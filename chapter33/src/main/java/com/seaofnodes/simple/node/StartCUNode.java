package com.seaofnodes.simple.node;

import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.codegen.CompUnit;
import com.seaofnodes.simple.codegen.Serialize;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.BAOS;

import java.util.HashMap;
import java.util.IdentityHashMap;

// Start of a single compilation unit, distinct from the outer whole-program Start.
public class StartCUNode extends StartNode {
    public final String _fname;
    public StartCUNode(StartNode start, StopCUNode stop, Type arg, String fname) { super(start,stop,arg);  _fname = fname;  }
    public StartCUNode(StartCUNode start) { super(start); _fname = start._fname; }
    @Override public Tag serialTag() { return Tag.StartCU; }
    @Override public void packed( BAOS baos, HashMap<String,Integer> strs, HashMap<Type,Integer> types, IdentityHashMap<Node,Integer> anodes ) {
        baos.packed2(types.get(_arg));
        baos.packed2(strs.get(_fname));
    }
    static Node make( BAOS bais, String[] strs, Type[] types )  {
        return new StartCUNode(null,null,types[bais.packed2()],strs[bais.packed2()]);
    }

    @Override public CFGNode cfg0() { return (CFGNode)in(0); }

    @Override public TypeTuple compute() {
        TypeTuple state = super.compute();
        CompUnit cu = CodeGen.CODE._compunits.get(_fname);
        if( cu!=null && (cu._preinit || preinit(cu)) )
            state = state.makeFrom(1,state.mem().initialized(cu._clz.field("$init")._alias));
        return state;
    }

    // Check that this CompUinit/Class can be pre-initialized.  True for
    // classes with only constant fields and no unknown init code; this covers
    // all the current `sys` calls.
    private boolean preinit(CompUnit cu) {
        // Bail out for various mis-configurations
        if( //CodeGen.CODE._phase==null ||
            CodeGen.CODE._phase.ordinal()<CodeGen.Phase.IterPostOpto.ordinal()
            //|| cu._clz._open
            )
            return false;

        // Parent class has to pre-init first
        if( cu._par!=null ) {
            if( cu._par._start!=null ) addDepForwards(cu._par._start);
            if( !cu._par._preinit ) return false;
        }

        // The flag field
        TypeStruct clz = cu._clz;
        Field flag = clz.field("$init");

        // CNC: Any non-final fields need more smarts to declare pre-initalized
        for( Field fld : clz._fields )
            if( fld!=flag && !fld._final )
                return false;   // Non-final field

        FunNode fun = CodeGen.CODE.link(cu);
        if( fun==null || fun.summary()!=null )
            return false;       // External class inits itself

        ReturnNode ret = addDepForwards(fun.ret());
        if( ret.ctrl()!=fun ||
            !addDepForwards(ret.expr())._type.isConstant() )
            // CNC - any pure math is OK here, just no side-effects
            return false;       // Class returns a non-constant

        // Bail if any visible memory effects
        if( !(addDepForwards(ret.mem()) instanceof MemJoinNode join) ||
            !(join.pub() instanceof ParmNode parm) || parm.fun()!=fun )
            return false;
        assert !join.isSlice() && parm._idx==1;

        // Check all aliases being stored
        boolean setFlag = false;
        for( int i=0; i<join.size(); i++ ) {
            if( join.fld(i)!=null ) return false; // No publication or borrowed memory.

            int alias = join.aliasAt(2+3*i);
            Node part = addDepForwards(join.pub(i));
            // Found the flag alias
            if( alias==flag._alias ) {
                if( !(part instanceof StoreNode st) || st.mem() != parm )
                    return false; // Something else going on with init
                assert st._name=="$init" && st._alias==alias && st.in(0)==fun &&
                    st.val()._type==TypeInteger.TRUE &&
                    (st.ptr()._type instanceof TypeMemPtr ptr) &&
                    ptr._one && ptr._obj._name==clz._name ;
                setFlag = true;   // Found a normal flag-set
                continue;
            }

            // Found other field
            int fldx = clz.findAlias(alias);
            if( fldx>=0 ) {
                Field fld = clz.at(fldx);
                if( fld._extern ) return false; // Native storage is never initialized here.
                Type value;
                // We allow stores to this clinit only
                if( part instanceof StoreNode st ) {
                    if( !st._init || st._name!=fld._fname || st._alias!=alias || st.mem()!=parm || st.in(0)!=fun ||
                        !(addDepForwards(st.ptr())._type instanceof TypeMemPtr ptr) ||
                        !ptr._one || ptr._obj._name!=clz._name )
                        return false;
                    value = addDepForwards(st.val())._type;

                    // Stores to this <clinit> might be folded to a direct constant memory
                } else if( part instanceof ConstantNode con && con._con instanceof TypeMem mem &&
                           mem._alias==alias && mem._one && mem._clz && mem._final ) {
                    value = mem._t;
                } else
                    return false; // Dunno what update this is
                if( !value.isConstant() || !value.isa(fld._t) )
                    return false; // Didn't store a constant

            } else {

                // Somewhere in this <clinit>, a node produced a memory slice
                // that is not the default and not from this clazz.  If this
                // happens to be the memory state a parent $init, we allow it.
                // Happens when a child checks his parent CLInit, but the
                // parent is already constant folding the $init field.
                if( !(part instanceof ConstantNode con) ||
                    !(con._con instanceof TypeMem mem) ||
                    mem._alias!=alias || mem._t!=TypeInteger.TRUE )
                    return false; // Some unknown memory update

                CompUnit par = cu._par;
                while( par!=null && par._clz.field("$init")._alias!=alias )
                    par = par._par;
                if( par==null || !par._preinit )
                    return false; // Parent was not pre-init
            }
        }
        // A broad declaration alone does not supply an initial value. Its
        // final Store (or folded slice) must be present in the checked join.
        for( Field fld : clz._fields )
            if( fld!=flag && !fld._extern && !fld._t.isConstant() && join.alias(fld._alias)==parm )
                return false;
        return setFlag;
    }

