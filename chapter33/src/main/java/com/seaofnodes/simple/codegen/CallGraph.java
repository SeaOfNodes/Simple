package com.seaofnodes.simple.codegen;

import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.parser.Lexer;
import com.seaofnodes.simple.type.TypeFunPtr;
import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.util.WorkList;
import java.util.*;

/** View of activation nesting, after loop normalization and before
 *  lowering/unlinking.  Edges are nesting edges, NOT sequential control flow:
 *  function/loop -> nested loop/call site -> possible callee.
 *  A loop denotes one iteration.  Call sites remain distinct even when they
 *  share a callee. This on-demand diagnostic view does not change the IR.
 *  Global graph dominators are NOT object lifetime bounds: unrelated callers
 *  of a shared callee need not have access to a particular local allocation.
 */
public final class CallGraph {
    public static final class Vertex {
        public final CFGNode _node; // Null only for the synthetic START root.
        public final ArrayList<Vertex> _preds = new ArrayList<>();
        public final ArrayList<Vertex> _succs = new ArrayList<>();
        public Vertex _idom;
        public int _depth;
        private int _pending, _pre;
        private String _boundary;
        private final ArrayList<NewNode> _allocs = new ArrayList<>();

        private Vertex(CFGNode node) { _node = node; }
        public String key() {
            return _node==null ? "START" :
                (_node instanceof FunNode ? "F" : _node instanceof LoopNode ? "L" : "C")+_node._nid;
        }
        private int nid() { return _node==null ? -1 : _node._nid; }
    }

    private final CodeGen _code;
    public final Vertex _root = new Vertex(null);
    public final IdentityHashMap<CFGNode,Vertex> _vertices = new IdentityHashMap<>();
    public final ArrayList<Vertex> _order;
    // Kahn's remainder includes cycles AND vertices downstream of cycles.
    // No invented dominators for these; recursive region analysis is deferred.
    public final ArrayList<Vertex> _deferred = new ArrayList<>();

    public CallGraph(CodeGen code) {
        assert code._phase==CodeGen.Phase.Allocation;
        _code = code;
        ArrayList<NewNode> allocs = new ArrayList<>();
        code._start.walk(n -> {
            if( n instanceof CFGNode cfg && cfg._type!=null && !cfg._type.isHigh() ) {
                if( cfg instanceof FunNode || cfg instanceof CallNode ||
                    (cfg instanceof LoopNode && !(cfg instanceof StartNode)) ||
                    (cfg instanceof CLInitNode init && init.cproj(3)!=null) )
                    _vertices.put(cfg,new Vertex(cfg));
            }
            if( n instanceof NewNode alloc && alloc._type!=null && !alloc._type.isHigh() ) allocs.add(alloc);
            return null;
        });
        ArrayList<Vertex> vertices = new ArrayList<>(_vertices.values());
        vertices.sort(Comparator.comparingInt(Vertex::nid));
        for( Vertex v : vertices ) {
            if( v._node instanceof FunNode fun ) {
                for( int i = 1; i<fun.nIns(); i++ ) {
                    Node caller = fun.in(i);
                    if( caller instanceof StartNode ) {
                        edge(_root,v);
                        v._boundary = "default caller"; // Includes callers retained by summaries.
                    } else {
                        if( caller instanceof CProjNode cp && cp.in(0) instanceof CLInitNode )
                            caller = cp.in(0);
                        Vertex from = _vertices.get(caller);
                        if( from!=null ) edge(from,v);
                    }
                }
                if( v._preds.isEmpty() ) {
                    edge(_root,v);
                    v._boundary = "retained; no linked caller";
                }
            } else {
                edge(container(v._node instanceof LoopNode loop ? loop.entry() : v._node),v);
            }
        }
        allocs.sort(Comparator.comparingInt(n -> n._nid));
        for( NewNode alloc : allocs ) container(alloc.cfg0())._allocs.add(alloc);
        for( Vertex v : vertices ) {
            v._preds.sort(Comparator.comparingInt(Vertex::nid));
            v._succs.sort(Comparator.comparingInt(Vertex::nid));
        }
        vertices.add(0,_root);
        // In a DAG all predecessors are complete when we compute the idom.
        _order = topo(vertices,Comparator.comparingInt(Vertex::nid));
        _root._idom = _root;
        for( Vertex v : _order ) {
            if( v==_root ) continue;
            Vertex dom = null;
            for( Vertex pred : v._preds ) dom = dom==null ? pred : lca(dom,pred);
            v._idom = dom;
            v._depth = dom._depth+1;
        }
        for( Vertex v : vertices ) if( v._idom==null ) _deferred.add(v);
        // Prefer dominator-tree order among ready vertices, keeping related
        // rows together WITHOUT printing a shared callee ahead of a caller.
        IdentityHashMap<Vertex,ArrayList<Vertex>> children = new IdentityHashMap<>();
        for( Vertex v : _order )
            if( v!=_root ) children.computeIfAbsent(v._idom,k -> new ArrayList<>()).add(v);
        preorder(_root,children,0);
        _order.clear();
        _order.addAll(topo(vertices,Comparator.comparingInt(v -> v._pre)));
    }

