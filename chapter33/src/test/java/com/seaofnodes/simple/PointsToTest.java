package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.*;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.Ary;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import org.junit.Test;
import static org.junit.Assert.*;

/** Allocation-site points-to facts; no allocation decisions or IR rewrites. */
public class PointsToTest {
    @Test public void testAnalysisDoesNotChangeIR() {
        CodeGen code=new CodeGen("""
            struct Box { u8[] data=new u8[8]; };
            val _read_noInline={Box b -> b.data#;};
            return _read_noInline(new Box);
            """).driver(CodeGen.Phase.LoopTree);
        var types=new IdentityHashMap<Node,Type>();
        var inputs=new IdentityHashMap<Node,Node[]>();
        code._start.walk(n -> { types.put(n,n._type); inputs.put(n,n._inputs.asAry()); return null; });
        code.allocation();
        assertTrue(code._allocation._pointsTo.verify());
        assertTrue(code._iter._work.isEmpty());
        int[] count={0};
        code._start.walk(n -> {
            assertTrue("Analysis must not create IR nodes",types.containsKey(n));
            assertSame(types.get(n),n._type);
            assertArrayEquals(inputs.get(n),n._inputs.asAry());
            count[0]++;
            return null;
        });
        assertEquals(types.size(),count[0]);
    }

    @Test public void testEscapedCycleAndLateFieldGrowth() {
        for( long seed : new long[]{1,123,987654321} ) {
            CodeGen code=new CodeGen("""
                struct Box { Box? !next=null; u8[]? !data=null; };
                {Box -> i64} retain="C";
                {i64 -> u8[]} fetch="C";
                {
                    val a=new Box; val b=new Box;
                    int n=retain(a);
                    a.next=b; b.next=a;
                    b.data=new u8[arg];
                    return n+fetch(0)#;
                }
                """,seed,true).driver(CodeGen.Phase.Allocation);
            PointsTo a=code._allocation._pointsTo;
            for( var box : sites(a,"Box") ) {
                assertTrue(a._escapes.contains(box));
                for( var child : box.field("next")._sites ) assertTrue(a._escapes.contains(child));
                if( box.field("data")!=null )
                    for( var data : box.field("data")._sites ) assertTrue(a._escapes.contains(data));
            }
            int arrays=0;
            for( var site : a._sites.values() )
                if( site._node instanceof NewNode && site.type().isAry() ) {
                    assertTrue(a._escapes.contains(site));
                    arrays++;
                }
            assertEquals(1,arrays);
            assertTrue(a.verify());
        }
    }

    @Test public void testRecursivePointerReturn() {
        PointsTo a=points(THING+"""
            val _pass_noInline={Thing t,i64 n -> n ? _pass_noInline(t,n-1) : t;};
            { val t=new Thing(arg); return read_noInline(_pass_noInline(t,arg)); }
            """);
        var things=sites(a,"Thing");
        assertEquals(1,things.size());
        int calls=0;
        for( var entry : a._points.entrySet() )
            if( entry.getKey() instanceof CallEndNode end && "_pass_noInline".equals(end.call().name()) ) {
                assertFalse(entry.getValue()._unknown);
                assertTrue(entry.getValue().contains(things.get(0)));
                calls++;
            }
        assertEquals(2,calls);
    }

    private static final String THING = """
        struct Thing {
            i64 x;
            new Thing = { i64 x -> self.x=x; };
        };
        val read_noInline = { Thing t -> t.x; };
        """;

    private static PointsTo points(String source) {
        CodeGen code=new CodeGen(source).driver(CodeGen.Phase.Allocation);
        assertTrue(code._allocation._pointsTo.verify());
        return code._allocation._pointsTo;
    }

    private static ArrayList<PointsTo.Site> sites(PointsTo analysis, String type) {
        var sites = new ArrayList<PointsTo.Site>();
        for( var site : analysis._sites.values() )
            if( site._node instanceof NewNode &&
                !com.seaofnodes.simple.type.TypeStruct.startsClzPrefix(site.type()._name) &&
                site.type()._name.endsWith("."+type) ) {
                FunNode fun = ((NewNode)site._node).cfg0().fun();
                // Inspect inlined allocations, excluding the retained constructor body.
                if( !fun._name.endsWith(".<new>") )
                    sites.add(site);
            }
        return sites;
    }

    @Test public void testPointsToSharedFactory() {
        PointsTo a = points(THING+"""
            val make_noInline={i64 x -> new Thing(x);};
            val first=make_noInline(arg);
            val second=make_noInline(arg+1);
            return read_noInline(first)+read_noInline(second);
            """);
        var things = sites(a,"Thing");
        assertEquals("A shared factory has one abstract NewNode, not a copy per call",1,things.size());
        int[] calls={0};
        CodeGen.CODE._start.walk(n -> {
            if( n instanceof CallEndNode cend && "make_noInline".equals(cend.call().name()) ) {
                assertFalse(a.getPts(cend)._unknown);
                assertEquals(1,a.getPts(cend)._sites.size());
                assertTrue(a.getPts(cend).contains(things.get(0)));
                calls[0]++;
            }
            return null;
        });
        assertEquals(2,calls[0]);
    }

