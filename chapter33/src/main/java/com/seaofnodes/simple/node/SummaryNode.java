package com.seaofnodes.simple.node;

import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.codegen.*;
import java.util.HashMap;

// Analysis of an imported function whose implementation has not been loaded.
// This is never an inlineable or executable body.
public class SummaryNode extends CFGNode implements MultiNode {

    public TypeTuple _state;
    // Callees and touched class initializers, by FIDX. Used for class-init
    // cycle checks and to retain callees until their call sites are loaded.
    public final int[] _classDependencyFIDXs;
    // Inputs [2,_args) are actual arguments; the remaining inputs retain
    // callees whose call sites are still inside this unloaded body.
    private final int _args;

    public SummaryNode(TypeTuple state, int[] classDependencyFIDXs, Node... inputs) {
        super(inputs);
        _state = state;
        _classDependencyFIDXs = classDependencyFIDXs;
        _args = inputs[0] instanceof FunNode fun ? 2+fun.sig().nargs() : inputs.length;
        CodeGen.CODE.add(CodeGen.CODE._globalEscapes);
    }

    // Bind after all summaries have been installed, so forward references
    // can use ordinary graph edges rather than another linker-side table.
    public void bindCallees() {
        assert nIns()==_args;
        if( _classDependencyFIDXs==null ) return;
        for( int fidx : _classDependencyFIDXs ) {
            if( fidx==0 ) continue; // Unknown callbacks are covered by escapes.
            FunNode fun = CodeGen.CODE._link(fidx);
            if( (fun==null || fun.isDead()) && CodeGen.CODE._phase!=null &&
                CodeGen.CODE._phase.ordinal()>CodeGen.Phase.Opto.ordinal() )
                fun = CodeGen.CODE.restoreFunction(fidx);
            if( fun!=null && !fun.isDead() )
                addDef(new FunPtrNode(fun.sig(),CodeGen.CODE._start,fun.ret()).init());
        }
    }

    public boolean references(FunPtrNode ptr) {
        for( int i=_args; i<nIns(); i++ ) if( in(i)==ptr ) return true;
        return false;
    }

    // SCCP activates these defaults only when this summary becomes reachable.
    // A dependency does not publish the callee's function pointer.
    public void linkCallees() {
        for( int i=_args; i<nIns(); i++ ) {
            FunPtrNode ptr = (FunPtrNode)in(i);
            if( ptr.ret()!=null ) Opto.linkStart(CodeGen.CODE,ptr.fun());
        }
    }

    @Override public String label() { return "Summary"; }
    @Override public boolean blockHead() { return true; }
    @Override public Type compute() {
        if( in(0)._type.isHigh() ) return TypeTuple.STATE.dual();
        // A library summary does not forget escapes already present in the caller.
        TypeMem mem = in(1)._type instanceof TypeMem m ? m : in(1)._type.isHigh() ? TypeMem.TOP : TypeMem.BOT;
        TypeMem before=mem;
        mem = ((TypeMem)mem.meet(_state.mem())).after(before).after(_state.mem());
        for( int i = firstArgument(); i<_args; i++ ) {
            Type arg = in(i)._type;
            // Only opaque arguments can hide identities supplied by outside code.
            TypeMem outside = TypeMem.opaque(arg) ? CodeGen.CODE._start.outside(this) : TypeMem.BOT;
            mem = mem.escapesFrom(arg,outside);
        }
        return TypeTuple.make(_state.ctl(),mem,_state.ret());
    }
    @Override public Node idealize() { return null; }
    public TypeMem exposed(Node dep) {
        dep.addDepForwards(this);
        if( dep.addDepForwards(in(0))._type.isHigh() ) return TypeMem.START;
        TypeMem mem = (TypeMem)_state.mem();
        for( int i = firstArgument(); i<_args; i++ ) {
            Type arg = dep.addDepForwards(in(i))._type;
            TypeMem outside = TypeMem.opaque(arg) ? CodeGen.CODE._start.outside(dep) : TypeMem.BOT;
            mem = mem.escapesFrom(arg,outside);
        }
        return TypeMem.make(1,Type.BOTTOM,false,false,false,mem._escFs,mem._escAs);
    }
    // A class receiver is supplied by the callee, not exposed by its caller.
    // Actual uses which publish self are already represented in _state.
    private int firstArgument() {
        if( !(in(0) instanceof FunNode fun) ) return 2;
        TypeFunPtr sig = fun.sig();
        return sig.nargs()>0 && sig.arg(0)==TypePtr.PTR ? 3 : 2;
    }
    @Override boolean _upgradeType(HashMap<String,Type> types) {
        TypeTuple state = (TypeTuple)_state.upgradeType(types);
        if( state==_state ) return false;
        unlock();
        _state=state;
        return true;
    }
    // Materialize an object and publish real FIDX targets without rewriting
    // callers or reoptimizing their active graphs. The evaluator schedules
    // this object's checked ideal IR before entering any of its functions.
    public static ElfReader load(CodeGen code, FunNode fun) {
        assert fun.summary()!=null;
        ElfReader elf = code.getElf(fun._compunit._obj);
        assert elf._nodes==null; // Not loaded yet, or we would already have code for `fun`
        elf.loadSimple(code);    // Load all the IR, including code for `fun`
        StopNode stop = (StopNode)elf._nodes.last();
        for( Node n : stop._inputs ) {
            StopCUNode stopcu = (StopCUNode)n;
            for( Node r : stopcu._inputs ) {
                FunNode target = ((ReturnNode)r).fun();
                target._compunit._start = stopcu.start();
                target._compunit._stop  = stopcu;
                code.link(target);
            }
        }
        return elf;
    }
}
