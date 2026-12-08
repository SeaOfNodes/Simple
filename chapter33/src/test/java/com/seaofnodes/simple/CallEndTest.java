package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class CallEndTest {
    // Inlining unlinks the original call before cloning. Each edited Parm
    // needs a visit even when removing the argument leaves its type unchanged.
    @Test public void testUnlinkSchedulesParameters() {
        CodeGen code = new CodeGen("val f = { int x -> x+1; }; return f(arg);").parse();
        FunNode fun = null;
        for( FunNode f : code._linker )
            if( f!=null && "f".equals(f._name) ) fun=f;
        assertNotNull(fun);
        CallNode call = null;
        for( Node in : fun._inputs )
            if( in instanceof CallNode c ) call=c;
        assertNotNull(call);
        Node[] uses = fun._outputs.asAry();
        code._iter._work.clear();
        call.unlink(fun,fun._inputs.find(call));
        int parms = 0;
        for( Node use : uses )
            if( use instanceof ParmNode && !use.isDead() ) {
                assertTrue(code._iter._work.on(use));
                parms++;
            }
        assertTrue(parms>0);
    }

    // An unknown value can become a private object or callback. Both escape
    // sinks must reserve those possibilities before the value is known.
    @Test public void testUnknownEscapesRefineToPrivateValues() {
        CodeGen code = new CodeGen("return 0;").parse();
        code._phase = CodeGen.Phase.IterPostOpto;
        StopCUNode stop = code.compunit()._stop;
        stop._type = TypeTuple.make(Type.CONTROL,TypeMem.START,Type.BOTTOM);
        ReturnNode ret = (ReturnNode)stop.in(0);
        TypeFunPtr callback = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.BOT,100);
        TypeMemPtr object = TypeMemPtr.make(TypeStruct.make("_Private",false,
            Field.make("callback",callback,100,false)));
        code.externFunc(101,"retain");
        TypeFunPtr retain = TypeFunPtr.make1((byte)2,true,
            new Type[]{TypeScalar.BOT},TypeInteger.BOT,101);
        Node value = ConstantNode.raw(TypeScalar.BOT);
        CallNode call = new CallNode(null,ConstantNode.raw(Type.CONTROL),
            ConstantNode.raw(TypeMem.START),value,ConstantNode.raw(retain));
        call._type = Type.CONTROL;
        GlobalEscapeNode global = new GlobalEscapeNode();
        global._type = TypeMem.START;
        for( Type broad : new Type[]{Type.BOTTOM,TypeScalar.BOT} ) {
            value._type = broad;
            ret._type = TypeTuple.make(Type.CONTROL,TypeMem.START,broad);
            TypeTuple unknownStop = stop.compute();
            TypeMem unknownGlobal = global.compute();
            assertSame(TypeSet.FULL,((TypeMem)unknownStop.mem())._escFs);
            assertSame(TypeSet.FULL,((TypeMem)unknownStop.mem())._escAs);
            assertSame(TypeSet.FULL,unknownGlobal._escFs);
            assertSame(TypeSet.FULL,unknownGlobal._escAs);
            for( Type precise : new Type[]{object,callback} ) {
                assertTrue(precise.isa(broad));
                value._type = precise;
                ret._type = TypeTuple.make(Type.CONTROL,TypeMem.START,precise);
                assertTrue(stop.compute().isa(unknownStop));
                assertTrue(global.compute().isa(unknownGlobal));
            }
        }
    }

    @Test public void testUnresolvedOffsetInInlineBody() {
        CodeGen code = new CodeGen("val f = { int[] data -> return data#; }; return f;").parse();
        for( FunNode fun : code._linker )
            if( fun!=null && "f".equals(fun._name) ) {
                // Keep the offset unresolved: an early inline must copy it
                // with its data parameter, not share it with the old body.
                FldOffNode off = new FldOffNode(fun.parm(3),"<<",null).init();
                fun.ret().setDef(2,off);
                assertSame(TypeInteger.BOT,off._type);
                assertTrue("Unresolved field offset belongs to the function",fun.body().get(off._nid));
                return;
            }
        fail("Missing test function");
    }

    @Test public void testReturnWideningMonotonicity() {
        new CodeGen("return 0;").parse();
        TypeFunPtr sig = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.I32,100);
        FunNode fun = new FunNode(null,sig,"f",null);
        Node value = ConstantNode.raw(Type.TOP);
        ReturnNode ret = new ReturnNode(ConstantNode.raw(Type.CONTROL),
            ConstantNode.raw(TypeMem.START),value,null,fun);
        Type[] inputs = new Type[]{Type.TOP,TypeInteger.TOP,TypeInteger.I32.dual(),
            TypeInteger.ZERO,TypeInteger.constant(Long.MAX_VALUE),
            TypeInteger.make(-1,1,(byte)0),TypeInteger.make(-1,1,(byte)1),
            TypeInteger.make(-1,1,(byte)2),TypeInteger.make(-1,1,(byte)3),
            TypeInteger.I32,TypeInteger.BOT,TypeScalar.BOT,Type.BOTTOM};
        Type[] outputs = new Type[inputs.length];
        for( int i=0; i<inputs.length; i++ ) {
            value._type = inputs[i];
            outputs[i] = ret.compute();
        }
        for( int i=0; i<inputs.length; i++ )
            for( int j=0; j<inputs.length; j++ )
                if( inputs[i].isa(inputs[j]) )
                    assertTrue(inputs[i]+" -> "+inputs[j],outputs[i].isa(outputs[j]));
    }

    // Growing the target set must not narrow the result, even when the linked
    // return has exhausted its integer widening budget.
    @Test public void testUnknownTargetMonotonicity() {
        CodeGen code = new CodeGen("return 0;").parse();
        TypeFunPtr sig = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.BOT,100);
        FunNode fun = new FunNode(null,sig,"f",null);
        code._linker.setX(100,fun);
        Node ctrl = ConstantNode.raw(Type.CONTROL);
        Node mem = ConstantNode.raw(TypeMem.START);
        Node value = ConstantNode.raw(TypeInteger.I32);
        ReturnNode ret = new ReturnNode(ctrl,mem,value,null,fun);
        ret._type = ret.compute();
        Node fptr = ConstantNode.raw(sig.makeFrom(TypeInteger.I32));
        CallNode call = new CallNode(null,ctrl,mem,fptr).init();
        CallEndNode end = new CallEndNode(call,TypeRPC.BOT);
        end.addDef(ret);
        Type linked = end.compute();
        TypeFunPtr unknown = TypeFunPtr.make(false,TypeFunPtr.TEMPTY,TypeInteger.I32);
        assertTrue(fptr._type.isa(unknown));
        fptr._type = unknown;
        assertTrue("Adding unknown targets must only lose precision",linked.isa(end.compute()));
    }

    @Test public void testUnlinkedCallIsPhaseIndependent() {
        CodeGen code = new CodeGen("return 0;").parse();
        TypeFunPtr sig = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.I32,100);
        CallNode call = new CallNode(null,ConstantNode.raw(Type.CONTROL),
            ConstantNode.raw(TypeMem.START),ConstantNode.raw(sig)).init();
        CallEndNode end = new CallEndNode(call,TypeRPC.BOT);
        Type expected = TypeTuple.make(Type.CONTROL,TypeMem.BOT,TypeInteger.I32);
        for( CodeGen.Phase phase : new CodeGen.Phase[]{CodeGen.Phase.Parse,
                CodeGen.Phase.Opto,CodeGen.Phase.IterPostOpto} ) {
            code._phase = phase;
            assertSame(phase.toString(),expected,end.compute());
        }
    }

    // A callback can become finite before Call idealize links its Returns.
    // Computing CallEnd first must preserve the outside call's memory bound.
    @Test public void testSpecializedUnlinkedCallRetainsMemory() {
        CodeGen code = new CodeGen("return 0;").driver(CodeGen.Phase.Opto);
        code._phase = CodeGen.Phase.IterPostOpto;
        TypeFunPtr unknown = TypeFunPtr.make(false,TypeFunPtr.TEMPTY,TypeInteger.I32);
        Node fptr = ConstantNode.raw(unknown);
        CallNode call = new CallNode(null,ConstantNode.raw(Type.CONTROL),
            ConstantNode.raw(TypeMem.START),fptr).init();
        CallEndNode end = new CallEndNode(call,TypeRPC.BOT);
        TypeTuple outside = (TypeTuple)end.compute();
        end.setType(outside);
        assertNotSame(TypeMem.BOT,outside.mem());

        fptr._type = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.BOOL,100);
        assertTrue(fptr._type.isa(unknown));
        TypeTuple finite = (TypeTuple)end.compute();
        assertTrue(finite.isa(outside));
        assertSame(outside.mem(),finite.mem());
        assertSame(TypeInteger.BOOL,finite.ret());
        end.setType(finite);
        assertSame(finite,end.compute());
        assertEquals("compute must not link Returns",1,end.nIns());
    }

    // Check the transfer, not just TypeMem's lattice: generic TOP and a high
    // memory with finite guarantees must use the same composition as low memory.
    @Test public void testInitializationCompositionMonotonicity() {
        new CodeGen("return 0;").parse();
        TypeFunPtr sig = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.I32,100);
        FunNode fun = new FunNode(null,sig,"f",null);
        Node ctrl = ConstantNode.raw(Type.CONTROL);
        Node before = ConstantNode.raw(TypeMem.START);
        ReturnNode ret = new ReturnNode(ctrl,ConstantNode.raw(TypeMem.START),
            ConstantNode.raw(TypeInteger.ZERO),null,fun);
        CallNode call = new CallNode(null,ctrl,before,ConstantNode.raw(sig));
        call._type = Type.CONTROL;
        CallEndNode end = new CallEndNode(call,TypeRPC.BOT);
        end.addDef(ret);
        Type[] inputs = { Type.TOP, TypeMem.TOP, TypeMem.TOP.withInits(TypeSet.of(2)),
            TypeMem.START.initialized(2).initialized(3), TypeMem.START.initialized(2),
            TypeMem.START.initialized(3), TypeMem.START, TypeMem.BOT, Type.BOTTOM };
        TypeMem[] returns = { TypeMem.TOP, TypeMem.TOP.withInits(TypeSet.of(3)),
            TypeMem.START.initialized(3), TypeMem.START, TypeMem.BOT };
        TypeTuple[][] outputs = new TypeTuple[inputs.length][returns.length];
        for( int i = 0; i<inputs.length; i++ ) {
            before._type = inputs[i];
            for( int j = 0; j<returns.length; j++ ) {
                ret._type = TypeTuple.make(Type.CONTROL,returns[j],TypeInteger.ZERO);
                TypeTuple result = outputs[i][j] = (TypeTuple)end.compute();
                assertSame(Type.CONTROL,result.ctl());
                assertSame(TypeInteger.ZERO,result.ret());
                assertSame("Only initialization guarantees may change",
                    returns[j].withInits(TypeSet.EMPTY),result.mem().withInits(TypeSet.EMPTY));
            }
        }
        for( int i = 0; i<inputs.length; i++ )
            for( int j = 0; j<returns.length; j++ )
                for( int k = 0; k<inputs.length; k++ )
                    for( int l = 0; l<returns.length; l++ )
                        if( inputs[i].isa(inputs[k]) && returns[j].isa(returns[l]) )
                            assertTrue("before "+inputs[i]+" -> "+inputs[k]+", return "+returns[j]+" -> "+returns[l],
                                outputs[i][j].isa(outputs[k][l]));
        assertTrue(outputs[4][2].mem()._inits.contains(2));
        assertTrue(outputs[4][2].mem()._inits.contains(3));
        assertFalse(outputs[4][2].mem()._inits.contains(4));
    }

    @Test public void testExternalTargets() {
        CodeGen code = new CodeGen("return 0;").parse();
        code.externFunc(100,"first");
        code.externFunc(101,"second");
        TypeFunPtr sig = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.I32,100);
        Node fptr = ConstantNode.raw(sig);
        CallNode call = new CallNode(null,ConstantNode.raw(Type.CONTROL),
            ConstantNode.raw(TypeMem.START),fptr).init();
        CallEndNode end = new CallEndNode(call,TypeRPC.BOT);
        Type first = end.compute();
        fptr._type = sig.meet(sig.makeFrom(101));
        assertTrue(first.isa(end.compute()));
        assertSame(TypeInteger.I32,((TypeTuple)end.compute()).ret());
        assertSame(Type.BOTTOM,((TypeMem)((TypeTuple)end.compute()).mem())._t);
    }
}
