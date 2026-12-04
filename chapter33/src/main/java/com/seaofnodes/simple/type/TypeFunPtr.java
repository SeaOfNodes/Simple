package com.seaofnodes.simple.type;

import com.seaofnodes.simple.codegen.CodeGen;

import com.seaofnodes.simple.util.*;
import java.util.*;

/**
 * Represents a Pointer to a function.
 * <p></p>
 * Functions have argument types and a return type, making a function
 * signature.  Within a signature there can be many instances of functions, and
 * each function is labeled with a small integer constant.  A TFP can represent
 * a single signature and a set of functions; the set might contain only 1
 * function or the zeroth function (the null ptr).
 * <p></p>
 * Functions with different signatures cannot be mixed, and will result in a
 * bottom function type, which can only be null-checked.
 */
public class TypeFunPtr extends TypeNil {
    // A TypeFunPtr is Signature and a set of functions.
    public Type[] _sig;
    public Type _ret;
    boolean _open;              // Extra args are true:scalar BOT, false:scalar TOP
    // Function identities, including independent local and external unknowns.
    public TypeSet _fidxs;

    private static final Ary<TypeFunPtr> FREE = new Ary<>(TypeFunPtr.class);
    private TypeFunPtr(byte nil) { super(TFUNPTR,nil); }
    private TypeFunPtr init(byte nil, boolean open, Type[] sig, Type ret, TypeSet fidxs ) {
        assert sig != null;
        _nil  = nil;
        _open = open;
        _sig  = sig;
        _ret  = ret;
        assert _fidxs == null;
        _fidxs= fidxs;
        return this;
    }
    static TypeFunPtr malloc( byte nil, boolean open, Type[] sig, Type ret, TypeSet fidxs ) {
        return (FREE.isEmpty() ? new TypeFunPtr(nil) : FREE.pop()).init(nil,open,sig,ret,fidxs);
    }
    @Override TypeFunPtr free(Type t) {
        TypeFunPtr fun = (TypeFunPtr)t;
        assert !fun.isFree() && !fun._terned;
        fun._sig = null;
        fun._ret = null;
        fun._dual = null;
        fun._hash = 0;
        fun._fidxs = null;
        FREE.push(fun);
        return this;
    }
    @Override boolean isFree() { return _sig==null; }

    // All fields directly listed
    public static TypeFunPtr make( byte nil, boolean open, Type[] sig, Type ret, TypeSet fidxs ) {
        TypeFunPtr fun = malloc(nil,open,sig,ret,fidxs);
        TypeFunPtr f2  = fun.intern();
        if( f2==fun ) return fun;
        return VISIT.isEmpty() ? f2.free(fun) : f2.delayFree(fun);
    }
    // Trim trailing args which match the default.
    private static TypeFunPtr makeAdjusted( byte nil, boolean open, Type[] sig, Type ret, TypeSet fidxs ) {
        Type def = open ? TypeScalar.BOT : TypeScalar.TOP;
        int nargs = sig.length;
        while( nargs > 0 && sig[nargs-1] == def )
            nargs--;
        if( nargs != sig.length )
            sig = nargs == 0 ? ARG_EMPTY : Arrays.copyOf(sig,nargs);
        return make(nil,open,sig,ret,fidxs);
    }
    public static TypeFunPtr make( boolean nil, Type[] sig, Type ret ) { return makeAdjusted((byte)(nil ? 3 : 2),true,sig,ret, TypeSet.FULL); }
    public static TypeFunPtr make1( byte nil, boolean open, Type[] sig, Type ret, int fidx ) {
        return makeAdjusted(nil,open,sig,ret,TypeSet.of(fidx));
    }



