package com.seaofnodes.simple.node;

import com.seaofnodes.simple.parser.Lexer;
import com.seaofnodes.print.ExprPrinter;

import com.seaofnodes.simple.parser.Parser;
import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.codegen.Iter;
import com.seaofnodes.simple.type.Type;
import com.seaofnodes.simple.type.TypePtr;
import com.seaofnodes.simple.type.TypeMemPtr;
import com.seaofnodes.simple.type.TypeFunPtr;
import com.seaofnodes.simple.type.TypeMem;
import com.seaofnodes.simple.type.TypeRPC;
import com.seaofnodes.simple.type.TypeSet;
import com.seaofnodes.simple.util.BAOS;
import com.seaofnodes.simple.util.Utils;
import java.util.HashMap;
import java.util.IdentityHashMap;

/**
 *  Call
 */
public class CallNode extends CFGNode {

    // Source location for late reported errors
    public final Lexer _loc;

    public CallNode(Lexer loc, Node... nodes) {
        super(nodes);
        _loc = loc;
        CodeGen.CODE._calls.add(this);
        // Imported targets may be installed after this call is parsed.
        // Retry linking when Iter drains the parser's worklist.
        CodeGen.CODE.add(this);
        CodeGen.CODE.add(CodeGen.CODE._globalEscapes);
    }
    public CallNode(CallNode call) { super(call); _loc = call._loc; }
    @Override public Tag serialTag() { return Tag.Call; }
    public void packed( BAOS baos, HashMap<String,Integer> strs, HashMap<Type,Integer> types, IdentityHashMap<Node, Integer> anodes ) {
        baos.packed1(nIns());
        Lexer.packed(_loc,baos,strs);
    }
    @Override public void gather(HashMap<String,Integer> strs) { Lexer.gather(_loc,strs); }
    static Node make( BAOS bais, String[] strs ) {
        int nIns = bais.packed1();
        return new CallNode(Lexer.unpack(bais,strs),new Node[nIns]);
    }

    @Override protected ExprPrinter<Node> _print1(ExprPrinter<Node> p) {
        String fname = name();
        if( fname == null ) p.n(fptr());
        else p.p(fname);
        p.p("( ");
        for( int i=2; i<nIns()-1; i++ )
            p.n(in(i)).p(",");
        return p.unchar(',').unchar(' ').close();
    }
    public String name() {
        if( fptr()._type instanceof TypeFunPtr tfp && tfp._isConstant() && tfp.notNull() ) {
            FunNode fun = CodeGen.CODE._link(tfp);
            if( fun !=null ) return fun._name;
            if( fptr() instanceof ExternNode ex )  return ex._extern;
        }
        return null;
    }



    Node ctrl() { return in(0); }
    Node mem () { return in(1); }
    // Args mapped 1-to-1 on inputs, so conceptually start at 2
    public Node arg(int idx) { return in(idx); }
    // Same arg accounting as TFPs, although the numbering starts at 2
    public int nargs() { return nIns()-3; } // Minus control, memory, fptr
    // args from input 2 to last; last is function input
    public Node fptr() { return _inputs.last(); }
    // Error if not a TFP
    public TypeFunPtr tfp() { return (TypeFunPtr)fptr()._type; }

    // Call is to an externally supplied code
    public boolean external() {
        if( !(fptr()._type instanceof TypeFunPtr tfp) ) return false;
        if( !tfp.fidxs().isFinite() ) return true;
        for( int fidx=tfp.fidxs().next(-1); fidx>=0; fidx=tfp.fidxs().next(fidx) )
            if( CodeGen.CODE.externFunc(fidx)!=null ) return true;
        return false;
    }

