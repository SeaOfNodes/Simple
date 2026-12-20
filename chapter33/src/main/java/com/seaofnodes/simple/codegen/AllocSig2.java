package com.seaofnodes.simple.codegen;

import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.tvar.*;
import com.seaofnodes.simple.util.*;
import java.util.*;
import java.util.function.Supplier;

/**  Experimental unification-based allocation signatures.
 */
public final class AllocSig2 {
    // Just temp to bridge the tests
    public ArrayList<AllocationSignatures.Signature> order() { return null; }
    public static String field(MemOpNode mem) { return "#"+mem._alias+":"+mem._name; }
    public AllocSig2 conservative() { throw Utils.TODO(); }

    final CodeGen _code;
    final PointsTo _pts2;
    // Post-Order visit, easy RPO walking
    final Ary<Node> _rpo;

    // Map from Node._nid -> TVar
    private final Ary<TVar> _tvars;


    AllocSig2( CodeGen code ) {
        assert code._phase==CodeGen.Phase.Allocation;
        _code = code;
        _pts2 = code._allocation._pointsTo;

        // Build an RPO order for later walks
        _rpo = new Ary<>(Node.class);
        assert code._visit.isEmpty();
        _rpo(code._start,null);
        code._visit.clear();

        // Map from nid->tvar
        _tvars = new Ary<>(TVar.class);

        // Walk in RPO order, gather TVars and unify
        infer();
    }

    private void _rpo( Node n, Node prior ) {
        if( n==null || _code._visit.get(n._nid) ) return;
        _code._visit.set(n._nid);
        for( Node use : n._outputs )
            // There are many valid RPO orders; a little filtering helps keep
            // the order a little closer to something sensible
            if( rpoFilter(n,use) )
                _rpo( use, n );
        _rpo.push(n);
    }

    // There are many valid RPO orders
    private static boolean rpoFilter( Node n, Node use ) {
        if( use == null ) return true;
        // Phis only recurse along slot zero; forces the recursion to hit all
        // the phi headers before looping into the loop body from a backedge
        if( use instanceof PhiNode phi ) return phi.in(0) == n;
        // Mem-ops only through the memory edge; prevents e.g. visiting a Store
        // (and after) via a constant stored value, with no visit (yet) of the
        // memory.
        if( use instanceof MemOpNode mem ) return mem.mem()==n;
        // Do not follow from a Call to unrelated linked Fun
        if( use instanceof FunNode fun ) return !(n instanceof CallNode);
        return true;
    }


    // Infer all allocation types
    private void infer() {
        for( int i=_rpo._len-1; i>=0; i--) {
            Node n = _rpo.at(i);
            boolean progress = switch( n ) {
            case   ArithNode add  -> false;
            case   CProjNode cprj -> false;
            case     FunNode fun  -> false; // Do nothing: inputs are cloned fresh
            case    ParmNode parm -> false; // Do nothing: inputs are cloned fresh
            case    StopNode stop -> false;
            case   XCtrlNode x    -> false;

            case    CallNode call -> doCall(call);
            case CallEndNode cend -> doCend(cend);
            case ConstantNode con -> doCon (con );
            case  FunPtrNode fptr -> doFPtr(fptr);
            case    LoadNode load -> doLoad(load);
            case MemJoinNode join -> doJoin(join);
            case     NewNode nnn  -> doNew (nnn );
            case     PhiNode phi  -> doPhi (phi );
            case    ProjNode proj -> doProj(proj);
            case  ReturnNode ret  -> doRet (ret );
            case   StartNode strt -> doStart(strt);
            case   StoreNode stor -> doStore(stor);
            default -> throw Utils.TODO();
            };
        }
    }

    // Call - unify arguments vs fresh of tvar(FunPtr)
    private boolean doCall(CallNode call) {
        final int len = call.nargs()+2/*adds ctrl,mem*/;
        // Function allocation type
        TVLambda tfun = tvar(call.fptr(), () -> new TVLambda(len,new TVTuple(3)));

        // Call allocation type
        TVLambda tcall = (TVLambda)_tvars.atX(call._nid);
        // Does not exist; first time unify vs return and all args
        if( tcall==null ) {
            tcall = tvar(call, () -> new TVLambda(len, state(call.cend()) ));
            assert tcall.result()==tvar(call.cend());
            TVTuple vargs = tcall.input();

            // Walk the parms and unify vs the matching arg
            for( int i=1; i<len; i++ )
                // This uses init===true, because a new TVar[] is all empty,
                // and it avoids an extra "new TVLeaf().unify(parm)"
                vargs.unify1Arg(i,tvar(call.in(i)),true);
        }

        // Fresh copy of tfun, unified into tcall
        tfun.freshUnify(tcall);
        return true;
    }

