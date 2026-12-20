package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.util.Utils;

/** On execution of the enclosing effect, replace one owner's field reference.
 *  The old and new objects remain distinct terms. This is not a drop/free proof.
 *  Control and call-site nesting belong to the enclosing effect row. */
public final class TVReplace extends TVar {
    public final String _field;

    public TVReplace(String field, TVPtr owner, TVPtr before, TVPtr after) {
        super(owner,before,after);
        _field = field.intern();
    }
    public TVPtr owner () { return (TVPtr)arg(0); }
    public TVPtr before() { return (TVPtr)arg(1); }
    public TVPtr after () { return (TVPtr)arg(2); }

    @Override void unifyImpl(TVar other) {
        if( !_field.equals(((TVReplace)other)._field) )
            throw new IllegalArgumentException("Different replacement fields");
        unifyArgs(other);
    }
    @Override void _freshUnifyImpl(TVar other) {
        throw Utils.TODO();
    }
    @Override SB print(SB out, Printer printer) {
        out.p("replace("); printer.print(owner(),out);
        out.p('.').p(printer.label(_field)).p(", "); printer.print(before(),out);
        out.p(" -> "); printer.print(after(),out); return out.p(')');
    }
}
