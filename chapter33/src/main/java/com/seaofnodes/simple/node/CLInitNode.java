package com.seaofnodes.simple.node;

import com.seaofnodes.simple.parser.Lexer;
import com.seaofnodes.print.ExprPrinter;
import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.codegen.CompUnit;
import com.seaofnodes.simple.codegen.Iter;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.BAOS;
import java.util.*;

// Track class initializers - the code just after this point expects the named
// class to be initialized.  If this code path dies, then the dependency dies
// also - dead code does not force class init.
//
public class CLInitNode extends CFGNode implements MultiNode {
    public Lexer _loc;          // For error reporting

    // Inputs: control, whole memory, class pointer, loaded $init flag
    // Results: control, whole memory, known-true flag alias memory, call control.
    // For field references, the ptr might be the dst clz ptr or not.
    public CLInitNode(Lexer loc, Node ctrl, Node mem, Node ptr, Node ready) {
        super(ctrl,mem,ptr,ready);
        _loc = loc;
    }

    CLInitNode(BAOS bais, String[] strs) { super(null,null,null,null); _loc=Lexer.unpack(bais,strs); }
    @Override public Tag serialTag() { return Tag.CLInit; }
    @Override public void packed( BAOS baos, HashMap<String,Integer> strs, HashMap<Type,Integer> types, IdentityHashMap<Node, Integer> anodes ) {
        Lexer.packed(_loc,baos,strs);
    }
    @Override public void gather(HashMap<String,Integer> strs) { Lexer.gather(_loc,strs); }

    public CLInitNode(CLInitNode init) {
        super(init);
        _loc = init._loc;
    }

    public Node mem() { return in(1); }
    public Node ptr() { return in(2); }
    public Node ready() { return in(3); }

    // The field/alias can be unresolved until forward references are loaded.
    public Field flag() {
        return ptr()._type instanceof TypeMemPtr tmp && TypeStruct.startsClzPrefix(tmp._obj._name)
            ? tmp._obj.field("$init") : null;
    }
    @Override public String label() { return "CLInit"; }

    // Best effort dst compunit, based on ptr - or null
    public CompUnit cu() {
        if( !(ptr()._type instanceof TypeMemPtr ptr && TypeStruct.startsClzPrefix(ptr._obj._name)) )
            return null;
        // Convert "class:sys.ary" into "sys/ary" and lookup CompUnit
        String fname = ptr._obj._name.substring(6).replace(".","/");
        return CodeGen.CODE._compunits.get(fname);
    }

    @Override protected ExprPrinter<Node> _print1(ExprPrinter<Node> p) {
        FunNode fun = fun();
        CompUnit cu = cu();
        return p.p("CLInit ").p(fun._name).p(" -> ").p(cu==null ? "---" : cu._cname);
    }

    // Block head is Start, Region, CProj, but not e.g. If, Return, Stop
    public boolean blockHead() { return true; }

    private boolean instance() {
        return ptr()._type==Type.NIL ||
            (ptr()._type instanceof TypeMemPtr tmp && tmp._obj!=TypeStruct.BOT &&
             !tmp._obj.isHigh() && !tmp._obj._open && !tmp._obj._fref &&
             !TypeStruct.startsClzPrefix(tmp._obj._name));
    }

    private boolean preinit(Node dep) {
        // Imported metadata is complete at SCCP's reset, not while parsing
        // forward class references which do not yet have a StartCU.
        if( CodeGen.CODE._phase.ordinal()<CodeGen.Phase.Opto.ordinal() ) return false;
        CompUnit cu = cu();
        if( cu==null ) return false;
        if( cu._start!=null ) dep.addDepForwards(cu._start);
        return cu._preinit;
    }

    public boolean bypass() { return bypass(this); }
    public boolean bypass(Node dep) {
        // A distant memory search needs the metadata dependency itself: this
        // node can still be queued when pre-initialization becomes provable.
        // Also observe rewiring, not just the types of the current inputs.
        if( dep!=this ) dep.addDepForwards(this);
        dep.addDepForwards(ptr());
        dep.addDepForwards(ready());
        return instance() || preinit(dep) || ready()._type==TypeInteger.TRUE;
    }