    // As in the escape chapter, native code may retain an argument even if
    // this path never returns. StopCU reads this independently of CallEnd.
    TypeMem exposed(Node dep) {
        dep.addDepForwards(this);
        dep.addDepForwards(fptr());
        if( _type.isHigh() ) return TypeMem.START;
        // A broad scalar target can refine to a function pointer during Iter.
        // It cannot yet promise that the call exposes nothing.
        if( _type!=Type.CONTROL ) return TypeMem.BOT;
        if( !(fptr()._type instanceof TypeFunPtr tfp) )
            return fptr()._type.isHigh() ? TypeMem.START : TypeMem.BOT;
        if( Intrinsic.pure(this) ) return TypeMem.START;
        if( !external() ) return TypeMem.START;
        Type input = dep.addDepForwards(mem())._type;
        TypeMem escaped = input instanceof TypeMem m ? m : input.isHigh() ? TypeMem.TOP : TypeMem.BOT;
        // The class-receiver slot is absent from the ABI. The callee supplies
        // its own singleton, so passing a callback does not expose our class.
        for( int i = tfp.nargs()>0 && tfp.arg(0)==TypePtr.PTR ? 3 : 2; i<nIns()-1; i++ ) {
            Type arg = dep.addDepForwards(arg(i))._type;
            TypeMem outside = TypeMem.opaque(arg) ? CodeGen.CODE._start.outside(dep) : TypeMem.BOT;
            escaped = escaped.escapesFrom(arg,outside);
        }
        return TypeMem.make(1,Type.BOTTOM,false,false,false,escaped._escFs,escaped._escAs);
    }


    // Find the Call End from the Call
    public CallEndNode cend() {
        // Always in use slot 0
        if( nOuts()>0 && out(0) instanceof CallEndNode cend ) {
            assert _cend()==cend;
            return cend;
        } else {
            assert _cend()==null;
            return null;
        }
    }
    private CallEndNode _cend() {
        CallEndNode cend=null;
        for( Node n : _outputs )
            if( n instanceof CallEndNode cend0 )
                { assert cend == null; cend = cend0; }
        return cend;
    }

    // Get the one control following; error to call with more than one e.g. an
    // IfNode or other multi-way branch.
    @Override public CFGNode uctrl() { return cend(); }


    @Override
    public Type compute() {
        return ctrl()._type;
    }

    @Override
    public Node idealize() {
        // Lowering may introduce calls after the call graph has been analyzed.
        // These use the callee interface without reopening its parameter flow.
        if( CodeGen.CODE._phase.ordinal() >= CodeGen.Phase.Lower.ordinal() ) return null;
        CallEndNode cend = cend();
        if( cend==null ) return null; // Still building

        // Link: call calls target function.  Linking makes the target FunNode
        // point to this Call, and all his Parms point to the call arguments;
        // also the CallEnd points to the Return.
        Node progress = null;
        if( fptr()._type instanceof TypeFunPtr tfp && tfp.nargs() == nargs() ) {
            // Only finite target sets can be enumerated to link known functions.
            TypeSet fidxs = tfp.fidxs();
            if( fidxs.isFinite() ) {
                // Walk the bits and link
                for( int fidx = fidxs.next(0); fidx > 0; fidx = fidxs.next(fidx) ) {
                    FunNode fun = CodeGen.CODE.link(fidx);
                    boolean restored = fun==null;
                    if( fun==null && !CodeGen.CODE._midAssert ) fun = CodeGen.CODE.restoreFunction(fidx);
                    if( fun==null ) addDepForwards(CodeGen.CODE._start);
                    if( fun!=null && !addDep(fun)._folding && !linked(fun) )
                        progress = link(fun,restored);
                }
            }
        }

        return progress;
    }

    // True if Fun is linked to this Call
    public boolean linked( FunNode fun ) {
        for( Node n : fun._inputs )
            if( n == this )
                return true;
        return false;
    }

    // Link so this calls fun
    public Node link( FunNode fun ) { return link(fun,false); }
    private Node link( FunNode fun, boolean restored ) {
        assert !linked(fun);
        CodeGen.CODE.add(fun).addDef(this);
        for( Node use : fun._outputs )
            if( use instanceof ParmNode parm ) {
                // A class function's receiver belongs to the callee, even
                // when a different class or an instance forwards its callback.
                // Match its declared view: before SCCP, forward fields can
                // still differ from the completed class layout.
                Node def = parm._idx==0 ? ConstantNode.seed(cend()._rpc).peephole()
                    : parm._idx==2 && fun.sig().arg(0)==TypePtr.PTR
                    ? ConstantNode.seed(parm._declaredType).peephole() : arg(parm._idx);
                CodeGen.CODE.add(parm).addDef(def);
                // Linking can happen during post-SCCP inlining.  Keep an RPC
                // Parm's cached finite set synchronized with its newly added
                // input instead of waiting for the next worklist visit.
                if( parm._idx==0 && parm._type instanceof TypeRPC )
                    parm._type = parm._type.meet(def._type);
            }
        // Call end points to function return
        CodeGen.CODE.add(cend()).addDef(fun.ret());
        // Loading/inlining can reveal a target after SCCP.  Its new caller
        // may bring escapes absent from the cached formal parameter types.
        // Repair affected bounds before the next type-lifting peephole.
        CodeGen code = CodeGen.CODE;
        if( code._phase.ordinal()>CodeGen.Phase.Opto.ordinal() &&
            code._phase.ordinal()<CodeGen.Phase.Lower.ordinal() ) {
            boolean repair = restored || !fun.compute().isa(fun._type) || !cend().compute().isa(cend()._type);
            for( Node use : fun._outputs )
                if( use instanceof ParmNode && !use.compute().isa(use._type) ) repair = true;
            if( repair ) Iter.repair(code);
        }
        return this;
    }