    @Override public Node idealize() {
        if( CodeGen.CODE._phase.ordinal()<CodeGen.Phase.IterPostOpto.ordinal() ) return null;
        CompUnit cu = CodeGen.CODE._compunits.get(_fname);
        if( cu==null || cu._preinit || cu._clz==null ) return null;
        Field flag = cu._clz.field("$init");
        if( flag==null || !((TypeTuple)_type).mem()._inits.contains(flag._alias) ) return null;
        if( CodeGen.CODE._midAssert ) return this;
        // Preserve the proof when removing checks makes the initializer dead.
        MemJoinNode join = (MemJoinNode)CodeGen.CODE.link(cu).ret().mem();
        Type[] values = new Type[cu._clz._fields.length];
        for( int i=0; i<values.length; i++ ) {
            Field fld = cu._clz.at(i);
            Node part = join.alias(fld._alias);
            // External fields have no slot in the image. Retain their declared
            // type here; their immutable value is supplied by native storage.
            values[i] = fld._extern ? fld._t : fld==flag ? TypeInteger.TRUE :
                part instanceof StoreNode st ? st.val()._type :
                part instanceof ConstantNode con && con._con instanceof TypeMem mem ? mem._t : fld._t;
            assert (fld._extern || values[i].isConstant()) && values[i].isa(fld._t);
        }
        cu._initial = TypeTuple.make(values);
        cu._preinit = true;
        moveDepsToWorklist();
        return this;
    }

    // IDom is cfg0() and depth is always Start+1 which is 0+1 or 1
    @Override public int idepth() { return 1; }
    @Override public CFGNode idom(Node dep) { return cfg0(); }
    @Override public void gather( HashMap<String,Integer> strs ) {
        Serialize.gather(strs,_fname);
    }
}
