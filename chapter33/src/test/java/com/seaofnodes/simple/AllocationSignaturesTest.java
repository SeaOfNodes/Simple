package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.*;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.tvar.*;
import com.seaofnodes.simple.type.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import org.junit.Test;
import static org.junit.Assert.*;

public class AllocationSignaturesTest {
    private static final String BOX = """
        struct Box {
            i64 x;
            new Box={i64 x -> self.x=x;};
        };
        val read_noInline={Box b -> b.x;};
        """;

    private static AllocationSignatures analyze(String source) {
        return new CodeGen(source).driver(CodeGen.Phase.Allocation)._allocation.signatures();
    }
    private static AllocationSignatures.Signature function(AllocationSignatures a, String name) {
        return a._order.stream().filter(s -> s._fun._name.endsWith(name)).findFirst().orElseThrow();
    }
    private static TVPtr input(TVLambda type, int idx) {
        return (TVPtr)((TVStruct)type.input()).field("arg"+idx);
    }
    private static TVPtr result(TVLambda type) {
        return (TVPtr)((TVStruct)type.result()).field("return");
    }
    private static ArrayList<TVLambda> calls(AllocationSignatures a, String name) {
        ArrayList<TVLambda> calls = new ArrayList<>();
        for( var sig : a._order )
            for( var call : sig._calls.entrySet() )
                if( call.getKey().name()!=null && call.getKey().name().endsWith(name) ) calls.addAll(call.getValue());
        return calls;
    }

    @Test public void testFreshArgumentsAndReturn() {
        AllocationSignatures a = analyze(BOX+"""
            val pass_noInline={Box b -> b;};
            {
                val a=new Box(arg); val b=new Box(arg+1);
                return read_noInline(pass_noInline(a))+read_noInline(pass_noInline(b));
            }
            """);
        var pass = function(a,"pass_noInline");
        assertTrue(pass.complete());
        assertSame(input(pass._type,3),result(pass._type));
        assertEquals(TypeSet.EMPTY,input(pass._type,3).sites());
        var calls = calls(a,"pass_noInline");
        assertEquals(2,calls.size());
        assertSame(input(calls.get(0),3),result(calls.get(0)));
        assertSame(input(calls.get(1),3),result(calls.get(1)));
        assertNotSame(result(calls.get(0)),result(calls.get(1)));
        assertNotEquals(result(calls.get(0)).sites(),result(calls.get(1)).sites());
        assertNull(((TVStruct)pass._type.result()).field("retain1"));
    }

    @Test public void testFactoryInstancesShareProvenanceOnly() {
        AllocationSignatures a = analyze(BOX+"""
            val make_noInline={i64 x -> new Box(x);};
            { return read_noInline(make_noInline(arg))+read_noInline(make_noInline(arg+1)); }
            """);
        var calls = calls(a,"make_noInline");
        assertEquals(2,calls.size());
        assertNotSame(result(calls.get(0)),result(calls.get(1)));
        assertSame(result(calls.get(0)).sites(),result(calls.get(1)).sites());
        assertNotEquals(TypeSet.EMPTY,result(calls.get(0)).sites());
    }

    @Test public void testOwnFieldRowsAndBorrowChain() {
        AllocationSignatures a = analyze("""
            struct Scan { u8[] buf; new Scan={i64 n -> self.buf=new u8[n];}; };
            val skip_noInline={Scan s -> s.buf#;};
            val match_noInline={Scan s -> skip_noInline(s)+1;};
            { return match_noInline(new Scan(arg))+match_noInline(new Scan(arg+1)); }
            """);
        var skip = function(a,"skip_noInline");
        var match = function(a,"match_noInline");
        // Class-init checks are reported separately; they do not receive s.
        assertTrue(skip._boundaries.toString(),skip._boundaries.stream().allMatch(s -> s.startsWith("class initialization")));
        assertTrue(a._order.indexOf(skip)<a._order.indexOf(match));
        var calls = calls(a,"match_noInline");
        assertEquals(2,calls.size());
        TVPtr left = input(calls.get(0),3), right = input(calls.get(1),3);
        assertNotSame(left,right);
        assertNotSame(left.target(),right.target());
        String label = skip._values.keySet().stream()
            .filter(n -> n instanceof LoadNode && n._type instanceof TypeMemPtr)
            .map(n -> AllocationSignatures.field((LoadNode)n)).findFirst().orElseThrow();
        assertNotSame(((TVStruct)left.target()).field(label),((TVStruct)right.target()).field(label));
        assertEquals(TypeSet.EMPTY,input(match._type,3).sites());
        assertNull(((TVStruct)match._type.result()).field("retain1"));
    }

