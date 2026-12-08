package com.seaofnodes.simple.codegen;

import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.tvar.*;
import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.util.WorkList;
import java.util.*;

/** Experimental unification-based allocation signatures. Walk callees before
 *  callers; instantiate a completed signature afresh at each call site.
 *  Formals are symbolic, never seeded from PointsTo's merged caller facts.
 *
 *  An input row contains pointer arguments and referenced static objects. Each
 *  pointer has a site set and its OWN open field row, keyed by field alias.
 *  The output row contains a pointer result and explicitly retained pointers.
 *  Field constraints are shared between input and output (weak updates).
 *  Scalar operations are omitted; pointer arguments conservatively count as
 *  uses. This does not yet express ordered replacement, drop, or frame bounds.
 *
 *  Unknown calls and recursive edges are explicit incomplete boundaries, NOT
 *  proofs of non-retention. No IR edits, loading, or storage decisions.
 */
public final class AllocationSignatures {
    public static final class Signature {
        public final FunNode _fun;
        public final IdentityHashMap<Node,TVPtr> _values = new IdentityHashMap<>();
        public final IdentityHashMap<CallNode,ArrayList<TVLambda>> _calls = new IdentityHashMap<>();
        public final ArrayList<String> _boundaries = new ArrayList<>();
        public TVLambda _type;
        private final ArrayList<Node> _body = new ArrayList<>();
        private final ArrayList<ParmNode> _parms = new ArrayList<>();
        private final ArrayList<ConstantNode> _statics = new ArrayList<>();
        private final HashMap<String,TVPtr> _globals = new HashMap<>();
        private final ArrayList<TVar> _retained = new ArrayList<>();
        private boolean _active;

        private Signature(FunNode fun) { _fun = fun; }
        public boolean complete() { return _boundaries.isEmpty(); }
        public TVPtr value(Node n) {
            TVPtr ptr = _values.get(n);
            return ptr==null ? null : (TVPtr)ptr.find();
        }
    }

    private final CodeGen _code;
    public final IdentityHashMap<FunNode,Signature> _functions = new IdentityHashMap<>();
    public final ArrayList<Signature> _order = new ArrayList<>(); // Callees first.

    public AllocationSignatures(CodeGen code) {
        assert code._phase==CodeGen.Phase.Allocation;
        _code = code;
        code._start.walk(n -> {
            if( n instanceof FunNode fun && !fun._type.isHigh() )
                _functions.put(fun,new Signature(fun));
            return null;
        });
        var functions = new ArrayList<>(_functions.keySet());
        functions.sort(Comparator.comparingInt(n -> n._nid));
        for( FunNode fun : functions ) infer(_functions.get(fun));
    }

    private static TVPtr pointer(TypeSet sites) {
        return new TVPtr(sites,new TVStruct(new String[0],new TVar[0],new TVLeaf()));
    }
    private static boolean pointer(Node n) {
        return n!=null && n._type instanceof TypeMemPtr && !n._type.isHigh();
    }
    private TVPtr value(Signature sig, Node n) {
        TVPtr old = sig._values.get(n);
        if( old!=null ) return (TVPtr)old.find();
        TVPtr ptr = pointer(n instanceof NewNode || n instanceof ConstantNode
                            ? TypeSet.of(n._nid) : TypeSet.EMPTY);
        if( n instanceof ConstantNode con ) {
            TVPtr prior = sig._globals.putIfAbsent(global(con),ptr);
            if( prior!=null ) ptr.unify(prior);
            sig._statics.add(con);
        }
        sig._values.put(n,ptr);
        return ptr;
    }

    // Follow local definitions, cutting interprocedural linkage at parameters
    // and CallEnds. Following those IR inputs would import other callers!
    private void body(Signature sig) {
        WorkList<Node> work = new WorkList<>();
        work.push(sig._fun.ret());
        for( Node n; (n = work.popOnce())!=null; ) {
            if( n instanceof FunNode || n instanceof StartNode || n instanceof FunPtrNode ) continue;
            sig._body.add(n);
            if( n instanceof ParmNode parm ) {
                assert parm.fun()==sig._fun;
                if( pointer(parm) ) sig._parms.add(parm);
                continue;
            }
            if( n instanceof CallEndNode end ) { work.push(end.call()); continue; }
            if( n instanceof SummaryNode ) continue;
            for( Node def : n._inputs ) work.push(def);
        }
        sig._body.sort(Comparator.comparingInt(n -> n._nid));
        sig._parms.sort(Comparator.comparingInt(n -> n._idx));
    }

