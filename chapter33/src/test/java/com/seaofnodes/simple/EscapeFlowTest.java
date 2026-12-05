package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class EscapeFlowTest {
    @Test public void testLocalLinkedListEscapeMonotonicity() {
        CodeGen code = new CodeGen(
"""
{
    struct _LLI {
        _LLI? next;
        i64 i;
        new _LLI = { _LLI? n, i64 ii -> next=n; i=ii; };
    };
    _LLI? !head = null;
    while( arg-- ) {
        head = new _LLI(head,arg);
    }
    int sum = 0;
    for( var ptr = head; ptr; ptr = ptr.next )
        sum += ptr.i;
    return sum;
}
""").driver(CodeGen.Phase.FinalizeIR);
        assertEquals("45",Eval2.eval(code,10));
    }

    @Test public void testFieldPublicationSelectsValue() {
        CodeGen code = new CodeGen("return 0;").parse();
        TypeFunPtr callback = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.BOT,7);
        TypeFunPtr unrelated = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.BOT,9);
        Field selected = Field.make("callback",callback,21,true);
        TypeStruct shape = TypeStruct.make("PublishFields",false,
            selected,Field.make("other",unrelated,22,true));
        Node self = code.con(TypeMemPtr.make(shape));
        TypeMem pub = TypeMem.START.makeFrom(TypeSet.of(3),TypeSet.of(4));
        // The aggregate includes escapes from other fields. Publishing just
        // callback must not publish the whole construction group.
        Node priv = code.con(TypeMem.makePrivate(shape));
        MemJoinNode esc = new MemJoinNode(null,code.con(pub)).join(selected,code.con(pub),priv,self,false);
        TypeMem result = (TypeMem)esc.sliceType(21,esc);
        assertSame(TypeSet.of(3).with(7),result._escFs);
        assertSame(TypeSet.of(4),result._escAs);
        assertSame(callback,result._t);
        MemJoinNode borrow = new MemJoinNode(null,code.con(pub)).join(selected,code.con(pub),priv,self,true);
        assertSame(pub._escFs,((TypeMem)borrow.sliceType(21,borrow))._escFs);
        assertSame(pub._escAs,((TypeMem)borrow.sliceType(21,borrow))._escAs);
    }

    @Test public void testFieldPublicationAfterAliasSelection() {
        CodeGen code = new CodeGen("return 0;").parse();
        Field selected = Field.make("count",TypeInteger.I32,21,false);
        TypeStruct shape = TypeStruct.make("PublishCount",false,selected);
        Node self = code.con(TypeMemPtr.make(shape));
        TypeMem pub = TypeMem.START.makeFrom(TypeSet.of(3),TypeSet.of(4));
        MemJoinNode esc = new MemJoinNode(null,code.con(pub)).join(selected,code.con(pub),code.con(TypeMem.makePrivate(shape)),self,false);
        TypeMem before = (TypeMem)esc.sliceType(21,esc);
        // An alias selected from a MemJoin can have a weaker scalar bound
        // and escape summary. The declared integer field cannot hold pointers.
        esc.setDef(3,code.con(TypeMem.make(21,TypeScalar.BOT,true,false,false,TypeSet.FULL,TypeSet.FULL)));
        assertSame(before,esc.sliceType(21,esc));
        assertSame(pub._escFs,before._escFs);
        assertSame(pub._escAs,before._escAs);
    }

    @Test public void testOpaqueFieldPublication() {
        CodeGen code = new CodeGen("return 0;").parse();
        TypeMemPtr opaque = TypeMemPtr.makeNullable(TypeStruct.forward("PublishedExternal"));
        Field selected = Field.make("external",opaque,21,false);
        TypeStruct shape = TypeStruct.make("PublishOpaque",false,selected);
        TypeMem pub = TypeMem.START.makeFrom(TypeSet.of(3),TypeSet.of(4));
        MemJoinNode esc = new MemJoinNode(null,code.con(pub)).join(selected,code.con(pub),code.con(TypeMem.makePrivate(shape)),code.con(TypeMemPtr.make(shape)),false);
        TypeMem result = (TypeMem)esc.sliceType(21,esc);
        assertSame(pub._escFs,result._escFs);
        assertSame(pub._escAs,result._escAs);
    }

    @Test public void testConstructorPrivateMemoryDefault() {
        CodeGen code = new CodeGen("""
            struct Box { int n; new Box = { int x -> n=x; }; };
            return new Box(((arg<<32)>>32)).n;
            """).parse();
        int helpers=0;
        for( FunNode fun : code._linker )
            if( fun!=null && fun.sig().nargs()>1 && fun.sig().arg(1) instanceof TypeMem bound ) {
                helpers++;
                TypeMem initial=(TypeMem)fun.defaultArg(1);
                assertTrue(initial._one);
                assertSame(Type.BOTTOM,initial._t);
                assertSame(TypeSet.EMPTY,initial._escFs);
                assertSame(TypeSet.EMPTY,initial._escAs);
                // This is a default, not a restriction on actual private memory.
                assertSame(TypeSet.FULL,bound._escFs);
                assertSame(TypeSet.FULL,bound._escAs);
            }
        assertTrue(helpers>0);
        code.driver(CodeGen.Phase.TypeCheck);
        assertEquals("42",Eval2.eval(code,42));
    }

    @Test public void testSummaryCallDependencyDoesNotEscape() {
        CodeGen code = new CodeGen("return 0;").parse();
        code._phase = CodeGen.Phase.Opto;
        TypeFunPtr sig = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.BOT,100);
        FunNode fun = new FunNode(null,sig,"summaryOwner",code.compunit(),code._start);
        fun._type = Type.CONTROL;
        TypeTuple state = TypeTuple.make(Type.CONTROL,
            TypeMem.START.makeFrom(TypeSet.of(9),TypeSet.EMPTY),TypeInteger.BOT);
        SummaryNode summary = new SummaryNode(state,new int[]{7},fun,code.con(TypeMem.START)).init();
        code.link(fun);
        assertSame(summary,fun.summary());
        TypeMem exposed = new GlobalEscapeNode().compute();
        assertTrue("Published function pointers escape",exposed._escFs.contains(9));
        assertFalse("Internal call dependencies do not escape",exposed._escFs.contains(7));
    }

    @Test public void testArrayGeneratorDoesNotPublishUnrelatedFunctions() {
        for( long seed : new long[]{1,123,987654321} )
            for( String access : new String[]{"","~"} ) {
                CodeGen code=new CodeGen("""
                    val _hidden_noInline={i64 x -> x+1;};
                    val data=new i32[%s(arg&7)]{int i -> i*i;};
                    return data#;
                    """.formatted(access),seed,true).parse();
                int hidden=named(code,"_hidden_noInline").sig().fidx();
                code.driver(CodeGen.Phase.TypeCheck);
                TypeMem outside=((TypeTuple)code._start._type).mem();
                assertFalse(outside._escFs.contains(hidden));
                assertEquals("0",Eval2.eval(code,0));
                assertEquals("4",Eval2.eval(code,4));
            }
    }

    @Test public void testArrayGeneratorPublishesItsCallbacks() {
        CodeGen code=new CodeGen("""
            val _callback_noInline={i64 x -> x+1;};
            val callbacks=new {i64 -> i64}[~3]{int i -> _callback_noInline;};
            return callbacks;
            """).parse();
        FunNode callback=named(code,"_callback_noInline");
        int fidx=callback.sig().fidx();
        code.driver(CodeGen.Phase.TypeCheck);
        assertTrue(((TypeTuple)code._start._type).mem()._escFs.contains(fidx));
        assertFalse(callback.isDead());
        assertTrue(callback.unknownCallers());
    }

    // A cofinite outside set must not revive private allocation helpers.
    @Test public void testOpaqueRoundTrip() {
        for( long seed : new long[]{1,123,987654321} ) {
            CodeGen code = new CodeGen("""
                struct _A { B? !b; new _A = { B? p -> b=p; }; };
                val wrap = { B? b -> return new _A(b); };
                return wrap;
                """,seed,true).driver(CodeGen.Phase.TypeCheck);
            TypeMem outside = ((TypeTuple)code._start._type).mem();
            assertTrue(!outside._escFs.isFinite());
            assertNotSame(TypeSet.FULL,outside._escFs);
            for( FunNode fun : code._linker )
                if( fun!=null && fun._name!=null && fun._name.contains("_A.") )
                    assertFalse(fun._name,fun.unknownCallers());
        }
    }

    // Foreign callbacks remain possible. The default callback argument reads
    // Start memory rather than a frozen declaration constant.
    @Test public void testUnknownCallerCallback() {
        CodeGen code = new CodeGen("""
            val _hidden_noInline = { int n -> int result=n+2; return result; };
            val apply_noInline = { {int->int} f,int n -> return f(n); };
            return apply_noInline;
            """).parse();
        TypeMemPtr self = (TypeMemPtr)named(code,"apply_noInline").parm(2).in(1)._type;
        assertTrue(self._one);
        assertEquals("class:Test",self._obj._name);
        code.driver(CodeGen.Phase.TypeCheck);
        FunNode apply = named(code,"apply_noInline");
        assertTrue(apply.unknownCallers());
        ParmNode callback = apply.parm(3);
        assertTrue(callback.in(1) instanceof ProjNode);
        TypeFunPtr type = (TypeFunPtr)callback._type;
        assertTrue(!type.fidxs().isFinite());
        assertSame(TypeInteger.I32,apply.ret().expr()._type);
        // Only <clinit> and apply escape; forwarding #self must not expose _hidden.
        assertEquals("Stop[ return { apply_noInline}; return #2; ]",code.print());
    }

    @Test public void testNativeCallbackRoundTrip() {
        CodeGen code = new CodeGen("""
            val _callback_noInline = { int n -> int result=n+1; return result; };
            { {int->int} -> {int->int} } bounce = "C";
            return bounce(_callback_noInline)(((arg<<32)>>32));
            """).driver(CodeGen.Phase.TypeCheck);
        FunNode callback = named(code,"_callback_noInline");
        assertTrue(callback.unknownCallers());
        assertTrue(((TypeTuple)code._start._type).mem()._escFs.contains(callback.sig().fidx()));
    }

    // Call remains CONTROL. Changing only the outside set must wake CallEnd
    // and extend the possible callback returned by the native factory.
    @Test public void testOutsideReturnDependency() {
        CodeGen code = new CodeGen("return 0;").parse();
        code._phase = CodeGen.Phase.Opto;
        code.externFunc(100,"factory");
        TypeFunPtr callback = TypeFunPtr.make(false,TypeFunPtr.TEMPTY,TypeInteger.BOT);
        TypeFunPtr factory = TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,callback,100);
        CallNode call = new CallNode(null,ConstantNode.raw(Type.CONTROL),
            ConstantNode.raw(TypeMem.START),ConstantNode.raw(factory)).init();
        CallEndNode end = new CallEndNode(call,TypeRPC.BOT);
        TypeSet foreign = TypeSet.of(7).dual();
        code._start._type = TypeTuple.make(Type.CONTROL,TypeMem.START.makeFrom(foreign,TypeSet.EMPTY),TypeInteger.BOT);
        TypeTuple before = (TypeTuple)end.compute();
        assertFalse(((TypeFunPtr)before.ret()).fidxs().contains(7));
        boolean depends = false;
        for( int i = 0; i<code._start.nDeps(); i++ ) depends |= code._start.dep(i)==end;
        assertTrue(depends);
        code._start._type = TypeTuple.make(Type.CONTROL,TypeMem.START.makeFrom(TypeSet.FULL,TypeSet.EMPTY),TypeInteger.BOT);
        TypeTuple after = (TypeTuple)end.compute();
        assertTrue(before.isa(after));
        assertTrue(((TypeFunPtr)after.ret()).fidxs().contains(7));
    }

    // Ordinary arguments do not read Start, but a later opaque argument must
    // subscribe both the summary and consumers of its exposed escapes.
    @Test public void testSummaryOutsideDependency() {
        CodeGen code = new CodeGen("return 0;").parse();
        code._phase = CodeGen.Phase.Opto;
        TypeTuple state = TypeTuple.make(Type.CONTROL,TypeMem.START,TypeInteger.BOT);
        code._start._type = TypeTuple.make(Type.CONTROL,TypeMem.BOT,TypeInteger.BOT);
        Node ctrl = ConstantNode.raw(Type.CONTROL), mem = ConstantNode.raw(TypeMem.START);
        Node arg = ConstantNode.raw(Type.BOTTOM);
        SummaryNode summary = new SummaryNode(state,new int[0],ctrl,mem,arg).init();
        SummaryNode observer = new SummaryNode(state,new int[0],ctrl,mem).init();
        summary.exposed(observer);
        code._iter._work.clear();
        code._start.setType(TypeTuple.make(Type.CONTROL,TypeMem.START.makeFrom(TypeSet.of(7).with(8),TypeSet.EMPTY),TypeInteger.BOT));
        assertFalse(code._iter._work.on(summary));
        assertFalse(code._iter._work.on(observer));

        arg.setType(TypeMemPtr.makeNullable(TypeStruct.forward("OpaqueSummary")));
        assertTrue(code._iter._work.on(summary));
        assertTrue(code._iter._work.on(observer));
        assertTrue(((TypeTuple)summary.compute()).mem()._escFs.contains(7));
        assertTrue(summary.exposed(observer)._escFs.contains(7));
        code._iter._work.clear();
        code._start.setType(TypeTuple.make(Type.CONTROL,TypeMem.START.makeFrom(TypeSet.of(8),TypeSet.EMPTY),TypeInteger.BOT));
        assertTrue(code._iter._work.on(summary));
        assertTrue(code._iter._work.on(observer));
        assertTrue(((TypeTuple)summary.compute()).mem()._escFs.contains(8));
        assertTrue(summary.exposed(observer)._escFs.contains(8));
        assertFalse(summary.exposed(observer)._escFs.contains(7));
    }

    // Public construction exposes the allocator; private-memory helpers
    // remain internal and can inline into it.
    @Test public void testPublicAllocator() {
        CodeGen code = new CodeGen("""
            struct Box { int n; new Box = { int x -> n=x; }; };
            return new Box(((arg<<32)>>32)).n;
            """).parse();
        FunNode allocator = named(code,"Test.Box.<new>");
        TypeSet helpers = TypeSet.EMPTY;
        for( FunNode fun : code._linker )
            if( fun!=null && fun.sig().ret() instanceof TypeMem )
                helpers = helpers.with(fun.sig().fidx());
        assertNotSame(TypeSet.EMPTY,helpers);
        code.driver(CodeGen.Phase.TypeCheck);
        TypeMem outside = ((TypeTuple)code._start._type).mem();
        assertTrue(allocator.unknownCallers());
        assertTrue(outside._escFs.contains(allocator.sig().fidx()));
        for( int fidx = helpers.next(0); fidx>=0; fidx = helpers.next(fidx) )
            assertFalse(outside._escFs.contains(fidx));
        assertEquals("42",Eval2.eval(code,42));
    }

    private static FunNode named(CodeGen code, String name) {
        for( FunNode fun : code._linker )
            if( fun!=null && name.equals(fun._name) ) return fun;
        throw new AssertionError("Missing function "+name);
    }
}
