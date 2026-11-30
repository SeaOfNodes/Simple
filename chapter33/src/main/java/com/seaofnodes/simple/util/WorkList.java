package com.seaofnodes.simple.util;

import com.seaofnodes.simple.node.Node;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;

/** Deduplicated node worklist with seeded random removal. Membership uses
 *  Node IDs, never Node.hashCode (which participates in GVN).
 *  Use pop() for iterative solvers and popOnce() for graph traversals. */
public class WorkList<E extends Node> {
    private Node[] _es;
    private int _len;
    private final BitSet _on;   // Queued nodes, plus visited nodes with popOnce().
    private final Random _R;
    private final long _seed;
    private long _totalWork = 0;

    public WorkList() { this(123); }
    public WorkList(long seed) {
        _es = new Node[1];
        _on = new BitSet();
        _seed = seed;
        _R = new Random(seed);
    }

    /** Add a node unless already marked. Null is ignored. */
    public E push(E x) {
        if( x==null ) return null;
        int idx = x._nid;
        if( !_on.get(idx) ) {
            _on.set(idx);
            if( _len==_es.length )
                _es = Arrays.copyOf(_es,_len<<1);
            _es[_len++] = x;
            _totalWork++;
        }
        return x;
    }

    public void addAll(Ary<E> ary) {
        for( E n : ary ) push(n);
    }
    public void addAll(E[] es) {
        for( E n : es ) push(n);
    }

    /** Queued membership; popOnce() also retains already-visited membership. */
    public boolean on(E x) { return _on.get(x._nid); }

    /** Remove a random node and allow it to be queued again. Null when empty. */
    public E pop() {
        E x = popOnce();
        if( x!=null ) _on.clear(x._nid);
        return x;
    }

    /** Remove a random node, retaining its mark to prevent revisits in cyclic
     *  graph walks. clear() starts a fresh traversal. Null when empty. */
    @SuppressWarnings("unchecked")
    public E popOnce() {
        if( _len==0 ) return null;
        int idx = _R.nextInt(_len);
        E x = (E)_es[idx];
        _es[idx] = _es[--_len];
        _es[_len] = null;
        return x;
    }

    public boolean isEmpty() { return _len==0; }
    public void clear() {
        Arrays.fill(_es,0,_len,null);
        _len = 0;
        _on.clear();
        _R.setSeed(_seed);
        _totalWork = 0;
    }
}
