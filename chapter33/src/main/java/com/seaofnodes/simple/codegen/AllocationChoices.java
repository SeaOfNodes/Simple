package com.seaofnodes.simple.codegen;

import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.TypeInteger;
import com.seaofnodes.simple.tvar.*;
import com.seaofnodes.simple.util.SB;
import java.util.*;

/** First storage heuristic: a constant-size allocation, once per invocation,
 *  confined to its allocating function can use a fixed slot in that frame.
 *  Choices are diagnostic only; no allocation, frame, or reclamation IR changes.
 *  Caller/loop frames, replacement and growing-tip strategies come later.
 */
public final class AllocationChoices {
    public enum Reason {
        VARIABLE_SIZE("size is not a nonnegative constant"),
        REPEATED("allocation is inside a loop; iteration lifetimes deferred"),
        RETURNED("reachable from the result; caller lifetime needed"),
        INPUT_OR_STATIC("reachable from a parameter or static root"),
        RETAINED("reachable from an explicitly retained pointer"),
        INCOMPLETE("signature has unresolved effects"),
        NO_SIGNATURE("no analyzed function-local allocation variable"),
        NO_LOOP_INFO("no loop descriptor");

        public final String _why;
        Reason(String why) { _why = why; }
    }

    public static final class Choice {
        public final NewNode _allocation;
        public final FunNode _function;
        public final long _bytes; // -1 when the size is not known.
        public final EnumSet<Reason> _reasons = EnumSet.noneOf(Reason.class);

        private Choice(NewNode alloc) {
            _allocation = alloc;
            _function = PointsTo.function(alloc);
            _bytes = alloc.size()._type instanceof TypeInteger size && size.isConstant() && size.value()>=0
                ? size.value() : -1;
        }
        public boolean fixedStack() { return _reasons.isEmpty(); }
        public FunNode frame() { return fixedStack() ? _function : null; }
    }

    public final AllocationSignatures _signatures;
    public final IdentityHashMap<NewNode,Choice> _choices = new IdentityHashMap<>();
    public final ArrayList<Choice> _order = new ArrayList<>();

    public AllocationChoices(PointsTo points, AllocationSignatures signatures) {
        _signatures = signatures;
        // Reuse the allocation inventory already needed by PointsTo. A missing
        // signature must still produce a reported choice, never disappear.
        for( Node n : points._sites.keySet() )
            if( n instanceof NewNode alloc ) {
                Choice choice = new Choice(alloc);
                _choices.put(alloc,choice);
                _order.add(choice);
            }
        _order.sort(Comparator.comparingInt(c -> c._allocation._nid));

        // Traverse each signature boundary once, not once per allocation.
        IdentityHashMap<FunNode,Reach> reach = new IdentityHashMap<>();
        for( var sig : signatures._order ) reach.put(sig._fun,new Reach(sig));
        for( Choice choice : _order ) {
            if( choice._bytes<0 ) choice._reasons.add(Reason.VARIABLE_SIZE);
            var loop = choice._allocation.cfg0()._ltree;
            if( loop==null ) choice._reasons.add(Reason.NO_LOOP_INFO);
            else if( !(loop._head instanceof StartNode) ) choice._reasons.add(Reason.REPEATED);
            var sig = signatures._functions.get(choice._function);
            TVPtr ptr = sig==null ? null : sig.value(choice._allocation);
            if( ptr==null ) {
                choice._reasons.add(Reason.NO_SIGNATURE);
                continue;
            }
            if( !sig.complete() ) choice._reasons.add(Reason.INCOMPLETE);
            Reach roots = reach.get(choice._function);
            if( roots._input.contains(ptr) ) choice._reasons.add(Reason.INPUT_OR_STATIC);
            if( roots._result.contains(ptr) ) choice._reasons.add(Reason.RETURNED);
            if( roots._retained.contains(ptr) ) choice._reasons.add(Reason.RETAINED);
        }
    }

    // Follow fields OUTWARD from roots whose lifetimes can exceed this frame.
    // A local scanner pointing to a borrowed input does not make the scanner
    // reachable from that input. Use variable identity, not NewNode provenance:
    // fresh call instances can share a site ID while remaining independent.
    private static final class Reach {
        final HashSet<TVar> _input = new HashSet<>(), _result = new HashSet<>(), _retained = new HashSet<>();
        Reach(AllocationSignatures.Signature sig) {
            add(sig._type.input(),_input);
            TVStruct output = (TVStruct)sig._type.result();
            add(output.field("return"),_result);
            for( int i = 1; ; i++ ) {
                TVar root = output.field("retain"+i);
                if( root==null ) break;
                add(root,_retained);
            }
        }
        private static void add(TVar root, HashSet<TVar> seen) {
            if( root==null ) return;
            ArrayList<TVar> work = new ArrayList<>();
            work.add(root);
            while( !work.isEmpty() ) {
                TVar value = work.removeLast().find();
                if( !seen.add(value) ) continue;
                for( int i = 0; i<value.nArgs(); i++ ) {
                    TVar child = value.arg(i);
                    if( child!=null ) work.add(child);
                }
            }
        }
    }

    public int fixedCount() {
        int count = 0;
        for( Choice choice : _order ) if( choice.fixedStack() ) count++;
        return count;
    }

    @Override public String toString() {
        SB out = new SB().p("Allocation choices (diagnostic; function-frame fixed slots only)\n");
        for( Choice choice : _order ) {
            out.p("New#").p(choice._allocation._nid).p(' ').p(choice._allocation._ts._name)
                .p(" in ").p(choice._function==null ? "?" : choice._function._name).p(": ");
            if( choice.fixedStack() )
                out.p("stack, fixed size ").p(choice._bytes).p(" bytes, frame ").p(choice.frame()._name);
            else {
                out.p("no lifetime choice figured out: ");
                boolean first = true;
                for( Reason reason : choice._reasons ) {
                    if( !first ) out.p("; ");
                    out.p(reason._why);
                    first = false;
                }
            }
            out.p('\n');
        }
        int fixed = fixedCount();
        return out.p("Total: ").p(_order.size()).p(", fixed stack: ").p(fixed)
            .p(", no lifetime choice: ").p(_order.size()-fixed).p('\n').toString();
    }
}
