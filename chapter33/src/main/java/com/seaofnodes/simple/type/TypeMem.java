package com.seaofnodes.simple.type;

import com.seaofnodes.simple.util.*;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;


/**
 * Represents a slice of memory corresponding to a set of aliases
 */
public class TypeMem extends Type {

    // Which slice of memory?
    //  1 and TOP means no slice.
    //  1 and BOT means all memory.
    //  N means alias slice#N.
    public int _alias;
    public Type _t;       // Memory contents, some scalar type
    public boolean _one;  // Singleton memory, corresponding to TypeMemPtr._one.
    public boolean _clz;  // Class-object singleton memory; true singletons stay constant after construction.
    public boolean _final;// Memory is only set in the constructor

    // Escaped aliases and functions - escaped into this memory.  These are
    // reachable from some chain of indirections from `_t`.  Bit zero is
    // used for mutable/immutable safety.  Sign bit repeats infinitely.
    public TypeSet _escFs;
    public TypeSet _escAs;

    // Class $init aliases; true means definitely set, false means unknown.
    // This is the opposite polarity from escapes: meet intersects these.
    // Use existing alias identities, including their object-file renaming.
    // TOP has FULL (vacuous guarantees), BOT has EMPTY; dual complements.
    // Bulk memory carries all covered flags; a precise slice carries only
    // its own flag.
    public TypeSet _inits;

    static public int CNT;

    private static final Ary<TypeMem> FREE = new Ary<>(TypeMem.class);

    private TypeMem() { super(TMEM); CNT++; }
    private TypeMem init(int alias, Type t, boolean one, boolean clz, boolean xfinal, TypeSet fidxs, TypeSet aliases, TypeSet inits) {
        _alias = alias;
        _t = t;
        _one = one;
        _clz = clz;
        // Alias 1 represents an aggregate, including a private object's fields.
        // Its fields carry finality individually. Canonicalize the unused bit
        // with _one so normalization commutes with dual, including named structs.
        _final = alias==1 ? one : xfinal;

        assert _escFs == null && _escAs == null;
        _escFs = fidxs;
        _escAs = aliases;
        _inits = inits;
        return this;
    }
    @Override TypeMem free(Type t) {
        TypeMem mem = (TypeMem)t;
        mem._alias= -99;
        mem._dual = null;
        mem._hash = 0;
        mem._t = null;
        mem._one = false;
        mem._clz = false;
        mem._final = false;
        mem._escFs = null;
        mem._escAs = null;
        mem._inits = null;
        FREE.push(mem);
        return this;
    }
    @Override boolean isFree() { return _alias == -99; }

    public static TypeMem malloc(int alias, Type t, boolean one, boolean clz, boolean xfinal, TypeSet fidxs, TypeSet aliases) {
        return malloc(alias,t,one,clz,xfinal,fidxs,aliases,t.isHigh() ? TypeSet.FULL : TypeSet.EMPTY);
    }
    private static TypeMem malloc(int alias, Type t, boolean one, boolean clz, boolean xfinal, TypeSet fidxs, TypeSet aliases, TypeSet inits) {
        return (FREE.isEmpty() ? new TypeMem() : FREE.pop()).init(alias,t,one,clz,xfinal,fidxs,aliases,inits);
    }
    public static TypeMem make(int alias, Type t, boolean one, boolean clz, boolean xfinal, TypeSet fidxs, TypeSet aliases) {
        return make(alias,t,one,clz,xfinal,fidxs,aliases,t.isHigh() ? TypeSet.FULL : TypeSet.EMPTY);
    }
    public static TypeMem make(int alias, Type t, boolean one, boolean clz, boolean xfinal, TypeSet fidxs, TypeSet aliases, TypeSet inits) {
        if( fidxs  ==null ) fidxs  = TypeSet.EMPTY;
        if( aliases==null ) aliases= TypeSet.EMPTY;
        TypeMem f = malloc(alias,t,one,clz,xfinal,fidxs,aliases,inits);
        TypeMem f2 = f.intern();
        if( f2==f ) return f;
        return VISIT.isEmpty() ? f2.free(f) : f2.delayFree(f);
    }
    public static TypeMem make(int alias, Type t) { return make(alias,t,false,false,false,null,null); }
    // Make a private memory
    public static TypeMem makePrivate(Type t) { return make(1,t,true,false,false,escapeFIDX(TypeSet.EMPTY,t), escapeAlias(TypeSet.EMPTY,t)); }

