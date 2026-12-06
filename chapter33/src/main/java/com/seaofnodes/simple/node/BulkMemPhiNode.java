package com.seaofnodes.simple.node;

import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.codegen.GlobalBits;
import com.seaofnodes.simple.type.Type;
import com.seaofnodes.simple.type.TypeMem;
import com.seaofnodes.simple.type.TypeSet;
import com.seaofnodes.simple.util.BAOS;
import com.seaofnodes.simple.util.Utils;

import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;

/**
 * A Phi for bulk memory.  It covers all aliases except {@link #_aliases};
 * those aliases must be represented by parallel precise MemPhis at the same
 * program slice.
 */
public class BulkMemPhiNode extends PhiNode {

    private static final BitSet EMPTY = new BitSet();

    // Excluded Aliases; empty means NO exclusions.
    // Directly visible by design.  Empty sets share EMPTY; splitAlias performs
    // copy-on-first-write and removes the node from GVN before mutation.
    public BitSet _aliases;

    public BulkMemPhiNode(String label, Node... inputs) {
        this(label,EMPTY,inputs);
    }

    private BulkMemPhiNode(String label, BitSet aliases, Node... inputs) {
        super(label, inputs);
        _aliases = aliases;
    }

    public BulkMemPhiNode(BulkMemPhiNode phi) {
        super(phi,phi._label);
        _aliases = phi._aliases.isEmpty() ? EMPTY : (BitSet)phi._aliases.clone();
    }

    public BulkMemPhiNode(RegionNode r, Node sample) {
        super(r,sample);
        _aliases = EMPTY;
    }

    public boolean isSplit(int alias) { return _aliases.get(alias); }

    @Override public Tag serialTag() { return Tag.BulkMemPhi; }

    @Override
    public void packed(BAOS baos, HashMap<String,Integer> strs, HashMap<Type,Integer> types,
                       IdentityHashMap<Node,Integer> anodes) {
        super.packed(baos,strs,types,anodes);
        baos.packed2(_aliases.cardinality());
        for( int alias = _aliases.nextSetBit(0); alias >= 0; alias = _aliases.nextSetBit(alias+1) )
            baos.packed2(alias);
    }

    static Node make(BAOS bais, String[] strs, Type[] types, GlobalBits fileAliases, GlobalBits aliases) {
        Node[] ins = new Node[bais.packed1()];
        String label = strs[bais.packed2()];
        BitSet bits = new BitSet();
        for( int i=bais.packed2(); i>0; i-- ) {
            int alias = bais.packed2();
            if( alias >= GlobalBits.RESERVED ) alias = aliases.map(fileAliases,alias);
            bits.set(alias);
        }
        return new BulkMemPhiNode(label,bits.isEmpty() ? EMPTY : bits,ins);
    }

    @Override
    public Type compute() {
        Type t = super.compute();
        if( !(t instanceof TypeMem mem) ) return t==Type.BOTTOM ? TypeMem.BOT : TypeMem.TOP;
        if( mem.isHigh() ) return TypeMem.TOP;
        // Split flags travel on their parallel precise Phis, just like values.
        TypeSet inits=mem._inits;
        for( int alias=_aliases.nextSetBit(0); alias>=0; alias=_aliases.nextSetBit(alias+1) )
            inits=inits.without(alias);
        return mem.withInits(inits);
    }

    @Override
    public Node idealize() {
        Node progress = super.idealize();
        if( progress != null ) return progress;
        if( ((RegionNode)region()).inProgress() || region().nIns()<=1 )
            return null;        // Input is in-progress

        // "Peek through" a MemJoin that covers this alias set on its default
        for( int i=1; i<nIns(); i++ )
            if( in(i) instanceof MemJoinNode mmm && canPeek(mmm) ) {
                setDef(i,mmm.in(1));
                return this;
            }

        // If any input or output uses or defines a specific alias we cover,
        // make a private MemPhi for it, and add it to the excluded list.
        for( int i=1; i<nIns(); i++ ) {
            int alias = inputAlias(in(i));
            if( alias!=0 )
                return slice(alias);
        }

        for( int i=0; i<nOuts(); i++ ) {
            int alias = outputAlias(out(i));
            if( alias!=0 )
                return slice(alias);
        }

        return null;
    }

    static public boolean checkMem(Node n, int alias) {
        for( Node m : n._inputs )
            // Bulk memory supplies this alias
            if( m instanceof BulkMemPhiNode bulk ) {
                if( bulk._aliases.get(alias) )
                    return false;
            } else if( m instanceof MemJoinNode mmm &&
                       mmm.in(1) instanceof BulkMemPhiNode bulk &&
                       bulk._aliases.get(alias) &&
                       !mmm.hasAlias(alias) )
                return false;
        return true;
    }