    @Test public void testPointsToSeparateObjectsAndWeakStores() {
        PointsTo a=points(THING+"""
            struct Box { Thing? !child=null; };
            val get_noInline = { Box b -> b.child ? read_noInline(b.child) : 0;};
            val b = new Box;
            val c = new Box;
            b.child = new Thing(arg);
            c.child = new Thing(arg+1);
            int result=get_noInline(b)+get_noInline(c);
            b.child = new Thing(arg+2);
            return result+get_noInline(b);
            """);
        var boxes = sites(a,"Box");
        var things= sites(a,"Thing");
        assertEquals(2,boxes.size());
        assertEquals(3,things.size());
        var b = boxes.get(0).field("child");
        var c = boxes.get(1).field("child");
        assertFalse(b._unknown); assertFalse(c._unknown);
        assertEquals(3,b._sites.size()+c._sites.size());
        assertTrue("One field remembers both pre- and post-overwrite values",
                   b._sites.size()==2 || c._sites.size()==2);
        for( var site : b._sites )
            assertFalse("Fields belong to sites, not the shared TypeStruct",c.contains(site));
        for( var site : c._sites )
            assertFalse("Fields belong to sites, not the shared TypeStruct",b.contains(site));
        for( var thing : things ) {
            int incoming=0;
            for( var base : a._sites.values() )
                if( base._byFld!=null )
                    for( var field : base._byFld )
                        if( field!=null && field.contains(thing) ) incoming++;
            assertEquals(1,incoming);
        }
    }

    @Test public void testPointsToLoopAndPhi() {
        PointsTo a = points("""
            struct Cell { Cell? next; i64 x; new Cell = { Cell? n, i64 x -> next=n; self.x=x;}; };
            val read_noInline = { Cell? c -> c ? c.x : 0;};
            Cell? !head = null;
            for(int i=0;i<arg;i++) head = new Cell(head,i);
            return read_noInline(head);
            """);
        var cells = sites(a,"Cell");
        assertEquals(1,cells.size());
        var cell = cells.get(0);
        assertFalse(cell.field("next")._unknown);
        assertTrue("A summary self edge represents distinct list cells",cell.field("next").contains(cell));
        for( Node n : a._points.keySet() )
            if( n instanceof PhiNode && !(n instanceof ParmNode) )
                assertTrue( a.getPts(n).contains(cell) );
    }

    @Test public void testPointsToPointerArrays() {
        PointsTo a=points(THING+"""
            val readArray_noInline={Thing?[] xs,u32 i -> xs[i] ? read_noInline(xs[i]) : 0;};
            val xs=new Thing?[2];
            xs[0]=new Thing(arg);
            xs[1]=new Thing(arg+1);
            return readArray_noInline(xs,0)+readArray_noInline(xs,1);
            """);
        var things = sites(a,"Thing");
        assertEquals(2,things.size());
        int arrays=0;
        for( var site : a._sites.values() ) {
            var elements = site.field("[]");
            if( elements!=null ) {
                assertFalse(elements._unknown);
                assertEquals(2,elements._sites.size());
                for( var thing : things ) assertTrue(elements.contains(thing));
                arrays++;
            }
        }
        assertEquals(1,arrays);
    }

    @Test public void testPointsToUnknownBoundary() {
        PointsTo a = points("""
            {i64 -> u8[]} native="C";
            val get_noInline={i64 n -> native(n);};
            return get_noInline(arg)#;
            """);
        int cnt=0;
        for( Node n : a._points.keySet() )
            if( n instanceof CallEndNode cend &&
                "get_noInline".equals(cend.call().name()) ) {
                assertTrue("An external result is unknown",a.getPts(cend)._unknown);
                cnt++;
            }
        assertEquals(1,cnt);
    }

    @Test public void testPointsToExternalParameters() {
        CodeGen code=new CodeGen(null,null,null,"External",
                THING+"val borrow_noInline = { Thing t -> read_noInline(t); };",
                123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation);
        PointsTo a = code._allocation._pointsTo;
        int cnt = 0;
        for( Node n : a._points.keySet() )
            if( n instanceof ParmNode p && p._idx==3 && "borrow_noInline".equals(p.fun()._name) ) {
                assertTrue("Start's memory input denotes an external pointer, even with no known escaping objects",a.getPts(p)._unknown);
                cnt++;
            }
        assertEquals(1,cnt);
        assertTrue(a.verify());
    }