    @Override public Type compute() {
        // The pointer family can be known before its object shape during
        // SCCP. Do not commit to a class flag before it can become an instance.
        if( in(0)._type.isHigh() || ptr()._type.isHigh() ||
            (ptr()._type instanceof TypeMemPtr tmp && tmp._obj.isHigh()) )
            return TypeTuple.make(Type.XCONTROL,TypeMem.TOP,TypeMem.TOP,Type.XCONTROL);
        if( instance() )
            return TypeTuple.make(in(0)._type,mem()._type,mem()._type,Type.XCONTROL);
        Field flag = flag();
        Type ready = preinit(this) ? TypeInteger.TRUE : ready()._type;
        Type slice = flag==null ? TypeMem.BOT : TypeMem.make(flag._alias,TypeInteger.TRUE).initialized(flag._alias);
        // Before Opto, the initializer has conservative effects. Once linked,
        // its Return supplies them through the ordinary dependency worklist.
        // Meet with incoming memory for the path that was already initialized.
        Type bulk = ready.isHigh() || mem()._type.isHigh() ? TypeMem.TOP :
            ready==TypeInteger.TRUE ? mem()._type : TypeMem.BOT;
        if( bulk==TypeMem.BOT && ready!=TypeInteger.TRUE &&
            CodeGen.CODE._phase.ordinal()>=CodeGen.Phase.Opto.ordinal() ) {
            FunNode target = CodeGen.CODE.link(cu());
            if( target!=null && target.ret()!=null ) {
                Type result = addDepForwards(target.ret())._type;
                Type effects = result instanceof TypeTuple tt ? tt.mem() : result.isHigh() ? TypeMem.TOP : TypeMem.BOT;
                bulk = mem()._type.meet(effects);
            } else {
                // Loading an inline body can expose a private initializer
                // whose unused summary was deleted. Keep the established
                // bound until link() restores it, as CallEnd does for missing
                // Return edges. Installing the target wakes this dependency.
                addDepForwards(CodeGen.CODE._start);
                if( _type instanceof TypeTuple old ) bulk = mem()._type.meet(old.mem());
            }
        }
        Type call = ready.isHigh() || ready==TypeInteger.TRUE ? Type.XCONTROL : in(0)._type;
        if( bulk instanceof TypeMem mem && !mem.isHigh() ) {
            mem=mem.after((TypeMem)mem()._type);
            if( flag!=null ) mem=mem.initialized(flag._alias);
            bulk=mem;
        }
        return TypeTuple.make(in(0)._type,bulk,slice,call);
    }

    @Override public Node pcopy(int idx, Node dep) {
        if( idx==3 ) return null; // Analysis call edge, removed before scheduling.
        dep.addDep(ptr());
        dep.addDep(ready());
        if( instance() ) return idx==0 ? in(0) : mem();
        if( !preinit(dep) && ready()._type!=TypeInteger.TRUE ) return null;
        if( idx==0 ) return in(0);
        if( idx==1 ) {
            Field flag=flag();
            if( flag==null || ((TypeMem)mem()._type)._inits.contains(flag._alias) ) return mem();
            MemJoinNode join=new MemJoinNode(null,mem());
            join.alias(flag._alias,CodeGen.CODE.con(((TypeTuple)_type)._types[2]));
            return join.peephole();
        }
        // Already established on the incoming path; this is a memory fact,
        // not a new store to the class object.
        return CodeGen.CODE.con(((TypeTuple)_type)._types[2]);
    }

    @Override public Node idealize() {
        if( CodeGen.CODE._phase.ordinal()<CodeGen.Phase.Opto.ordinal() ) return null;
        if( CodeGen.CODE._phase.ordinal()<CodeGen.Phase.Lower.ordinal() ) return link() ? this : null;
        if( CodeGen.CODE._phase!=CodeGen.Phase.Lower || bypass() || in(0)._type.isHigh() ) return null;
        if( CodeGen.CODE._midAssert ) return this;
        // Until entry arguments become arrays, ordinary initializers receive zero.
        return expand(CodeGen.CODE.con(TypeInteger.ZERO));
    }

    // Before lowering, expose the conditional call to interprocedural analysis.
    // No Return edge is needed: CLInit already conservatively models its effects.
    public boolean link() {
        if( in(0)._type.isHigh() || ptr()._type.isHigh() || ready()._type.isHigh() || bypass() ) return false;
        FunNode target = CodeGen.CODE.link(cu());
        boolean restored = target==null;
        if( target==null && !CodeGen.CODE._midAssert ) target = CodeGen.CODE.restoreClinit(cu());
        if( target==null ) return false; // Forward class reference during parsing.
        assert !target.isDead() : "dead initializer "+target._name;
        CProjNode call = cproj(3);
        if( call!=null && target._inputs.find(call)!=-1 ) return false;
        if( CodeGen.CODE._midAssert ) return true;
        if( call==null ) call = CodeGen.CODE.add(new CProjNode(this,3,"InitCall").init());
        CodeGen.CODE.keepInCompUnit(target);
        CodeGen.CODE.add(target).addDef(call);
        for( Node use : target._outputs )
            if( use instanceof ParmNode parm ) {
                Node arg = switch( parm._idx ) {
                case 0 -> CodeGen.CODE.con(TypeRPC.BOT);
                case 1 -> mem();
                case 2 -> ptr();
                case 3 -> CodeGen.CODE.con(TypeInteger.ZERO);
                default -> throw new IllegalStateException("initializer parameter");
                };
                CodeGen.CODE.add(parm).addDef(arg);
            }
        if( CodeGen.CODE._phase.ordinal()>CodeGen.Phase.Opto.ordinal() ) {
            boolean repair = restored || !target.compute().isa(target._type);
            for( Node use : target._outputs )
                if( use instanceof ParmNode && !use.compute().isa(use._type) ) repair = true;
            if( repair ) Iter.repair(CodeGen.CODE);
        }
        return true;
    }