    public TypeMem makeFrom(int alias) { return make(alias,_t,_one,_clz,_final,_escFs,_escAs,_inits); }
    public TypeMem withInits(TypeSet inits) {
        return inits==_inits ? this : make(_alias,_t,_one,_clz,_final,_escFs,_escAs,inits);
    }
    public TypeMem initialized(int alias) { return withInits(_inits.with(alias)); }

    // Used by CallEnd to lift the $init flags; these are monotonic one-shot
    // booleans.  A partiular Call might call several functions, with the flag
    // set on some and not others.  The end result is then the merge which can
    // clear a flag; the CallEnd knows, on this specific call path, the flag
    // remains set.
    public TypeMem after(TypeMem before) { return withInits(_inits.meet(before._inits)); }

    // Widen numeric fields at cyclic memory merges just as scalar Phis do.
    public TypeMem widen() {
        if( !_one || !(_t instanceof TypeStruct ts) ) return this;
        TypeStruct wide = ts;
        for( Field fld : ts._fields )
            if( fld._t instanceof TypeInteger ti && !ti.isHigh() && !ti.isConstant() )
                wide = wide.replace(fld.makeFrom(ti.same_but_slightly_wider_than()));
        return wide==ts ? this : make(_alias,wide,_one,_clz,_final,_escFs,_escAs,_inits);
    }
    public TypeMem makeFrom(TypeSet fidxes, TypeSet aliases) {
        return make(_alias,_t,_one,_clz,_final,fidxes,aliases,_inits);
    }
    // Existing escapes plus `t` escapes
    public TypeMem escapes(Type t) {
        return make(_alias,_t,_one,_clz,_final, escapeFIDX(_escFs,t), escapeAlias(_escAs,t),_inits);
    }
    // Existing escapes plus `t` escapes
    public TypeMem escapesFrom(Type t) {
        return make(_alias,_t,_one,_clz,_final, escapeFIDX(_escFs,t), escapeAlias(_escAs,t),_inits);
    }
    // An opaque external object can expose the public interface and whatever
    // private values have already escaped. It cannot invent access to other
    // private definitions here. The caller supplies FULL until local forward
    // types are resolved. Ordinary unknown values still require FULL.
    public TypeMem escapesFrom(Type t, TypeMem defaults) {
        if( opaque(t) )
            return makeFrom(_escFs.meet(defaults._escFs),_escAs.meet(defaults._escAs));
        return escapesFrom(t);
    }
    public static boolean opaque(Type t) {
        TypeStruct ts = t instanceof TypeMemPtr ptr ? ptr._obj : t instanceof TypeStruct obj ? obj : null;
        return ts!=null && ts._open && ts._fref && !ts.isAry();
    }
    public TypeMem escapesAliases(Type t) {
        return make(_alias,_t,_one,_clz,_final, _escFs, escapeAlias(_escAs,t),_inits);
    }

    // A value supplied by the outside world, bounded by its declared family.
    // Foreign identities remain possible even when no local function escapes.
    public Type outside(Type declared) {
        return declared instanceof TypeFunPtr fun ? fun.restrictFIDXs(_escFs) : declared;
    }

    public static final TypeMem TOP = make(1, Type.TOP   ,true ,true, true , TypeSet.EMPTY, TypeSet.EMPTY);
    public static final TypeMem BOT = make(1, Type.BOTTOM,false,false,true , TypeSet.FULL , TypeSet.FULL );
    public static final TypeMem START= make(1,Type.BOTTOM,false,false,false, TypeSet.EMPTY, TypeSet.EMPTY);
    public static final TypeMem SELF_MEM = make(1, TypeStruct.BOT);

    public static void gather(ArrayList<Type> ts) {
        ts.add(make(2,Type.NIL));
        ts.add(make(2,TypeInteger.ZERO));
        ts.add(BOT);
        ts.add(SELF_MEM);
        ts.add(START);
        ts.add(make(2,TypeInteger.ZERO,true,false,true,TypeSet.EMPTY,TypeSet.of(2)));
        ts.add(make(2,TypeInteger.BOT,false,false,false,TypeSet.EMPTY,TypeSet.FULL));
        ts.add(START.initialized(2));
        ts.add(START.initialized(3));
        ts.add(START.initialized(2).initialized(3));
    }

