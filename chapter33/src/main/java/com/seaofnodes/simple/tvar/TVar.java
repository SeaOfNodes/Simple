package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.type.TypeSet;
import com.seaofnodes.simple.util.Utils;

import java.util.*;

/** Structural type variables, distilled from AA's TV3.  No IR dependencies,
 *  delayed refinement, or flow types.  Unification is destructive; after an
 *  error discard the attempted inference, not just its last equation.
 *  Recursive fields are supported; row tails must describe finite rows. */
public abstract class TVar implements Cloneable {
    private TVar _uf;             // Points to set leader, or null if the set leader
    private static short UID=1;   // Nice debug help
    private short _uid;           // Nice debug help
    TVar[] _args;                 // Structural children; meaning varies by subclass

    TVar(TVar... args) {
        _args = args;
        _uid = UID++;
    }

    // Classic Union from the Union-Find algo.  If flipping
    // sides due to rank, already flipped here
    final TVar union(TVar lose) {
        assert lose._uf==null && lose != this && (lose._uid >= this._uid || lose instanceof TVLeaf);
        lose._uf = this;
        return this;
    }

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

    // Return _args[i]; null returns null.  Not-null does a find() first
    public final TVar arg(int i) {
        assert _uf==null;       // Called with updated this
        TVar arg = _args[i], arg2;
        if( arg==null || (arg2=arg.find())==arg ) return arg;
        return (_args[i] = arg2); // Guarded store
    }

    // No local update, since TVar is dead/unified and we now doing the args
    public final TVar argx(int i) {
        assert _uf!=null;
        TVar arg = _args[i];
        return arg==null ? null : arg.find();
    }

    public final int nArgs() { return find()._args.length; }
    public boolean loser() { return _uf!=null; }

    // ------------------------------------------------------------------------


    /** Unify two graphs; true iff their representatives were distinct.
     *  Link matching constructors before descending, closing recursive pairs.
     *  Subclasses retain snapshots of children so recursive unions cannot
     *  invalidate the traversal. No global visited tables are needed. */
    public final void unify(TVar other) {
        assert _uf==null && other._uf==null;
        if( this==other ) return;
        // Sort by rank.  This ranking forces a winner to get "more winning",
        // which helps to rapidly get to a canonical winner who rarely changes.
        TVar keep = this, lose = other;
        if( keep._uid>lose._uid ) { keep = other; lose = this; }
        if( lose instanceof TVLeaf ) keep.union(lose);
        // Invariant: keep and lose are same subclass (or keep is a leaf)
        else keep.unifyImpl(lose);
    }

    // Union and subclass specific structural unification.  Both this and
    // other are the same subclass, or one of them is a Leaf.
    abstract void unifyImpl(TVar other);

    //final void forward(TVar other) {
    //    assert this instanceof TVLeaf && _uf==null && other._uf==null;
    //    _uf = other;
    //}

    // Unify all sub-parts
    public final void unifyArgs(TVar other) {
        assert _args.length==other._args.length;
        // Must union before recursion to stop cycles
        union(other);
        for( int i = 0; i<_args.length; i++ )
            unify1Arg(i,other.argx(i),false);
    }

    // If init is clear, both are neither must null.
    // If init is set, a null self will get set
    public final void unify1Arg( int idx, TVar arg, boolean init ) {
        assert _uf==null;       // Unify into set leader args
        if( _args[idx]==null ) {
            if( init ) _args[idx] = arg;
            else assert arg==null;
        } else {
            arg(idx).unify(arg);
        }
    }

    // ------------------------------------------------------------------------
    // Make a (lazy) fresh copy of 'this' and unify it with 'that'.  This is
    // the same as calling 'fresh' then 'unify', without the clone of 'this'.

    // This is a cycle-aware recursive descent structure walker, done in a
    // tik-tok style.  Common work is in _freshUnify, which then calls
    // subclass specific work in _freshUnifyImpl, which recursively calls
    // back into _freshUnify.

    // Example: 'this' == { A B -> A }, 'that' = { X Y -> Y }
    // After fresh unify 'this' is ALWAYS unchanged, but X and Y are forced to
    // be unified because 'this' return is the same as arg0, and 'that' return
    // is the same as arg1.  SO 'that' == { XY XY -> XY }

    static private final IdentityHashMap<TVar,TVar> VARS = new IdentityHashMap<>();

    // A per-fresh-unify NONGEN "non-generative", do not generate a new TVar
    // here instead use the old one.
    static private TVar[] NONGEN;

