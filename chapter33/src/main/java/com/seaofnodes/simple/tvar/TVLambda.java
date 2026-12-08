package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;

/** A structural input/output signature. Both may be rows of points-to facts;
 *  this core assigns no runtime calling convention or allocation semantics. */
public final class TVLambda extends TVar {
    public TVLambda(TVar input, TVar result) {
        super(input,result);
    }
    public TVar input () { return arg(0); }
    public TVar result() { return arg(1); }

    @Override void unifyImpl(TVar other) { unifyArgs(other); }
    @Override void print(SB out, Printer printer) {
        out.p('{'); printer.print(input(),out);
        out.p(" -> "); printer.print(result(),out); out.p('}');
    }
}