    public void unlink() {
        CProjNode call = cproj(3);
        if( call==null ) return;
        keep();
        for( Node use : call._outputs.asAry() )
            if( use instanceof FunNode target ) {
                CodeGen.CODE.add(target);
                target.removeDeadPath(target._inputs.find(call));
            }
        call.isKill();
        unkeep();
    }

    // Called only after cycle/type checking. The initialized arm skips the
    // call; both arms rejoin with whole memory and a known-true flag slice.
    private Node expand(Node arg) {
        FunNode target = CodeGen.CODE.link(cu());
        assert target!=null && !target.isDead();
        keep();
        Node ctrl = in(0);
        Node memory = mem();

        // The callee establishes its parent before setting its own flag.
        IfNode iff = CodeGen.CODE.add(new IfNode(ctrl,ready()).init());
        CProjNode done = CodeGen.CODE.add(new CProjNode(iff,0,"True").init());
        CProjNode cold = CodeGen.CODE.add(new CProjNode(iff,1,"False").init());

        Node fptr = new FunPtrNode(target.sig(),CodeGen.CODE._start,target.ret()).peephole();
        CallNode call = CodeGen.CODE.add(new CallNode(_loc,cold,memory,ptr(),arg,fptr).init());
        CallEndNode end = new CallEndNode(call,TypeRPC.constant(CodeGen.CODE.rpc(_loc._cu._cname)));
        CodeGen.CODE.add(end.init());
        // Replace the analysis edge with the ordinary call. Its arguments
        // are the same ones already analyzed before lowering.
        call.link(target);
        // Publish the linked effects before projections can feed callers.
        // The unlinked CallEnd's pessimistic seed is not the replacement for
        // the precise initializer effects already analyzed above.
        end.setType(end.compute());
        unlink();
        CProjNode called = CodeGen.CODE.add(new CProjNode(end,0,ScopeNode.CTRL).init());
        Node after = CodeGen.CODE.add(new ProjNode(end,1,ScopeNode.MEM0).init());
        RegionNode region = CodeGen.CODE.add(new RegionNode(_loc,null,done,called).init());
        // This diamond stays within the original operation's containing loop.
        iff._ltree = done._ltree = cold._ltree = call._ltree = end._ltree = called._ltree = region._ltree = _ltree;
        Node merged = CodeGen.CODE.add(new BulkMemPhiNode(ScopeNode.MEM0,region,memory,after).init());
        // Both arms establish this flag: the true arm observes it, the cold
        // arm runs the initializer. Keep that fact when lowering the diamond.
        Field flag=flag();
        if( flag!=null ) {
            MemJoinNode join=new MemJoinNode(null,merged);
            join.alias(flag._alias,CodeGen.CODE.con(((TypeTuple)_type)._types[2]));
            merged=CodeGen.CODE.add(join.init());
        }

        // Replace the individual outputs; no tuple-pack node or second
        // representation of CLInit is needed while the projections collapse.
        for( Node use : _outputs.asAry() ) {
            if( use==null ) continue; // Our temporary keep.
            assert use instanceof Proj;
            int idx = ((Proj)use).idx();
            use.subsume(idx==0 ? region : idx==1 ? merged : CodeGen.CODE.con(((TypeTuple)_type)._types[2]));
        }
        CodeGen.CODE.invalidateIDepthCaches();
        return unkeep(); // Iter removes this now-unused node.
    }

    // Resolve a precise flag slice even when the parser did not yet know the
    // class/alias and could only install the whole-memory projection.
    static Node slice(Node mem, int alias, Node dep) {
        if( !(mem instanceof ProjNode proj && proj._idx==1 && proj.in(0) instanceof CLInitNode init) )
            return mem;
        dep.addDep(init.ptr());
        Field flag = init.flag();
        if( flag==null || flag._alias!=alias ) return mem;
        return new ProjNode(init,2,ScopeNode.memName(alias)).peephole();
    }
}