    // Unlink a single function
    public void unlink( FunNode fun, int path ) {
        assert linked(fun);
        for( Node use : fun._outputs )
            if( use instanceof ParmNode )
                // Removing an argument unlocks the Parm even if its type stays
                // unchanged. Revisit it without relying on unrelated fanout.
                CodeGen.CODE.add(use).delDef(path);
        fun.delDef(path);
        CodeGen.CODE.add(fun);
        CallEndNode cend = cend();
        ReturnNode ret = fun.ret();
        if( cend != null ) {
            ret.keep();
            cend.delDef(cend._inputs.find(ret));
            CodeGen.CODE.add(cend);
            ret.unkeep();
        }
        assert !linked(fun);
    }


    // Unlink all linked functions
    public void unlink_all() {
        for( int i=0; i<_outputs._len; i++ )
            if( out(i) instanceof FunNode fun ) {
                int path = fun._inputs.find(this);
                unlink(fun,path);
                i--;
            }
    }

    @Override
    public Parser.ParseException err() {
        if( fptr()._type == Type.BOTTOM )
            return null;        // Wrong, but failing earlier
        if( !(fptr()._type instanceof TypeFunPtr tfp) )
            return Parser.error("Expected a function, but found " + fptr()._type, _loc);
        if( !tfp.notNull() )
            return Parser.error( "Might be null calling "+tfp, _loc);
        Parser.ParseException intrinsic=Intrinsic.err(this);
        if( intrinsic!=null ) return intrinsic;
        if( nargs() != tfp.nargs() )
            return Parser.error( "Expecting "+(tfp.nargs()-1)+" arguments, but found "+(nargs()-1), _loc);

        // Check for args
        for( int i=0; i<tfp.nargs(); i++ )
            if( !arg(i+2)._type.isa(tfp.arg(i) instanceof TypeMemPtr p ? p.partialBound() : tfp.arg(i)) || !arg(i+2)._type.accessISA(tfp.arg(i)) ) {
                if( arg(i+2)._type instanceof TypeMemPtr actual && actual._partial &&
                    tfp.arg(i) instanceof TypeMemPtr formal && !formal._partial )
                    return Parser.error("Cannot pass an incomplete object to a parameter without '^' (ordinary function or constructor)",_loc);
                // Constructors return private memory and carry hidden self and
                // selfMem arguments ahead of the source-level arguments.
                int argno = i - (tfp.ret() instanceof TypeMem ? 2 : 0);
                // Access qualifiers are not shown by the structural type dump.
                // Report the differing permission instead of two huge shapes.
                if( arg(i+2)._type instanceof TypeMemPtr actual && actual._ro &&
                    tfp.arg(i) instanceof TypeMemPtr formal && !formal._ro ) {
                    String who = i == 0 ? name() == null ? "Receiver" : "Receiver for method '"+name()+"'"
                                        : "Argument #"+argno;
                    return Parser.error(who+" is read-only "+actual._obj.str()+
                                        "; expected writable "+formal._obj.str(),_loc);
                }
                return Parser.error( "Argument #" + argno + " isa " + arg(i+2)._type + ", but must be a " + tfp.arg(i), _loc );
            }

        if( tfp.isHigh() )
            throw Utils.TODO(); // Infinite unknown TFPs?  Should be fairly precise CG

        return null;
    }

}