    @Override
    TypeMem xmeet(Type t) {
        TypeMem that = (TypeMem) t; // Invariant: TypeMem and unequal
        if( this==TOP ) return that;
        if( that==TOP ) return this;
        if( this==BOT ) return BOT;
        if( that==BOT ) return BOT;
        // Treat a alias-1 has either very-high or very-low, according to "_t"
        int alias = _alias==that._alias ? _alias // Same-same
            : this._alias==1 && this._t.isHigh() ? that._alias // this is high-1 alias, so take that
            : that._alias==1 && that._t.isHigh() ? this._alias // that is high-1 alias, so take this
            : 1;
        Type mt = _t.meet(that._t);
        TypeSet fidxs  = _escFs.meet(that._escFs);
        TypeSet aliases= _escAs.meet(that._escAs);
        // Singleton and class facts are kept only when both sides agree.
        // An aggregate has no field-wide finality. If meeting with it selects
        // a precise alias, retain that slice's finality without mixing in the
        // aggregate's canonical placeholder bit.
        boolean xfinal = _alias==1 ? that._final : that._alias==1 ? _final : (_final | that._final);
        return make(alias, mt, _one & that._one, _clz & that._clz, xfinal, fidxs, aliases,_inits.join(that._inits));
    }

    @Override
    Type xdual() { return malloc(_alias,_t.dual(),!_one,!_clz,!_final, _escFs.dual(), _escAs.dual(),_inits.dual()); }

    @Override TypeMem rdual() {
        if( _dual!=null ) return dual();
        assert !_terned;
        TypeMem d = malloc(_alias,null,!_one,!_clz,!_final, _escFs.dual(), _escAs.dual(),_inits.dual());
        (_dual = d)._dual = this; // Cross link duals
        d._t = _t._terned ? _t.dual() : _t.rdual();
        return d;
    }

    @Override public TypeMem makeZero() { return TOP; }
    @Override public boolean isHigh() { return _t.isHigh(); }
    // A fixed field value alone does not make its temporal guarantees static.
    @Override boolean _isConstant() { return _inits==TypeSet.EMPTY && _one && _clz && _alias!= 1 && _t._isConstant(); }
    @Override public int log_size() { throw Utils.TODO("Should not reach here: memory has no scalar storage size"); }
    @Override boolean _isFinal() { throw Utils.TODO("Should not reach here"); }
    @Override TypeMem _makeStorage() { throw Utils.TODO("Should not reach here"); /*return make(_alias,_t._makeStorage(),_one,_clz,_final,_escFs,_escAs,_inits);*/ }

    @Override TypeMem _close( String name, HashMap<String, Type> TYPES ) { return malloc(_alias,_t._close(name, TYPES ),_one,_clz,_final,_escFs,_escAs,_inits); }

    @Override Type _upgradeType(HashMap<String,Type> TYPES) {
        return make(_alias,_t._upgradeType(TYPES),_one,_clz,_final,_escFs,_escAs,_inits);
    }

    @Override public TypeMem upgradeType(HashMap<String,Type> TYPES) {
        TypeMem mem = (TypeMem)super.upgradeType(TYPES);
        Type t = mem._t;
        // A final singleton slot may have been seeded while its referent was
        // still open. Recompute its escapes after closure, when recursive
        // types are interned and their cached alias/FIDX summaries are valid.
        // Aggregate memory and mutable slots can also hold earlier escapes.
        if( mem._one && mem._clz && mem._final && mem._alias!=1 && t.isConstant() && !opaque(t) )
            return make(mem._alias,t,mem._one,mem._clz,mem._final,
                        escapeFIDX(TypeSet.EMPTY,t),escapeAlias(TypeSet.EMPTY,t),mem._inits);
        return mem;
    }

    @Override int hash() { return 9876543 + _alias + _t.hashCode() + (_one ? 8196 : 0) + (_clz ? 4098 : 0) + (_final ? 16392 : 0) + _escFs.hashCode() + _escAs.hashCode() + _inits.hashCode(); }

    @Override boolean eq(Type t) {
        TypeMem that = (TypeMem) t; // Invariant
        return _alias == that._alias && _t == that._t && _one == that._one && _clz == that._clz && _final == that._final && _escFs == that._escFs && _escAs == that._escAs && _inits==that._inits;
    }

    @Override boolean cycle_eq(Type t) {
        if( t._type!=TMEM ) return false;
        TypeMem that = (TypeMem) t; // Invariant
        return _alias == that._alias && _one == that._one && _clz == that._clz && _final == that._final && _escFs == that._escFs && _escAs == that._escAs && _inits==that._inits && _t.cycle_eq(that._t);
    }