    @Override TypeFunPtr makeFrom( byte nil ) { return  nil ==_nil ? this : make(  nil,_open,_sig,_ret, _fidxs); }
    public    TypeFunPtr makeFrom( Type ret ) { return  ret ==_ret ? this : make( _nil,_open,_sig, ret, _fidxs); }
    public    TypeFunPtr makeFrom( int fidx ) { return make1(_nil,_open,_sig,_ret,fidx); }
    public    TypeFunPtr makeFrom( TypeSet fidxs ) { return fidxs==_fidxs ? this : make(_nil,_open,_sig,_ret,fidxs); }
    public TypeFunPtr restrictFIDXs(TypeSet fidxs) {
        TypeSet ids = _fidxs.join(fidxs,CodeGen.fidxMask());
        return ids==_fidxs ? this : make(_nil,_open,_sig,_ret,ids);
    }
    public    TypeFunPtr makeFrom( Type arg, int idx ) {
        // Alter named arg
        Type[] sig = _sig.clone();
        sig[idx] = arg;
        return make(_nil,_open,sig,_ret,_fidxs);
    }
    @Override public Type nonZero() { return makeFrom((byte)(_nil <= 1 ? 1 : 2)); }

    public static final Type[] TEMPTY = new Type[0];
    static final Type[] TINT    = new Type[]{TypeInteger.BOT};
    static final Type[] TINTMEM = new Type[]{TypeInteger.BOT,TypeFloat.F32};
    static final Type[] TINTINT = new Type[]{TypeInteger.BOT,TypeInteger.BOT};
    public static TypeFunPtr BOT   = make((byte)3,true,TEMPTY,Type.BOTTOM, TypeSet.FULL);
    public static TypeFunPtr TEST  = make((byte)2,true,TINTMEM,TypeInteger.BOT, TypeSet.SET1);
    public static TypeFunPtr TEST0 = make((byte)3,true,TINTMEM,TypeInteger.BOT, TypeSet.SET3);
    public static TypeFunPtr MAIN  = make((byte)3,true,TINT   ,Type.BOTTOM, TypeSet.FULL); // Main can return anything
    public static TypeFunPtr CALLOC= make((byte)3,true,TINTINT,TypeMemPtr .BOT, TypeSet.FULL);
    public static void gather(ArrayList<Type> ts) {
        ts.add(TEST);
        ts.add(TEST0);
        ts.add(BOT);
        ts.add(MAIN);
        ts.add(CALLOC);
        ts.add(make((byte)2,false,TINT,TypeInteger.I32, TypeSet.SET1));
        ts.add(make((byte)2,true ,TINT,TypeInteger.BOT, TypeSet.SET3));
        ts.add(make1((byte)2,true,
                     new Type[]{TypeInteger.BOT},
                     TypeInteger.BOT, 65));
        ts.add(make1((byte)2,true,
                     new Type[]{TypeInteger.BOT, TypeScalar.BOT},
                     TypeInteger.BOT, 65));
        // Explicit trailing defaults must agree with the implicit argument tail.
        for( boolean open : new boolean[]{false,true} ) {
            Type def = open ? TypeScalar.BOT : TypeScalar.TOP;
            ts.add(make1((byte)2,open,TINT,TypeInteger.I32,1));
            ts.add(make1((byte)2,open,new Type[]{TypeInteger.BOT,def,def},TypeInteger.I32,1));
            ts.add(make1((byte)2,open,new Type[]{def,def},TypeInteger.I32,1));
            ts.add(make1((byte)2,open,new Type[]{def,TypeInteger.BOT},TypeInteger.I32,1));
        }
    }

    private static final Type[] ARG_EMPTY = new Type[0];
    @Override
    Type xmeet(Type t) {
        TypeFunPtr that = (TypeFunPtr) t;
        boolean open = _open | that._open;
        Type def0 = this._open ? TypeScalar.BOT : TypeScalar.TOP;
        Type def1 = that._open ? TypeScalar.BOT : TypeScalar.TOP;
        Type def  =       open ? TypeScalar.BOT : TypeScalar.TOP;

        int nargs = Math.max(_sig.length,that._sig.length);
        Type[] args = new Type[nargs];

        for( int i=0; i<nargs; i++ ) {
            Type t0 = i < this._sig.length ? this._sig[i] : def0;
            Type t1 = i < that._sig.length ? that._sig[i] : def1;
            args[i] = t0.meet(t1);
        }

        while( nargs>0 && args[nargs-1] == def )
            nargs--;

        if( nargs != args.length )
            args = nargs == 0 ? ARG_EMPTY : Arrays.copyOf(args,nargs);

        return make(xmeet0(that), open, args, _ret.meet(that._ret), _fidxs.meet(that._fidxs,CodeGen.fidxMask()));
    }

