package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.util.Utils;

import java.util.Arrays;
import java.util.HashMap;

// A String-indexed collection of args, instead of position indexed.
// The strings are expected to be pretty alias numbers
public final class TVStruct extends TVar {
    public TVStruct(String[] strs, TVar[] tvs) { throw Utils.TODO(); }

    final HashMap<String,Integer> _idxs = new HashMap<>();

    public TVStruct() { super(null,null); }

    public void add( String label, TVar tv ) {
        assert !_idxs.containsKey(label);
        unifyField(label,tv);
    }


    // Unify based on label
    public void unifyField(String label, TVar tv) {
        Integer ii = _idxs.get(label);
        // If missing, extend the mapping
        if( ii==null ) {
            int idx = _idxs.size();
            if( idx >= _args.length )
                _args = Arrays.copyOf(_args,_args.length*2);
            _idxs.put(label,idx);
            assert _args[idx]==null;
            _args[idx] = tv;
        } else {
            unify1Arg(ii,tv,true);
        }
    }


    public TVar field(String label) {
        //TVar value = ((TVStruct)find()).row().fields().get(label);
        //return value==null ? null : value.find();
        throw Utils.TODO();
    }

    @Override void unifyImpl(TVar other) {
        TVStruct ts = (TVStruct)other; // Invariant, same class
        assert _idxs.size() == ts._idxs.size();
        union(ts);
        for( String label : _idxs.keySet() ) {
            int lhsx =    _idxs.get(label);
            int rhsx = ts._idxs.get(label); // Will NPE if labels do not align
            unify1Arg(lhsx,ts.argx(rhsx),false);
        }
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
        for( String label : _idxs.keySet() ) {
            sb.p(label).p(":");
            printer.print(_args[_idxs.get(label)],sb).p(", ");
        }
        return sb.unchar(2).p("}");
    }
}
