package com.seaofnodes.simple.node;

import com.seaofnodes.print.ExprPrinter;
import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.codegen.GlobalBits;
import com.seaofnodes.simple.parser.Var;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.*;
import java.util.*;

/**
 * Join ordinary aliases, completed private allocations, and partial
 * allocations (as read-only loans).  Input 0 is control, input 1 the bulk
 * default.  Each dense alias entry after that holds a {public memory, private
 * memory, owner pointer} triple, and a Field.  Ordinary entries have null
 * private and owner inputs.  Fields name publication/loan entries; a borrow
 * bit distinguishes MID-construction loans from POST-construction publication.
 *
 * Several fields can share one private aggregate and owner.  Nested allocations
 * of the same class nest joins: one alias entry names one private owner.  This
 * can only happen if we have nested constructors fir the same class, e.g.
 * allocate another Link insight of allocating a Link.
 *
 * MID-construction inputs are used to order private memory updates vs calls
 * taking partial objects.
 *
 * Bulk types summarize externally reachable contents. A precise slice view
 * uses the same node, with _slice set, to retain a field's value and escape
 * bounds through memory Phis and calls. Such views are made only on demand.
 */
public class MemJoinNode extends Node {
    // Dense input to alias map
    private AryInt _aliases;
    // Alias to input map
    private IntHashMap _aliasToInput;
    // Field by input
    private Ary<Field> _fields;
    // Borrow bit by input
    private BitSet _borrows;

    private int _slice;                 // Zero for bulk, alias for a precise view.
    private int _aliasLimit=2;          // Preserve ordinary aggregate fold eligibility.

    public MemJoinNode(Node... nodes) { super(nodes); _type=TypeMem.BOT; }
    public MemJoinNode(MemJoinNode mem) {
        super(mem);
        copyAliases(mem);
        // Ownership is a typing/alias proof, not a runtime machine operand.
        for( int i=0; i<size(); i++ ) _inputs.set(4+3*i,null);
    }
    private void copyAliases(MemJoinNode mem) {
        _slice=mem._slice;
        _aliasLimit=mem._aliasLimit;
        if( mem._aliases==null ) return;
        _aliases=new AryInt().addAll(mem._aliases);
        _fields=new Ary<>(mem._fields.asAry());
        _borrows=(BitSet)mem._borrows.clone();
        _aliasToInput=new IntHashMap(0);
        reindex();
    }
    @Override protected Object clone() throws CloneNotSupportedException {
        MemJoinNode copy=(MemJoinNode)super.clone();
        copy.copyAliases(this);
        return copy;
    }

    public Node pub ()      { return in(1); }
    public Node pub (int i) { return in(2+3*i); }
    public Node priv(int i) { return in(3+3*i); }
    public Node self(int i) { return in(4+3*i); }
    public Field fld(int i) { return _fields.at(i); }
    public boolean borrow(int i) { return _borrows.get(i); }
    public int size() { return _aliases==null ? 0 : _aliases.len(); }
    public boolean isSlice() { return _slice!=0; }
    public int sliceAlias() { return _slice; }
    public int aliasAt(int input) { assert (input-2)%3==0; return _aliases.at((input-2)/3); }
    public Node in(Var v) { return in(v._idx); }

    private int findAlias(int alias) { return _aliasToInput==null ? 0 : _aliasToInput.get(alias); }
    public boolean hasAlias(int alias) { return findAlias(alias)!=0; }
    private void reindex() {
        _aliasToInput.clear();
        for( int i=0; i<size(); i++ ) _aliasToInput.put(_aliases.at(i),2+3*i);
    }
    private void removeAlias(int idx) {
        int input=2+3*idx;
        for( int j=0; j<3; j++ ) { setDef(input,null); _inputs.remove(input); }
        _aliases.remove(idx);
        _fields.remove(idx);
        for( int i=idx; i<size(); i++ ) _borrows.set(i,_borrows.get(i+1));
        _borrows.clear(size());
        reindex();
    }

    // Explicit ordinary slice, a precise join view, or null if defaulted.
    public Node explicitAlias(int alias) {
        int input = findAlias(alias);
        if( input==0 ) return null;
        int idx=(input-2)/3;
        if( fld(idx)==null ) return pub(idx);
        if( _slice==alias ) return this;
        MemJoinNode slice = new MemJoinNode(null,pub(idx));
        slice.join(fld(idx),pub(idx),priv(idx),self(idx),borrow(idx));
        slice._slice=alias;
        return slice.peephole();
    }

