package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.CodeGen;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import org.junit.Ignore;
import static org.junit.Assert.*;

public class Chapter15Test {

    @Test public void testArrayLoadDominatingControl() {
        String src = """
            int[] !a=new int[arg+1]; a[arg]=7;
            if(a#>1) {
                if(arg==2) a[1]=9;
                return a[1];
            }
            return 42;
            """;
        var code = new CodeGen(src).parse();
        var stop = code._stop;
        var load = stop.walk(n -> n instanceof com.seaofnodes.simple.node.LoadNode ld && ld._name.equals("[]") ? ld : null);
        org.junit.Assert.assertNotNull(load);
        // The parser uses current control as a placeholder for a range check.
        // Model an explicit check already performed before the inner diamond:
        // both predecessors are below the a#>1 true projection.
        var region = (com.seaofnodes.simple.node.RegionNode)load.in(0);
        var checked = region.idom().cfg(0);
        org.junit.Assert.assertTrue(checked instanceof com.seaofnodes.simple.node.CProjNode);
        load.setDef(0,checked);
        code.driver(CodeGen.Phase.TypeCheck);
        org.junit.Assert.assertTrue("Common dominating control permits Phi splitting",load.isDead());
        var split = stop.walk(n -> n instanceof com.seaofnodes.simple.node.LoadNode ld && ld._name.equals("[]") ? ld : null);
        org.junit.Assert.assertNotNull(split);
        org.junit.Assert.assertSame("The surviving read retains the earlier check",checked,split.in(0));
        code.driver(CodeGen.Phase.LocalSched);
        assertEquals("42",Eval2.eval(code,0));
        assertEquals("7",Eval2.eval(code,1));
        assertEquals("9",Eval2.eval(code,2));
    }


    @Test public void testArrayLoadControl() {
        // With arg==0, a has length 1 and a[1] must not execute. The memory
        // merge must not pull the read above its array-length guard.
        String src = """
            int n=1; if(arg) n=2;
            int[] !a=new int[n]; a[arg]=7;
            if(arg) a[1]=9;
            if(a#>1) return a[1];
            return 42;
            """;
        var code = new CodeGen(src).parse();
        var stop = code._stop;
        var load = stop.walk(n -> n instanceof com.seaofnodes.simple.node.LoadNode ld && ld._name.equals("[]") ? ld : null);
        org.junit.Assert.assertNotNull(load);
        org.junit.Assert.assertNotNull("Element loads carry their range-check control",load.in(0));
        code.driver(CodeGen.Phase.LocalSched);
        assertEquals("42",Eval2.eval(code,0));
        assertEquals("9",Eval2.eval(code,1));
    }


