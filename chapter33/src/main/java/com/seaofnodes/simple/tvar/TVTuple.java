package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;

// Ordered tuple
public final class TVTuple extends TVar {
    public TVTuple(TVar... ts) { super(ts); }
    public TVTuple(int len) { super(new TVar[len]); }
    public TVar mem () { return arg(1); }
    public TVar expr() { return arg(2); }

    @Override void unifyImpl(TVar other) { unifyArgs(other); }

    @Override void _freshUnifyImpl( TVar that ) { }

    @Override SB print(SB sb, Printer printer) {
        sb.p("[ ");
        for( int i = 0; i<_args.length; i++ )
            printer.print(_args[i],sb).p(", ");
        return sb.unchar(2).p("]");
    }
}
