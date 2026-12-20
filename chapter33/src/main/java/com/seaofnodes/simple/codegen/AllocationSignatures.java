package com.seaofnodes.simple.codegen;

import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.tvar.*;
import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.util.WorkList;
import com.seaofnodes.simple.util.Utils;
import java.util.*;

/** Experimental unification-based allocation signatures. Walk callees before
 *  callers; instantiate a completed signature afresh at each call site.
 *  Formals are symbolic, never seeded from PointsTo's merged caller facts.
 *
 *  An input row contains pointer arguments and referenced static objects. Each
 *  pointer has a site set and its OWN open field row, keyed by field alias.
 *  The output row contains a pointer result and explicitly retained pointers.
 *  Unmatched field constraints are shared between input and output (weak updates).
 *  Local replacement matches instead produce guarded TVReplace effects.
 *  Scalar operations are omitted; pointer arguments conservatively count as
 *  uses. Replacement effects retain their store/call execution context, but
 *  post-call state composition, drop, and frame bounds remain unfinished.
 *
 *  Unknown calls and recursive edges are explicit incomplete boundaries, NOT
 *  proofs of non-retention. No IR edits, loading, or storage decisions.
 */
public final class AllocationSignatures {
    public static final class Signature {
        public final FunNode _fun;
        public final IdentityHashMap<Node,TVPtr> _tvars = new IdentityHashMap<>();
        public final IdentityHashMap<CallNode,ArrayList<TVLambda>> _calls = new IdentityHashMap<>();
        public final ArrayList<String> _boundaries = new ArrayList<>();
        public final IdentityHashMap<StoreNode,TVReplace> _replacements = new IdentityHashMap<>();
        public TVLambda _type;
        private final TreeMap<String,TVar> _effects = new TreeMap<>();
        private final ArrayList<Node> _body = new ArrayList<>();
        private final ArrayList<ParmNode> _parms = new ArrayList<>();
        private final ArrayList<ConstantNode> _statics = new ArrayList<>();
        private final HashMap<String,TVPtr> _globals = new HashMap<>();
        private final ArrayList<TVar> _retained = new ArrayList<>();
        private boolean _active;

        private Signature(FunNode fun) { _fun = fun; }
        public boolean complete() { return _boundaries.isEmpty(); }
        public TVPtr tvar(Node n) {
            TVPtr ptr = _tvars.get(n);
            return ptr==null ? null : (TVPtr)ptr.find();
        }
    }

    private final CodeGen _code;
    private final boolean _matchReplacements;
    private AllocationSignatures _conservative;
    public final IdentityHashMap<FunNode,Signature> _functions = new IdentityHashMap<>();
    private final ArrayList<Signature> _order = new ArrayList<>(); // Callees first.
    public ArrayList<Signature> order() { return _order; }

    public AllocationSignatures(CodeGen code) {
        this(code,true);
    }

    AllocationSignatures(CodeGen code, boolean replacements) {
        assert code._phase==CodeGen.Phase.Allocation;
        _code = code;
        _matchReplacements = replacements;
        code._start.walk(n -> {
            if( n instanceof FunNode fun && !fun._type.isHigh() )
                _functions.put(fun,new Signature(fun));
            return null;
        });
        var functions = new ArrayList<>(_functions.keySet());
        functions.sort(Comparator.comparingInt(n -> n._nid));
        for( FunNode fun : functions )
            if( !fun._extern && fun.summary()==null ) body(_functions.get(fun));
        for( FunNode fun : functions ) infer(_functions.get(fun));
    }

    // Fixed-frame selection still consumes the complete weak-update summary.
    // Replacement state composition is experimental and must not weaken its
    // escape proof. Build this view only when a client actually requests it.
    public AllocationSignatures conservative() {
        if( !_matchReplacements ) return this;
        if( _conservative==null ) _conservative = new AllocationSignatures(_code,false);
        return _conservative;
    }