    // True if the MemJoin has no precise slice still covered by this Phi.
    private boolean canPeek(MemJoinNode mmm) {
        return !mmm.isSlice() && missingAlias(mmm)==0;
    }

    // Return an alias required by an input but still covered by this Phi, or 0.
    private int inputAlias(Node n) {
        return switch(n) {
        case ParmNode p -> { assert p._idx==1; yield 0; }
        case ProjNode proj -> 0;
        case ConstantNode con -> {
            assert !(con._con instanceof TypeMem tmem && tmem._alias != 1);
            yield 0;
        }
        case MemJoinNode mmm -> missingAlias(mmm);
        case MemOpNode mem -> unsplit(mem._alias);
        case BulkMemPhiNode bulk -> missingAlias(bulk);
        default -> throw Utils.TODO("Should not reach here");
        };
    }

    // Return an alias required by a user but still covered by this Phi, or 0.
    private int outputAlias(Node use) {
        // This decision depends backwards on an immediate user's alias/set.
        // Normal graph-neighbor enqueueing flows from defs to uses, so retain
        // an explicit forward dependency to revisit this Phi when the user
        // sharpens.
        use = addDepForwards(use);
        return switch(use) {
        case ScopeNode scope -> 0;
        case ParmNode parm -> 0;
        case MemJoinNode mmm -> missingAlias(mmm);
        case BulkMemPhiNode bulk -> missingAlias(bulk);
        case MemOpNode mem -> unsplit(mem._alias);
        case MemPhiNode phi -> unsplit(phi._alias);
        default -> {
            assert use instanceof ReturnNode || use instanceof CallNode || use instanceof CLInitNode
                : "Unexpected bulk-memory user "+use.getClass().getSimpleName()+"#"+use._nid+": "+use;
            yield 0;
        }
        };
    }

    // Alias zero/one is bulk, and an already excluded precise alias cannot
    // trigger another split of this Phi.
    private int unsplit(int alias) {
        if( alias <= 1 ) return 0;
        assert !_aliases.get(alias);
        return alias;
    }

    // First alias excluded by the neighboring bulk Phi but not by this one.
    private int missingAlias(BulkMemPhiNode bulk) {
        for( int alias = bulk._aliases.nextSetBit(0); alias >= 0; alias = bulk._aliases.nextSetBit(alias+1) )
            if( !_aliases.get(alias) )
                return alias;
        return 0;
    }

    // First explicit MemJoin slice still covered by this Phi. A user's slice
    // may point to this Phi after a precise Phi folds; splitting is still valid.
    private int missingAlias( MemJoinNode mmm ) {
        for( int i=2; i<mmm.nIns(); i+=3 )
            if( mmm.in(i)!=null && (mmm.fld((i-2)/3)!=null || mmm.in(i)!=mmm.in(1)) && !_aliases.get(mmm.aliasAt(i)) )
                return mmm.aliasAt(i);
        return 0;
    }

    // Slice out given alias
    private MemJoinNode slice( int alias ) {
        assert !_aliases.get(alias);
        // Inputs are the same; MemPhi will sharpen his own inputs.  If a
        // parallel precise Phi already exists, reuse it instead of building a
        // duplicate for the same Region/alias pair.
        Node mem = precisePhi(alias);
        assert ((TypeMem)mem._type)._alias==alias;
        // A parallel Phi may still be waiting for its inputs' type changes.
        // Do not replace this memory with slices carrying weaker escape facts.
        if( !readySlice(mem) ) return null;
        for( int old = _aliases.nextSetBit(0); old>=0; old = _aliases.nextSetBit(old+1) ) {
            Node prior = precisePhi(old);
            if( !readySlice(prior) ) return null;
        }

        BitSet aliases = ((BitSet)_aliases.clone());
        aliases.set(alias);
        BulkMemPhiNode bphi = new BulkMemPhiNode(_label,aliases);
        for( int i=0; i<nIns(); i++ )
            bphi.addDef(in(i));
        // Installing bphi creates a new bulk user with a different exclusion
        // set.  Queue the original memory inputs before bphi itself can peep
        // away and hide those neighbor relationships.
        for( int i=1; i<bphi.nIns(); i++ )
            CodeGen.CODE.add(bphi.in(i));
        // Do not peephole bphi here, as BulkMemPhi can recursively start a
        // second bulk rewrite before this one has finished.  Let the worklist
        // discover any further splits
        Node bulk = bphi.init();
        CodeGen.CODE.add(bulk);
        CodeGen.CODE.add(mem);
        return aggregate(bulk,alias,mem);
    }

