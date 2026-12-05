package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.TypeInteger;
import org.junit.Test;

import static org.junit.Assert.*;

public class Chapter05Test {

    @Test
    public void testIfStmt() {
        CodeGen code = new CodeGen(
"""
int a = 1;
if (arg == 1)
    a = arg+2;
else {
    a = arg-3;
}
return a;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return ((Phi(Region,(arg+2),(arg-3))<<32)>>32);", code.print());
    }

    @Test
    public void testTest() {
        CodeGen code = new CodeGen(
"""
int c = 3;
int b = 2;
if (arg == 1) {
    b = 3;
    c = 4;
}
return c;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return Phi(Region,4,3);", code.print());
    }

    @Test
    public void testReturn2() {
        CodeGen code = new CodeGen(
"""
if( arg==1 )
    return 3;
else
    return 4;
""");
        code.parse();
        assertEquals("return Phi(Region,3,4);", code.print());
    }

    @Test
    public void testIfMergeB() {
        CodeGen code = new CodeGen(
"""
{ // Local SSA regression; file-level bindings are class fields.
int a=arg+1;
int b=0;
if( arg==1 )
    b=a;
else
    b=a+1;
return a+b;
}
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return ((((Phi(Region,arg,(((arg+1)<<32)>>32))+1)<<32)>>32)+Sar);", code.print());
    }

    @Test
    public void testIfMerge2() {
        CodeGen code = new CodeGen(
"""
{ // Local SSA regression; file-level bindings are class fields.
int a=arg+1;
int b=arg+2;
if( arg==1 )
    b=b+a;
else
    a=b+1;
return a+b;
}
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return ((((Phi(Region,arg,(((arg+2)<<32)>>32))+1)<<32)>>32)+(((Phi(Region,(((arg+1)<<32)>>32),2)+Phi(Region,Sar,arg))<<32)>>32));", code.print());
    }

    @Test
    public void testMerge3() {
        CodeGen code = new CodeGen(
"""
int a=1;
if( arg==1 )
    if( arg==2 )
        a=2;
    else
        a=3;
else if( arg==3 )
    a=4;
else
    a=5;
return a;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return Phi(Region,3,5,2,4);", code.print());
    }

    @Test
    public void testMerge4() {
        CodeGen code = new CodeGen(
"""
{ // Local SSA regression; file-level bindings are class fields.
int a=0;
int b=0;
if( arg )
    a=1;
if( arg==0 )
    b=2;
return arg+a+b;
}
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        String ir = code.print();
        assertTrue(ir,
                   ir.equals("return ((arg+Phi(Region,1,0))+Phi(Region,2,0));") ||
                   ir.equals("return (Phi(Region,((!=0)arg+1),0)+Phi(Region,2,0));"));
    }

    @Test
    public void testMerge5() {
        CodeGen code = new CodeGen(
"""
{ // Local SSA regression; file-level bindings are class fields.
int a=arg==2;
if( arg==1 )
{
    a=arg==3;
}
return a;
}
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return (arg==Phi(Region,3,2));", code.print());
    }

    @Test
    public void testMergeSameCon() {
        CodeGen code = new CodeGen(
"""
int a=arg;
if( arg==1 )
    a=3;
else
    a=3;
return a;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 3;", code.print());
    }

    @Test
    public void testTrue() {
      CodeGen code = new CodeGen("return true;").parse();
      assertEquals("return 1;",code.print());
    }

    @Test
    public void testHalfDef() {
        try { new CodeGen("if( arg==1 ) int b=2; return b;").parse(); fail(); }
        catch( RuntimeException e ) { assertEquals("Cannot define a 'b' on one arm of an if",e.getMessage()); }
    }

    @Test
    public void testHalfDef2() {
        try { new CodeGen("if( arg==1 ) { int b=2; } else { int b=3; } return b;").parse(); fail(); }
        catch( RuntimeException e ) { assertEquals("Undefined name 'b'",e.getMessage()); }
    }

    @Test
    public void testRegress1() {
        try { new CodeGen("if(arg==2) int a=1; else int b=2; return a;").parse(); fail(); }
        catch( RuntimeException e ) { assertEquals("Cannot define a 'a' on one arm of an if",e.getMessage()); }
    }


    @Test
    public void testBadNum() {
        try { new CodeGen("return 1-;").parse();  fail(); }
        catch( RuntimeException e ) { assertEquals("Syntax error, expected `an identifier or expression` but found `;`",e.getMessage()); }
    }

    @Test
    public void testKeyword1() {
        try { new CodeGen("int true=0; return true;").parse(); fail(); }
        catch( RuntimeException e ) { assertEquals("Expected an identifier, found 'true'",e.getMessage()); }
    }

    @Test
    public void testKeyword2() {
        try { new CodeGen("int else=arg; if(else) else=2; else else=1; return else;").parse(); fail(); }
        catch( RuntimeException e ) { assertEquals("Expected an identifier, found 'else'",e.getMessage()); }
    }

    @Test
    public void testKeyword3() {
        try { new CodeGen("int a=1; ififif(arg);a=2;return a;").parse(); fail(); }
        catch( RuntimeException e ) { assertEquals("Undefined name 'ififif'",e.getMessage()); }
    }

    @Test public void testDoublingBeforeAndAfterStrengthReduction() {
        for( boolean shift : new boolean[]{false,true} )
            for( boolean reverse : new boolean[]{false,true} ) {
                CodeGen code = new CodeGen("");
                Node ctrl = new CProjNode(code._start,0,"Ctrl").init();
                RegionNode region = new RegionNode(null,null,ctrl,ctrl).init();
                Node p = code.con(TypeInteger.BOT), i = code.con(TypeInteger.I32);
                Node twice = shift ? new ShlNode(null,p,code.con(1)).init()
                                   : new AddNode(p,p,(byte)1).init();
                Node sum = new AddNode(i,p,(byte)1).init();
                PhiNode phi = new PhiNode("sum",region,reverse ? sum : twice,reverse ? twice : sum).init();
                phi.keep();
                Node factored = phi.idealize();
                assertTrue(factored instanceof AddNode);
                assertSame(p,factored.in(2));
                assertTrue(factored.in(1) instanceof PhiNode);
                assertSame(reverse ? i : p,factored.in(1).in(1));
                assertSame(reverse ? p : i,factored.in(1).in(2));
                phi.unkeep();
            }
    }

    @Test public void testOtherShiftIsNotDoubling() {
        CodeGen code = new CodeGen("");
        Node ctrl = new CProjNode(code._start,0,"Ctrl").init();
        RegionNode region = new RegionNode(null,null,ctrl,ctrl).init();
        Node p = code.con(TypeInteger.BOT), i = code.con(TypeInteger.I32);
        Node shift = new ShlNode(null,p,code.con(2)).init();
        Node sum = new AddNode(i,p,(byte)1).init();
        PhiNode phi = new PhiNode("sum",region,shift,sum).init();
        phi.keep();
        assertNull(phi.idealize());
        phi.unkeep();
    }
}
