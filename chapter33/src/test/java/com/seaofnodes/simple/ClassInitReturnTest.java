package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.*;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.TypeInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class ClassInitReturnTest {
    @Test public void testIntegerExitNeedsNoConversion() {
        CodeGen code=new CodeGen("return arg;").driver(CodeGen.Phase.TypeCheck);
        assertTrue(code.expr() instanceof ParmNode);
        assertEquals("return arg;",code.print());
        assertEquals(Long.toString(Long.MIN_VALUE),Eval2.eval(code,Long.MIN_VALUE));
        assertEquals(Long.toString(Long.MAX_VALUE),Eval2.eval(code,Long.MAX_VALUE));
    }

    @Test public void testNumericExitStatus() {
        for( String[] test : new String[][] {
            {"return 4294967297;", "4294967297"},
            {"4294967297;", "4294967297"},
            {"return 2147483648;", "2147483648"},
            {"return -2.75;", "-2"},
            {"return null;", "0"},
            {"return new u8[3];", "1"}
        } ) {
            CodeGen code=new CodeGen(test[0]).driver(CodeGen.Phase.TypeCheck);
            assertTrue(code.expr()._type.isa(TypeInteger.BOT));
            assertEquals(test[0],test[1],Eval2.eval(code,0));
        }
    }

    @Test public void testConvertBeforeMergingExits() {
        CodeGen code=new CodeGen("if(arg) return 7.75; return { -> 42; };")
            .driver(CodeGen.Phase.TypeCheck);
        assertEquals("7",Eval2.eval(code,1));
        assertEquals("1",Eval2.eval(code,0));
    }

    @Test public void testNullablePointerStatus() {
        CodeGen code=new CodeGen("u8[]? p=arg ? new u8[3] : null; return p;")
            .driver(CodeGen.Phase.TypeCheck);
        assertEquals("0",Eval2.eval(code,0));
        assertEquals("1",Eval2.eval(code,1));
    }

    @Test public void testLastPrivateFunctionDoesNotEscape() {
        for( String tail : new String[]{"", "return _draw_noInline;"} ) {
            CodeGen code=new CodeGen("""
                val main={i64 n -> _draw_noInline(n)+_draw_noInline(n+1);};
                val _draw_noInline={i64 n -> n+1;};
                """+tail).driver(CodeGen.Phase.Allocation);
            FunNode draw=null;
            for( FunNode fun : code._linker )
                if( fun!=null && "_draw_noInline".equals(fun._name) ) draw=fun;
            assertNotNull(draw);
            assertFalse(draw.unknownCallers());
            for( FunNode fun : code._linker )
                if( fun!=null && !fun.isDead() && fun.isClz() )
                    assertTrue(fun.ret().expr()._type.isa(TypeInteger.BOT));
        }
    }

    @Test public void testOrdinaryFunctionKeepsItsReturnType() {
        CodeGen code=new TestFunction("return arg+0.5;").driver(CodeGen.Phase.TypeCheck);
        assertEquals("2.5",Eval2.eval(code,2));
        code=new TestFunction("return arg+4294967296;").driver(CodeGen.Phase.TypeCheck);
        assertEquals("4294967298",Eval2.eval(code,2));
    }
}
