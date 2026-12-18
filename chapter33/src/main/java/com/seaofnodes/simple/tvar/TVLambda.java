package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;

/** A structural input/output signature. Both may be rows of points-to facts;
 *  this core assigns no runtime calling convention or allocation semantics. */
public final class TVLambda extends TVar {
    public TVLambda(TVTuple input, TVTuple result) {
        super(input,result);
    }
    public TVLambda(int len, TVTuple result) {
        super(new TVTuple(len),result);
    }
    public TVTuple input () { return (TVTuple)arg(0); }
    public TVTuple result() { return (TVTuple)arg(1); }

    @Override void unifyImpl(TVar other) { unifyArgs(other); }
    @Override void _freshUnifyImpl( TVar that ) { }
    @Override SB print(SB sb, Printer printer) {
        sb.p('{');
        printer.print(input(),sb).p(" -> ");
        return printer.print(result(),sb).p('}');
    }
}
