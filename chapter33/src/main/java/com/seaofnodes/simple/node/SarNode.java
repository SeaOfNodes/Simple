package com.seaofnodes.simple.node;

import com.seaofnodes.simple.parser.Lexer;
import com.seaofnodes.simple.parser.Parser;
import com.seaofnodes.simple.type.Type;
import com.seaofnodes.simple.type.TypeInteger;

public class SarNode extends ArithNode {
    public SarNode(Lexer loc, Node lhs, Node rhs) { super(loc, lhs, rhs, (byte)1); }
    @Override public Tag serialTag() { return Tag.Sar; }

    @Override public String op() { return ">>"; }
    @Override long doOp( long x, long y ) { return x >> y; }
    @Override TypeInteger doOp( TypeInteger x, TypeInteger y ) {
        if( y.isConstant() ) {
            int log = (int)y.value();
            return TypeInteger.make(-1L<<(63-log),(1L<<(63-log))-1);
        }
        return TypeInteger.BOT;
    }

    @Override
    public Node idealize() {
        Node lhs = in(1);
        Node rhs = in(2);

        Type t2 = rhs._type;

        if( t2 instanceof TypeInteger i && i.isConstant() && forceInt(lhs) && lhs._type instanceof TypeInteger ) {
            int shift = (int)(i.value()&63);
            if( shift==0 ) return lhs;
            // A value already in the signed range needs no further extension.
            if( lhs instanceof ShlNode && addDep(lhs.in(2))._type instanceof TypeInteger j &&
                j.isConstant() && (j.value()&63)==shift ) {
                Node value = addDep(lhs.in(1));
                if( value._type instanceof TypeInteger && value._type==_type )
                    return value;
            }
        }

        // TODO: x >> 3 >> (y ? 1 : 2) ==> x >> (y ? 4 : 5)

        return super.idealize();
    }
    @Override Node copy(Node lhs, Node rhs) { return new SarNode(_loc,lhs,rhs); }
}
