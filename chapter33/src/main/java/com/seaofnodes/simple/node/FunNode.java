package com.seaofnodes.simple.node;

import com.seaofnodes.simple.parser.Lexer;
import com.seaofnodes.simple.parser.Parser;
import com.seaofnodes.simple.codegen.*;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.BAOS;
import com.seaofnodes.simple.util.SB;
import com.seaofnodes.simple.util.Utils;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import static com.seaofnodes.simple.codegen.CodeGen.CODE;

public class FunNode extends RegionNode {

    // When set true, this Call/CallEnd/Fun/Return is being trivially inlined
    public boolean _folding;
    public boolean folding() { return _folding; }

    private TypeFunPtr _sig;    // Initial signature
    private ReturnNode _ret;    // Return pointer
    // Never adds structural exits, not executions that return. Preserve the
    // checked return state for diagnostics and separately compiled summaries.
    public TypeTuple _semanticReturn;
    public TypeTuple returnState() { return _semanticReturn==null ? (TypeTuple)ret()._type : _semanticReturn; }

    public String _name;        // Debug name

    public int _approxUIDs;     // Approximate function size, used as a inlining heuristic
    public CompUnit _compunit;  // Defined in source file
    public final boolean _extern; // External function; no code, name only

    private FunNode( Lexer loc, Node[] nodes, TypeFunPtr sig, String name, CompUnit compunit, boolean ext ) {
        super(loc,nodes);
        _name   = name;
        _sig    = sig;
        _extern = ext;
        _compunit = compunit;
    }
    public FunNode( Lexer loc, TypeFunPtr sig, String name, CompUnit compunit, Node... nodes ) { this(loc,nodes,sig,name,compunit,false); }
    public FunNode( FunNode fun ) {
        super( fun, fun._loc );
        _sig = fun.sig();
        _name = fun._name;
        _compunit = fun._compunit;
        _extern = fun._extern;
        _semanticReturn = fun._semanticReturn;
    }
    @Override public Tag serialTag() { return Tag.Fun; }
    @Override public void packed(BAOS baos, HashMap<String,Integer> strs, HashMap<Type,Integer> types, IdentityHashMap<Node,Integer> anodes ) {
        assert !_folding;
        baos.packed1(Serialize.nIns(this,anodes)); // Object-local linked calls
        baos.packed2(types.get(_sig)); // NPE if fails lookup
        baos.packed2(_name==null ? 0 : strs.get(_name));
        baos.packed2(_approxUIDs);
        // _compunit set from context on loading, do not write
    }
    static Node make( BAOS bais, String[] strs, Type[] types)  {
        Node[] ins = new Node[bais.packed1()];
        TypeFunPtr sig = (TypeFunPtr)types[bais.packed2()];
        String name = strs[bais.packed2()];
        FunNode fun = new FunNode(null,sig,name,null,ins);
        fun._approxUIDs = bais.packed2();
        // _compunit set from context on loading, do not read
        return fun;
    }

    @Override public String label() { return _name == null ? "$fun"+_sig.fidx() : _name; }

    // Find the one CFG user from Fun.  It's not always the Return, but always
    // the Return *is* a CFG user of Fun.
    @Override public CFGNode uctrl() {
        for( Node n : _outputs )
            if( n instanceof CFGNode cfg &&
                (cfg instanceof RegionNode || cfg.cfg0()==this) )
                return cfg;
        return null;
    }

    public ParmNode parm(int idx) {
        ParmNode pidx = null;
        for( Node n : _outputs )
            if( n instanceof ParmNode parm && parm._idx==idx )
                { assert pidx==null; pidx=parm; }
        return pidx;
    }
    public ParmNode rpc() { return parm(0); }

    // An unloaded body's Summary is constructed before every other user.
    public SummaryNode summary() { return nOuts()>0 && out(0) instanceof SummaryNode summary ? summary : null; }

    // Different sharpened FunPtrs can denote this same FIDX. Inspect their
    // graph uses, not pointer use counts, to find still-unmaterialized calls.
    public boolean hasSummaryCallers() {
        if( _ret==null ) return false;
        for( Node use : _ret._outputs )
            if( use instanceof FunPtrNode ptr ) {
                addDep(ptr); // Removing a summary use can release the default.
                for( Node user : ptr._outputs )
                    if( user instanceof SummaryNode summary && summary.references(ptr) &&
                        !addDep(summary.in(0))._type.isHigh() ) return true;
            }
        return false;
    }

