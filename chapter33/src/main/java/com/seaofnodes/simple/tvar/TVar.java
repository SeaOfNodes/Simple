package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;
import java.util.HashSet;
import java.util.IdentityHashMap;

/** Structural type variables, distilled from AA's TV3.  No IR dependencies,
 *  delayed refinement, or flow types. Unification is destructive; after an
 *  error discard the attempted inference, not just its last equation.
 *  Recursive fields are supported; row tails must describe finite rows. */
public abstract class TVar implements Cloneable {
    private TVar _uf;             // Null at a representative.
    private int _rank;
    TVar[] _args;

    TVar(TVar... args) { _args = args; }

    // "find" a set leader for U-F
    public final TVar find() {
        // Smal/fast common case inlined for speed
        return _uf==null ? this
            : _uf._uf==null ? _uf : _find();
    }

    // Full "find" roll-up logic, bringing the good Union-Find big-O timing
    private final TVar _find() {
        TVar root = _uf;
        while( root._uf!=null ) root = root._uf;
        TVar v = this;
        while( v!=root ) {
            TVar next = v._uf;
            v._uf = root;
            v = next;
        }
        return root;
    }

    public final TVar arg(int i) {
        TVar root = find(), arg = root._args[i], arg2;
        if( arg==null || (arg2=arg.find())==arg ) return arg;
        root._args[i] = arg2;    // Guarded store
        return arg2;
    }

    /** Unify two graphs; true iff their representatives were distinct.
     *  Link matching constructors before descending, closing recursive pairs.
     *  Subclasses retain snapshots of children so recursive unions cannot
     *  invalidate the traversal. No global visited tables are needed. */
    public final boolean unify(TVar other) {
        TVar lhs = find(), rhs = other.find();
        if( lhs==rhs ) return false;
        if( lhs instanceof TVLeaf leaf ) leaf.bind(rhs);
        else if( rhs instanceof TVLeaf leaf ) leaf.bind(lhs);
        else {
            if( lhs.getClass()!=rhs.getClass() )
                throw new IllegalArgumentException("Cannot unify "+lhs+" and "+rhs);
            lhs.unifyImpl(rhs);
        }
        return true;
    }

    // Sub-class specific structural unification.  Both this and other are the
    // same subclass.
    abstract void unifyImpl(TVar other);

    // After structural unification of the sub-pieces, pick which one of
    // {this,other} to keep based on largest rank.  This ranking forces a
    // winner to get "more winning", which helps to rapidly get to a canonical
    // winner who rarely changes.
    final TVar union(TVar other) {
        assert _uf==null && other._uf==null && getClass()==other.getClass();
        TVar keep = this, lose = other;
        if( keep._rank<lose._rank ) { keep = other; lose = this; }
        if( keep._rank==lose._rank ) keep._rank++;
        lose._uf = keep;        // Loser declares keep as winner
        return keep;
    }

    final void forward(TVar other) {
        assert this instanceof TVLeaf && _uf==null && other._uf==null;
        _uf = other;
    }

    // Unify all sub-parts
    final void unifyArgs(TVar other) {
        assert _args.length==other._args.length;
        union(other);
        for( int i = 0; i<_args.length; i++ ) _args[i].unify(other._args[i]);
    }

    /** Copy a completed signature, preserving sharing and cycles. The shared
     *  roots and everything reachable from them are non-generic: retain their
     *  identities. One map spans all parts of a signature, including its rows.
     *  Later edits of the original are NOT propagated into the copy. */
    public final TVar fresh(TVar... shared) {
        IdentityHashMap<TVar,TVar> copies = new IdentityHashMap<>();
        for( TVar root : shared ) share(root,copies);
        return fresh(copies);
    }

    private static void share(TVar root, IdentityHashMap<TVar,TVar> copies) {
        root = root.find();
        if( copies.put(root,root)!=null ) return;
        for( TVar arg : root._args ) if( arg!=null ) share(arg,copies);
    }

    private TVar fresh(IdentityHashMap<TVar,TVar> copies) {
        TVar root = find(), prior = copies.get(root);
        if( prior!=null ) return prior;
        TVar copy;
        try { copy = (TVar)root.clone(); }
        catch( CloneNotSupportedException e ) { throw new AssertionError(e); }
        copy._uf = null;
        copy._rank = 0;
        copy._args = root._args.clone();
        // Payloads are replaced, not modified: labels, finite site sets, and
        // lacks sets can be shared. Enter before recursion, not after children.
        copies.put(root,copy);
        for( int i = 0; i<copy._args.length; i++ )
            if( copy._args[i]!=null ) copy._args[i] = copy._args[i].fresh(copies);
        return copy;
    }

    // Row tails cannot contain a second occurrence of a prefix label.  Record
    // this on unresolved tails too, so a later binding checks the constraint.
    final void requireRow(HashSet<String> excluded) {
        HashSet<String> lacks = new HashSet<>(excluded);
        IdentityHashMap<TVar,Boolean> seen = new IdentityHashMap<>();
        TVar v = find();
        while( v instanceof TVStruct row ) {
            if( seen.put(v,true)!=null ) throw new IllegalArgumentException("Cyclic row rho");
            for( String label : row._labels )
                if( !lacks.add(label) ) throw new IllegalArgumentException("Duplicate row label: "+label);
            v = row.rho();
            if( v==null ) return;
        }
        if( !(v instanceof TVLeaf leaf) )
            throw new IllegalArgumentException("Expected a row, found "+v);
        lacks.addAll(leaf._lacks);
        leaf._lacks = lacks;
        leaf._row = true;
    }

    // Local print IDs make output deterministic and show cycles/sharing without
    // a static UID allocator or a compiler reset hook.
    static final class Printer {
        private final IdentityHashMap<TVar,Integer> _ids = new IdentityHashMap<>();
        void print(TVar value, SB out) {
            value = value.find();
            Integer old = _ids.get(value);
            int id = old==null ? _ids.size() : old;
            out.p(value instanceof TVLeaf leaf ? leaf._row ? "rho" : "V" : "T").p(id);
            if( old!=null ) return;
            _ids.put(value,id);
            if( !(value instanceof TVLeaf) ) { out.p('='); value.print(out,this); }
        }
    }

    abstract void print(SB out, Printer printer);

    @Override public final String toString() {
        SB out = new SB();
        new Printer().print(this,out);
        return out.toString();
    }
}
