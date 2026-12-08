package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.*;
import com.seaofnodes.simple.codegen.CallGraph.Vertex;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.Type;
import com.seaofnodes.simple.type.TypeInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class CallGraphTest {
    private static CodeGen compile(String source) {
        return new CodeGen(source).driver(CodeGen.Phase.Allocation);
    }

    private static Vertex function(CallGraph graph, String name) {
        return graph._vertices.values().stream()
            .filter(v -> v._node instanceof FunNode fun && name.equals(fun._name))
            .findFirst().orElseThrow();
    }

    @Test public void testRepeatedCallsAndNestedLoops() {
        CodeGen code=compile("""
            val _leaf_noInline={int x -> x+1;};
            {
                int sum=_leaf_noInline(arg);
                for( int i=0; i<arg; i++ )
                    for( int j=0; j<arg; j++ ) sum+=_leaf_noInline(i+j);
                return sum;
            }
            """);
        CallGraph graph=code._allocation.callGraph();
        Vertex leaf=function(graph,"_leaf_noInline");
        assertEquals(2,leaf._preds.size());
        Vertex nested=leaf._preds.stream().filter(v -> v._idom._node instanceof LoopNode).findFirst().orElseThrow();
        Vertex outer=nested._idom._idom;
        assertTrue(outer._node instanceof LoopNode);
        assertSame(outer._idom,leaf._idom);
        assertSame(leaf._idom,CallGraph.lca(leaf._preds.get(0),leaf._preds.get(1)));
        assertNotEquals(leaf._preds.get(0).key(),leaf._preds.get(1).key());
        checkDominators(graph);
    }

    @Test public void testDiamondAndReadOnlyView() {
        CodeGen code=compile("""
            {
            val _leaf_noInline ={int x -> x+1;};
            val _left_noInline ={int x -> _leaf_noInline(x)+2;};
            val _right_noInline={int x -> _leaf_noInline(x)+3;};
            return _left_noInline(arg)+_right_noInline(arg+1);
            }
            """);
        var types=new IdentityHashMap<Node,Type>();
        var inputs=new IdentityHashMap<Node,Node[]>();
        code._start.walk(n -> { types.put(n,n._type); inputs.put(n,n._inputs.asAry()); return null; });
        CallGraph graph=code._allocation.callGraph();
        Vertex leaf=function(graph,"_leaf_noInline");
        Vertex left=function(graph,"_left_noInline");
        Vertex right=function(graph,"_right_noInline");
        assertSame(CallGraph.lca(left,right),leaf._idom);
        assertNotSame(left,leaf._idom);
        assertNotSame(right,leaf._idom);
        checkDominators(graph);
        String first=graph.toString();
        assertEquals(first,code._allocation.callGraph().toString());
        String focused=graph.print("_left_noInline",false);
        assertTrue(focused.contains("View: reachable from _left_noInline"));
        assertTrue(focused.contains(leaf.key()+" _leaf_noInline <-"));
        assertFalse(focused.contains(right.key()+" _right_noInline <-"));
        int[] count={0};
        code._start.walk(n -> {
            assertTrue(types.containsKey(n));
            assertSame(types.get(n),n._type);
            assertArrayEquals(inputs.get(n),n._inputs.asAry());
            count[0]++;
            return null;
        });
        assertEquals(types.size(),count[0]);
        assertTrue(code._iter._work.isEmpty());
    }

    @Test public void testRecursionIsDeferred() {
        CodeGen code=compile("""
            val _recursive_noInline={int x -> x ? x+_recursive_noInline(x-1) : 0;};
            return _recursive_noInline(arg);
            """);
        CallGraph graph=code._allocation.callGraph();
        Vertex recur=function(graph,"_recursive_noInline");
        assertTrue(graph._deferred.contains(recur));
        assertNull(recur._idom);
        assertTrue(graph.toString().contains("TODO recursion"));
        try {
            CallGraph.lca(recur,graph._root);
            fail("Recursive frame must not have an LCA");
        } catch( IllegalArgumentException expected ) { }
    }

    @Test public void testAllocationInsideLoop() {
        CodeGen code=compile("""
            val _read_noInline={u8[] a -> a#;};
            {
                int sum=0;
                for( int i=0; i<arg; i++ ) sum+=_read_noInline(new u8[i+1]);
                return sum;
            }
            """);
        CallGraph graph=code._allocation.callGraph();
        NewNode alloc=(NewNode)code._allocation._pointsTo._sites.keySet().stream()
            .filter(n -> n instanceof NewNode).findFirst().orElseThrow();
        Vertex loop=graph._vertices.get(alloc.cfg0()._ltree._head);
        assertTrue(loop._node instanceof LoopNode);
        assertTrue(graph.toString().contains("[allocs=1]"));
        assertFalse(graph.print(false).contains("new#"+alloc._nid));
        String detailed=graph.print(true);
        assertTrue(detailed.contains("new#"+alloc._nid+" "+alloc._ts._name+" bytes="));
        assertTrue(detailed.indexOf(loop.key()+" loop")<detailed.indexOf("new#"+alloc._nid));
        checkDominators(graph);
    }

    @Test public void testIndirectCallHasBothTargets() {
        CodeGen code=compile("""
            {
                val _one_noInline={int x -> x+1;};
                val _two_noInline={int x -> x*2;};
                val target=arg ? _one_noInline : _two_noInline;
                return target(arg);
            }
            """);
        CallGraph graph=code._allocation.callGraph();
        Vertex one=function(graph,"_one_noInline"), two=function(graph,"_two_noInline");
        assertEquals(1,one._preds.size());
        assertEquals(1,two._preds.size());
        Vertex call=one._preds.get(0);
        assertSame(call,two._preds.get(0));
        assertSame(call,one._idom);
        assertSame(call,two._idom);
        assertEquals(2,call._succs.size());
        checkDominators(graph);
    }

    @Test public void testClassInitializerAndExternalCall() throws Exception {
        Path root=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs")),"call-graph-");
        Files.writeString(root.resolve("C.smp"),"""
            {int -> int} native_call="C";
            int value=native_call(arg);
            val read_noInline={ -> value;};
            """);
        CodeGen code=new CodeGen(root.toString(),root.resolve("obj").toString(),null,"Main",
            "return C.read_noInline();",123,true,TypeInteger.BOT).driver(CodeGen.Phase.Allocation);
        CallGraph graph=code._allocation.callGraph();
        assertTrue(graph._vertices.values().stream().anyMatch(v ->
            v._node instanceof CLInitNode && !v._succs.isEmpty()));
        assertTrue(graph.toString().contains("extern native_call"));
        checkDominators(graph);
    }

    // Independent, intentionally expensive oracle: removing a dominator must
    // disconnect its descendants. Normal compilation never pays for this.
    private static void checkDominators(CallGraph graph) {
        assertTrue(graph._deferred.isEmpty());
        for( Vertex cut : graph._order ) {
            HashSet<Vertex> reachable=new HashSet<>();
            ArrayList<Vertex> work=new ArrayList<>();
            if( cut!=graph._root ) { work.add(graph._root); reachable.add(graph._root); }
            for( int i=0; i<work.size(); i++ )
                for( Vertex next : work.get(i)._succs )
                    if( next!=cut && reachable.add(next) ) work.add(next);
            for( Vertex v : graph._order ) {
                boolean dominates=false;
                for( Vertex up=v; ; up=up._idom ) {
                    if( up==cut ) { dominates=true; break; }
                    if( up==graph._root ) break;
                }
                assertEquals(cut.key()+" dominates "+v.key(),!reachable.contains(v),dominates);
                for( Vertex pred : v._preds )
                    assertTrue(graph._order.indexOf(pred)<graph._order.indexOf(v));
            }
        }
    }
}