    // This invocation compiles the defining CompUnit from source. Imported
    // functions still belong to a CompUnit, but its _src is null.
    public boolean isFromSource() { return _compunit!=null && _compunit._src!=null; }

    // Cannot create the Return and Fun at the same time; one has to be first.
    // So setting the return requires a second step.
    public void setRet(ReturnNode ret) { _ret=ret; }
    public ReturnNode ret() { assert _ret!=null; return _ret; }

    // Signature can improve over time
    public TypeFunPtr sig() { return _sig; }
    // A class function's hidden receiver defaults to its owning singleton.
    // Keep PTR in the signature: it marks the hidden ABI slot and permits
    // uniform call syntax, including callbacks forwarded by another class.
    public Type defaultArg(int idx) {
        Type t = sig().arg(idx);
        // Private construction memory starts without published identities.
        // Keep the signature broad: real calls supply their actual memory.
        if( t instanceof TypeMem mem && mem._one )
            return mem.makeFrom(TypeSet.EMPTY,TypeSet.EMPTY);
        if( t instanceof TypeMemPtr ptr && ptr._partial &&
            !(idx==0 && sig().nargs()>1 && sig().arg(1) instanceof TypeMem) ) return ptr.partialBound();
        if( idx!=0 || t!=TypePtr.PTR ) return t;
        TypeStruct clz = (TypeStruct)Parser.TYPES.get(TypeStruct.addClzPrefix(_compunit._cname));
        assert clz!=null;
        return TypeMemPtr.make((byte)2,clz,true);
    }

    public void setSig( TypeFunPtr sig ) {
        assert sig.isa(_sig) || resolvesForwardSelf(sig,_sig);
        if( _sig != sig ) {
            CODE.add(this);
            // Return uses the signature to bound recursive-result widening.
            CODE.add(_ret);
            // Changing the signature can allow more inlining
            if( _ret != null )
                for( Node use : ret().outs() )
                    if( use instanceof CallEndNode || use instanceof FunPtrNode )
                        CODE.add(use);
            unlock();
            _sig = sig;
        }
    }

    // A class initializer starts parsing with an open singleton receiver and
    // closes that same receiver after discovering its fields.  Function
    // arguments are contravariant, so ordinary isa does not describe this
    // parser-time forward-reference resolution even though every other part
    // of the signature sharpens normally.
    private static boolean resolvesForwardSelf(TypeFunPtr sig, TypeFunPtr old) {
        if( !(sig.arg(0) instanceof TypeMemPtr now) ||
            !(old.arg(0) instanceof TypeMemPtr prior) ||
            now._obj._name != prior._obj._name ||
            !prior._obj._open || now._obj._open )
            return false;
        return sig.makeFrom(old.arg(0),0).isa(old);
    }

    @Override boolean _upgradeType( HashMap<String,Type> TYPES) {
        TypeFunPtr sig = (TypeFunPtr)_sig.upgradeType(TYPES);
        if( sig == _sig ) return false;
        unlock();
        _sig = sig;
        return true;
    }

    public void setName( String name ) {
        if( _name==null )
            _name = _compunit==null || _compunit._cname==null || _compunit._cname.indexOf('.')==-1
                ? name
                : (_compunit._cname+"."+name).intern();
    }

    @Override
    public Type compute() {
        // Only dead if no callers after SCCP
        if( unknownCallers() )
            return Type.CONTROL;
        Type t = Type.XCONTROL;
        for( int i = 1; i < nIns(); i++) {
            // Since there are no unknown callers, the Start input is only a
            // fake hook and will be a Tuple with XControl, so ignore it.  Need
            // to be called from someplace other than Start.
            if( !(in(i) instanceof StartNode) )
                t = t.meet(in(i)._type);
        }
        return t;
    }

