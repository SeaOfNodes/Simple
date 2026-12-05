package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.util.WorkList;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.parser.Parser;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

/** Regressions for the independent compiler fixes introduced in this chapter. */
public class Chapter33Test {
    @Test public void testBroadFieldStoreMatchesLayout() {
        CodeGen code=new CodeGen("return 0;").driver(CodeGen.Phase.FinalizeIR);
        int alias=code.alias("Test");
        TypeStruct ts=TypeStruct.make("Test.Broad",false,Field.make("value",Type.BOTTOM,alias,false));
        Parser.TYPES.put(ts._name,ts);
        Node ptr=code.con(TypeMemPtr.make(ts));
        StoreNode store=new StoreNode(null,"value",alias,Type.BOTTOM,null,
            code.con(TypeMem.make(alias,Type.BOTTOM)),ptr,code.con(ts.offset(0)),code.con(4294967297L),false).init();
        store.idealize();
        assertEquals("A broad declaration still reserves a complete storage slot",
                     ts.offset(1)-ts.offset(0),store.storeSize());
    }

    @Test public void testWorkListRequeueAndTraversal() {
        CodeGen code = new CodeGen("return arg;").parse();
        Node arg = code.expr();
        WorkList<Node> work = new WorkList<>();
        work.push(null);
        work.push(arg);
        work.push(arg);
        assertSame(arg,work.pop());
        assertNull(work.pop());
        work.push(arg);
        assertSame(arg,work.popOnce());
        work.push(arg);
        assertNull("A traversal must not revisit a cycle",work.popOnce());
        work.clear();
        work.push(arg);
        assertSame(arg,work.popOnce());
    }

    @Test public void testPeepholeMayReturnDeadSelf() {
        CodeGen code = new CodeGen("return arg;").parse();
        Node replacement = code.expr();
        // A rewrite may replace its own uses and thereby kill itself before
        // returning self to report progress to the iterative peephole driver.
        Node rewritten = new AddNode(replacement,code.con(1)) {
            @Override public Node idealize() {
                subsume(in(1));
                return this;
            }
        }.init();
        code.driver(CodeGen.Phase.TypeCheck);
        assertTrue(rewritten.isDead());
        assertEquals("42",Eval2.eval(code,42));
    }
    // Reduced from Clock: the preceding qualified new used to leave only
    // a sys placeholder, causing the parameter to stop at the first dot.
    @Test public void testSourceQualifiedCanvasParameter() throws Exception {
        Path out=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs")),"canvas-source-");
        CodeGen code=new CodeGen("src/main/smp",out.toString(),null,"Clock","""
            val _survey_sys = sys;
            val main = { -> new sys.draw.Canvas(320,240); };
            val _draw = { sys.draw.Canvas screen -> screen.width; };
            return 0;
            """,456,true,TypeInteger.BOT);
        code.driver(CodeGen.Phase.Parse);
    }

    @Test public void testQualifiedForwardTypeChain() {
        CodeGen code=new CodeGen("""
            val make={ -> new A.B.C.D(); };
            val read={ A.B.C.D d -> d.x; };
            A.B.C.D? saved=null;
            struct A { struct B { struct C { struct D { int x=42; }; }; }; };
            return read(make());
            """).driver(CodeGen.Phase.TypeCheck);
        assertEquals("42",Eval2.eval(code,0));
    }

    @Test public void testQualifiedTypeThroughOpenDefinition() {
        CodeGen code=new CodeGen("""
            struct A {
                val make={ -> new A.B.C.D(); };
                struct B { struct C { struct D { int x=42; }; }; };
            };
            return new A.make().x;
            """).driver(CodeGen.Phase.TypeCheck);
        assertEquals("42",Eval2.eval(code,0));
    }

    @Test public void testQualifiedExpressionIsMemberAccess() throws Exception {
        Path root=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs")),"qualified-expr-");
        Files.createDirectories(root.resolve("sys/draw"));
        Files.writeString(root.resolve("sys.smp"),"val draw=draw;");
        Files.writeString(root.resolve("sys/draw.smp"),"val Canvas=Canvas;");
        Files.writeString(root.resolve("sys/draw/Canvas.smp"),"int foo=42;");
        CodeGen code=new CodeGen(root.toString(),root.resolve("obj").toString(),null,"Clock","""
            val keep=sys;
            sys.draw.Canvas.foo;
            if( sys.draw.Canvas.foo ) return sys.draw.Canvas.foo;
            return 0;
            """,456,true,TypeInteger.BOT).driver(CodeGen.Phase.TypeCheck);
        assertEquals("42",Eval2.eval(code,0));
        for( String name : com.seaofnodes.simple.parser.Parser.TYPES.keySet() )
            assertFalse("Expression lookahead created a type: "+name,name.endsWith(".foo"));
    }

    @Test public void testRepeatedSignExtension() {
        for( int bits : new int[]{8,16,32} ) {
            int shift = 64-bits;
            String source = "i"+bits+" x=arg; return (x<<"+shift+")>>"+shift+";";
            for( long seed : new long[]{1,123,126,456} ) {
                CodeGen code = new CodeGen(source,seed,true).driver(CodeGen.Phase.FinalizeIR);
                Node result = code.expr();
                assertTrue(code.print(),result instanceof SarNode);
                assertTrue(code.print(),result.in(1) instanceof ShlNode);
                assertTrue("Only the original narrowing remains: "+code.print(),
                           result.in(1).in(1) instanceof ParmNode);
                for( long arg : new long[]{0,1,-1,127,128,255,32767,32768,65535,
                        2147483647L,2147483648L,4294967295L,Long.MIN_VALUE,Long.MAX_VALUE} )
                    assertEquals(Long.toString((arg<<shift)>>shift),Eval2.eval(code,arg));
            }
        }
    }

    @Test public void testSignExtensionKeepsNecessaryShifts() {
        String[] sources = {
            "u32 x=arg; return (x<<32)>>32;",
            "i32 x=arg; return (x<<32)>>33;",
            "i32 x=arg; return (x<<33)>>32;"
        };
        for( int i=0; i<sources.length; i++ ) {
            CodeGen code = new CodeGen(sources[i]).driver(CodeGen.Phase.FinalizeIR);
            for( long arg : new long[]{0,1,-1,2147483647L,2147483648L,4294967295L,Long.MIN_VALUE,Long.MAX_VALUE} ) {
                long x = (int)arg;
                long expected = i==0 ? x : i==1 ? (x<<32)>>33 : (x<<33)>>32;
                assertEquals(Long.toString(expected),Eval2.eval(code,arg));
            }
        }
    }

    @Test public void testNarrowLoadBranchPhi() {
        String source="""
            struct Box { int n; };
            val box=new Box;
            if( arg ) box.n=arg;
            else box.n=2;
            return box.n;
            """;
        for( long seed : new long[]{1,123,126,456} ) {
            CodeGen code=new CodeGen(source,seed,true).driver(CodeGen.Phase.FinalizeIR);
            Node result=code.expr();
            assertTrue("No second narrowing around the merged i32 values: "+code.print(),result instanceof PhiNode);
            assertTrue(result._type.isa(TypeInteger.I32));
            for( long arg : new long[]{0,1,-1,2147483647L,2147483648L,-2147483649L,4294967296L,Long.MIN_VALUE,Long.MAX_VALUE} )
                assertEquals(Integer.toString(arg==0 ? 2 : (int)arg),Eval2.eval(code,arg));
        }
    }

}
