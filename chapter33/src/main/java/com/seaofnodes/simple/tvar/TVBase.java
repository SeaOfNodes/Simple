package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.type.TypeSet;
import com.seaofnodes.simple.util.SB;

/** Finite allocation-sites; unify unions the sets.  IDs can be NewNode IDs;
 *  with no dependency on Nodes or CodeGen.  Equal site sets do not imply equal
 *  objects or overlapping lifetimes.
 */
public final class TVBase extends TVar {
    private TypeSet _sites;

    public TVBase(int... sites) { this(TypeSet.of(sites)); }
    public TVBase(TypeSet sites) {
        if( !sites.isFinite() ) throw new IllegalArgumentException("Allocation sites must be finite");
        _sites = sites;
    }

    public TypeSet sites() { return ((TVBase)find())._sites; }

    @Override void unifyImpl(TVar other) {
        TypeSet sites = _sites.meet(((TVBase)other)._sites);
        ((TVBase)union(other))._sites = sites;
    }

    @Override void print(SB out, Printer printer) {
        printer.sites(_sites,out.p("sites"));
    }
}