    private boolean readySlice(Node precise) {
        TypeMem mem = (TypeMem)_type;
        TypeMem actual = (TypeMem)precise._type;
        if( mem._inits.contains(actual._alias) && !actual._inits.contains(actual._alias) ) {
            addDep(precise);
            return false;
        }
        // Other initialization guarantees belong to the bulk remainder.
        TypeMem part = actual.withInits(mem._inits);
        if( (!CodeGen.CODE.publicAlias(part._alias) && !mem._escAs.contains(part._alias)) || mem.meet(part).isa(mem) ) return true;
        precise.setType(precise.compute());
        if( mem.meet(((TypeMem)precise._type).withInits(mem._inits)).isa(mem) ) return true;
        addDep(precise);
        return false;
    }

    // Build aggregate memory over a bulk Phi, preserving every precise slice
    // which the bulk has already excluded.  The named alias is newly supplied
    // (or replaces its old slice).
    MemJoinNode aggregate(Node bulk, int alias, Node precise) {
        MemJoinNode mmm = new MemJoinNode(null,bulk);
        for( int old = _aliases.nextSetBit(0); old >= 0; old = _aliases.nextSetBit(old+1) )
            { assert old != alias; mmm.alias(old,precisePhi(old));}
        mmm.alias(alias,precise);
        assert checkMerge(mmm);
        mmm.init();
        return mmm;
    }

    // Find or make the precise Phi parallel to this bulk Phi at the same merge.
    private Node precisePhi(int alias) {
        MemPhiNode mphi = _findPhi(alias);
        if( mphi!=null ) return mphi;

        mphi = new MemPhiNode(ScopeNode.memName(alias),alias);
        mphi.addDef(region());
        // Due to cycles, must set before calling peephole
        // A public or reachable slice must preserve the bulk Phi's bound.
        // A private unescaped slice was excluded from that summary: include the
        // facts hidden in predecessor slices before wiring any cyclic Phis.
        TypeMem old = (TypeMem)_type;
        TypeSet inits=old._inits.join(TypeSet.of(alias));
        if( !CodeGen.CODE.publicAlias(alias) && !old._escAs.contains(alias) )
            old = (TypeMem)old.meet(sliceBound(this,alias,new BitSet()));
        mphi.setType(TypeMem.make(alias,old._t,old._one,old._clz,false,old._escFs,old._escAs,inits));
        for( int i=1; i<nIns(); i++ )
            mphi.addDef(CodeGen.CODE.add(preciseInput(in(i),alias)));
        return CodeGen.CODE.add(mphi);
    }

    // A bulk summary ignores private unescaped slots in MemJoin inputs. Follow the
    // same slots that splitting will expose, including across loop backedges.
    // A visited cycle contributes TOP; its incoming definitions supply the bound.
    private static TypeMem sliceBound(Node mem, int alias, BitSet visit) {
        if( visit.get(mem._nid) ) return TypeMem.TOP;
        visit.set(mem._nid);
        if( mem instanceof MemJoinNode merge && !merge.isSlice() ) {
            if( merge.hasAlias(alias) ) return merge.sliceType(alias,merge);
            return sliceBound(merge.pub(),alias,visit);
        }
        if( mem instanceof BulkMemPhiNode bulk ) {
            TypeMem bound = TypeMem.TOP;
            for( int i = 1; i < bulk.nIns(); i++ )
                bound = (TypeMem)bound.meet(sliceBound(bulk.in(i),alias,visit));
            return bound;
        }
        // Synthetic Never exits supply TOP, which contributes no memory facts.
        return mem._type instanceof TypeMem bound ? bound :
            mem._type.isHigh() ? TypeMem.TOP : TypeMem.BOT;
    }

    MemPhiNode _findPhi(int alias) {
        for( Node use : region().outs() )
            if( use instanceof MemPhiNode mphi && mphi._alias==alias )
                return mphi;
        return null;
    }

    // Select an alias already split out of a predecessor's bulk memory.
    private Node preciseInput(Node mem, int alias) {
        if( mem instanceof MemJoinNode mmm )
            return mmm.alias(alias);
        if( mem instanceof BulkMemPhiNode bulk && bulk.isSplit(alias) )
            return bulk.precisePhi(alias);
        return mem;
    }

    // Every alias excluded by a bulk default must be supplied explicitly.
    static boolean checkMerge(MemJoinNode mmm) {
        if( !(mmm.in(1) instanceof BulkMemPhiNode bulk) ) return true;
        for( int alias = bulk._aliases.nextSetBit(0); alias >= 0; alias = bulk._aliases.nextSetBit(alias+1) )
            if( !mmm.hasAlias(alias) )
                return false;
        return true;
    }

    @Override public boolean eq(Node n) {
        return _aliases.equals(((BulkMemPhiNode)n)._aliases) && super.eq(n);
    }

    @Override int hash() { return _aliases.hashCode(); }
}
