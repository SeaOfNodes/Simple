package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.type.TypeSet;

/** A pointer with allocation-site provenance and a structural target.
 *  Equal site sets do not imply equal variables. FULL denotes unknown sites;
 *  empty sets on symbolic formals acquire sites when instantiated. */
public final class TVPtr extends TVar {
    private TypeSet _sites;
    public TVPtr(TVar target) { this(TypeSet.EMPTY,target); }
    public TVPtr(TypeSet sites, TVar target) { super(target); _sites = sites; }
    public TVar target() { return arg(0); }
    public TypeSet sites() { return ((TVPtr)find())._sites; }

    @Override void unifyImpl(TVar other) {
        TVPtr ptr = (TVPtr)other;
        TVar left = target(), right = ptr.target();
        TypeSet sites = _sites.meet(ptr._sites);
        // Publish the payload before recursing: a field can point back here.
        ((TVPtr)union(other))._sites = sites;
        left.unify(right);
    }
    @Override void print(SB out, Printer printer) {
        // An unconstrained symbolic pointer, not a proven empty points-to set.
        // Keep shared rows/tails visible so their relationships survive printing.
        boolean anonymous = target() instanceof TVStruct row &&
            row._labels.length==0 && row.rho() instanceof TVLeaf &&
            !printer.shared(row) && !printer.shared(row.rho());
        if( _sites==TypeSet.EMPTY && anonymous ) {
            out.p('_');
            return;
        }
        out.p("ptr("); printer.sites(_sites,out);
        if( !anonymous ) { out.p(", "); printer.print(arg(0),out); }
        out.p(')');
    }
}
