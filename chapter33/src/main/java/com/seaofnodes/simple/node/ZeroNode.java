package com.seaofnodes.simple.node;

import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.util.WorkList;

// Implicit zero for a missing conditional arm. Its family may be unknown
// until imported declarations are available. Folds before serialization.
public class ZeroNode extends Node {
    public ZeroNode(Node value) { super(null,value); }
    public static Node make(Node value) {
        Type t=value._type;
        return unknown(t) && !t.isHigh() ? new ZeroNode(value).peephole() : CodeGen.CODE.con(t.makeZero());
    }
    private static boolean unknown(Type t) {
        return t==Type.TOP || t==Type.BOTTOM || t==TypeScalar.TOP || t==TypeScalar.BOT;
    }
    @Override public String label() { return "Zero"; }
    // The input supplies a type, not a runtime value or scheduling constraint.
    @Override public boolean isConst() { return true; }
    @Override public Type compute() {
        return zero(in(1));
    }
    private Type zero(Node value) {
        Type t = addDepForwards(value)._type;
        // A dead arm can have TOP flow while its declared result family is
        // known. The false arm still needs a real zero of that family.
        if( unknown(t) ) {
            if( value instanceof BoolNode || value instanceof NotNode ) t=TypeInteger.BOOL;
            else if( value instanceof ConvertNode convert && !unknown(convert.dst()) ) t=convert.dst();
            else if( value instanceof TypeNode typed && !unknown(typed._con) ) t=typed._con;
            else if( value instanceof PhiNode ) {
                // A short-circuit RHS may be unreachable on the first loop
                // iteration. Its Phis still describe the zero's type family;
                // waiting for that RHS to execute can stall SCCP's backedge.
                WorkList<Node> work=new WorkList<>();
                work.push(value);
                Type result=Type.TOP;
                Node n;
                while( (n=work.popOnce())!=null ) {
                    addDepForwards(n);
                    if( n instanceof PhiNode ) {
                        for( int i=1; i<n.nIns(); i++ ) work.push(n.in(i));
                    } else result=result.meet(zero(n));
                }
                return result;
            }
            else if( value instanceof ProjNode proj && proj._idx==2 && proj.in(0) instanceof CallEndNode end ) {
                Node fptr=addDepForwards(end.call().fptr());
                Type sig=fptr instanceof TypeNode typed ? typed._con : fptr._type;
                if( sig instanceof TypeFunPtr fp ) t=fp.ret();
            }
        }
        if( t==Type.TOP || t==TypeScalar.TOP ) return Type.TOP;
        if( t==Type.BOTTOM || t==TypeScalar.BOT ) return TypeScalar.BOT;
        return t.makeZero();
    }
    @Override public Node idealize() {
        return _type.isConstant() ? CodeGen.CODE.con(_type) : null;
    }
}