    @Override
    public Node idealize() {

        // Some linked path dies, except unknown caller hooks never kill Start.
        Node progress = deadPath(unknownCallers());
        if( progress!=null ) {
            if( nIns()==2 && in(1) instanceof CallNode call )
                CODE.add(call.cend()); // If no Start and one call, check for inline
            return progress;
        }

        // Upgrade inferred or user-written return type to actual
        if( _ret!=null && addDep(_ret)._type instanceof TypeTuple tt &&
            tt.ret() != _sig.ret() && tt.ret().isa(_sig.ret()) ) {
            setSig(_sig.makeFrom(tt.ret()));
            return this;
        }

        // Attempt to get rid of the unknown caller.
        // - Must be past pessimistic Iter, which discovers and links calls
        //   through class-field loads and other initially imprecise values.
        // - FIDX is not in the escape set
        // - No live unloaded summary still holds a call dependency
        // Concrete callers keep the body alive; FinalizeIR retains surviving
        // functions for emission without giving them unknown callers.
        // After serialization this can be a native entry for saved callers.
        if( !isRoot() && in(1) instanceof StartCUNode start &&
            (CODE._phase==null || CODE._phase.ordinal()<CodeGen.Phase.Serialize.ordinal()) ) {
            boolean preOpto = CodeGen.CODE._phase == null ||
                CodeGen.CODE._phase.ordinal() < CodeGen.Phase.Opto.ordinal();
            if( !preOpto && !start.escapedFIDX(_sig.fidx()) && !hasSummaryCallers() && _ret!=null ) {
                // CLInit has a call edge but no Return edge. Keep a called
                // body's Return rooted even after dropping unknown callers.
                if( !isClz() || nIns()<=2 ) {
                    StopCUNode stop = _compunit._stop;
                    // A replaced summary can outlive its Return while its
                    // outgoing callee references are being released.
                    int idx = stop._inputs.find(ret());
                    if( idx!=-1 ) {
                        CODE.add(stop).delDef(idx);
                        CODE.addAll(stop._outputs); // The outer Stop can drop an empty unit.
                    }
                }
                return removeDeadPath(1);
            } else {
                addDep(start);
            }
        }


        // If no default/unknown caller, use the normal RegionNode ideal rules
        // to collapse
        if( unknownCallers() ) return null;

        // If folding (already inlined) down to a single input, become that input.
        // Cannot collapse if not-inlining, and might not inline if call site
        // calls multiple targets.
        if( _folding && nIns()==2 && !hasPhi() ) {
            CODE.add( CODE._stop ); // Stop will remove dead path
            CODE.add( _ret );       // Return will compute to TOP control
            return in(1); // Collapse if no Phis; 1-input Phis will collapse on their own
        }

        return null;
    }

    // Bypass Region idom, always assume depth == 1, one more than Start,
    // unless folding
    @Override public int idepth() { return _folding ? super.idepth() : 1; }

    // Bypass Region idom, always assume idom is Start
    @Override public CFGNode idom(Node dep) {
        return _folding ? cfg(1) : null;
    }

    // Always in-progress until we run out of unknown callers
    public boolean unknownCallers() { return nIns()>=2 && in(1) instanceof StartNode; }

    // The starting initializer and public source classes are external entry
    // points. Privacy stops at the first private class in the name's path.
    public boolean isRoot() {
        return isClz() && (CODE.entryClinitName().equals(_name) || (isFromSource() && isPublic()));
    }

    public boolean isModInit( ) {
        // The one top-level <clinit> with no internal dots:
        // "sys.<clinit>" is a module, but "sys.io.<clinit>" is not.
        return isClz() && _name.indexOf('.')==_name.lastIndexOf('.');
    }
    public boolean isClz ( ) { return isClz (_name); }
    public boolean isInit( ) { return isInit(_name); }
    public boolean isInstance() { return isInstance(_name); }
    public static boolean isClz (String name ) { return name!=null && name.endsWith(".<clinit>"); }
    public static boolean isInit(String name ) { return name!=null && name.endsWith("init>"); }
    public static boolean isInstance(String name ) { return name!=null && name.endsWith(".<init>"); }

    // Allocation factories and instance initializers carry extra memory boilerplate.
    public int inlineLimit() {
        return isInstance() || (_name!=null && _name.endsWith(".<new>")) ? 200 : 100;
    }

    // Function is public (callable from Start directly).
    public boolean isPublic( ) {
        // Never true for anonymous functions
        if( _name == null ) return false;
        // Only public for <clinit> and <init>, all others
        // are found via field loads.  The <init> Start hook also supplies its
        // conservative pre-Opto construction inputs; StopCU separately keeps
        // its private-memory return from escaping as a public result.
        if( !isInit() ) return false;
        // Private class, has to be found via program text, not linker
        if( _name.charAt(0)=='_' ) return false;

        // No instances of "...clz1._clz2..." where the class name path
        // includes a private class.
        if( _name.indexOf("._") != -1 ) return false;

        // Public class <cl/init>
        return true;
    }

    @Override public boolean inProgress() {
        return unknownCallers() && CodeGen.CODE._phase.ordinal() < CodeGen.Phase.Opto.ordinal();
    }