    @Test public void testRecursiveFieldsAndPhi() {
        AllocationSignatures a = analyze("""
            struct Link { Link? !next=null; int x; new Link={int x -> self.x=x;}; };
            val read_noInline={Link p -> p.next ? p.next.x : p.x;};
            {
                val a=new Link(arg); val b=new Link(arg+1);
                a.next=b; b.next=a;
                Link p=arg ? a : b;
                return read_noInline(p);
            }
            """);
        var calls = calls(a,"read_noInline");
        assertEquals(1,calls.size());
        TVPtr ptr = input(calls.get(0),3);
        assertTrue(ptr.sites().isFinite());
        assertNotEquals(TypeSet.EMPTY,ptr.sites());
        assertTrue(calls.get(0).toString().contains("alias"));
    }

    @Test public void testUnknownAndRecursionAreBoundaries() {
        AllocationSignatures a = analyze(BOX+"""
            {Box -> i64} retain="C";
            val recur_noInline={Box b,i64 n -> n ? recur_noInline(b,n-1) : retain(b);};
            { return recur_noInline(new Box(arg),arg); }
            """);
        var recur = function(a,"recur_noInline");
        assertFalse(recur.complete());
        assertNotNull(((TVStruct)recur._type.result()).field("retain1"));
        assertTrue(a.toString().contains("recursive target"));
    }

    @Test public void testAnalysisDoesNotChangeIR() {
        CodeGen code = new CodeGen(BOX+"{ return read_noInline(new Box(arg)); }").driver(CodeGen.Phase.Allocation);
        var types = new IdentityHashMap<Node,Type>();
        var inputs = new IdentityHashMap<Node,Node[]>();
        code._start.walk(n -> { types.put(n,n._type); inputs.put(n,n._inputs.asAry()); return null; });
        AllocationSignatures a = code._allocation.signatures();
        String before = a.toString();
        assertEquals(before,a.toString());
        assertEquals(before,code._allocation.signatures().toString());
        int[] count = {0};
        code._start.walk(n -> {
            assertSame(types.get(n),n._type);
            assertArrayEquals(inputs.get(n),n._inputs.asAry());
            count[0]++;
            return null;
        });
        assertEquals(types.size(),count[0]);
        assertTrue(code._iter._work.isEmpty());
    }

    @Test public void testHolderRetainsArgument() {
        AllocationSignatures a = analyze(BOX+"""
            struct Holder { Box? !buf=null; };
            val put_noInline={!Holder h,Box b -> h.buf=b; return b.x;};
            { val h=new Holder; put_noInline(h,new Box(arg)); return h.buf.x; }
            """);
        var put = function(a,"put_noInline");
        TVPtr holder = input(put._type,3), box = input(put._type,4);
        String label = put._values.keySet().stream().filter(n -> n instanceof ParmNode)
            .flatMap(n -> n._outputs.stream()).filter(n -> n instanceof StoreNode)
            .map(n -> AllocationSignatures.field((StoreNode)n)).findFirst().orElseThrow();
        assertSame(box,((TVStruct)holder.target()).field(label));
        assertEquals(TypeSet.EMPTY,box.sites());
    }