    // Existing loop descriptors have a common Start root, not function roots.
    // Map that root back to the enclosing function. A loop frame is attached
    // using its entry control; allocations pinned to the head belong INSIDE it.
    private Vertex container(CFGNode n) {
        var loop = n._ltree;
        CFGNode parent = loop!=null && !(loop._head instanceof StartNode) ? loop._head : n.fun();
        Vertex v = _vertices.get(parent);
        if( v==null ) throw new IllegalStateException("No containing frame for "+n.uniqueName());
        return v;
    }

    private static void edge(Vertex from, Vertex to) {
        if( from._succs.contains(to) ) return;
        from._succs.add(to);
        to._preds.add(from);
    }

    private static ArrayList<Vertex> topo(List<Vertex> vertices, Comparator<Vertex> cmp) {
        // A priority queue is needed for deterministic presentation, not a
        // compiler worklist with randomized removal.
        PriorityQueue<Vertex> ready = new PriorityQueue<>(cmp);
        for( Vertex v : vertices ) {
            v._pending = v._preds.size();
            if( v._pending==0 ) ready.add(v);
        }
        ArrayList<Vertex> order = new ArrayList<>();
        while( !ready.isEmpty() ) {
            Vertex v = ready.remove();
            order.add(v);
            for( Vertex next : v._succs ) if( --next._pending==0 ) ready.add(next);
        }
        return order;
    }

    public static Vertex lca(Vertex a, Vertex b) {
        if( a._idom==null || b._idom==null )
            throw new IllegalArgumentException("Recursive/downstream frame has no computed dominator");
        while( a!=b ) {
            if( a._depth>=b._depth ) a = a._idom;
            else b = b._idom;
        }
        return a;
    }

    private static int preorder(Vertex v, IdentityHashMap<Vertex,ArrayList<Vertex>> children, int pre) {
        v._pre = pre++;
        var kids = children.get(v);
        if( kids!=null ) {
            kids.sort(Comparator.comparingInt(Vertex::nid));
            for( Vertex kid : kids ) pre = preorder(kid,children,pre);
        }
        return pre;
    }

    @Override public String toString() { return print(false); }
    public String print(boolean allocations) { return print(null,allocations); }

    /** Focus only changes visibility, not dominance. References to callers
     *  outside the view retain their IDs. The full graph is always available. */
    public String print(String function, boolean allocations) {
        Set<Vertex> visible = null;
        if( function!=null ) {
            Vertex start = null;
            for( Vertex v : _vertices.values() )
                if( v._node instanceof FunNode fun && function.equals(fun._name) ) {
                    if( start!=null ) throw new IllegalArgumentException("Ambiguous function: "+function);
                    start = v;
                }
            if( start==null ) throw new IllegalArgumentException("No function: "+function);
            visible = new HashSet<>();
            WorkList<CFGNode> work = new WorkList<>();
            work.push(start._node);
            CFGNode n;
            while( (n = work.popOnce())!=null ) {
                Vertex v = _vertices.get(n);
                visible.add(v);
                for( Vertex next : v._succs ) work.push(next._node);
            }
            // Include dominator ancestors so each displayed indentation has
            // its parent in the view, even when starting below a function.
            for( Vertex v = start; v!=null && v!=_root; v = v._idom ) visible.add(v);
            visible.add(_root);
        }
        SB out = new SB("Call graph at Allocation\n");
        out.p("Topological rows; indentation = nesting-dominator depth (not CFG dominance).\n");
        out.p("F=function, L=one loop iteration, C=call site; START is not a storage frame.\n");
        out.p("Calls list targets; functions list incoming sites. Shared functions appear once.\n");
        if( function!=null ) out.p("View: reachable from ").p(function)
            .p("; full-graph dominators and incoming-site IDs retained.\n");
        int row = 0;
        for( Vertex v : _order ) {
            if( visible!=null && !visible.contains(v) ) continue;
            out.p(String.format("%3d ",row++)).i(v._depth);
            line(out,v,allocations);
        }
        boolean heading = false;
        for( Vertex v : _deferred ) {
            if( visible!=null && !visible.contains(v) ) continue;
            if( !heading ) out.p("\nTODO recursion: cyclic or downstream vertices; no topo order or dominator claimed:\n");
            heading = true;
            out.p("  ? "); line(out,v,allocations);
        }
        return out.toString();
    }