    @Test public void testPointsToImportedSignatureAndRefinedReturn() {
        var paths = new Ary<>(new String[]{"build/release/"+TestC.CPU_PORT+"_"+TestC.CALL_CONVENTION});
        CodeGen code = new CodeGen(null,null,paths,"Use","""
            val main = { u8[~][] args ->
                val nums = sys.aryi64.parseAryI64(args[0]);
                val dst = new u8[8];
                sys.ary.copy(dst,0,args[0],0,1);
                return nums ? nums.len+dst# : 0;
            };
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation);
        PointsTo a = code._allocation._pointsTo;
        boolean[] found={false,false};
        code._start.walk(n -> {
            if( n._type.isHigh() ) return null;
            if( n instanceof CallEndNode end && "sys.aryi64.parseAryI64".equals(end.call().name()) ) {
                var pts=a.getPts(end);
                assertNotNull(pts);
                assertTrue(pts._unknown || !pts._sites.isEmpty());
                found[0]=true;
            }
            if( n instanceof SummaryNode ) found[1]=true;
            return null;
        });
        assertTrue(found[0]); assertTrue(found[1]);
        assertTrue(a.verify());
    }

    @Test public void testPointsToImportedParameterConstants() {
        var paths=new Ary<>(new String[]{"build/release/"+TestC.CPU_PORT+"_"+TestC.CALL_CONVENTION});
        CodeGen code=new CodeGen(null,null,paths,"Copy","""
            val main={u8[~][] args ->
                val dst=new u8[8];
                sys.ary.copy(dst,0,args[0],0,1);
                return dst[0];
            };
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation);
        PointsTo a=code._allocation._pointsTo;
        int[] receivers={0};
        code._start.walk(n -> {
            if( n instanceof ParmNode parm && parm._idx==2 && "sys.ary.copy".equals(parm.fun()._name) ) {
                // The hidden TypePtr receiver is not a memory reference.
                assertNull(a.getPts(parm));
                receivers[0]++;
            }
            return null;
        });
        assertEquals(1,receivers[0]);
        assertTrue(a.verify());
    }

    // A newly escaped byte array must requeue the unknown call's result.
    @Test public void testPointsToEscapeCallProgress() {
        CodeGen code=new CodeGen("""
            {i64 -> u8[]?[]} get="C";
            {i64 -> u8[]} take="C";
            { val sink=get(0); sink[0]=new u8[8]; return take(0)#; }
            """).driver(CodeGen.Phase.Allocation);
        assertTrue(code._allocation._pointsTo.verify());
    }

    // The load and its guard likewise need to refire when escapes grow.
    @Test public void testPointsToEscapeLoadProgress() {
        CodeGen code=new CodeGen("""
            struct Sink { u8[]? !a=null; };
            {i64 -> !Sink} get="C";
            { val sink=get(0); sink.a=new u8[8];
              val other=get(1); return other.a ? other.a# : 0; }
            """).driver(CodeGen.Phase.Allocation);
        assertTrue(code._allocation._pointsTo.verify());
    }

    @Test public void testPointsToImportedPointerIdentity() throws Exception {
        Path lib=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs")),"points-import-");
        new CodeGen(null,lib.toString(),null,"Identity","val echo_noInline={u8[] a -> a;};",123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        var paths=new Ary<>(new String[]{lib.toString()});
        CodeGen code=new CodeGen(null,null,paths,"UseIdentity","""
            { val a=new u8[arg]; return Identity.echo_noInline(a)#; }
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation);
        PointsTo a=code._allocation._pointsTo;
        PointsTo.Site local=null;
        for( var site : a._sites.values() ) if( site._node instanceof NewNode ) local=site;
        assertNotNull(local);
        assertTrue(a._escapes.contains(local));
        int summaries=0;
        for( Node n : a._points.keySet() )
            if( n instanceof SummaryNode ) {
                assertTrue(a.getPts(n)._unknown);
                assertTrue("A returned argument remains a possible local target",a.getPts(n).contains(local));
                summaries++;
            }
        assertEquals(1,summaries);
        assertTrue(a.verify());
    }

    @Test public void testPointsToOpaqueScalarCallEscapesGraph() {
        CodeGen code=new CodeGen("""
            struct Box { u8[] !child=new u8[8]; };
            {!Box -> i64} native="C";
            { val b=new Box; return native(b); }
            """).driver(CodeGen.Phase.Allocation);
        PointsTo a=code._allocation._pointsTo;
        int roots=0;
        for( var box : sites(a,"Box") ) {
            assertTrue(a._escapes.contains(box));
            assertNotNull(box.field("child"));
            assertFalse(box.field("child")._sites.isEmpty());
            for( var child : box.field("child")._sites ) assertTrue(a._escapes.contains(child));
            roots++;
        }
        assertEquals(1,roots);
        assertTrue(a.verify());
    }

    // Return escape growth must requeue unknown-caller constants and parameters.
    @Test public void testPointsToReturnEscapeProgress() {
        CodeGen code=new CodeGen(null,null,null,"Progress","""
            val make_noInline={i64 n -> new u8[n];};
            val read_noInline={u8[] a -> a#;};
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation);
        assertTrue(code._allocation._pointsTo.verify());
    }


    @Test public void testPointsToReturnEscapeProgressEscapeDraw() {
        var paths = new Ary<>(new String[]{"build/release/"+TestC.CPU_PORT+"_"+TestC.CALL_CONVENTION});
        CodeGen code = new CodeGen(null,null,paths,"Use",
                                 "val _draw={i64 x -> x+1;};  val main={ -> sys.math.max(1,2);};",
                                 123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation);
        assertTrue(code._allocation._pointsTo.verify());
    }
}
