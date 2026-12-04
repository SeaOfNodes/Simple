package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.util.WorkList;
import com.seaofnodes.simple.type.TypeInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

/** Regressions for the independent compiler fixes introduced in this chapter. */
public class Chapter33Test {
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

}
