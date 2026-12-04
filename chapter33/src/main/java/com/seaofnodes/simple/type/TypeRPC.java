package com.seaofnodes.simple.type;

import com.seaofnodes.simple.util.Ary;
import com.seaofnodes.simple.util.BAOS;
import java.util.*;

/**
 *  Return Program Control or Return PC or RPC
 */
public class TypeRPC extends Type {

    // A set of CallEndNode IDs (or StopNode); commonly just one.
    // TypeSet defaults represent complements/infinite sets.
    public TypeSet _rpcs;

    private static final Ary<TypeRPC> FREE = new Ary<>(TypeRPC.class);
    private TypeRPC init(TypeSet rpcs) { _rpcs = rpcs; return this; }
    private TypeRPC() { super(TRPC); }
    private static TypeRPC malloc(TypeSet rpcs) {
        return (FREE.isEmpty() ? new TypeRPC() : FREE.pop()).init(rpcs);
    }
    private static TypeRPC make(TypeSet rpcs) {
        TypeRPC rpc = malloc(rpcs);
        TypeRPC t2 = rpc.intern();
        return t2==rpc ? rpc : t2.free(rpc);
    }
    @Override TypeRPC free(Type t) {
        TypeRPC rpc = (TypeRPC)t;
        rpc._rpcs = null;
        rpc._dual = null;
        rpc._hash = 0;
        FREE.push(rpc);
        return this;
    }
    @Override boolean isFree() { return _rpcs==null; }

    public static TypeRPC constant(int cend) {
        return make(TypeSet.of(cend));
    }

    public int rpc() {
        return _rpcs.onlyBit();
    }


    public  static final TypeRPC BOT = make(TypeSet.FULL);
    private static final TypeRPC TEST2 = constant(2);
    private static final TypeRPC TEST3 = constant(2);
    public  static final TypeRPC EMPTY = make(TypeSet.EMPTY);

    public static void gather(ArrayList<Type> ts) { ts.add(BOT); ts.add(TEST2); ts.add(TEST3); }

    @Override public TypeRPC makeZero() { return EMPTY; }


    @Override public String str() {
        if( _rpcs == TypeSet.FULL  ) return "$[ALL]";
        if( _rpcs == TypeSet.EMPTY ) return "$[]";
        return "$"+_rpcs.str();
    }

    @Override
    public TypeRPC xmeet(Type other) {
        TypeRPC rpc = (TypeRPC)other;
        return make(_rpcs.meet(rpc._rpcs));
    }

    @Override TypeRPC xdual() { return malloc(_rpcs.dual()); }
    @Override Type rdual() {
        TypeRPC d = xdual();
        (_dual = d)._dual = this;
        return d;
    }

    @Override boolean _isConstant() { return _rpcs.isConstant(); }
    @Override TypeRPC _makeStorage() { return this; }

    // Reserve tags for ALL, singleton, generic
    @Override int TAGOFF() { return 3; }
    @Override public void packed( BAOS baos, HashMap<String,Integer> strs ) {
        if( this==BOT ) {
            baos.write( TAGOFFS[_type] + 0 );
        } else if( _rpcs.isConstant() ) { // Singleton
            baos.write(TAGOFFS[_type] + 1);
            baos.packed2(rpc());
        } else {                // Generic
            assert _rpcs.isFinite(); // Not serializing above-center RPC
            baos.write(TAGOFFS[_type] + 2);
            _rpcs.packed(baos);
        }
    }
    static TypeRPC packed( int tag, BAOS bais ) {
        if( tag==0 ) return BOT;
        if( tag==1 ) return malloc(TypeSet.of(bais.packed2()));
        return malloc(TypeSet.unpack(bais));
    }

    @Override
    int hash() { return _rpcs.hashCode(); }
    @Override
    public boolean eq( Type t ) {
        TypeRPC rpc = (TypeRPC)t; // Contract
        return _rpcs==rpc._rpcs;
    }

}