    // CallEnd - its a State, but does NOT unify against all returns; instead
    // the Call makes a fresh-unify that sets the CallEnd
    private boolean doCend(CallEndNode cend) {
        TVTuple ts = state(cend);
        //// Walk the linked returns
        //for( int i=1; i<cend.nIns(); i++ ) {
        //    // Linked returns all return State
        //    ts.unify(state(cend.in(i)));
        //    ts = (TVTuple)ts.find();
        //}
        return true;
    }

    private boolean doCon(ConstantNode con ) {
        if( con._type instanceof TypeMem tmem ) {
            var sites = _pts2._points.get(con);
            if( sites!=null ) {
                assert tmem._clz;   // Pre-allocated static class memory
                TVPtr ptr = new TVPtr(new TVLeaf(), // Box contents
                    null);
                TVar tvmem = new TVStruct();

                throw Utils.TODO();
            } // Else clz memory contains non-ptr (e.g. fcn, int)
        }
        if( con._type instanceof TypeMemPtr )
            // If a class static, single site.  If an instance, then Constant
            // is the default-self-arg, and includes all allocation sites.
            // CNC: not sure how to tie this to memory.
            tvar(con, () -> new TVPtr(new TVLeaf(),_pts2._points.get(con).sites()));
        return true;
    }

    // Fun:    [args]
    // Return: [return]
    // FunPtr: Lambda( [args] -> [return] )
    private boolean doFPtr(FunPtrNode fptr) {
        // Return TVar
        ReturnNode ret = fptr.ret();
        final TVTuple vret = state(ret);

        // Arguments come from function arguments, one per parm.
        FunNode fun = ret.fun();
        TypeFunPtr tfp = fun.sig();
        final int len = tfp.nargs()+2/*adds ctrl,mem*/;
        final TVTuple vargs = tvar(fun, () -> new TVTuple(new TVar[len]) );
        // Walk the parms and unify vs the matching arg
        for( Node use : fun._outputs )
            if( use instanceof ParmNode parm && parm._idx > 0 )
                // This uses init===true, because a new TVar[] is all empty,
                // and it avoids an extra "new TVLeaf().unify(parm)"
                vargs.unify1Arg(parm._idx,tvar(parm),true);

        TVLambda vlam = tvar(fptr, () -> new TVLambda(vargs, vret) );
        vlam.input ().unify(vargs);
        vlam.result().unify(vret );
        return true;
    }

    // Load: unify self with pointer target; unify memory @ alias with pointer
    private boolean doLoad(LoadNode load) {
        TVar vld = tvar(load);
        PointsTo.Points P = _pts2.getPts(load.ptr());
        TVPtr tptr = tvar(load.ptr(), () -> new TVPtr(vld,P.sites()));
        tptr.target().unify(vld);

        TVMem tmem = tvar(load.mem(), TVMem::new );

        tmem.unifyPtr(load._alias,tptr);
        return true;
    }

    //// From the MemOp pointer, get a TVStruct; unify the MemOp field against
    //// the given value
    //void unifyField( MemOpNode memOp, TVar tv ) {
    //    if( memOp._alias <= 1 )
    //        throw Utils.TODO("Unresolved field at "+memOp.uniqueName());
    //    String label = field(memOp);
    //    TVPtr ptr = tvar(memOp.ptr(), () -> new TVPtr(new TVStruct()) );
    //    // CNC: might be a leaf, base, or struct???
    //    TVStruct tstr = (TVStruct)ptr.target();
    //    // Now unify based on fully qualfied field label
    //    tstr.unifyField(label,tv);
    //}


    // MemJoin
    private boolean doJoin(MemJoinNode join) {
        TVStruct ts = tvar(join, TVStruct::new );
        // Add bulk memory
        ts.add("#1",tvar(join.pub()));
        // Walk remaining triples of {pub,priv,ptr}
        for( int i=2; i<join.nIns(); i+=3 ) {
            int alias = join.aliasAt(i);
            Node pub = join.in(i+0);
            Node priv= join.in(i+1);
            Node ptr = join.in(i+2);
            ts.add(("#"+alias).intern(), tvar(pub));
            if( priv!=null )
                throw Utils.TODO();
        }

        throw Utils.TODO();
    }

    // NewNode
    private boolean doNew(NewNode nnn) {
        // Produces ptr, private memory
        tvar(nnn, () -> new TVTuple(new TVLeaf(),new TVLeaf()));
        return true;
    }

    // Merging memory, pointers, other
    private boolean doPhi(PhiNode phi) {
        if( phi._type instanceof TypeMem ) {
            throw Utils.TODO();
        }
        if( phi._type instanceof TypeMemPtr )
            throw Utils.TODO();
        return false;
    }