    // Build the function body set
    public BitSet body() {
        // Iter drains ordinary peeps between inlines; body discovery precedes
        // this inline's folding, so function boundaries are stable.
        assert !_folding;
        // Forward control includes paths that never reach Return.
        BitSet cfgs = new BitSet();
        walkCFG(this,cfgs);
        cfgs.set(ret()._nid);

        // Top down (start to stop) all flavors.  CFG limit to bitmap.
        // If data use bottoms out in wrong CFG, returns false - but tries all outputs.
        // If any output hits an in-CFG use (e.g. phi), then keep node.
        BitSet body = new BitSet();
        // The function owns its Return even when it has no executable exit.
        body.set(ret()._nid);
        BitSet visit = new BitSet();
        int old;
        do {
            old = body.cardinality();
            visit.clear();
            walkDown(this, cfgs, body, visit);
        } while( old != body.cardinality() );
        return body;
    }

    private static void walkCFG(CFGNode n, BitSet cfgs) {
        if( cfgs.get(n._nid) ) return;
        cfgs.set(n._nid);
        if( n instanceof ReturnNode ) return;
        for( Node use : n._outputs ) {
            if( !(use instanceof CFGNode cfg) || cfg instanceof FunNode ) continue;
            if( cfg instanceof RegionNode ? cfg._inputs.find(n)>0 : cfg.in(0)==n )
                walkCFG(cfg,cfgs);
        }
    }

    private static boolean walkDown( Node n, BitSet cfgs, BitSet body, BitSet visit ) {
        if( n==null ) return false;
        if( visit.get(n._nid) ) return body.get(n._nid);
        visit.set(n._nid);
        // Visit self as CFG outside the function
        if( n instanceof CFGNode && !cfgs.get(n._nid) )
            return false;
        // Pretend the NewNode is a CFG, so its projections stay with it in loops
        if( n instanceof NewNode nnn ) cfgs.set(n._nid);
        // Visit n.cfg() outside of function
        if( n.in(0)!=null && !cfgs.get(n.in(0)._nid) )
            return false;
        // Phis inside the function must have their body flag set BEFORE
        // recursion walks around a loop and finds them again.
        if( n instanceof PhiNode phi && cfgs.get(phi.in(0)._nid) )
            body.set(phi._nid); // Find data cycles
        boolean in = n.in(0)!=null || n instanceof CFGNode;
        for( Node use : n._outputs ) {
            // Will hit a backedge, so 'n' MUST be in the function, and must be
            // set before the cyclic walk finds 'n' again.
            if( use instanceof PhiNode puse && puse.in(0) instanceof LoopNode loop && puse.in(2)==n )
                body.set(n._nid); // Set before walk
            in |= walkDown(use,cfgs,body,visit);
        }
        if( in ) body.set(n._nid);
        return in;
    }

    // Clone function body.  Give function a new FIDX.
    FunNode copyBody() {
        // Build the function body BitSet
        BitSet body = body();
        assert body.cardinality() < inlineLimit();
        // Walk the body, cloning
        IdentityHashMap<Node,Node> map = new IdentityHashMap<>();
        BitSet visit = CodeGen.CODE.visit();
        bodyCopy( visit, body, map, this );
        bodyCopy( visit, body, map, _ret ); // May be disconnected from executable control.
        visit.clear();
        bodyEdge( visit, body, map, this );
        bodyEdge( visit, body, map, _ret );
        visit.clear();
        assert map.size()==body.cardinality();

        // New function/return cross-link each other
        FunNode    fun2 = (FunNode   )map.get(this);
        ReturnNode ret2 = (ReturnNode)map.get(_ret);
        fun2._ret = ret2;
        ret2._fun = fun2;
        BitSet body2 = new BitSet();
        for( Node n : map.values() )
            body2.set(n._nid);

        // Remove non-body callers.  Body-local call edges were cloned along
        // with their CallEnds and must stay linked so their cloned types remain
        // monotonic during the post-Opto Iter.
        for( int i=1; i<fun2.nIns(); i++ )
            if( !(fun2.in(i) instanceof CallNode call) || !body2.get(call._nid) )
                fun2.removeDeadPath(i--);

        // Linking adds graph edges and worklist entries; identity-map order
        // would make inlining depend on the host JVM's object hashes.
        Node[] olds = map.keySet().toArray(new Node[0]);
        Arrays.sort(olds, (x,y) -> Integer.compare(x._nid,y._nid));
        for( Node old : olds )
            if( old instanceof CallNode oldCall )
                relinkClonedCall(oldCall,(CallNode)map.get(oldCall),map);

        // Flip to a new FIDX to avoid confusion with the old one.
        // This is a non-monotonic (sideways) type move, only applicable
        // because fun2 is new.  The fidx is also a purely local fiction,
        // since this body will inline and the fidx goes dead.
        fun2._sig = _sig.makeFrom(CodeGen.CODE._fidxs.nextInline());
        return fun2;
    }

