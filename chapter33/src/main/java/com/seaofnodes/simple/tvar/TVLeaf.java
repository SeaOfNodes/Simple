package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;
import java.util.HashSet;

/** An unconstrained variable, or a row variable with excluded labels. */
public final class TVLeaf extends TVar {
    //boolean _row;

    //// `rho` contains all other fields, except these.
    //HashSet<String> _lacks = new HashSet<>(); // Shared by fresh; replace, never mutate.

    public TVLeaf() { }

    //void bind(TVar other) {
    //    if( other instanceof TVLeaf leaf ) {
    //        //boolean row = _row || leaf._row;
    //        TVLeaf root = (TVLeaf)union(other);
    //        //root._row = row;
    //        // union sets as needed; original sets are untouched
    //        //if( !_lacks.equals(leaf._lacks) ) {
    //        //    HashSet<String> lacks = new HashSet<>(_lacks);
    //        //    lacks.addAll(leaf._lacks);
    //        //    root._lacks = lacks;
    //        //}
    //    } else {
    //        //if( _row ) {
    //        //    if( other instanceof TVStruct row && row.row().rho()==this )
    //        //        throw new IllegalArgumentException("Cyclic row rho");
    //        //    other.requireRow(_lacks);
    //        //}
    //        forward(other);
    //    }
    //}


    @Override void unifyImpl(TVar other) {
        assert !(other instanceof TVLeaf);
        other.union(this);
    }
    @Override void _freshUnifyImpl( TVar that ) { }

    @Override SB print(SB sb, Printer printer) {
        return sb.unchar(1);    // Remove trailing "="
    }
}