    @Override public int nkids() { return 1; }
    @Override public Type at( int idx ) { return _t; }
    @Override public void set( int idx, Type t ) { _t = t; }
    // one tag for alias#1, one tag for generic alias.
    // tag bit for _one, another bit for _final.
    @Override int TAGOFF() { return 12; }
    @Override public void packed( BAOS baos, HashMap<String,Integer> strs ) {
        baos.write(TAGOFFS[_type]
                   + (_alias==1 ? 0 : 1)
                   + (!_final   ? 0 : 2)
                   + (!_one     ? 0 : (_clz ? 4 : 8)));
        if( _alias!=1 ) {
            // generic alias
            // Zero is reserved for alias-set flags, never a memory slice.
            // Use it as an escape for large libraries, retaining the existing
            // single-byte encoding (including 255) for older objects.
            assert _alias>1;
            baos.packed1(_alias<=255 ? _alias : 0);
            if( _alias>255 ) baos.packed4(_alias);
        }
        _escFs.packed(baos);
        _escAs.packed(baos);
        _inits.packed(baos);
    }
    static TypeMem packed( int tag, BAOS bais ) {
        int alias = (tag&1)==0 ? 1 : bais.packed1();
        if( alias==0 ) alias=bais.packed4();
        boolean xfinal= (tag&2)==2;
        boolean one   = (tag&12)!=0;
        boolean clz   = (tag&4)==4;
        TypeSet escFs = TypeSet.unpack(bais);
        TypeSet escAs = TypeSet.unpack(bais);
        return malloc(alias,null,one,clz,xfinal,escFs,escAs,TypeSet.unpack(bais));
    }

    @Override public SB _print(SB sb, BitSet visit, boolean html) {
        if( this==BOT ) return sb.p("MemBot");
        if( this==TOP ) return sb.p("MemTop");
        sb.p('#');
        if( !_final ) sb.p('!'); // Mutable memory
        if( _one ) sb.p(_clz ? 'z' : '-');
        if( _alias==0 ) return sb.p(_t._type==TTOP ? "TOP" : "BOT");
        sb.p(_alias).p(":[");
        _t.print(sb,visit,html).p(",");
        _escFs.str(sb).p(",");
        _escAs.str(sb);
        if( _inits!=TypeSet.EMPTY ) _inits.str(sb.p(",init="));
        return sb.p("]");
    }

    @Override public String str() {
        if( this==BOT ) return "MemBot";
        if( this==TOP ) return "MemTop";
        SB sb = new SB().p('#');
        if( !_final ) sb.p('!'); // Mutable memory
        if( _one ) sb.p(_clz ? 'z' : '-');
        if( _alias==0 ) return sb.p(_t._type==TTOP ? "TOP" : "BOT").toString();
        sb.p(_alias).p(":[").p(_t.str()).p(",");
        _escFs.str(sb).p(",");
        _escAs.str(sb);
        if( _inits!=TypeSet.EMPTY ) _inits.str(sb.p(",init="));
        return sb.p("]").toString();
    }


    // Tracking bulk escaped aliases and fidxs

    // Escape all FIDXs from t
    private static TypeSet escapeFIDX( TypeSet xs, Type t ) {
        return switch(t) {
        case TypeMemPtr tmp -> escapeFIDX(xs,tmp._obj);
        case TypeStruct ts  -> ts._open && !ts.isAry()
                ? TypeSet.FULL         // Open structs can have any fields
                : xs.meet(ts.fidxs());
        case TypeFunPtr tfp -> xs.meet(tfp.fidxs());
        case TypeMem    mem -> xs.meet(mem._escFs);
        // An abstract pointer or scalar can refine to a concrete escaped
        // object or function. Until then it must allow all of their bits.
        case TypePtr ptr -> ptr.isHigh() ? xs : TypeSet.FULL;
        case Type tt -> tt == BOTTOM || tt == TypeScalar.BOT ? TypeSet.FULL : xs;
        };
    }

    private static TypeSet escapeAlias( TypeSet xs, Type t ) {
        return switch(t) {
        case TypeMemPtr tmp -> escapeAlias(xs,tmp._obj);
        case TypeStruct ts  -> ts._open && !ts.isAry()
            ? TypeSet.FULL         // Open structs can have any fields
            : xs.meet(ts.aliases());
        case TypeMem    mem -> xs.meet(mem._escAs);
        case TypePtr ptr -> ptr.isHigh() ? xs : TypeSet.FULL;
        case Type tt -> tt == BOTTOM || tt == TypeScalar.BOT ? TypeSet.FULL : xs;
        };
    }
}
