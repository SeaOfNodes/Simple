package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.type.TypeSet;
import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.util.Utils;

/** A pointer from an allocation-site (a NewNode) to a target.
 */
public final class TVPtr extends TVar {
    private TypeSet _sites;
    public TVPtr(TVar target, TypeSet sites) { super(target); _sites = sites; }
    public TVPtr(TVar target) { this(target,TypeSet.EMPTY); }
    public TVPtr() { this(new TVLeaf()); }
    public TVar target() { return arg(0); }
    public TypeSet sites() { return ((TVPtr)find())._sites; }

    @Override void unifyImpl(TVar other) {
        TVPtr ptr = (TVPtr)other; // Invariant, same class
        _sites = _sites.meet(ptr._sites);
        unifyArgs(ptr);
    }
    @Override void _freshUnifyImpl( TVar that ) {
        throw Utils.TODO();
    }

    // *[sites] => Vx
    @Override SB print(SB sb, Printer printer) {
        sb.p("*(");
        printer.sites(_sites,sb);
        sb.p(" => ");
        return printer.print(target(),sb).p(')');
    }
}