    // The precise alias slice
    public Node alias(int alias) {
        if( pub()._type.isHigh() ) return pub();
        Node precise = explicitAlias(alias);
        assert !(pub() instanceof BulkMemPhiNode bulk && bulk.isSplit(alias) && precise==null);
        return precise==null ? pub() : precise;
    }

    // Set precise alias slice
    public Node alias(int alias, Node value) {
        if( alias==1 ) return setDef(1,value);
        if( value==null ) {
            int input=findAlias(alias);
            if( input!=0 ) removeAlias((input-2)/3);
        } else entry(alias,null,value,null,null,false);
        return value;
    }
    public MemJoinNode join(Field fld, Node pub, Node priv, Node self, boolean borrow) {
        entry(fld._alias,fld,pub,priv,self,borrow);
        return this;
    }
    private void entry(int alias, Field fld, Node pub, Node priv, Node self, boolean borrow) {
        assert alias>1;
        _aliasLimit=Math.max(_aliasLimit,alias+1);
        if( _aliases==null ) {
            _aliases=new AryInt(); _fields=new Ary<>(Field.class);
            _borrows=new BitSet(); _aliasToInput=new IntHashMap(0);
        }
        int input=findAlias(alias), idx;
        if( input==0 ) {
            idx=0;
            while( idx<size() && _aliases.at(idx)<alias ) idx++;
            for( int i=size(); i>idx; i-- ) _borrows.set(i,_borrows.get(i-1));
            _aliases.insert(idx,alias);
            _fields.insert(fld,idx);
            input=2+3*idx;
            insertDef(input  ,pub );
            insertDef(input+1,priv);
            insertDef(input+2,self);
            reindex();
        } else {
            idx=(input-2)/3;
            // Retain new inputs before replacing an old input's last use.
            if( pub !=null ) pub .keep();
            if( priv!=null ) priv.keep();
            if( self!=null ) self.keep();
            setDef(input  ,pub );
            setDef(input+1,priv);
            setDef(input+2,self);
            if( pub !=null ) pub .unkeep();
            if( priv!=null ) priv.unkeep();
            if( self!=null ) self.unkeep();
            _fields.set(idx,fld);
        }
        _borrows.set(idx,borrow);
    }

    @Override public String label() { return _slice==0 ? "MEMJOIN" : "Join#"+_slice; }
    @Override public boolean isMem() { return true; }
    @Override protected ExprPrinter<Node> _print1(ExprPrinter<Node> p) {
        p.p(label()).p("[ ");
        for( int i=0; i<size(); i++ ) {
            p.p(_aliases.at(i)).p(":").n(pub(i));
            if( fld(i)!=null ) p.p(borrow(i) ? " borrow{" : " publish{").n(priv(i)).p(",").n(self(i)).p("}");
            p.p(" ");
        }
        return p.p("]");
    }

    @Override public Type compute() {
        if( _slice!=0 ) return joined(0,this);
        Type tmem=pub()._type;
        if( !(tmem instanceof TypeMem defmem) ) return tmem.isHigh() ? TypeMem.TOP : TypeMem.BOT;
        if( defmem.isHigh() ) return TypeMem.TOP;
        TypeSet inits=defmem._inits;
        // Overrides supply only their named alias. Counting other flags from
        // an old slice would lose guarantees when this join is flattened.
        for( int i=0; i<size(); i++ ) {
            int alias=_aliases.at(i);
            inits=inits.without(alias);
            Type part=fld(i)==null ? pub(i)._type : joined(i,this);
            if( part.isHigh() || (part instanceof TypeMem mem && mem._inits.contains(alias)) )
                inits=inits.with(alias);
        }
        if( defmem._one ) {
            if( !(defmem._t instanceof TypeStruct ts) ) return defmem.escapes(defmem._t);
            for( int i=0; i<size(); i++ ) {
                Node in=pub(i);
                if( in!=null && in._type.isHigh() ) return TypeMem.TOP;
                if( in instanceof StoreNode st ) {
                    Type val=((TypeMem)st._type)._t;
                    Field old=ts.field(st._name);
                    if( old==null ) {
                        assert ts._open;
                        old=Field.make(st._name,Type.BOTTOM,st._alias,st._init);
                        ts=ts.add(old);
                    }
                    ts=ts.replace(old.makeFrom(val));
                }
            }
            return TypeMem.makePrivate(ts).withInits(inits);
        }
        TypeMem mem=defmem;
        for( int i=0; i<size(); i++ ) {
            int alias=_aliases.at(i);
            if( (CodeGen.CODE.publicAlias(alias) || mem._escAs.contains(alias)) && pub(i)!=null ) {
                Type part=fld(i)==null ? pub(i)._type : joined(i,this);
                if( !part.isHigh() ) mem=(TypeMem)mem.meet(part);
            }
        }
        return mem.withInits(inits);
    }