    static Type[] xmeet( Type[] ts0, Type[] ts1) {
        if( ts0==ts1 ) return ts0;
        assert ts0.length==ts1.length;
        Type[] ts = new Type[ts0.length];
        for( int i=0; i<ts0.length; i++ )
            ts[i] = ts0[i].meet(ts1[i]);
        return ts;
    }

    @Override TypeFunPtr xdual() { return malloc(dual0(), !_open, xdual(_sig), _ret.dual(), _fidxs.dual()); }
    static Type[] xdual(Type[] ts) {
        Type[] dual = new Type[ts.length];
        for( int i=0; i<ts.length; i++ )
            dual[i] = ts[i].dual();
        return dual;
    }

    @Override TypeFunPtr rdual() {
        if( _dual!=null ) return dual();
        assert !_terned;
        Type[] sigs = new Type[_sig.length];
        TypeFunPtr d = malloc(dual0(),!_open,sigs,null, _fidxs.dual());
        (_dual = d)._dual = this; // Cross link duals
        // Return rdual
        d._ret = _ret._terned ? _ret.dual() : _ret.rdual();
        // Signature rdual
        for( int i=0; i<_sig.length; i++ )
            sigs[i] = _sig[i]._terned ? _sig[i].dual() : _sig[i].rdual();
        return d;
    }

    // RHS is NIL; deep-dual when crossing the centerline
    @Override public Type meet0() {
        if( _nil==3 ) return this;
        if( _nil==2 ) return make((byte)3,_open,_sig,_ret,_fidxs);

        return make((byte)3,_open,_sig,_ret,_fidxs);
    }

    @Override public boolean isHigh() { return _nil <= 1 || (_nil==2 && _fidxs== TypeSet.EMPTY); }

    @Override public boolean _isConstant() { return (_nil==2 && _fidxs.isConstant()) || (_nil==3 && _fidxs== TypeSet.EMPTY); }

    @Override boolean _isFinal() { return true; }
    @Override TypeFunPtr _makeStorage() { return this; }

    @Override TypeFunPtr _close( String name, HashMap<String, Type> TYPES ) {
        Type[] sig = new Type[_sig.length];
        TypeFunPtr fun = malloc(_nil,true,sig,null,_fidxs);
        // Now start the recursion
        fun._ret = _ret._close(name, TYPES );
        for( int i=0; i<sig.length; i++ )
            sig[i] = _sig[i]._close(name, TYPES );
        return fun;
    }

    // Replace recursively all TypeBuilders with cyclic TypeStructs
    @Override Type _upgradeType(HashMap<String,Type> TYPES) {
        Type[] sig = new Type[_sig.length];
        TypeFunPtr fun = malloc(_nil,_open,sig,null,_fidxs);
        // Now start the recursion
        fun._ret = _ret._upgradeType(TYPES);
        for( int i=0; i<sig.length; i++ )
            sig[i] = _sig[i]._upgradeType(TYPES);
        return fun;
    }

    @Override public int log_size() { return 2; } // (1<<2)==4-byte pointers

    public Type arg(int i) { return _sig[i]; }
    public TypeSet fidxs() { return _fidxs; }
    public Type ret() { return _ret; }
    public int nargs() { return _sig.length; }
    public int fidx() { return _fidxs.onlyBit(); }
    public int nfcns() {
        if( !_fidxs.isFinite() ) return Integer.MAX_VALUE; // Infinite choices
        return _fidxs.bitCount();
    }


    // Used to walk over type structures
    @Override public int nkids() { return _sig.length+1; }
    @Override public Type at( int idx ) {
        return idx == _sig.length ? _ret : _sig[idx];
    }
    @Override public void set( int idx, Type t ) {
        if( idx == _sig.length ) _ret = t;
        else _sig[idx] = t;
    }