    //
    private boolean doProj(ProjNode proj) {
        if( proj._type instanceof TypeMem || proj._type instanceof TypeMemPtr ) {
            // Input done before proj, so the input should already be a TVTuple
            TVTuple tt = (TVTuple)tvar(proj.in(0));
            tt.arg(proj._idx).unify(tvar(proj));
        }
        return false;
    }

    // Return(ctrl,mem,expr) ==>> { _:_, 1:mem, 2:expr }
    // Return TVStruct is a triple of {ctrl,mem,expr}.
    // ctrl never exists, but its nice to keep the types with the normal Type STATE.
    // expr can also be null, if the return is not a pointer.
    private boolean doRet(ReturnNode ret) {
        final boolean isp = pointer(ret.expr());
        TVTuple ts = tvar(ret, () -> new TVTuple(null,new TVLeaf(),isp ? new TVLeaf() : null));
        ts.mem().unify(tvar(ret.mem()));
        if( isp )
            ts.expr().unify(tvar(ret.expr()));
        return true;
    }

    //
    private boolean doStart( StartNode start ) {
        state(start);
        return true;
    }

    // Store: unify value with pointer target; unify incoming memory @ alias
    // with pointer.
    private boolean doStore(StoreNode store) {
        assert store._alias>1;

        // Incoming memory must have this alias;
        TVAlias before = TVMem.select(tvar(store.mem(), () -> TVMem::new),store._alias);


        Type t = store.val()._type;
        // Get a TVar if type is a TypeMemPtr or TypeFunPtr
        TVar tv = t instanceof TypeNil ? tvar(store.val()) : null;

        // Store pointer; old target has a TVar IFF new value has a TVar
        PointsTo.Points P = _pts2.getPts(store.ptr());
        TVPtr tptr = tvar(store.ptr(), () -> new TVPtr(tv==null ? null : new TVLeaf(),P.sites()));

        // Unify incoming memory at alias with store pointer
        TVMem tmem = tvar(store.mem(), TVMem::new );
        tmem.unifyPtr(store._alias,tptr);

        // Semantics here: if ptr@alias is a strong update, the new memory is
        // the old memory replacing the ptr@alias.  Otherwise, we lose
        // precision, and unify ptr@alias with the old ptr@alias.
        TVMem tmem2 = tvar(store, () -> new TVMem());
        if( strongUpdate(store) ) {
            // Unify

            throw Utils.TODO();
        } else {
            throw Utils.TODO();
        }
        //return true;
    }
    private boolean strongUpdate( StoreNode store ) {
        return ((TypeMem)store.mem()._type)._one;
    }


    // Lookup; return new TVLeaf if missing or a TVar
    TVar tvar(Node n) {
        TVar tv = _tvars.atX(n._nid);
        TVar tv2 = tv==null ? new TVLeaf() : tv.find();
        if( tv != tv2 )
            _tvars.setX(n._nid,tv2);
        return tv2;
    }

    // Lookup; make a new one if missing
    TVTuple state(Node n) {
        return tvar(n, () -> new TVTuple(null,new TVLeaf(),new TVLeaf()));
    }

    // Lookup; return thunk-provided TVar if missing
    <T extends TVar> T tvar(Node n, Supplier<T> fcn) {
        // A little subtle for no good reason.
        // Spec: run from a Node, and usually making the first TVar for that
        // node... so `null` is possible.  Treat null as a Leaf, (as-if
        // unified), fina & unify a real Leaf, then update if changed.
        // Goal: no store updates if no changes (minor speed opt).
        // Goal: no TVar creation (no fcn.get()) if tvar is not-null and not-Leaf.
        TVar tv = _tvars.atX(n._nid), tv2;
        if( tv==null ) {
            tv2 = fcn.get();
        } else {
            tv2 = tv.find();
            if( tv2 instanceof TVLeaf ) {
                TVar old = tv2;
                tv2 = fcn.get();
                tv2.unify(old);
            }
        }
        if( tv != tv2 )
            _tvars.setX(n._nid,tv2);
        return (T)tv2;
    }

    private static boolean pointer(Node n) {
        return n!=null && n._type instanceof TypeMemPtr && !n._type.isHigh();
    }

    @Override public String toString() { return str(new SB()).toString(); }
    public SB str(SB sb) {
        TVar.Printer p = new TVar.Printer(null,null,_tvars._es);
        for( int i=_rpo._len-1; i>=0; i-- ) {
            Node n = _rpo.at(i);
            TVar tv = _tvars.atX(n._nid);
            if( tv!=null ) {
                sb.fix(4,String.valueOf(n._nid)).p(' ');
                sb.fix(6,n.label()).p(' ');
                p.print(tv,sb).p('\n');
            }
        }
        return sb;
    }
}