    public TypeMem sliceType(int alias, Node dep) {
        dep.addDepForwards(this);
        int input=findAlias(alias);
        if( input!=0 ) return joined((input-2)/3,dep);
        return memoryType(pub(),alias,dep);
    }
    private static TypeMem memoryType(Node n, int alias, Node dep) {
        dep.addDepForwards(n);
        if( n instanceof MemJoinNode join && !join.isSlice() ) return join.sliceType(alias,dep);
        return n._type instanceof TypeMem mem ? mem : n._type.isHigh() ? TypeMem.TOP : TypeMem.BOT;
    }
    private TypeMem joined(int idx, Node dep) {
        int alias=_aliases.at(idx);
        TypeMem mpub=memoryType(pub(idx),alias,dep);
        Field fld=fld(idx);
        if( fld==null ) return mpub;
        Node owner=self(idx);
        if( owner!=null && dep.addDepForwards(owner)._type instanceof TypeMemPtr ptr && ptr.isConstant() && ptr._obj.isConAry() ) return mpub;
        TypeMem mpriv=memoryType(priv(idx),alias,dep);
        if( mpriv.isHigh() || mpub.isHigh() ) return TypeMem.TOP;
        assert mpriv._alias==1 || mpriv._alias==alias;
        assert mpub ._alias==1 || mpub ._alias==alias;
        Type value=mpriv._t;
        if( value instanceof TypeStruct ts ) {
            int fldx=ts.findAlias(alias);
            value=fldx<0 ? TypeScalar.BOT : ts.at(fldx)._t;
        }
        Type bound=fld._t;
        if( borrow(idx) && bound instanceof TypeMemPtr ptr && TypeMemPtr.mayBePartial(value) ) bound=ptr.withPartial(true).partialBound();
        Type t=value.meet(mpub._t).join(bound);
        TypeMem result=TypeMem.make(alias,t,false,false,!borrow(idx) && fld._final,mpub._escFs,mpub._escAs);
        return borrow(idx) ? result : result.escapesFrom(t,mpub);
    }

    // Unknown aliasing keeps the join, never discards a memory side.
    public Node memory(int alias, Node ptr, Node dep) {
        dep.addDep(this);
        int input=findAlias(alias);
        if( input==0 ) return pub();
        int idx=(input-2)/3;
        if( fld(idx)==null ) return pub(idx);
        if( !fld(idx)._extern ) {
            Node owner=address(self(idx),dep);
            ptr=address(ptr,dep);
            if( ptr==owner ) return priv(idx);
            if( ptr instanceof ProjNode a && a.in(0) instanceof NewNode &&
                owner instanceof ProjNode b && b.in(0) instanceof NewNode && a.in(0)!=b.in(0) )
                return pub(idx);
        }
        return this;
    }
    private static Node address(Node ptr, Node dep) {
        dep.addDep(ptr);
        while( ptr instanceof InitViewNode || ptr instanceof ReadOnlyNode ||
               (ptr instanceof ConstructNode con && con._partial) ) {
            ptr=ptr.in(1);
            dep.addDep(ptr);
        }
        return ptr;
    }