    // Reserve tags for null/not and open/close, one fidx/bitset, 0-6 args
    // Tags 0-5 - not,close,1 fidx, 0-5 args (+fidx)
    // Tag 6 - not ,close+fidxs+nargs
    // Tag 7 - null,close+fidxs+nargs
    @Override int TAGOFF() { return 8; }
    @Override public void packed( BAOS baos, HashMap<String,Integer> strs ) {
        assert _open;           // Open: Passing extra args is fine, and extras ignored.
        if( _nil==2 && nargs()<6 && nfcns() == 1 && fidx()<=65535 ) {
            baos.write(TAGOFFS[_type] + nargs());
            baos.packed2(fidx());
        } else {
            baos.write(TAGOFFS[_type] + 6 + (_nil==2 ? 0 : 1));
            baos.packed1(nargs());
            _fidxs.packed(baos);
        }
    }
    static TypeFunPtr packed( int tag, BAOS bais ) {
        if( tag < 6 ) {
            int fidx = bais.packed2();
            return malloc((byte)2,true,new Type[tag],null, TypeSet.of(fidx));
        }
        byte nil = (byte)(tag==6 ? 2 : 3);
        int nargs = bais.packed1();
        TypeSet fidxs = TypeSet.unpack(bais);
        return malloc(nil,true,new Type[nargs],null,fidxs);
    }

    @Override
    int hash() {
        long hash = _ret.hashCode() ^ _fidxs.hashCode() ^ super.hash();
        for( Type arg : _sig )
            hash = hash*19 ^ arg.hashCode();
        return Utils.fold(hash);
    }

    @Override
    boolean eq(Type t) {
        // Recursive; so use cyclic equals
        if( !VISIT.isEmpty() ) {
            assert TypeStruct.CEQUALS.isEmpty();
            boolean rez = cycle_eq(t);
            TypeStruct.CEQUALS.clear();
            return rez;
        }
        TypeFunPtr fun = (TypeFunPtr)t; // Invariant
        if( !super.eq(fun) || _open != fun._open || _fidxs != fun._fidxs || _sig.length != fun._sig.length ) return false;
        if( _sig == fun._sig && _ret == fun._ret ) return true;

        if( !_ret.eq(fun._ret) ) return false;
        for( int i = 0; i < _sig.length; i++ )
            if( !_sig[i].eq(fun._sig[i]) )
                return false;
        return true;
    }
    @Override boolean cycle_eq(Type t) {
        if( t._type != TFUNPTR ) return false;
        TypeFunPtr fun = (TypeFunPtr)t; // Invariant
        if( !super.eq(fun) || _open != fun._open || _fidxs != fun._fidxs || _sig.length != fun._sig.length ) return false;
        if( _sig == fun._sig && _ret == fun._ret ) return true;

        // Check to see if we've ever compared this pair of types before;
        // if so, then assume the cycle is equal here.
        int pid = pid(fun);
        if( TypeStruct.CEQUALS.find(pid)!= -1 ) return true;
        TypeStruct.CEQUALS.push(pid);
        if( !_ret.cycle_eq(fun._ret) ) return false;
        for( int i = 0; i < _sig.length; i++ )
            if( !_sig[i].cycle_eq(fun._sig[i]) )
                return false;
        return true;
    }

    @Override public String str() {
        if( this==BOT ) return "FunBot";
        if( this==BOT.dual() ) return "FunTop";
        return "{"+printFIDX()+"}";
    }

    @Override
    SB _print(SB sb, BitSet visit, boolean html ) {
        if( this==BOT ) return sb.p("FunBot");
        if( this==BOT.dual() ) return sb.p("FunTop");
        sb.p(x()).p("{ ");
        if( _sig!=null )
            for( Type t : _sig )
                sb.p(t==null ? "---" : t.str()).p(" "); // Short form in signature
        if( !_open ) sb.p("^ ");
        _ret.print(sb.p(html ? "&rarr; " : "-> "),visit,html).p(" #");
        // Print fidxs
        return sb.p(printFIDX()).p("}").p(q());
    }
    String printFIDX() {
        String tilde = isHigh() ? "~" : "";
        String fidx = _fidxs.str(CodeGen.fidxMask());
        return tilde+fidx;
    }

    // Usage: for( long fidxs=fidxs(); fidxs!=0; fidxs=nextFIDX(fidxs) ) { int fidx = Long.numberOfTrailingZeros(fidxs); ... }
    //public static long nextFIDX(long fidxs) { return fidxs & (fidxs-1); }

}