    @Ignore
    @Test
    public void testJig() {
        CodeGen code = new CodeGen(
"""
return 3.14;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 3.14;", code.print());
        assertEquals("3.14", Eval2.eval(code,  0));
    }

    @Test
    public void testCyclic() {
        CodeGen code = new TestFunction(
"""
struct _C { !_C? !l; };
!_C !c = new _C;
c.l = c;
return c;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return Test._C;", code.print());
        assertEquals("Test._C{l=$cyclic}", Eval2.eval(code,  0));
    }

    @Test
    public void testSafetyCheck() {
        CodeGen code = new TestFunction(
"""
u8[] old = new u8[0];
u8[] !output = new u8[1];
int i = 0;
while (i < old#) {
    output[i] = old[i];
    i = i + 1;
}
output[i] = 1;
return output;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return []u8;", code.print());
        assertEquals("\u0001", Eval2.eval(code,  0));
    }

    @Test
    public void testBasic1() {
        CodeGen code = new CodeGen(
"""
int[] is = new int[2];
return is[1];
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 0;", code.print());
        assertEquals("0", Eval2.eval(code,  0));
    }

    @Test
    public void testBasic2() {
        CodeGen code = new CodeGen(
"""
int[] is = new int[2];
int[] is2 = new int[2];
return is[1];
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 0;", code.print());
        assertEquals("0", Eval2.eval(code,  0));
    }

    @Test
    public void testBasic3() {
        CodeGen code = new CodeGen(
"""
int[] !a = new int[2];
a[0] = 1;
a[1] = 2;
return a[0];
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 1;", code.print());
        assertEquals("1", Eval2.eval(code,  0));
    }

    @Test
    public void testBasic4() {
        CodeGen code = new TestFunction(
"""
struct _A { int i; };
!_A?[] !a = new !_A?[2];
return a;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return []*Test._A?;", code.print());
        assertEquals("*Test._A {i32 !i; }?[ null,null]", Eval2.eval(code, 0));
    }

    @Test
    public void testBasic5() {
        CodeGen code = new TestFunction(
"""
struct _S { int x; flt y; };
// A new _S
!_S !s = new _S; s.x=99; s.y = 3.14;

// Double-d array of _Ss.  Fill in one row.
!_S?[]?[] !iss = new !_S?[]?[2];
iss[0] = new !_S?[7];
iss[0][2] = s;

// Now pull out the filled-in value, with null checks
flt rez;
!_S?[]? is = iss[arg];
if( !is ) rez = 1.2;
else {
    _S? i = is[2];
    if( !i ) rez = 2.3;
    else rez = i.y;
}
return rez;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return Phi(Region,1.2,.y,2.3);", code.print());
        assertEquals("3.14", Eval2.eval(code, 0));
        assertEquals("1.2", Eval2.eval(code, 1));
    }

    @Test
    public void testBasic6() {
        CodeGen code = new TestFunction(
"""
struct _S { int x; flt y; };
// A new _S
!_S !s = new _S; s.x=99; s.y = 3.14;

// Double-d array of _Ss.  Fill in one row.
!_S?[]?[] !iss = new !_S?[]?[2];
iss[0] = new !_S?[7];
iss[0][2] = s;

// Now pull out the filled-in value, with null checks
flt rez = 1.2;
if( iss[arg] )
    if( iss[arg][2] )
        rez = iss[arg][2].y;
return rez;""");
        code.driver(CodeGen.Phase.TypeCheck);
        assertEquals("return Phi(Region,1.2,1.2,.y);", code.print());
        assertEquals("3.14", Eval2.eval(code,  0));
        try { Eval2.eval(code, 10); fail(); } // Fails AIOOBE in Eval2, no range checks
        catch( Exception e ) { assertEquals("Index 10 out of bounds for length 2",e.getMessage()); }
    }

    @Test
    public void testTree() {
        CodeGen code = new TestFunction(
"""
// Can we define a forward-reference array?
struct _Tree { !_Tree?[]? !_kids; };
!_Tree !root = new _Tree;
root._kids = new !_Tree?[2]; // NO BANG SO ARRAY IS OF IMMUTABLE TREES????
root._kids[0] = new _Tree;
return root;
""");
        code.driver(CodeGen.Phase.TypeCheck);
        assertEquals("return Test._Tree;", code.print());
        assertEquals("Test._Tree{_kids=*Test._Tree {*[]*Test._Tree?[mutable]? !_kids; }?[ Test._Tree{_kids=null},null]}", Eval2.eval(code,  0));
    }

    @Test
    public void testNestedStructAddMemProj() {
        CodeGen code = new CodeGen(
"""
struct _S { int a; int[] !b; new _S = { int[] ary -> b=ary; }; };
return 0;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 0;", code.print());
    }

    @Test
    public void testRollingSum() {
        CodeGen code = new CodeGen(
"""
int[] !ary = new int[arg];
// Fill [0,1,2,3,4,...]
int i=0;
while( i < ary# ) {
    ary[i] = i;
    i = i+1;
}
// Fill [0,1,3,6,10,...]
i=0;
while( i < ary# - 1 ) {
    ary[i+1] = ary[i+1] + ary[i];
    i = i+1;
}
return ary[1] * 1000 + ary[3]; // 1 * 1000 + 6
""");
        code.driver(CodeGen.Phase.TypeCheck);
        assertEquals("return (.[]+(.[]*1000));", code.print());
        assertEquals("1006", Eval2.eval(code,  4));
    }

    @Test @Ignore
    public void sieveOEratosthenes() throws IOException {
        String src = Files.readString(Path.of("src/test/java/com/seaofnodes/simple/progs/sieve.smp"));
        CodeGen code = new CodeGen(src+"return sieve(arg);");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return []u32;", code.print());
        assertEquals("u32[ 2,3,5,7,11,13,17,19]",Eval2.eval(code, 20));
    }

    @Test
    public void testNewNodeInit() {
        CodeGen code = new TestFunction(
"""
struct _S {int i; flt f;};
!_S !s1 = new _S;
!_S !s2 = new _S;
s2.i = 3;
s2.f = 2.0;
if (arg) s1 = new _S;
return s1.i + s1.f;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return ((flt).i+.f);", code.print());
        assertEquals("0.0", Eval2.eval(code,  0));
    }


    @Test
    public void testBad0() {
        CodeGen code = new CodeGen(
"""
return new flt;
""");
        try { code.driver(CodeGen.Phase.FinalizeIR); fail(); }
        catch( Exception e ) { assertEquals("Cannot allocate a flt",e.getMessage()); }
    }

    @Test
    public void testBad1() {
        CodeGen code = new CodeGen(
"""
flt is = new int[2];
return is;
""");
        try { code.driver(CodeGen.Phase.TypeCheck); fail(); }
        catch( Exception e ) { assertEquals("Type *[]i32 is not of declared type flt",e.getMessage()); }
    }

    @Test
    public void testBad2() {
        CodeGen code = new CodeGen(
"""
int[] is = new int[3.14];
return is[1];
""");
        try { code.driver(CodeGen.Phase.TypeCheck); fail(); }
        catch( Exception e ) { assertEquals("Cannot '<<' 3.14",e.getMessage()); }
    }

    @Test
    public void testBad3() {
        CodeGen code = new CodeGen("""
int[] is = new int[arg];
return is[1];
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 0;", code.print());
        assertEquals("0", Eval2.eval(code,  4));
        try { Eval2.eval(code,-1); fail(); }
        catch( NegativeArraySizeException e ) { assertEquals("-1",e.getMessage()); }
        // This test will not pass (i.e., failed range-check) until we have range checks.
        // Without the range check, the load `is[1]` optimizes against the `new int[]`
        // and assumes it loads a zero then folds away, and the Eval2 never sees an OOB load.
        //try { Eval2.eval(code,0); fail(); }
        //catch( ArrayIndexOutOfBoundsException e ) { assertEquals("Array index 1 out of bounds for array length 0",e.getMessage()); }
    }

    @Test
    public void testProgress() {
        CodeGen code = new CodeGen("""
i8 v1=0&0;
u8 v2=0;
byte v4=0;
if(0) {}
while(v2<0) {
    v4=0-v1;
    break;
}
int v5=0&0;
while(v5+(0&0)) {
    int v7=0&0;
    while(v7)
        v4=0>>>v5;
    while(v1)
        return 0;
}
return v1;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 0;", code.print());
        assertEquals("0", Eval2.eval(code,  0));
    }

    @Test
    public void testSharpNot() {
        CodeGen code = new CodeGen(
"""
if(0>>0) {}
while(0) {}
u32 v7=0;
int v8=0;
while(0<--1>>>---(v7*0==v8)) {}
return 0;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 0;", code.print());
    }


    @Test
    public void testProgress2() {
        CodeGen code = new CodeGen(
"""
if(1) {}
else {
        while(arg>>>0&0>>>0) {}
    byte v3=0>>>0;
                while(0) {}
        int v7=0>>>0;
        while(v7<0>>>0) {
                    while(0+v7<=0) if(1) arg=-12;
            if(arg) {
                v3=arg+v3+0;
                arg=0;
            }
        }
}
return 0;
""");
        code.driver(CodeGen.Phase.FinalizeIR);
        assertEquals("return 0;", code.print());
    }
}