    public final void freshUnify(TVar that) {
        assert VARS.isEmpty();
        assert NONGEN==null;
        // CNC: NONGEN needs lexical scoping to make sense
        _freshUnify(that);

        VARS.clear();
    }

    // After fresh unify 'this' is ALWAYS unchanged
    final void _freshUnify(TVar that) {
        assert _uf==null && that._uf==null;

        // Check for cycles
        TVar prior = vget();
        if( prior!=null )                 // Been there, done that
            //return prior._unify(that,test); // Also, 'prior' needs unification with 'that'
            throw Utils.TODO();

        // Must check this after the cyclic check, in case the 'this' is cyclic
        if( this==that ) return;

        // Famous 'occurs-check': In the non-generative set, so do a hard
        // unify, not a fresh-unify.
        if( nongenIn() )
            //return vput(that,_unify(that,test));
            throw Utils.TODO();

        // LHS leaf, RHS is unchanged but goes in the VARS
        if( this instanceof TVLeaf )
            { vput(that); return; }

        // If RHS is a leaf, union with a deep copy of LHS
        if( that instanceof TVLeaf ) // RHS is a tvar; union with a deep copy of LHS
            { _fresh().union(that); return; }

        // Two unrelated classes are an error
        if( getClass() != that.getClass() )
            throw Utils.TODO("Type error, mismatched classes");

        // Early set, to stop cycles
        vput(that);

        // Do subclass unification of the non-arg parts
        _freshUnifyImpl(that);

        // Generic field by field fresh unify.  Subclasses generally override to do
        // specials, then call super to get the fields done.  After fresh unify
        // 'this' is ALWAYS unchanged
        assert _uf==null && that._uf==null;
        assert _args.length == that._args.length;
        for( int i=0; i<_args.length; i++ ) {
            TVar lhs = this.arg(i);
            TVar rhs = that.arg(i);
            // Missing arg on the left?  Missing on the right is OK.  Also,
            // function args where the caller passes a value, but its dead in
            // the function is OK.
            // CNC: TODO: This caller should know arg is dead, and not pass it
            if( lhs==null ) {
                assert rhs==null || that instanceof TVTuple;
                // LHS treats null as a leaf; then makes fresh leaf and unify
                // w/RHS - which is a no-op
                continue;
            }
            assert _uf==null && that._uf==null; // Missing a find()?
            lhs._freshUnify(rhs);
            assert this._args[i]==lhs && lhs._uf==null; // LHS did not change, nor unify
            // RHS could have unified & updated, so may not be equal to that._args[i]
        }
    }

    abstract void _freshUnifyImpl( TVar that );

    private void vput(TVar that) {
        VARS.put(this,that);
    }

    TVar vget() {
        assert _uf==null;
        TVar val = VARS.get(this);
        if( val!=null && val._uf!=null )
            VARS.put(this,val=val.find());
        return val;
    }

    private boolean nongenIn() {
        if( NONGEN == null ) return false;
        throw Utils.TODO();
    }

    // Return a fresh copy of 'this'
    public TVar fresh() {
        assert VARS.isEmpty();
        assert NONGEN ==null;
        TVar rez = _fresh();
        VARS.clear();
        return rez;
    }

    // Make a deep fresh copy; can be called in the middle of e.g. _fresh_unify
    final TVar _fresh() {
        assert _uf==null;
        // Check for cycles
        TVar rez = vget();
        if( rez != null ) return rez; // Been there done that

        // Famous 'occurs-check': In the non-generative set, so do a hard
        // unify, not a fresh-unify.
        if( nongenIn() )
            throw Utils.TODO();

        // Shallow clone
        TVar tv = copy();
        vput(tv);

        // Recursive fresh clone args
        for( int i=0; i<tv._args.length; i++ )
            if( _args[i]!=null )
                tv._args[i] = arg(i)._fresh();
        assert tv._uf==null;
        return tv;
    }

    // Shallow clone of fields and args.
    public TVar copy() {
        try {
            assert _uf==null;
            TVar tv = (TVar)clone();
            tv._uid = UID++;
            tv._args = _args.clone(); // Shallow clone
            return tv;
        } catch(CloneNotSupportedException cnse) {throw Utils.TODO();}
    }


    // ------------------------------------------------------------------------
    /** Copy a completed signature, preserving sharing and cycles. The shared
     *  roots and everything reachable from them are non-generic: retain their
     *  identities. One map spans all parts of a signature, including its rows.
     *  Later edits of the original are NOT propagated into the copy. */
    public final TVar fresh(TVar... shared) {
        //IdentityHashMap<TVar,TVar> copies = new IdentityHashMap<>();
        //for( TVar root : shared ) share(root,copies);
        //return fresh(copies);
        throw Utils.TODO();
    }