    private void infer(Signature sig) {
        if( sig._type!=null ) return;
        sig._active = true;
        if( sig._fun._extern || sig._fun.summary()!=null ) {
            sig._boundaries.add("native or unloaded body");
        } else {
            body(sig);
            for( Node n : sig._body ) constrain(sig,n);
            for( Node n : sig._body ) if( n instanceof CallNode call ) call(sig,call);
        }
        TreeMap<String,TVar> input = new TreeMap<>(), output = new TreeMap<>();
        for( ParmNode parm : sig._parms ) input.put(argument(parm._idx),value(sig,parm));
        sig._statics.sort(Comparator.comparingInt(n -> n._nid));
        for( ConstantNode con : sig._statics ) input.put(global(con),value(sig,con));
        if( pointer(sig._fun.ret().expr()) ) output.put("return",value(sig,sig._fun.ret().expr()));
        IdentityHashMap<TVar,Boolean> seen = new IdentityHashMap<>();
        for( TVar retained : sig._retained )
            if( seen.put(retained.find(),true)==null ) output.put("retain"+seen.size(),retained);
        sig._type = new TVLambda(row(input),row(output));
        sig._active = false;
        _order.add(sig);
    }

    private static String argument(int idx) { return "arg"+idx; }
    private static String global(ConstantNode con) {
        TypeMemPtr ptr = (TypeMemPtr)con._type;
        // Different constant views of one class still name one singleton.
        return TypeStruct.startsClzPrefix(ptr._obj._name) ? ptr._obj._name : "static#"+con._nid;
    }
    private static TVStruct row(TreeMap<String,TVar> fields) {
        return new TVStruct(fields.keySet().toArray(String[]::new),fields.values().toArray(TVar[]::new));
    }

    /** Alias identity distinguishes unrelated classes' same-spelled fields.
     *  The owner is structural, not baked into the label as a formal's name. */
    public static String field(MemOpNode mem) { return "alias"+mem._alias+":"+mem._name; }
    private TVar field(Signature sig, MemOpNode mem) {
        TVPtr owner = value(sig,mem.ptr());
        TVStruct fields = (TVStruct)owner.target();
        String label = field(mem);
        TVar val = fields.field(label);
        if( val==null ) {
            val = pointer(TypeSet.EMPTY);
            fields.unify(new TVStruct(new String[]{label},new TVar[]{val},new TVLeaf()));
        }
        if( mem._alias<=1 ) sig._boundaries.add("unresolved field at "+mem.uniqueName());
        return val;
    }

    private void forward(Signature sig, Node n, Node def) {
        if( pointer(def) ) value(sig,n).unify(value(sig,def));
        else if( def!=null && def._type!=Type.NIL && !def._type.isHigh() )
            unknown(sig,n,"non-pointer source");
    }
    private void constrain(Signature sig, Node n) {
        // These constraints are equalities, including Phi joins and weak
        // field stores. Install each once; union-find handles loop cycles.
        switch( n ) {
        case NewNode alloc -> value(sig,alloc);
        case StoreNode store when pointer(store.val()) -> field(sig,store).unify(value(sig,store.val()));
        case LoadNode load when pointer(load) -> value(sig,load).unify(field(sig,load));
        case ParmNode parm when pointer(parm) -> {
            value(sig,parm);
            if( parm._idx==2 && sig._fun.sig().arg(0)==TypePtr.PTR )
                sig._boundaries.add("unfolded class receiver");
        }
        case PhiNode phi when pointer(phi) -> {
            for( int i = 1; i<phi.nIns(); i++ ) forward(sig,phi,phi.in(i));
        }
        case ProjNode proj when pointer(proj) -> {
            if( proj.in(0) instanceof NewNode alloc && proj._idx==0 )
                value(sig,proj).unify(value(sig,alloc));
            else if( proj.in(0) instanceof CallEndNode end && proj._idx==2 )
                value(sig,proj).unify(value(sig,end));
            else unknown(sig,proj,"pointer projection");
        }
        case ReadOnlyNode ro when pointer(ro) -> forward(sig,ro,ro.in(1));
        case GuardNode guard when pointer(guard) -> forward(sig,guard,guard.in(1));
        case ConstructNode con when pointer(con) -> forward(sig,con,con.in(1));
        case InitViewNode view when pointer(view) -> forward(sig,view,view.in(1));
        case ConvertNode cvt when pointer(cvt) -> forward(sig,cvt,cvt.in(1));
        case ArrayInitNode ary when pointer(ary) -> forward(sig,ary,ary.in(2));
        case PtrToIntNode raw -> {
            if( pointer(raw.in(1)) ) sig._retained.add(value(sig,raw.in(1)));
            sig._boundaries.add("raw pointer at "+raw.uniqueName());
        }
        case ConstantNode con when pointer(con) -> value(sig,con);
        case CLInitNode init -> {
            if( init.cproj(3)!=null && !init.cproj(3)._type.isHigh() )
                sig._boundaries.add("class initialization at "+init.uniqueName());
        }
        default -> { if( pointer(n) ) unknown(sig,n,"unhandled "+n.getClass().getSimpleName()); }
        }
    }

