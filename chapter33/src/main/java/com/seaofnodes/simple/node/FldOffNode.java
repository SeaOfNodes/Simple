package com.seaofnodes.simple.node;

import com.seaofnodes.simple.parser.Lexer;
import com.seaofnodes.print.ExprPrinter;

import com.seaofnodes.simple.parser.Parser;
import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.util.Utils;
import java.util.HashMap;

/**
 * A field offset.  This becomes a constant *after* other optimizations which
 * determine field sizes - some fields might be dead, or hold only zeros or
 * small values. The base is data in slot 1; slot 0 is reserved for control.
 */

public class FldOffNode extends TypeNode {
    public final String _fname; // Field name
    public final Lexer _loc;   //
    public FldOffNode( Node base, String fname, Lexer loc ) { super(TypeInteger.BOT,null,base); _fname = fname; _loc = loc; }
    @Override public Tag serialTag() { throw Utils.TODO("should not reach here"); }

    @Override public String label() {
        return _fname == " len" ? "sizeof()" : "#"+_fname;
    }

    @Override protected ExprPrinter<Node> _print1(ExprPrinter<Node> p) {
        return p.p(label());
    }

    @Override public Type compute() {
        return TypeInteger.BOT;
    }

    @Override public Node idealize() {
        // When base() gets typed, this xforms into a ConFldOffNode
        if( in(1)._type instanceof TypeMemPtr tmp )
            return new ConFldOffNode(tmp._obj,_fname);
        return null;
    }

    @Override public boolean eq(Node n) {
        FldOffNode off = (FldOffNode)n; // Invariant
        return _fname.equals(off._fname) && super.eq(n);
    }
    @Override int hash() { return super.hash() * _fname.hashCode(); }

    @Override public Parser.ParseException err() {
        if( in(1)._type instanceof TypeMemPtr tmp && tmp._obj._fref )
            return Parser.error("Unknown struct type '"+tmp._obj._name+"'",_loc);
        return null;
    }
}
