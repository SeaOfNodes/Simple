package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.*;
import com.seaofnodes.simple.type.TypeSet;
import com.seaofnodes.simple.codegen.PointsTo;

import java.util.Arrays;
import java.util.HashMap;

/**
  A TVMem is an alias, a TVar contents, a exclusion set, and a TVar/TVMem "the
  rest of memory" or `rho`.  `rho` can be empty, e.g. a Store produces only a
  single memory, there is no "rest of memory".

  TODO: This is too weak, and at a later time we'll sharpen this to aliases
  refined by disjoint allocation site sets.

  `rho` allows TVMems to be polymorphic in the excluded memory, or perhaps I
  can think of it as "this function looks at only these aliases, so all other
  aliases are just "pass-throughs".

  It is an error, if the `rho` part unifies with a TVMem that includes any of
  the excluded aliases.  This can be caught early by having unification
  "push downhill" excluded aliases and having TVMem having an excluded list.

  Suppose I start with
  mem0 = { 3#->old, ~[3], vother }

  I strong-update store at alias#3 into this memory: Store( alias0, 3#, val )
  Store memory is:  mem1 = { 3#->val, ~[3], vother }

  If instead, I weak-update the same store:
  Store memory is:  mem1 = { 3#->unify(val,old), ~[3], vother }

  Now support this store feeds into a MemJoin with default memory memD;
  mem2 = { 3#->val, ~[3], unify(memD, vother) }

  Or maybe I have a more complex memory:
  { V4={4#-> X } | {V3{3#->old} | Vrho } }   BEFORE STORE
  { V5={3#->val} | {V4          | Vrho } }   AFTER  STORE

  Example2: Unify { V3={3#->X} | rho0 } and { V4={4#->Y} | rho1 }
  { V3 | { V4 | rho2 } }; rho0.unifies( { V4 | rho2 });  rho1.unifies( { V3 | rho2 } );



*/
public final class TVMem extends TVar {

    // Aliases for each TVPtr
    final AryInt _aliases = new AryInt();

    public TVMem() {super( (TVar) null ); }

    public void unifyPtr( int alias, TVPtr vptr ) {
        assert !loser();
        for( int i=0; i<_aliases._len; i++ ) {
            if( _aliases.at(i)==alias ) {
                // Check no overlap, or one contains the other
                TVPtr ptr = (TVPtr)arg(i);
                throw Utils.TODO();
            }
        }

        int idx = _aliases._len;
        if( idx >= _args.length )
            _args = Arrays.copyOf(_args,_args.length*2);
        _aliases.push(alias);
        _args[idx] = vptr;
    }

    @Override void unifyImpl(TVar other) {
        throw Utils.TODO();
    }

    @Override void _freshUnifyImpl( TVar that ) {
        throw Utils.TODO();
    }

    @Override public TVar copy() {
        // Must copy _idxs as well
        throw Utils.TODO();
    }

    @Override SB print(SB sb, Printer printer) {
        sb.p("{  ");
        for( int i=0; i<_aliases._len; i++ ) {
            sb.p(_aliases.at(i)).p("#");
            printer.print(arg(i),sb).p(", ");
        }
        return sb.unchar(2).p("}");
    }
}