    private void unknown(Signature sig, Node n, String reason) {
        value(sig,n).unify(pointer(TypeSet.FULL));
        sig._boundaries.add(reason+" at "+n.uniqueName());
    }

    private void call(Signature sig, CallNode call) {
        if( Intrinsic.pure(call) || Intrinsic.exitsProcess(call) ) return;
        boolean unknown = !(call.fptr()._type instanceof TypeFunPtr);
        if( call.fptr()._type instanceof TypeFunPtr fp ) {
            unknown = !fp.fidxs().isFinite();
            for( int fidx = next(fp,0); fidx>=0; fidx = next(fp,fidx) ) {
                Signature target = _functions.get(_code._link(fidx));
                if( target==null || target._active || target._fun._extern || target._fun.summary()!=null ) {
                    unknown = true;
                    continue;
                }
                infer(target);
                TVLambda fresh = (TVLambda)target._type.fresh();
                sig._calls.computeIfAbsent(call,k -> new ArrayList<>()).add(fresh);
                TVStruct input = (TVStruct)fresh.input(), output = (TVStruct)fresh.result();
                for( ParmNode parm : target._parms ) {
                    if( parm._idx==2 && target._fun.sig().arg(0)==TypePtr.PTR ) continue;
                    if( parm._idx<call.nIns()-1 && pointer(call.arg(parm._idx)) )
                        input.field(argument(parm._idx)).unify(value(sig,call.arg(parm._idx)));
                }
                // Static objects are non-generative. Rebind their fresh views
                // to this caller's views instead of inventing a global per call.
                for( ConstantNode con : target._statics ) input.field(global(con)).unify(value(sig,con));
                TVar result = output.field("return");
                if( result!=null && call.cend()!=null ) value(sig,call.cend()).unify(result);
                for( int i = 1; ; i++ ) {
                    TVar retained = output.field("retain"+i);
                    if( retained==null ) break;
                    sig._retained.add(retained);
                }
                if( !target.complete() ) sig._boundaries.add("incomplete callee "+target._fun._name+" at C"+call._nid);
            }
        }
        if( unknown ) {
            sig._boundaries.add("unknown/native/summary/recursive target at C"+call._nid);
            int first = call.fptr()._type instanceof TypeFunPtr fp && fp.nargs()>0 && fp.arg(0)==TypePtr.PTR ? 3 : 2;
            for( int i = first; i<call.nIns()-1; i++ )
                if( pointer(call.in(i)) ) sig._retained.add(value(sig,call.in(i)));
            if( call.cend()!=null && call.cend()._type instanceof TypeTuple tt && tt.ret() instanceof TypeMemPtr )
                value(sig,call.cend()).unify(pointer(TypeSet.FULL));
        }
    }

    private int next(TypeFunPtr fp, int after) {
        return fp.fidxs().isFinite() ? fp.fidxs().next(after) : fp.fidxs().nextKnown(after,_code._linker.len());
    }

    @Override public String toString() {
        // Aliases remain the structural identity. Resolve readable names only
        // when printing, using the field's object type (not the formal's name).
        HashMap<String,String> labels = new HashMap<>();
        HashMap<Integer,String> sites = new HashMap<>();
        for( Signature sig : _order )
            for( Node n : sig._values.keySet() )
                if( n instanceof NewNode || n instanceof ConstantNode )
                    sites.put(n._nid,(n instanceof NewNode ? "New#" : "Static#")+n._nid);
        for( Signature sig : _order )
            for( Node n : sig._body )
                if( n instanceof MemOpNode mem && mem.ptr()._type instanceof TypeMemPtr ptr && mem._alias>1 ) {
                    String owner = ptr._obj._name;
                    if( TypeStruct.startsClzPrefix(owner) ) owner = owner.substring(TypeStruct.CLZ.length());
                    owner = owner.substring(owner.lastIndexOf('.')+1);
                    labels.put(field(mem),owner+"."+mem._name);
                }
        SB out = new SB().p("Allocation signatures (callee first; experimental, no lifetime decisions)\n");
        for( Signature sig : _order ) {
            out.p('F').p(sig._fun._nid).p(' ').p(sig._fun._name).p(sig.complete() ? "\n  " : " [incomplete]\n  ");
            out.p(sig._type.toString(labels,sites)).p('\n');
            for( String boundary : sig._boundaries ) out.p("  ? ").p(boundary).p('\n');
            for( Node n : sig._body ) {
                if( n instanceof NewNode ) out.p("  New#").p(n._nid).p(" = ").p(sig.value(n).toString(labels,sites)).p('\n');
                if( n instanceof CallNode call && sig._calls.containsKey(call) )
                    for( TVLambda instance : sig._calls.get(call) )
                        out.p("  C").p(call._nid).p(' ').p(call.name()).p(" = ").p(instance.toString(labels,sites)).p('\n');
            }
        }
        return out.toString();
    }
}