    private void line(SB out, Vertex v, boolean allocations) {
        out.p(v.key());
        Lexer loc = null;
        switch( v._node ) {
        case null -> out.p(" entry / default callers");
        case FunNode fun -> {
            out.p(' ').p(fun.label()).p(" <- ");
            keys(out,v._preds);
            if( fun.summary()!=null ) out.p(" [summary; internal call sites unavailable]");
            if( fun._extern ) out.p(" [external]");
        }
        case LoopNode loop -> { out.p(" loop"); loc = loop._loc; }
        case CallNode call -> {
            out.p(" call -> ");
            targets(out,v,call);
            loc = call._loc;
        }
        case CLInitNode init -> {
            out.p(" clinit -> "); names(out,v._succs); loc = init._loc;
            if( v._succs.isEmpty() ) out.p("[unlinked initializer]");
        }
        default -> throw new IllegalStateException();
        }
        if( loc!=null ) out.p(" @").p(loc._cu==null ? "input" : loc._cu._cname).p(':').p(loc.position());
        if( v!=_root && v._idom!=null ) out.p(" [dom=").p(v._idom.key()).p(']');
        if( v._boundary!=null ) out.p(" [").p(v._boundary).p(']');
        if( !v._allocs.isEmpty() ) out.p(" [allocs=").p(v._allocs.size()).p(']');
        out.p('\n');
        if( allocations )
            for( NewNode alloc : v._allocs ) {
                out.p("    ").i(v._depth+1).p("new#").p(alloc._nid)
                    .p(' ').p(alloc._ts._name).p(" bytes=").pobj(alloc.size()._type);
                out.p('\n');
            }
    }

    private void targets(SB out, Vertex v, CallNode call) {
        int start = out.len();
        names(out,v._succs);
        if( !(call.fptr()._type instanceof TypeFunPtr fp) ) { out.p(" ?target"); return; }
        // Known unlinked targets are usually externs. Do not load bodies just
        // to print them. A cofinite set also has unenumerable unknown targets.
        for( int fidx = next(fp,0); fidx>=0; fidx = next(fp,fidx) ) {
            FunNode fun = _code._link(fidx);
            Vertex target = _vertices.get(fun);
            if( target!=null && v._succs.contains(target) ) continue;
            String name = _code.externFunc(fidx);
            if( out.len()!=start ) out.p(' ');
            out.p('[').p(name==null ? "unlinked fidx="+fidx : "extern "+name).p(']');
        }
        if( !fp.fidxs().isFinite() ) out.p(" [unknown targets]");
        if( out.len()==start ) out.p("[no targets]");
    }

    private int next(TypeFunPtr fp, int after) {
        return fp.fidxs().isFinite() ? fp.fidxs().next(after) : fp.fidxs().nextKnown(after,_code._linker.len());
    }

    private static void keys(SB out, List<Vertex> vertices) {
        for( int i = 0; i<vertices.size(); i++ ) {
            if( i!=0 ) out.p(',');
            out.p(vertices.get(i).key());
        }
    }

    private static void names(SB out, List<Vertex> vertices) {
        for( int i = 0; i<vertices.size(); i++ ) {
            if( i!=0 ) out.p(", ");
            Vertex v = vertices.get(i);
            out.p(v.key()).p(' ').p(((FunNode)v._node).label());
        }
    }
}