    @Override public Node idealize() {
        boolean progress=false, allDefault=size()==_aliasLimit-2;
        for( int i=0; i<size(); i++ ) {
            if( fld(i)!=null ) {
                Node owner=self(i);
                if( owner!=null && owner._type instanceof TypeMemPtr ptr && ptr.isConstant() && ptr._obj.isConAry() ) {
                    if( isSlice() ) return pub(i);
                    alias(_aliases.at(i),pub(i));
                    return this;
                }
                for( int j=0; j<2; j++ ) {
                    int input=2+3*i+j;
                    if( in(input) instanceof MemJoinNode join && !join.isSlice() ) {
                        Node n=join.alias(_aliases.at(i));
                        if( n!=in(input) ) { setDef(input,n); return this; }
                    }
                }
                if( isSlice() && owner!=null && owner._type.isHigh() ) {
                    if( pub(i)._type.isa(_type) ) return pub(i);
                    addDep(pub(i));
                }
                allDefault=false;
            } else if( pub(i)==pub() ) { removeAlias(i--); progress=true; }
            else allDefault=false;
        }
        if( allDefault && !isSlice() ) return pub();
        // Preserve triples while flattening; an ordinary override replaces
        // the entire entry. A precise view cannot supply the bulk remainder.
        if( !isSlice() && pub() instanceof MemJoinNode mem && !mem.isSlice() ) {
            keep();
            for( int i=0; i<mem.size(); i++ ) {
                int alias=mem._aliases.at(i);
                if( findAlias(alias)==0 ) entry(alias,mem.fld(i),mem.pub(i),mem.priv(i),mem.self(i),mem.borrow(i));
            }
            CodeGen.CODE.add(mem.pub());
            setDef(1,mem.pub());
            return unkeep();
        }
        return progress ? this : null;
    }

    void _useless() {
        for( int i=1; i<nIns(); i++ )
            if( in(i) instanceof PhiNode phi ) {
                Node in=phi.peephole();
                CodeGen.CODE.addAll(phi._outputs);
                phi.moveDepsToWorklist();
                if( in!=phi ) { if( !phi.iskeep() ) phi.subsume(in); setDef(i,in); }
            }
    }
    @Override boolean _upgradeType(HashMap<String,Type> types) {
        boolean progress=false;
        for( int i=0; i<size(); i++ ) {
            Field fld=fld(i);
            if( fld==null ) continue;
            Field next=(Field)fld.upgradeType(types);
            if( next!=fld ) { unlock(); _fields.set(i,next); progress=true; }
        }
        return progress;
    }
    @Override public boolean eq(Node n) {
        MemJoinNode join=(MemJoinNode)n;
        return this==n || (isSlice() && _slice==join._slice && fld(0)==join.fld(0) && borrow(0)==join.borrow(0));
    }
    @Override int hash() { return _slice==0 ? 0 : _slice ^ fld(0).hashCode() ^ (borrow(0) ? 1024 : 0); }

    @Override public Tag serialTag() { return Tag.MemJoin; }
    @Override public void packed(BAOS baos, HashMap<String,Integer> strs, HashMap<Type,Integer> types, IdentityHashMap<Node,Integer> nodes) {
        baos.packed4(_slice);
        baos.packed4(_aliasLimit);
        baos.packed2(size());
        for( int i=0; i<size(); i++ ) {
            assert !borrow(i); // Source ^ interfaces are not separately compiled.
            baos.packed2(_aliases.at(i));
            baos.packed2(fld(i)==null ? 0 : types.get(fld(i))+1);
        }
    }
    static MemJoinNode make(BAOS bais, Type[] types, GlobalBits fileAliases, GlobalBits aliases) {
        MemJoinNode mem=new MemJoinNode(null,null);
        int slice=bais.packed4();
        mem._slice=slice==0 ? 0 : aliases.map(fileAliases,slice);
        int limit=bais.packed4(), size=bais.packed2();
        for( int i=0; i<size; i++ ) {
            int alias=aliases.map(fileAliases,bais.packed2()), type=bais.packed2();
            // Retain edge order even when alias renaming reorders IDs.
            if( mem._aliases==null ) {
                mem._aliases=new AryInt(); mem._fields=new Ary<>(Field.class);
                mem._borrows=new BitSet(); mem._aliasToInput=new IntHashMap(0);
            }
            mem._aliases.push(alias);
            mem._fields.add(type==0 ? null : (Field)types[type-1]);
            mem.addDef(null); mem.addDef(null); mem.addDef(null);
            mem._aliasLimit=Math.max(mem._aliasLimit,alias+1);
        }
        mem._aliasLimit=Math.max(mem._aliasLimit,limit);
        if( size!=0 ) mem.reindex();
        return mem;
    }
}