    private static void relinkClonedCall( CallNode oldCall, CallNode call, IdentityHashMap<Node,Node> map ) {
        CallEndNode oldCend = oldCall.cend();
        if( oldCend==null || oldCend._folding )
            return;
        for( int i=1; i<oldCend.nIns(); i++ ) {
            ReturnNode oldRet = (ReturnNode)oldCend.in(i);
            FunNode oldFun = oldRet.fun();
            FunNode fun = (FunNode)map.get(oldFun);
            if( fun==null ) fun = oldFun;
            if( !call.linked(fun) )
                call.link(fun);
        }
        CallEndNode cend = call.cend();
        if( cend.nIns() > 1 )
            cend._type = cend.compute();
    }

    // Clone small function
    private void bodyCopy( BitSet visit, BitSet body, IdentityHashMap<Node,Node> map, Node n ) {
        if( n==null ) return;
        if( !body.get(n._nid) ) return; // Not part of the body
        if( visit.get(n._nid) ) return; // Been there, done that
        visit.set(n._nid);
        Node m = n.copy();
        CodeGen.CODE.add(m);
        map.put(n,m);
        m._type = n._type;
        for( Node x : n._outputs )
            bodyCopy(visit,body,map,x);
    }
    private void bodyEdge( BitSet visit, BitSet body, IdentityHashMap<Node,Node> map, Node n ) {
        if( n==null ) return;
        if( !body.get(n._nid) ) return; // Not part of the body
        if( visit.get(n._nid) ) return; // Been there, done that
        visit.set(n._nid);
        Node m = map.get(n);
        for( Node e : n._inputs ) {
            Node x = e;
            if( e != null ) {
                if( n instanceof CallEndNode cend && e != cend.call() &&
                    (!(e instanceof ReturnNode ret) || map.get(ret.fun()) == null) )
                    continue;
                x = map.get(e);
                if( x == null ) {
                    if( n instanceof CallEndNode cend && e != cend.call() )
                        continue;
                    x = e;
                }
            }
            m.addDef(x);
        }
        for( Node x : n._outputs )
            bodyEdge(visit,body,map,x);
    }


    // no 2 FunNodes are ever GVN'able
    @Override public boolean eq( Node n ) {
        return this==n;
    }

    @Override public int hash() {
        return _sig.hashCode();
    }

    // ------------
    // MachNode specifics, shared across all CPUs

    // Function may call other functions?  X86 requires 16b aligned SP on
    // outbound calls, but not leaf.  Set during an unrelated RA scan.
    public boolean _hasCalls;

    // Maximum incoming argument slot, based on function type
    public int _maxArgSlot;

    // Frame adjust, including padding, set during early Encoding
    public int _frameAdjust;

    public String op() { return _frameAdjust==0 ? "entry" : "subi"; }
    public void postSelect(CodeGen code) {
        code.link(this);
        // Max slot seen past space reserved for incoming arguments
        _maxArgSlot = code._mach.maxArgSlot(sig());
    }
    public RegMask regmap(int i) { return null; }
    public RegMask outregmap() { return null; }
    public void encoding( Encoding enc ) { throw Utils.TODO();  }
    public void asm(CodeGen code, SB sb) {
        if( _frameAdjust!=0 )
            sb.p("rsp -= #").p(_frameAdjust);
    }

    public void computeFrameAdjust(CodeGen code, int maxReg) {
        // Max slot seen, or 0.
        int maxSlot = Math.max(maxReg - code._mach.regs().length,_maxArgSlot);
        // Frame adjust before rounding, can be negative for no spills
        int size = maxSlot - _maxArgSlot;
        _frameAdjust = size*8;
    }

    // Given a high register number and during encoding compute the stack
    // pointer offset.  Pre-RA we lack the fun._frameAdjust.  We also need a
    // FunNode.
    public int computeStackOffset(CodeGen code, int reg) {
        String[] regs = code._mach.regs();
        int stackSlot = reg - regs.length;
        int slotRotate = stackSlot < _maxArgSlot
            ? stackSlot + (_frameAdjust>>3)
            : stackSlot - _maxArgSlot;
        return slotRotate*8;
    }

    @Override public void gather( HashMap<String,Integer> strs ) {
        Serialize.gather(strs,_name);
    }
}
