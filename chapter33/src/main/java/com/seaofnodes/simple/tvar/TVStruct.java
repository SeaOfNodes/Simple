package com.seaofnodes.simple.tvar;

import com.seaofnodes.simple.util.SB;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.TreeMap;

/** A row of labeled terms and an optional remainder variable.  Labels are
 *  immutable, interned names. The core treats labels as opaque; allocation
 *  signatures use field aliases inside a separate row for each owner pointer.
 *  Unlike AA, closed rows unify exactly; they do not
 *  intersect their fields. */
public final class TVStruct extends TVar {
    // Reserved structural edge; '<' and '>' cannot occur in a source field name.
    public static final String RHO = "<rho>";
    String[] _labels;             // Sorted, immutable; values precede the rho.

    public TVStruct(String[] labels, TVar[] values) { this(labels,values,null); }
    public TVStruct(String[] labels, TVar[] values, TVar rho) {
        if( labels.length!=values.length ) throw new IllegalArgumentException("Row arity mismatch");
        TreeMap<String,TVar> fields = new TreeMap<>();
        for( int i = 0; i<labels.length; i++ ) {
            String label = labels[i].intern();
            if( label==RHO ) throw new IllegalArgumentException("Reserved row label: "+RHO);
            if( fields.put(label,values[i])!=null )
                throw new IllegalArgumentException("Duplicate row label: "+label);
        }
        set(fields,rho);
        requireRow(new HashSet<>());
    }

    private TVStruct(Map<String,TVar> fields, TVar rho) {
        this(fields.keySet().toArray(String[]::new),fields.values().toArray(TVar[]::new),rho);
    }

    private void set(Map<String,TVar> fields, TVar rho) {
        _labels = fields.keySet().toArray(String[]::new);
        _args = new TVar[_labels.length+1];
        for( int i = 0; i<_labels.length; i++ ) _args[i] = fields.get(_labels[i]);
        _args[_labels.length] = rho;
    }

    /** The immediate remainder, which may have been bound to another row. */
    public TVar rho() {
        TVStruct root = (TVStruct)find();
        return root.arg(root._labels.length);
    }
    public TVar field(String label) {
        TVar value = ((TVStruct)find()).row().fields().get(label);
        return value==null ? null : value.find();
    }
    public boolean isOpen() { return ((TVStruct)find()).row().rho()!=null; }

    record Row(TreeMap<String,TVar> fields, TVar rho) { }

    // Flatten only the rho spine, not field contents (which can be cyclic).
    Row row() {
        TreeMap<String,TVar> fields = new TreeMap<>();
        IdentityHashMap<TVar,Boolean> seen = new IdentityHashMap<>();
        TVar v = find();
        while( v instanceof TVStruct row ) {
            if( seen.put(v,true)!=null ) throw new IllegalArgumentException("Cyclic row rho");
            for( int i = 0; i<row._labels.length; i++ )
                if( fields.put(row._labels[i],row.arg(i))!=null )
                    throw new IllegalArgumentException("Duplicate row label: "+row._labels[i]);
            v = row.rho();
        }
        assert v==null || v instanceof TVLeaf;
        return new Row(fields,v);
    }

    @Override void unifyImpl(TVar other) {
        Row lhs = row(), rhs = ((TVStruct)other).row();
        TreeMap<String,TVar> leftOnly = new TreeMap<>(lhs.fields());
        TreeMap<String,TVar> rightOnly = new TreeMap<>(rhs.fields());
        leftOnly.keySet().removeAll(rhs.fields().keySet());
        rightOnly.keySet().removeAll(lhs.fields().keySet());
        if( lhs.rho()==null && !rightOnly.isEmpty() )
            throw new IllegalArgumentException("Missing row fields: "+rightOnly.keySet());
        if( rhs.rho()==null && !leftOnly.isEmpty() )
            throw new IllegalArgumentException("Missing row fields: "+leftOnly.keySet());
        if( lhs.rho()==rhs.rho() && (!leftOnly.isEmpty() || !rightOnly.isEmpty()) )
            throw new IllegalArgumentException("Incompatible fields with a shared row rho");

        TVar rho = (lhs.rho()==null || rhs.rho()==null) ? null :
            lhs.rho()==rhs.rho() ? lhs.rho() : new TVLeaf();
        TreeMap<String,TVar> fields = new TreeMap<>(rhs.fields());
        fields.putAll(lhs.fields());
        TVStruct root = (TVStruct)union(other);
        root.set(fields,rho);
        root.requireRow(new HashSet<>());

        // Each old rho receives the other side's extra fields, plus the same
        // new remainder. This keeps correlations with other rows/signatures.
        if( lhs.rho()!=null && lhs.rho()!=rho ) lhs.rho().unify(extension(rightOnly,rho));
        if( rhs.rho()!=null && rhs.rho()!=rho ) rhs.rho().unify(extension(leftOnly,rho));
        for( var entry : lhs.fields().entrySet() ) {
            TVar right = rhs.fields().get(entry.getKey());
            if( right!=null ) entry.getValue().unify(right);
        }
    }

    private static TVar extension(Map<String,TVar> fields, TVar rho) {
        return fields.isEmpty() && rho!=null ? rho : new TVStruct(fields,rho);
    }

    @Override void print(SB out, Printer printer) {
        out.p('{');
        for( int i = 0; i<_labels.length; i++ ) {
            if( i!=0 ) out.p(", ");
            out.p('[').p(printer.label(_labels[i])).p(" -> "); printer.print(arg(i),out); out.p(']');
        }
        TVar rho = rho();
        if( rho!=null ) {
            out.p(" | ");
            // An anonymous open tail needs only the bar. Keep names where
            // sharing relates this remainder to another row in the signature.
            if( !(rho instanceof TVLeaf) || printer.shared(rho) ) printer.print(rho,out);
        }
        out.p('}');
    }
}