    @Test public void testSourceScanner() throws Exception {
        CodeGen code = new CodeGen("src/main/smp",null,null,"ScanSignature","""
            { val a=sys.aryi64.parseAryI64("[1,2,3]"); return a ? a.buf[0] : 0; }
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation);
        AllocationSignatures a = code._allocation.signatures();
        assertFalse(a._order.isEmpty());
        Files.writeString(Path.of("build/scanner-signatures.txt"),a.toString());
        var match = function(a,"sys.scan.match");
        assertEquals(TypeSet.EMPTY,input(match._type,2).sites());
        assertNull(((TVStruct)match._type.result()).field("retain1"));
        var parse = function(a,"sys.aryi64.parseAryI64");
        assertTrue(parse._boundaries.toString(),parse.complete());
        assertTrue(function(a,"sys.aryi64._grow").complete());
        NewNode scan = parse._values.keySet().stream()
            .filter(n -> n instanceof NewNode nn && nn._ts._name.equals("sys.scan"))
            .map(n -> (NewNode)n).findFirst().orElseThrow();
        TVPtr scanner = parse.value(scan);
        assertNotSame(scanner,result(parse._type));
        AllocationChoices choices = new AllocationChoices(code._allocation._pointsTo,a);
        var choice = choices._choices.get(scan);
        assertTrue(choices.toString(),choice.fixedStack());
        assertSame(parse._fun,choice.frame());
        Files.writeString(Path.of("build/scanner-choices.txt"),choices.toString());
        for( var entry : parse._calls.entrySet() )
            if( entry.getKey().name().equals("sys.scan.match") )
                assertSame(scanner,input(entry.getValue().getFirst(),2));
    }

    @Test public void testSameSpellingDifferentFields() {
        AllocationSignatures a = analyze("""
            struct A { u8[] buf; new A={int n -> self.buf=new u8[n];}; };
            struct B { u8[] buf; new B={int n -> self.buf=new u8[n];}; };
            val read_noInline={A a,B b -> a.buf#+b.buf#;};
            { return read_noInline(new A(arg),new B(arg+1)); }
            """);
        var read = function(a,"read_noInline");
        TVPtr left = input(read._type,3), right = input(read._type,4);
        ArrayList<String> labels = new ArrayList<>();
        for( Node n : read._values.keySet() )
            if( n instanceof LoadNode load && load._type instanceof TypeMemPtr ) labels.add(AllocationSignatures.field(load));
        assertEquals(2,labels.size());
        assertNotEquals(labels.get(0),labels.get(1));
        assertTrue(a.toString().contains("[A.buf ->"));
        assertTrue(a.toString().contains("[B.buf ->"));
        for( String label : labels )
            assertTrue((((TVStruct)left.target()).field(label)==null) != (((TVStruct)right.target()).field(label)==null));
    }

    @Test public void testIndirectTargetsCompose() {
        AllocationSignatures a = analyze(BOX+"""
            val first_noInline={Box a,Box b -> a;};
            val second_noInline={Box a,Box b -> b;};
            {
                val target=arg ? first_noInline : second_noInline;
                return read_noInline(target(new Box(arg),new Box(arg+1)));
            }
            """);
        var instances = a._order.stream().flatMap(s -> s._calls.values().stream())
            .filter(cs -> cs.size()==2).findFirst().orElseThrow();
        assertSame(result(instances.get(0)),result(instances.get(1)));
        assertSame(input(instances.get(0),3),input(instances.get(1),4));
        assertEquals(TypeSet.EMPTY,result(function(a,"first_noInline")._type).sites());
        assertEquals(TypeSet.EMPTY,result(function(a,"second_noInline")._type).sites());
    }

    @Test public void testStaticObjectsAreNotFreshPerCall() {
        AllocationSignatures a = analyze(BOX+"""
            Box? !saved=null;
            val save_noInline={Box b -> saved=b; return b.x;};
            val get_noInline={ -> saved;};
            {
                val b=new Box(arg); save_noInline(b);
                val t=get_noInline(); return t ? read_noInline(t) : 0;
            }
            """);
        var saves = calls(a,"save_noInline");
        var gets = calls(a,"get_noInline");
        assertEquals(1,saves.size());
        assertEquals(1,gets.size());
        assertSame(input(saves.getFirst(),3),result(gets.getFirst()));
        assertEquals(TypeSet.EMPTY,input(function(a,"save_noInline")._type,3).sites());
    }

    @Test public void testProcessExitAddsNoAllocationConstraints() {
        CodeGen code = new CodeGen("""
            {i32 -> i32} _exit="C";
            val exit_noInline={i32 status -> _exit(status); return 0;};
            { return exit_noInline(arg); }
            """).driver(CodeGen.Phase.Allocation);
        CallNode exit = (CallNode)code._start.walk(n -> n instanceof CallNode call && Intrinsic.exitsProcess(call) ? call : null);
        assertNotNull(exit);
        assertFalse(Intrinsic.pure(exit));
        Node[] inputs = exit._inputs.asAry();
        var sig = function(code._allocation.signatures(),"exit_noInline");
        // This fixture still has a class-init check; the exit adds no boundary.
        assertTrue(sig._boundaries.toString(),sig._boundaries.stream().allMatch(s -> s.startsWith("class initialization")));
        assertNull(((TVStruct)sig._type.result()).field("retain1"));
        assertArrayEquals(inputs,exit._inputs.asAry());
        assertFalse(exit.isDead());

        // The spelling alone does not make an ordinary Simple function exit.
        CodeGen local = new CodeGen("""
            {i32 -> i32} native="C";
            val _exit={i32 status -> native(status);};
            { return _exit(arg); }
            """).driver(CodeGen.Phase.Allocation);
        assertNull(local._start.walk(n -> n instanceof CallNode call && Intrinsic.exitsProcess(call) ? call : null));
        assertTrue(local._allocation.signatures()._order.stream().anyMatch(s -> !s.complete()));
    }
}