    private static TVPtr pointer(TypeSet sites) {
        //return new TVPtr(sites,new TVStruct(new String[0],new TVar[0],new TVLeaf()));
        throw Utils.TODO();
    }
    private static boolean pointer(Node n) {
        return n!=null && n._type instanceof TypeMemPtr && !n._type.isHigh();
    }
    private TVPtr value(Signature sig, Node n) {
        TVPtr old = sig._tvars.get(n);
        if( old!=null ) return (TVPtr)old.find();
        TVPtr ptr = pointer(n instanceof NewNode || n instanceof ConstantNode
                            ? TypeSet.of(n._nid) : TypeSet.EMPTY);
        if( n instanceof ConstantNode con ) {
            TVPtr prior = sig._globals.putIfAbsent(global(con),ptr);
            if( prior!=null ) ptr.unify(prior);
            sig._statics.add(con);
        }
        sig._tvars.put(n,ptr);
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
            if( _matchReplacements ) replacements(sig);
            for( Node n : sig._body ) constrain(sig,n);
            for( Node n : sig._body ) if( n instanceof CallNode call ) call(sig,call);
            // Another equality (for example through a helper's returned value)
            // can defeat the local distinction. Do not advertise it as a match.
            for( Node n : sig._body )
                if( n instanceof StoreNode store ) {
                    TVReplace replace = sig._replacements.get(store);
                    if( replace!=null && replace.before()==replace.after() ) {
                        sig._replacements.remove(store);
                        sig._effects.remove("on Store#"+store._nid);
                        sig._boundaries.add("replacement distinction lost at Store#"+store._nid);
                    }
                }
        }
        TreeMap<String,TVar> input = new TreeMap<>(), output = new TreeMap<>();
        for( ParmNode parm : sig._parms ) input.put(argument(parm._idx),value(sig,parm));
        sig._statics.sort(Comparator.comparingInt(n -> n._nid));
        for( ConstantNode con : sig._statics ) input.put(global(con),value(sig,con));
        if( pointer(sig._fun.ret().expr()) ) output.put("return",value(sig,sig._fun.ret().expr()));
        IdentityHashMap<TVar,Boolean> seen = new IdentityHashMap<>();
        for( TVar retained : sig._retained )
            if( seen.put(retained.find(),true)==null ) output.put("retain"+seen.size(),retained);
        if( !sig._effects.isEmpty() ) output.put("effects",row(sig._effects));
        //sig._type = new TVLambda(row(input),row(output));
        //sig._active = false;
        //_order.add(sig);
        throw Utils.TODO();
    }

    private static String argument(int idx) { return "arg"+idx; }
    private static String global(ConstantNode con) {
        TypeMemPtr ptr = (TypeMemPtr)con._type;
        // Different constant views of one class still name one singleton.
        return TypeStruct.startsClzPrefix(ptr._obj._name) ? ptr._obj._name : "static#"+con._nid;
    }
    private static TVStruct row(TreeMap<String,TVar> fields) {
        //return new TVStruct(fields.keySet().toArray(String[]::new),fields.values().toArray(TVar[]::new));
        throw Utils.TODO();
    }

    /** Alias identity distinguishes unrelated classes' same-spelled fields.
     *  The owner is structural, not baked into the label as a formal's name. */
    public static String field(MemOpNode mem) { return "alias"+mem._alias+":"+mem._name; }
    private TVar field(Signature sig, MemOpNode mem) {
        TVPtr owner = value(sig,mem.ptr());
        TVStruct fields = (TVStruct)owner.target();
        throw Utils.TODO();
        //String label = field(mem);
        //TVar val = fields.field(label);
        //if( val==null ) {
        //    val = pointer(TypeSet.EMPTY);
        //    fields.unify(new TVStruct(new String[]{label},new TVar[]{val},new TVLeaf()));
        //}
        //if( mem._alias<=1 ) sig._boundaries.add("unresolved field at "+mem.uniqueName());
        //return val;
    }

    private static Node address(Node n) {
        while( n instanceof ReadOnlyNode || n instanceof GuardNode || n instanceof ConstructNode ||
               n instanceof InitViewNode || n instanceof ConvertNode ) n = n.in(1);
        return n;
    }

    // Match before installing field equalities. One fresh array, one named
    // field store, an existing parameter/static owner, and old-field loads
    // whose memory reaches the store without another write to that alias.
    // No copy/doubling requirement: discarding the old contents is legitimate.
    // Decline post-store/merged reads and loop-carried replacements for now.
    private void replacements(Signature sig) {
        for( Node n : sig._body ) {
            if( !(n instanceof StoreNode store) || store.isInit() || store._alias<=1 || store._name.equals("[]") ) continue;
            Node owner = address(store.ptr()), fresh = address(store.val());
            if( !(owner instanceof ParmNode || owner instanceof ConstantNode) ||
                !(fresh instanceof ProjNode proj && proj._idx==0 && proj.in(0) instanceof NewNode alloc && alloc._ts.isAry()) ) continue;
            LoadNode old = null;
            boolean match = true;
            for( Node other : sig._body ) {
                if( other instanceof StoreNode st && st!=store && st._alias==store._alias ) { match = false; break; }
                if( other instanceof LoadNode load && load._alias==store._alias && pointer(load) ) {
                    if( address(load.ptr())!=owner || !unchanged(store.mem(),load.mem(),store._alias) ) { match = false; break; }
                    if( old==null ) old = load;
                }
                // An equality Phi would immediately identify the two states.
                if( other instanceof PhiNode phi && !(phi instanceof ParmNode) && pointer(phi) )
                    for( int i = 1; i<phi.nIns(); i++ )
                        if( phi.in(i)!=null && address(phi.in(i))==fresh ) match = false;
            }
            if( !match || old==null ) continue;
            TVPtr before = (TVPtr)field(sig,old), after = value(sig,alloc);
            TVReplace replacement = new TVReplace(field(store),value(sig,store.ptr()),before,after);
            sig._replacements.put(store,replacement);
            // This key means execution of this particular store, not an
            // unconditional function-exit update. Nest it beneath call sites.
            sig._effects.put("on Store#"+store._nid,replacement);
            sig._boundaries.add("replacement state composition pending at Store#"+store._nid);
        }
    }

    // Read raw memory edges only: MemJoin.alias() can create IR while slicing
    // private memory. A publication of this alias is deliberately a barrier.
    private boolean unchanged(Node memory, Node stop, int alias) {
        WorkList<Node> work = new WorkList<>();
        work.push(memory);
        boolean reached = false;
        for( Node mem; (mem = work.popOnce())!=null; ) {
            if( mem==stop ) { reached = true; continue; }
            if( mem instanceof StoreNode store ) {
                if( store._alias<=1 || store._alias==alias ) return false;
                work.push(store.mem());
            } else if( mem instanceof MemJoinNode join ) {
                Node prior = join.pub();
                for( int i = 0; i<join.size(); i++ )
                    if( join.aliasAt(2+3*i)==alias ) {
                        if( join.fld(i)!=null ) return false;
                        prior = join.pub(i);
                        break;
                    }
                if( prior==null ) return false;
                work.push(prior);
            } else if( mem instanceof PhiNode phi && !(phi instanceof ParmNode) ) {
                for( int i = 1; i<phi.nIns(); i++ )
                    if( !phi.region().in(i)._type.isHigh() ) {
                        if( phi.in(i)==null ) return false;
                        work.push(phi.in(i));
                    }
            } else if( mem instanceof ProjNode proj && proj._idx==1 && proj.in(0) instanceof CallEndNode end ) {
                if( !preserves(end.call(),alias) ) return false;
                work.push(end.call().in(1));
            } else return false;
        }
        return reached;
    }

    // A known helper such as ary.copy may update elements without changing
    // the wrapper's buf field. Unknown effects cannot justify this bypass.
    private boolean preserves(CallNode call, int alias) {
        WorkList<Node> work = new WorkList<>();
        work.push(call);
        for( Node n; (n = work.popOnce())!=null; ) {
            if( n instanceof CallNode c ) {
                if( Intrinsic.pure(c) || Intrinsic.exitsProcess(c) ) continue;
                if( !(c.fptr()._type instanceof TypeFunPtr fp) || !fp.fidxs().isFinite() ) return false;
                for( int fidx = next(fp,0); fidx>=0; fidx = next(fp,fidx) ) {
                    Signature target = _functions.get(_code._link(fidx));
                    if( target==null || target._fun._extern || target._fun.summary()!=null ) return false;
                    work.push(target._fun);
                }
            } else if( n instanceof FunNode fun ) {
                for( Node node : _functions.get(fun)._body ) {
                    if( node instanceof StoreNode store && (store._alias<=1 || store._alias==alias) ) return false;
                    if( node instanceof CLInitNode init && init.cproj(3)!=null && !init.cproj(3)._type.isHigh() ) return false;
                    if( node instanceof CallNode ) work.push(node);
                }
            }
        }
        return true;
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
        case StoreNode store when pointer(store.val()) -> {
            if( !sig._replacements.containsKey(store) ) field(sig,store).unify(value(sig,store.val()));
        }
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
                //TVStruct input = (TVStruct)fresh.input(), output = (TVStruct)fresh.result();
                //for( ParmNode parm : target._parms ) {
                //    if( parm._idx==2 && target._fun.sig().arg(0)==TypePtr.PTR ) continue;
                //    if( parm._idx<call.nIns()-1 && pointer(call.arg(parm._idx)) )
                //        input.field(argument(parm._idx)).unify(value(sig,call.arg(parm._idx)));
                //}
                //// Static objects are non-generative. Rebind their fresh views
                //// to this caller's views instead of inventing a global per call.
                //for( ConstantNode con : target._statics ) input.field(global(con)).unify(value(sig,con));
                //TVar result = output.field("return");
                //if( result!=null && call.cend()!=null ) value(sig,call.cend()).unify(result);
                //TVar effects = output.field("effects");
                //if( effects!=null ) sig._effects.put("on C"+call._nid+" -> F"+target._fun._nid,effects);
                //for( int i = 1; ; i++ ) {
                //    TVar retained = output.field("retain"+i);
                //    if( retained==null ) break;
                //    sig._retained.add(retained);
                //}
                //if( !target.complete() ) sig._boundaries.add("incomplete callee "+target._fun._name+" at C"+call._nid);
                throw Utils.TODO();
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
        ArrayList<TVar> roots = new ArrayList<>();
        for( Signature sig : _order )
            for( Node n : sig._tvars.keySet() )
                if( n instanceof NewNode || n instanceof ConstantNode )
                    sites.put(n._nid,(n instanceof NewNode ? "New#" : "Static#")+n._nid);
        for( Signature sig : _order ) {
            roots.add(sig._type);
            for( Node n : sig._body )
                if( n instanceof MemOpNode mem && mem.ptr()._type instanceof TypeMemPtr ptr && mem._alias>1 ) {
                    String owner = ptr._obj._name;
                    if( TypeStruct.startsClzPrefix(owner) ) owner = owner.substring(TypeStruct.CLZ.length());
                    owner = owner.substring(owner.lastIndexOf('.')+1);
                    labels.put(field(mem),owner+"."+mem._name);
                }
            // Gather in the same deterministic order as the lines below.
            // A signature, its allocations and its call instances share TVars.
            for( Node n : sig._body ) {
                if( n instanceof NewNode ) roots.add(sig.tvar(n));
                if( n instanceof CallNode call && sig._calls.containsKey(call) ) roots.addAll(sig._calls.get(call));
            }
        }
        TVar.Printer printer = new TVar.Printer(labels,sites,roots.toArray(TVar[]::new));
        SB out = new SB().p("Allocation signatures (callee first; experimental, no lifetime decisions)\n");
        for( Signature sig : _order ) {
            out.p('F').p(sig._fun._nid).p(' ').p(sig._fun._name).p(sig.complete() ? "\n  " : " [incomplete]\n  ");
            printer.print(sig._type,out); out.p('\n');
            for( String boundary : sig._boundaries ) out.p("  ? ").p(boundary).p('\n');
            for( Node n : sig._body ) {
                if( n instanceof NewNode ) {
                    out.p("  New#").p(n._nid).p(" = "); printer.print(sig.tvar(n),out); out.p('\n');
                }
                if( n instanceof CallNode call && sig._calls.containsKey(call) )
                    for( TVLambda instance : sig._calls.get(call) ) {
                        out.p("  C").p(call._nid).p(' ').p(call.name()).p(" = "); printer.print(instance,out); out.p('\n');
                    }
            }
        }
        return out.toString();
    }
}