    private static void share(TVar root, IdentityHashMap<TVar,TVar> copies) {
        root = root.find();
        if( copies.put(root,root)!=null ) return;
        for( TVar arg : root._args ) if( arg!=null ) share(arg,copies);
    }

    private TVar fresh(IdentityHashMap<TVar,TVar> copies) {
        //TVar root = find(), prior = copies.get(root);
        //if( prior!=null ) return prior;
        //TVar copy;
        //try { copy = (TVar)root.clone(); }
        //catch( CloneNotSupportedException e ) { throw new AssertionError(e); }
        //copy._uf = null;
        //copy._rank = 0;
        //copy._args = root._args.clone();
        //// Payloads are replaced, not modified: labels, finite site sets, and
        //// lacks sets can be shared. Enter before recursion, not after children.
        //copies.put(root,copy);
        //for( int i = 0; i<copy._args.length; i++ )
        //    if( copy._args[i]!=null ) copy._args[i] = copy._args[i].fresh(copies);
        //return copy;
        throw Utils.TODO();
    }

    //// Row tails cannot contain a second occurrence of a prefix label.  Record
    //// this on unresolved tails too, so a later binding checks the constraint.
    //final void requireRow(HashSet<String> excluded) {
    //    HashSet<String> lacks = new HashSet<>(excluded);
    //    IdentityHashMap<TVar,Boolean> seen = new IdentityHashMap<>();
    //    TVar v = find();
    //    while( v instanceof TVStruct row ) {
    //        if( seen.put(v,true)!=null ) throw new IllegalArgumentException("Cyclic row rho");
    //        for( String label : row._labels )
    //            if( !lacks.add(label) ) throw new IllegalArgumentException("Duplicate row label: "+label);
    //        v = row.rho();
    //        if( v==null ) return;
    //    }
    //    if( !(v instanceof TVLeaf leaf) )
    //        throw new IllegalArgumentException("Expected a row, found "+v);
    //    lacks.addAll(leaf._lacks);
    //    leaf._lacks = lacks;
    //    leaf._row = true;
    //}

    // ------------------------------------------------------------------------
    // Gather the entire print scope before emitting any of it. Every layer
    // delegates to print(), including rows and effects. Even single-use terms
    // need IDs: fresh variables can have identical-looking bodies. IDs are local to
    // this printer, so unrelated dumps need no global allocator/reset hook.
    public static final class Printer {
        private final IdentityHashMap<TVar,Integer> _ids = new IdentityHashMap<>();
        private final HashSet<TVar> _printed = new HashSet<>();
        private final HashMap<String,String> _labels;
        private final HashMap<Integer,String> _sites;
        private final BitSet _dups = new BitSet();

        public Printer(HashMap<String,String> labels, HashMap<Integer,String> sites, TVar... roots) {
            _labels = labels; _sites = sites;
            for( TVar root : roots ) visit(root);
        }
        String label(String label) { return _labels==null ? label : _labels.getOrDefault(label,label); }
        void sites(TypeSet sites, SB out) { sites.str(out,null,_sites); }
        private void visit( TVar tvar ) {
            if( tvar==null ) return;
            if( _ids.containsKey(tvar) ) { _dups.set(tvar._uid); return; }
            _ids.put(tvar,(int)tvar._uid);
            // Unioned tvars are placeholders only, args are not meaningful.
            if( tvar._uf==null )
                for( TVar arg : tvar._args )
                    visit(arg);
            else
                visit(tvar._uf);
        }

        public final SB print(TVar tvar, SB sb) {
            if( tvar==null ) return sb.p("_");
            assert _ids.containsKey(tvar) : "TVar was not gathered before printing";
            sb.p(tvar._uf!=null ? 'X' : (_dups.get(tvar._uid) ? 'Z' : 'V')).p(tvar._uid);
            if( tvar == tvar._uf )
                return sb.p("CYCLE! ");
            if( !_printed.add(tvar) && tvar._uf==null  ) return sb;
            if( tvar._uf!=null )
                return print(tvar._uf,sb.p(">>"));
            return tvar.print(sb.p('='),this);
        }
    }

    abstract SB print(SB out, Printer printer);

    @Override public final String toString() { return toString(null); }

    /** Optional display names; structural labels and unification are unchanged. */
    public final String toString(HashMap<String,String> labels) { return toString(labels,null); }
    public final String toString(HashMap<String,String> labels, HashMap<Integer,String> sites) {
        SB sb = new SB();
        new Printer(labels,sites,this).print(this,sb);
        return sb.toString();
    }
}
