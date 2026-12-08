package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;

/** A pointer to an allocation variable or a structural description. */
public final class TVPtr extends TVar {
    public TVPtr(TVar target) { super(target); }
    public TVar target() { return arg(0); }

    @Override void unifyImpl(TVar other) { unifyArgs(other); }
    @Override void print(SB out, Printer printer) {
        out.p("ptr("); printer.print(arg(0),out); out.p(')');
    }
}
