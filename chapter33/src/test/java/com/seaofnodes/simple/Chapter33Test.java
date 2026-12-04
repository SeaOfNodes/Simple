package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.*;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.Ary;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Points-to and conservative separate-compilation boundaries. */
public class Chapter33Test {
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
        assertTrue("Published function pointers escape",exposed._escFs.contains(9,CodeGen.fidxMask()));
        assertFalse("Internal call dependencies do not escape",exposed._escFs.contains(7,CodeGen.fidxMask()));
    }

    @Test public void testPrivateMemoryDefaultDoesNotEscape() {
        CodeGen code = new CodeGen("""
            struct Box { int n; new Box = { int x -> n=x; }; };
            return new Box(((arg<<32)>>32)).n;
            """).parse();
        int helpers = 0;
        for( FunNode fun : code._linker )
            if( fun!=null && fun.sig().nargs()>1 && fun.sig().arg(1) instanceof TypeMem bound ) {
                helpers++;
                TypeMem def = (TypeMem)fun.defaultArg(1);
                assertTrue(def._one);
                assertSame(Type.BOTTOM,def._t);
                assertSame(TypeSet.EMPTY,def._escFs);
                assertSame(TypeSet.EMPTY,def._escAs);
                assertTrue("Actual initialized memory must still fit the signature",bound._one);
                assertSame(TypeSet.FULL,bound._escFs);
                assertSame(TypeSet.FULL,bound._escAs);
            }
        assertTrue(helpers>0);
        code.driver(CodeGen.Phase.TypeCheck);
        assertEquals("42",Eval2.eval(code,42));
    }

    private static final String THING = """
        struct Thing {
            i64 x;
            new Thing = { i64 x -> self.x=x; };
        };
        val read_noInline = { Thing t -> t.x; };
        """;

    private static CodeGen compile(String source) {
        return new CodeGen(source).driver(CodeGen.Phase.TypeCheck);
    }

    private static List<KeepAliveNode> keeps(CodeGen code) {
        var keeps=new ArrayList<KeepAliveNode>();
        code._start.walk(n -> { if( n instanceof KeepAliveNode k ) keeps.add(k); return null; });
        return keeps;
    }

    @Test public void testKeepAliveImportedBody() throws Exception {
        Path build=Path.of("build/objs/separate");
        Files.createDirectories(build);
        Path lib=Files.createTempDirectory(build,"keepalive-");
        new CodeGen(null,lib.toString(),null,"Borrow","""
            { i64 -> i64 } native="C";
            val borrow={ u8[] a -> i64 raw=a; return native(raw); };
            """,123,true,TypeInteger.BOT).driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        var paths=new Ary<>(new String[]{lib.toString()});
        CodeGen code=new CodeGen(null,lib.toString(),paths,"BorrowClient",
            "return Borrow.borrow(new u8[16]);",123,true,TypeInteger.BOT)
            .driver(CodeGen.Phase.TypeCheck);
        assertFalse(keeps(code).isEmpty());
        code.driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        assertTrue(keeps(code).isEmpty());
    }

    @Test public void testArrayDeleteExecutionNotImplemented() {
        CodeGen code=compile("{ val a=new u8[^8]; a.del(); return 0; }");
        try { Eval2.eval(code,0); fail("Deletion must not silently become a no-op"); }
        catch( UnsupportedOperationException e ) {
            assertTrue(e.getMessage(),e.getMessage().contains("runtime recycling is not implemented"));
        }
    }

    @Test public void testExitCallEnd() {
        CodeGen code=compile("""
            { i32 -> i64 } _exit="C";
            if(arg) return _exit(1);
            return 17;
            """);
        var ends=new ArrayList<CallEndNode>();
        code._start.walk(n -> { if( n instanceof CallEndNode end ) ends.add(end); return null; });
        assertEquals(1,ends.size());
        assertEquals(TypeTuple.make(Type.CONTROL,TypeMem.TOP,TypeScalar.TOP),ends.get(0)._type);
        // The concrete call survives scheduling and encoding; do not execute it.
        code.driver(CodeGen.Phase.Encoding,TestC.CPU_PORT,TestC.CALL_CONVENTION);
        var calls=new ArrayList<CallNode>();
        code._start.walk(n -> { if( n instanceof CallNode call ) calls.add(call); return null; });
        assertEquals(1,calls.size());
        assertTrue(calls.get(0) instanceof MachNode);
    }

    @Test public void testExitMixedTargets() {
        CodeGen code=compile("""
            { i32 -> i64 } _exit="C", other="C";
            return (arg ? _exit : other)(1);
            """);
        var ends=new ArrayList<CallEndNode>();
        code._start.walk(n -> { if( n instanceof CallEndNode end ) ends.add(end); return null; });
        assertEquals(1,ends.size());
        TypeTuple state=(TypeTuple)ends.get(0)._type;
        assertEquals(Type.CONTROL,state.ctl());
        assertNotEquals(TypeMem.TOP,state._types[1]);
        assertEquals(TypeInteger.BOT,state.ret());
        // A Simple function named _exit has ordinary return semantics.
        code=compile("val _exit={i64 x -> x+1;}; return _exit(arg);");
        assertEquals("18",Eval2.eval(code,17));
    }

    private static Allocation2 points2(String source) {
        CodeGen code=new CodeGen(source).driver(CodeGen.Phase.Allocation2);
        assertTrue(code._allocation2.verify());
        return code._allocation2;
    }

    private static ArrayList<Allocation2.Site> sites2(Allocation2 analysis, String type) {
        var sites = new ArrayList<Allocation2.Site>();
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

    @Test public void testAllocation2SharedFactory() {
        Allocation2 a = points2(THING+"""
            val make_noInline={i64 x -> new Thing(x);};
            val first=make_noInline(arg);
            val second=make_noInline(arg+1);
            return read_noInline(first)+read_noInline(second);
            """);
        var things = sites2(a,"Thing");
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

    @Test public void testAllocation2SeparateObjectsAndWeakStores() {
        Allocation2 a=points2(THING+"""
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
        var boxes = sites2(a,"Box");
        var things= sites2(a,"Thing");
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
        for( var thing : things ) assertEquals(1,thing._incoming);
    }

    @Test public void testAllocation2LoopAndPhi() {
        Allocation2 a = points2("""
            struct Cell { Cell? next; i64 x; new Cell = { Cell? n, i64 x -> next=n; self.x=x;}; };
            val read_noInline = { Cell? c -> c ? c.x : 0;};
            Cell? !head = null;
            for(int i=0;i<arg;i++) head = new Cell(head,i);
            return read_noInline(head);
            """);
        var cells = sites2(a,"Cell");
        assertEquals(1,cells.size());
        var cell = cells.get(0);
        assertFalse(cell.field("next")._unknown);
        assertTrue("A summary self edge represents distinct list cells",cell.field("next").contains(cell));
        for( Node n : a._points.keySet() )
            if( n instanceof PhiNode && !(n instanceof ParmNode) )
                assertTrue( a.getPts(n).contains(cell) );
    }

    @Test public void testAllocation2PointerArrays() {
        Allocation2 a=points2(THING+"""
            val readArray_noInline={Thing?[] xs,u32 i -> xs[i] ? read_noInline(xs[i]) : 0;};
            val xs=new Thing?[2];
            xs[0]=new Thing(arg);
            xs[1]=new Thing(arg+1);
            return readArray_noInline(xs,0)+readArray_noInline(xs,1);
            """);
        var things = sites2(a,"Thing");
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

    @Test public void testAllocation2UnknownBoundary() {
        Allocation2 a = points2("""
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

    @Test public void testAllocation2ExternalParameters() {
        CodeGen code=new CodeGen(null,null,null,"External",
                THING+"val borrow_noInline = { Thing t -> read_noInline(t); };",
                123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation2);
        Allocation2 a = code._allocation2;
        int cnt = 0;
        for( Node n : a._points.keySet() )
            if( n instanceof ParmNode p && p._idx==3 && "borrow_noInline".equals(p.fun()._name) ) {
                assertTrue("Start's memory input denotes an external pointer, even with no known escaping objects",a.getPts(p)._unknown);
                cnt++;
            }
        assertEquals(1,cnt);
        assertTrue(a.verify());
    }

    @Test public void testAllocation2ImportedSignatureAndRefinedReturn() {
        var paths = new Ary<>(new String[]{"build/release/"+TestC.CPU_PORT+"_"+TestC.CALL_CONVENTION});
        CodeGen code = new CodeGen(null,null,paths,"Use","""
            val main = { u8[~][] args ->
                val nums = sys.aryi64.parseAryI64(args[0]);
                val dst = new u8[8];
                sys.ary.copy(dst,0,args[0],0,1);
                return nums ? nums.len+dst# : 0;
            };
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation2);
        Allocation2 a = code._allocation2;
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
        CodeGen code=compile("""
            val make={ -> new A.B.C.D(); };
            val read={ A.B.C.D d -> d.x; };
            A.B.C.D? saved=null;
            struct A { struct B { struct C { struct D { int x=42; }; }; }; };
            return read(make());
            """);
        assertEquals("42",Eval2.eval(code,0));
    }

    @Test public void testQualifiedTypeThroughOpenDefinition() {
        CodeGen code=compile("""
            struct A {
                val make={ -> new A.B.C.D(); };
                struct B { struct C { struct D { int x=42; }; }; };
            };
            return new A.make().x;
            """);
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

    @Test public void testAllocation2ImportedParameterConstants() {
        var paths=new Ary<>(new String[]{"build/release/"+TestC.CPU_PORT+"_"+TestC.CALL_CONVENTION});
        CodeGen code=new CodeGen(null,null,paths,"Copy","""
            val main={u8[~][] args ->
                val dst=new u8[8];
                sys.ary.copy(dst,0,args[0],0,1);
                return dst[0];
            };
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation2);
        Allocation2 a=code._allocation2;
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
    @Test public void testAllocation2EscapeCallProgress() {
        CodeGen code=new CodeGen("""
            {i64 -> u8[]?[]} get="C";
            {i64 -> u8[]} take="C";
            { val sink=get(0); sink[0]=new u8[8]; return take(0)#; }
            """).driver(CodeGen.Phase.Allocation2);
        assertTrue(code._allocation2.verify());
    }

    // The load and its guard likewise need to refire when escapes grow.
    @Test public void testAllocation2EscapeLoadProgress() {
        CodeGen code=new CodeGen("""
            struct Sink { u8[]? !a=null; };
            {i64 -> !Sink} get="C";
            { val sink=get(0); sink.a=new u8[8];
              val other=get(1); return other.a ? other.a# : 0; }
            """).driver(CodeGen.Phase.Allocation2);
        assertTrue(code._allocation2.verify());
    }

    @Test public void testAllocation2ImportedPointerIdentity() throws Exception {
        Path lib=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs")),"points-import-");
        new CodeGen(null,lib.toString(),null,"Identity","val echo_noInline={u8[] a -> a;};",123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        var paths=new Ary<>(new String[]{lib.toString()});
        CodeGen code=new CodeGen(null,null,paths,"UseIdentity","""
            { val a=new u8[arg]; return Identity.echo_noInline(a)#; }
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation2);
        Allocation2 a=code._allocation2;
        Allocation2.Site local=null;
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

    @Test public void testAllocation2OpaqueScalarCallEscapesGraph() {
        CodeGen code=new CodeGen("""
            struct Box { u8[] !child=new u8[8]; };
            {!Box -> i64} native="C";
            { val b=new Box; return native(b); }
            """).driver(CodeGen.Phase.Allocation2);
        Allocation2 a=code._allocation2;
        int roots=0;
        for( var box : sites2(a,"Box") ) {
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
    @Test public void testAllocation2ReturnEscapeProgress() {
        CodeGen code=new CodeGen(null,null,null,"Progress","""
            val make_noInline={i64 n -> new u8[n];};
            val read_noInline={u8[] a -> a#;};
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation2);
        assertTrue(code._allocation2.verify());
    }


    @Test public void testAllocation2ReturnEscapeProgressEscapeDraw() {
        var paths = new Ary<>(new String[]{"build/release/"+TestC.CPU_PORT+"_"+TestC.CALL_CONVENTION});
        CodeGen code = new CodeGen(null,null,paths,"Use",
                                 "val _draw={i64 x -> x+1;};  val main={ -> sys.math.max(1,2);};",
                                 123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation2);
        assertTrue(code._allocation2.verify());
    }
    @Test public void testLateImportUniverses() {
        ImportTestSupport.checkUniverses();
    }

    @Test public void testInterleavedImportReturnedCallback() throws Exception {
        Path lib=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs")),"late-callback-");
        new CodeGen(null,lib.toString(),null,"Relay","val relay_noInline={{i64->i64} f -> f;}; return 0;",
            123,true,TypeInteger.BOT).driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        CodeGen code=new CodeGen(null,null,new Ary<>(new String[]{lib.toString()}),"Client","""
            val _sent={i64 x -> x+1;};
            val _private={i64 x -> x-1;};
            val main={->Relay.relay_noInline(_sent);};
            return 0;
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.Opto);
        FunNode sent=null, hidden=null, relay=null;
        for( FunNode fun : code._linker ) if( fun!=null ) {
            if( "_sent".equals(fun._name) ) sent=fun;
            if( "_private".equals(fun._name) ) hidden=fun;
            if( "relay_noInline".equals(fun._name) ) relay=fun;
        }
        assertNotNull(sent); assertNotNull(hidden); assertNotNull(relay);
        TypeFunPtr result=(TypeFunPtr)((TypeTuple)relay.summary()._type).ret();
        assertTrue(result._fidxs.contains(sent.sig().fidx(),CodeGen.fidxMask()));
        assertFalse(result._fidxs.contains(hidden.sig().fidx(),CodeGen.fidxMask()));
        assertFalse(hidden.unknownCallers());
    }

    @Test public void testDeferredConditionalZero() {
        for( String source : new String[]{
            "val test={->arg;}; return arg && (test()==1);",
            "val test={->arg;}; return arg && (test()==1 && test()==1);",
            "val test={->arg;}; return 0 && (test()==1);"
        } ) {
            CodeGen code;
            try { code=compile(source); }
            catch( Exception e ) { throw new AssertionError(source,e); }
            assertEquals("0",Eval2.eval(code,0));
            assertNull(code._start.walk(n -> n instanceof ZeroNode ? n : null));
        }
    }

    @Test public void testInterleavedImportPrivateFunctions() throws Exception {
        Path root=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs")),"late-import-");
        Path src=Files.createDirectory(root.resolve("src"));
        Path obj=Files.createDirectory(root.resolve("obj"));
        new CodeGen(null,obj.toString(),null,"Library",
            "val id_noInline={i64 x -> x;}; return 0;",123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        Files.writeString(src.resolve("Helper.smp"),"val _hidden={i64 x -> x;}; val value_noInline={->2;}; return 0;");
        var paths=new Ary<>(new String[]{obj.toString()});
        String draw="val _draw={i64 x -> x+1;};";
        String main="val main={->Library.id_noInline(1)+Helper.value_noInline();};";
        for( boolean early : new boolean[]{true,false} ) {
            CodeGen code=new CodeGen(src.toString(),obj.toString(),paths,"Client",
                (early ? draw+main : main+draw)+"return 0;",123,true,TypeInteger.BOT).parse();
            FunNode privateFun=null, library=null;
            for( FunNode fun : code._linker ) if( fun!=null ) {
                if( "_draw".equals(fun._name) ) privateFun=fun;
                if( "class:Library.<clinit>".equals(fun._name) ) library=fun;
            }
            assertNotNull(privateFun);
            assertNotNull(library);
            assertEquals("Type loading really interleaves with declarations",early,
                         privateFun.sig().fidx()<library.sig().fidx());
            assertNotNull("The later discovered source unit was parsed",code._compunits.get("Helper")._src);
            TypeMem saved=(TypeMem)library.summary()._state.mem();
            for( FunNode fun : code._linker )
                if( fun!=null && fun._compunit._src!=null )
                    assertFalse(fun._name,saved._escFs.contains(fun.sig().fidx(),CodeGen.fidxMask()));
            int fidx=privateFun.sig().fidx();
            code.driver(CodeGen.Phase.Opto);
            assertFalse(privateFun.unknownCallers());
            assertFalse((((TypeTuple)code._start._type).mem()._escFs).contains(fidx,CodeGen.fidxMask()));
        }
    }

    @Test public void testDeferredConditionalZeroLoop() {
        CodeGen code=compile("""
            int count=0;
            for( int i=0; i<4; i++ ) {
                var inside = i>=2;
                var border = inside && (i==2 || i==3);
                if( border ) count++;
            }
            return count;
            """);
        assertEquals("2",Eval2.eval(code,0));
        assertNull(code._start.walk(n -> n instanceof ZeroNode ? n : null));
    }

    @Test public void testTypeSetDiscoveryAndInterning() {
        int[] external = {0xAAAAAAAA,0xAAAAAAAA,2}; // Odd identities are external.
        int[] exceptions = {0,31,32,63,65};
        TypeSet s = TypeSet.make(false,true,exceptions);
        exceptions[0] = 1; // The caller's array is not retained.
        assertSame(s,TypeSet.EXTERNAL.with(0,false).without(31,true).with(32,false).without(63,true).without(65,true));
        assertSame(s,TypeSet.make(false,true,65,32,31,63,0,0));
        assertSame(TypeSet.EXTERNAL,s.without(0,false).with(31,true).without(32,false).with(63,true).with(65,true));
        TypeSet dual = s.dual();
        int hash = s.hashCode();
        for( int i=0; i<66; i++ ) {
            boolean exception = i==0 || i==31 || i==32 || i==63 || i==65;
            assertEquals(((i&1)!=0)^exception,s.contains(i,(i&1)!=0));
            assertEquals(!s.contains(i,(i&1)!=0),dual.contains(i,(i&1)!=0));
        }
        int local = 66, remote = 67;
        external[2] |= 1<<3; // Caller discovers an external identity; no set is updated.
        assertFalse(s.contains(local,false));
        assertTrue(dual.contains(local,false));
        assertTrue(s.contains(remote,true));
        assertFalse(dual.contains(remote,true));
        assertEquals(hash,s.hashCode());
        assertSame(s,dual.dual());
        assertSame(s,TypeSet.make(false,true,0,31,32,63,65));
        assertSame(TypeSet.EXTERNAL,TypeSet.LOCAL.dual());
        assertSame(TypeSet.FULL,TypeSet.EMPTY.dual());
        assertTrue(TypeSet.EMPTY.isEmpty());
        assertTrue(TypeSet.EMPTY.with(local,false).isFinite());
        assertFalse(s.isFinite());

        int next = -1;
        for( int i=0; i<68; i++ ) if( s.contains(i,(i&1)!=0) ) {
            next = s.nextKnown(next,68,external);
            assertEquals(i,next);
        }
        assertEquals(-1,s.nextKnown(next,68,external));
        assertEquals(-1,s.nextKnown(Integer.MAX_VALUE,68,external));
        assertEquals(-1,TypeSet.EMPTY.nextKnown(-1,68,external));
        // FULL's padding bits are not identities, including the sign bit.
        next = -1;
        for( int i=0; i<68; i++ ) assertEquals(i,next=TypeSet.FULL.nextKnown(next,68,external));
        assertEquals(-1,TypeSet.FULL.nextKnown(next,68,external));
        // Classification and namespace do not participate in interning.
        TypeSet same = TypeSet.make(false,true,0,31,32,63,65);
        assertSame(s,same);
        assertTrue(same.contains(0,false));
        assertFalse(same.contains(0,true));
    }

    @Test public void testTypeSetLattice() {
        TypeSet[] sets = new TypeSet[32];
        for( int flags=0; flags<4; flags++ )
            for( int mask=0; mask<8; mask++ ) {
                int[] ids = new int[Integer.bitCount(mask)];
                int len = 0;
                for( int i=0; i<3; i++ ) if( (mask & (1<<i))!=0 ) ids[len++] = i;
                sets[flags*8+mask] = TypeSet.make((flags&1)!=0,(flags&2)!=0,ids);
            }
        // Use the SAME interned sets with every ownership pattern for IDs 0..2.
        // IDs 3 and 4 are later discoveries, one local and one external.
        for( int owners=0; owners<8; owners++ ) {
            int[] external = {owners | 16};
            for( TypeSet a : sets ) {
                assertSame(a,a.dual().dual());
                assertSame(a,a.meet(a,external));
                assertSame(TypeSet.FULL,a.meet(a.dual(),external));
                assertSame(TypeSet.EMPTY,a.join(a.dual(),external));
                for( TypeSet b : sets ) {
                    TypeSet meet = a.meet(b,external), join = a.join(b,external);
                    assertSame(meet,b.meet(a,external));
                    assertSame(join,b.join(a,external));
                    assertSame(a,a.meet(join,external));
                    assertSame(a,a.join(meet,external));
                    boolean subset = true;
                    for( int i=0; i<5; i++ ) {
                        boolean ext = (external[0] & (1<<i))!=0;
                        assertEquals(a.contains(i,ext) || b.contains(i,ext),meet.contains(i,ext));
                        assertEquals(a.contains(i,ext) && b.contains(i,ext),join.contains(i,ext));
                        subset &= !a.contains(i,ext) || b.contains(i,ext);
                    }
                    assertEquals(subset,a.isa(b,external));
                    for( TypeSet c : sets ) {
                        assertSame(a.meet(b,external).meet(c,external),a.meet(b.meet(c,external),external));
                        assertSame(a.join(b,external).join(c,external),a.join(b.join(c,external),external));
                        assertSame(a.meet(b.join(c,external),external),a.meet(b,external).join(a.meet(c,external),external));
                    }
                }
            }
        }
    }

    @Test public void testTypeSetRebase() {
        int[] sourceExternal = {4}, targetExternal = {14};
        int a = 0, b = 1, c = 2;
        TypeSet s = TypeSet.EXTERNAL.with(a,false); // b absent, c present.
        int local = 0, mappedB = 1, mappedC = 2, mappedA = 3;
        int[] map = {mappedA,mappedB,mappedC};
        TypeSet copy = s.rebase(map,sourceExternal,targetExternal,false,true);
        assertFalse(copy.contains(local,false));
        assertTrue(copy.contains(mappedA,true));
        assertFalse(copy.contains(mappedB,true));
        assertTrue(copy.contains(mappedC,true));
        assertSame(TypeSet.EXTERNAL.without(mappedB,true),copy);
        assertSame(s,s.rebase(new int[]{a,b,c},sourceExternal,sourceExternal,false,true));
        assertSame(TypeSet.EMPTY,TypeSet.EMPTY.rebase(map,sourceExternal,targetExternal,false,false));
        assertSame(TypeSet.EMPTY.with(mappedA,true),TypeSet.EMPTY.with(a,false).rebase(map,sourceExternal,targetExternal,false,false));
        TypeSet bound = TypeSet.FULL.rebase(map,sourceExternal,targetExternal,true,true);
        assertSame(TypeSet.FULL,bound);
        assertFalse(copy.contains(4,false));
        assertTrue(bound.contains(4,false));
        assertTrue(copy.contains(5,true));
        try { s.rebase(new int[]{mappedA,mappedA,mappedC},sourceExternal,targetExternal,false,true); fail("Duplicate mapping"); }
        catch( IllegalArgumentException expected ) { }
    }

    @Test public void testTypeSetReset() {
        Type.reset(); // Initialize the basic-table snapshots first.
        TypeSet empty = TypeSet.EMPTY, external = TypeSet.EXTERNAL;
        for( int run=0; run<2; run++ ) {
            TypeSet old = TypeSet.make(false,true,12345,12347+run);
            int hash = old.hashCode();
            assertSame(old,TypeSet.make(false,true,12345,12347+run));
            Type.reset(); // Exercises the actual compiler/test reset hook.
            TypeSet fresh = TypeSet.make(false,true,12345,12347+run);
            // Reset may recycle old and its dual; only inspect the new result.
            assertEquals(hash,fresh.hashCode());
            assertTrue(fresh.contains(12345,false));
            assertTrue(fresh.contains(12347+run,false));
            assertFalse(fresh.contains(12346,false));
            assertSame(fresh,TypeSet.make(false,true,12345,12347+run));
            assertSame(fresh,fresh.dual().dual());
            assertSame(empty,TypeSet.make(false,false));
            assertSame(external,TypeSet.make(false,true));
            assertSame(TypeSet.FULL,empty.dual());
            assertSame(TypeSet.LOCAL,external.dual());
        }
    }

    @Test public void testTypeSetInternHitsReuseStorage() {
        var bean = java.lang.management.ManagementFactory.getThreadMXBean();
        org.junit.Assume.assumeTrue(bean instanceof com.sun.management.ThreadMXBean);
        var allocation = (com.sun.management.ThreadMXBean)bean;
        org.junit.Assume.assumeTrue(allocation.isThreadAllocatedMemorySupported());
        if( !allocation.isThreadAllocatedMemoryEnabled() ) allocation.setThreadAllocatedMemoryEnabled(true);
        int[] ids = {0,31,63,95};
        int[] external = {0x80000000,0,0x80000000};
        int[] map = {95,31,0}, sourceExternal = {4};
        TypeSet s = TypeSet.make(false,false,ids);
        TypeSet source = TypeSet.EMPTY.with(0,false).with(2,true);
        TypeSet union = s.meet(TypeSet.EXTERNAL,external);
        TypeSet rebased = source.rebase(map,sourceExternal,external,false,true);
        TypeSet shorter = s.without(95,true);
        // Warm all pool sizes, table entries, and the measured Java methods.
        for( int i=0; i<5; i++ )
            typeSetHits(20000,ids,external,map,sourceExternal,s,source,union,rebased,shorter);
        long thread = Thread.currentThread().threadId();
        long before = allocation.getThreadAllocatedBytes(thread);
        typeSetHits(10000,ids,external,map,sourceExternal,s,source,union,rebased,shorter);
        long bytes = allocation.getThreadAllocatedBytes(thread)-before;
        assertEquals("Warmed intern hits allocate no storage",0,bytes);
        assertSame(s,s.dual().dual());
        assertTrue(s.contains(95,true)); // Scratch reuse did not clear retained bits.
    }

    @Test public void testSysImportBeforePrivateFunction() {
        String draw="val _draw={i64 x -> x+1;};";
        String main="val main={->sys.math.max(1,2);};";
        for( boolean early : new boolean[]{true,false} ) {
            CodeGen code = new CodeGen(null,null,new Ary<>(new String[]{TestC.RELEASE_SYS_DIR}),"Client",
                (early ? draw+main : main+draw)+"return 0;",123,true,TypeInteger.BOT).parse();
            FunNode hidden=null, library=null;
            for( FunNode fun : code._linker ) if( fun!=null ) {
                if( "_draw".equals(fun._name) ) hidden=fun;
                if( "class:sys.<clinit>".equals(fun._name) ) library=fun;
            }
            assertNotNull(hidden); assertNotNull(library);
            int id=hidden.sig().fidx();
            assertEquals(early,id<library.sig().fidx());
            TypeSet saved=library.summary()._state.mem()._escFs;
            assertFalse("Exercise an imported unknown tail",saved.isFinite());
            assertFalse(saved.contains(id,CodeGen.fidxMask()));
            code.driver(CodeGen.Phase.Opto);
            assertFalse(hidden.unknownCallers());
            assertFalse(((TypeTuple)code._start._type).mem()._escFs.contains(id,CodeGen.fidxMask()));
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

    private static void typeSetHits(int count, int[] ids, int[] external, int[] map, int[] sourceExternal,
                                    TypeSet s, TypeSet source, TypeSet union, TypeSet rebased, TypeSet shorter) {
        for( int i=0; i<count; i++ )
            if( TypeSet.make(false,false,ids)!=s || s.meet(TypeSet.EXTERNAL,external)!=union ||
                s.meet(TypeSet.FULL,external)!=TypeSet.FULL || s.without(95,true)!=shorter ||
                source.rebase(map,sourceExternal,external,false,true)!=rebased )
                throw new AssertionError("Noncanonical intern result");
    }

}
