package com.seaofnodes.simple.codegen;

import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.*;

import java.util.*;

/** Flow-insensitive, field-sensitive, inclusion-based points-to analysis.
 *  One abstract site per NewNode; calls share their callee's facts (context
 *  sensitivity comes from earlier inlining).  Fields use weak updates and array
 *  indices share one field.
 *  <p></p>
 *  This is a Points-To analysis pass: it does not edit the graph; it does not
 *  decide object lifetimes, nor dictate malloc/free placement - those decisions
 *  build from this analysis.
 *  <p></p>
 *  Points-to facts only grow.  Reading a fact registers a dependency; changing it
 *  schedules its readers.  Loads/stores discover field dependencies as their
 *  bases grow.  "Unknown" denotes storage outside the local Site collection.
 *  Unloaded and native callees conservatively escape reference arguments and
 *  return unknown storage or compatible escaped sites.
 */
public final class PointsTo {
    private final CodeGen _code;

    // ---------------------------------
    // Things that can be pointed-at; a NewNode allocation or a static pre-
    // initialized Constant (basically a NewNode moved to program startup).
    public static final class Site {
        public final Node _node; // NewNode or static ConstantNode
        // Each field has its own set of things it points to.  This array is
        // indexed by Field index; it may be null if there are no reference
        // fields; each element can be null if e.g. its a non-pointer, OR if no
        // points-to info is discovered.
        public final Points[] _byFld;
        // A Site is an allocated TypeStruct, with all reference fields
        // holding points-to info
        private Site(Node n) {
            _node = n;
            TypeStruct ts = type();
            Points[] byFld = null;
            if( ts._fields != null )
                for( int fx=0; fx<ts._fields.length; fx++ )
                    if( reference(ts._fields[fx]._t) )
                        { byFld = new Points[ts._fields.length]; break; }
            _byFld = byFld;
        }

        public String name() { return (_node instanceof NewNode ? "new#" : "static#")+_node._nid; }
        public int nid() { return _node._nid; }
        public TypeStruct type() {
            return _node instanceof NewNode nnn ? nnn._ts : ((TypeMemPtr)(_node._type))._obj;
        }


        // Test access
        public Points field(String name) {
            if( _byFld==null ) return null;
            int fx = type().find(name);
            return fx<0 ? null : _byFld[fx];
        }

        // Return Site outgoing points-to on the field's alias.
        Points field( int alias ) {
            if( _byFld==null ) return null;
            assert alias>1;
            int fx = type().findAlias(alias);
            if( fx<0 || !reference(type().at(fx)._t) ) return null;
            Points field = _byFld[fx];
            if( field==null )
                _byFld[fx] = field = new Points();
            return field;
        }

        @Override public String toString() { return str(new SB()).toString(); }
        public SB str( SB sb ) {
            TypeStruct ts = type();
            sb.p(name()).p(':').p(ts._name);
            FunNode fun = function(_node);
            if( fun!=null ) sb.p(" in ").p(fun._name);
            if( _node instanceof NewNode alloc ) sb.p(" bytes=").p(alloc.size()._type.toString());
            sb.p('\n');
            // Print field breakdown
            if( _byFld !=null )
                for( int fx=0; fx<_byFld.length; fx++ ) {
                    Points fld = _byFld[fx];
                    if( fld!=null ) {
                        sb.p("  .").p(ts._fields[fx]._fname).p(" -> ");
                        fld.strSite(sb).p('\n');
                    }
                }
            return sb;
        }
    }

    // All allocation Sites by Node
    public final IdentityHashMap<Node,Site> _sites = new IdentityHashMap<>();
    private Site site(Node n) { Site site = new Site(n); _sites.put(n,site); return site; }

    // ---------------------------------
    // Outgoing edge structure; all the things a Node might point to.  This is
    // treated as an extra field on Nodes, found by HashMap lookup instead of
    // field name.
    public static final class Points {
        // All the Sites we point to.  This changes during solving as we
        // discover more points-to relations
        public final HashSet<Site> _sites = new HashSet<>();

        // Might point to storage not represented in the Site collection.
        public boolean _unknown;

        // HashSet of readers of this PointsTo; if this Points changes, these
        // readers hit the worklist.  Identity is required: Node.hashCode
        // caches the GVN lock.
        private IdentityHashMap<Node,String> _readers;
        Points addDep( Node dep ) {
            if( _readers==null ) _readers = new IdentityHashMap<>();
            _readers.put(dep,"");
            return this;
        }

        private Points() { }

        // A half-dozen variants of merge()
        //
        // Have a Point, merge the Point._unknown and all Point._sites.
        // Have a HashSet<Site> instead.
        // Have a Type, filter by Type.
        // Have a WorkList, add changes if progress.

        // Merge Site into our existing Sites, return true if progress
        boolean merge( Site site ) { return _sites.add(site); }

        // Merge and push changes to worklist
        void merge( Site site, WorkList<Node> work ) {
            if( merge(site) )
                changed(work);
        }

        // Merge all the Points-to with the correct Type, returning progress
        boolean merge( Points p, Type t ) {
            boolean progress = !_unknown && p._unknown && (_unknown = true);
            for( Site site : p._sites )
                if( t==null || site.type().isa(t) )
                    progress |= _sites.add(site);
            return progress;
        }

        // Merge all the Points-to, ignoring Type, returning progress
        boolean merge( Points p ) { return merge(p,(Type)null); }

        // Merge Points into self Points; queue readers if progress
        void merge( Points p, WorkList<Node> work ) {
            if( merge(p,(Type)null) )
                changed(work);
        }

        // Queue readers for the worklist
        void changed( WorkList<Node> work ) {
            if( _readers != null )
                for( Node n : _readers.keySet() )
                    work.push(n);
        }

        // Do we Point-to this particular site>
        public boolean contains(Site site) {
            return _sites.contains(site);
        }

        // Sites, as a TypeSet
        public TypeSet sites() {
            TypeSet ts = TypeSet.EMPTY;
            for( Site site : _sites )
                ts = ts.with(site._node._nid,false);
            return ts;
        }


        @Override public String toString() { return str(new SB(),null).toString(); }
        public SB str( SB sb, Node n ) {
            if( n != null ) {
                sb.p("#").p(n._nid).p(' ').p(n.label());
                FunNode fun = function(n);
                if( fun!=null ) sb.p(" in ").p(fun._name);
            }
            return strSite(sb.p(" => ")).p('\n');
        }

        SB strSite( SB sb ) {
            sb.p('{');
            for( Site site : _sites.stream().sorted(Comparator.comparingInt(Site::nid)).toList() )
                sb.p(site.name()).p(", ");
            if( _unknown )
                sb.p("...");
            else if( !_sites.isEmpty() )
                sb.unchar(2);
            return sb.p('}');
        }
    }

    // Map from a Node to what it might point-to
    public final IdentityHashMap<Node,Points> _points = new IdentityHashMap<>();

    // Set or add points-to from a Node
    private Points points(Node n) {  return _points.computeIfAbsent( n, k -> new Points() );  }
    public  Points getPts(Node n) {  return _points.get(n); }


    // All local allocations that escape
    public final Points _escapes;


    // ---------------------------------
    // Worklist; iterate to a solution
    private final WorkList<Node> _work = new WorkList<>();
    private final WorkList<Node> _escapeWork = new WorkList<>();

    // TypePtr is a mix of TypeMemPtr and TypeFunPtr; disallowed from following
    // it to the pointed-at memory
    private static boolean reference(Type type) {
        if( type.isHigh() ) return false;
        if( type instanceof TypeMemPtr ) return true;
        if( type instanceof TypeTuple tt && tt._types.length==3 && tt.ret() instanceof TypeMemPtr ) return true;
        return false;
    }

    private static boolean constraint(Node n) {
        return !n._type.isHigh() && (reference(n._type) || n instanceof CallEndNode ||
            n instanceof SummaryNode || n instanceof PtrToIntNode ||
            (n instanceof StoreNode st && reference(st.val()._type)));
    }

    public PointsTo(CodeGen code) {
        _code = code;
        _escapes = new Points();
        _escapes._unknown = true;

        // Establish the finite object universe before solving any constraints.
        code._start.walk(n -> {
            if( n instanceof NewNode ) {
                // Make new memory, without pointing to it
                site(n);

            } else if( reference(n._type) ) {
                // Node n points-to something
                points(_work.push(n));
                // ConstantNodes imply some memory was pre-allocated at
                // start time (unlike NewNodes, which make new every time)
                if( n instanceof ConstantNode && n._type.isConstant() )
                    getPts(n).merge(site(n));

            } else if( constraint(n) ) {
                // Includes Calls and Summaries that call external functions
                // and escape all arguments, even if they do not return a reference.
                _work.push(n);
            }

            return null;
        });

        // Solve the points-to
        solve();
    }

    // Solve the points-to; classic Monotone Analysis Framework
    private void solve() {
        Node n;
        while( (n = _work.pop()) != null )
            transfer( n );
    }

    // Read the Points-to for some other Node, which means we become dependent
    // on that other node.
    private Points read(Node node, Node dep) {
        return points(node).addDep(dep);
    }

    // Transfer functions: update the Points-to for `n` by looking at neighbors.
    // No IR edits here, this is just an analysis phase.
    // Monotonic: only adds edges.
    // Updates the worklist for changes.
    private void transfer(Node n) {
        switch( n ) {
        case StoreNode store when store.val()._type instanceof TypeMemPtr -> {
            Points bases = read(store.ptr(),n), src = read(store.val(),n);
            for( Site site : bases._sites ) {
                Points field = site.field(store._alias);
                if( field!=null )
                    field.merge(src,_work);
            }
            if( bases._unknown ) escape(src,n);
        }

        case CallEndNode cend -> cend(cend);
        case SummaryNode sum -> {
            FunNode fun=(FunNode)sum.in(0);
            escapeCallArgs(sum,firstArgument(fun.sig()),2+fun.sig().nargs(),sum);
            if( reference(sum._type) ) unknownResult(sum,((TypeTuple)sum._type).ret());
        }
        case ReturnNode ret -> {
            if( reference(ret.expr()._type) ) {
                Points result = read(ret.expr(),n);
                points(n).merge(result, _work);
                if( ret.fun().unknownCallers() ) escape(result,n);
            }
        }
        case ConstantNode con -> { // Constant static memory already handled
            assert n._type instanceof TypeMemPtr;
            // Constant non-constants are the default argument from an unknown
            // caller; means any escaped allocation of the correct type might
            // come in here
            if( !n._type.isConstant() && points(n).merge(_escapes.addDep(n),((TypeMemPtr)n._type)._obj) )
                points(n).changed(_work);
        }

        case PhiNode phi -> {
            boolean progress = false;
            Points dst = points(n);
            for( int i = 1; i<n.nIns(); i++ ) {
                if( phi.region().in(i)._type.isHigh() ) continue;
                if( phi.in(i)._type==Type.NIL ) continue; // null does not point to anything
                if( phi.in(i)._type.isHigh() ) continue; // Never-exit as a TOP here
                // Unknown-caller memory carries the escape bound, not a
                // pointer value. TypeCheck diagnoses other malformed inputs.
                if( reference(phi.in(i)._type) ) progress |= dst.merge(read(phi.in(i),n));
                // If getting from the unknown caller, might get all the escapes
                if( phi instanceof ParmNode && i==1 && phi.region().in(i) instanceof StartNode )
                    progress |= dst.merge(_escapes.addDep(phi),((TypeMemPtr)phi._type)._obj);
            }
            if( progress ) dst.changed(_work);
        }

        case LoadNode load -> {
            boolean progress = false;
            Points dst = points(n);
            Points bases = read(load.ptr(),n);
            for( Site site : bases._sites ) {
                Points field = site.field(load._alias);
                if( field!=null ) progress |= dst.merge(field.addDep(n));
            }
            if( bases._unknown )
                // Loading from an unknown; dst includes all escapees of the correct type
                progress |= dst.merge(_escapes.addDep(load), ((TypeMemPtr)load._type)._obj );
            if( progress ) dst.changed(_work);
        }

        case ProjNode proj -> {
            switch( proj.in(0) ) {
            case NewNode     nnn  -> { assert proj._idx==0;  points(n).merge( _sites.get(nnn), _work ); }
            case CallEndNode cend -> { assert proj._idx==2;  points(n).merge(read(cend,n), _work ); }
            case SummaryNode sum  -> { assert proj._idx==2;  points(n).merge(read(sum,n),_work);  }
            case StartNode start -> unknownResult(n,n._type);
            default -> throw Utils.TODO("points-to projection: "+proj.in(0).getClass().getSimpleName());
            };
        }

        case ReadOnlyNode  ro    -> forward(ro);
        case GuardNode     guard -> forward(guard);
        case ConstructNode con   -> forward(con);
        case InitViewNode  view  -> forward(view);
        case ConvertNode conv -> {
            if( reference(conv.in(1)._type) ) forward(conv);
        }
        case ArrayInitNode init  -> points(n).merge(read(init.in(2),n),_work);
        case PtrToIntNode raw -> escape(read(raw.in(1),raw),raw);
        default ->
            throw Utils.TODO("transfer: "+n.getClass().getSimpleName());
        }
    }

    private void forward(Node n) {
        if( reference(n.in(1)._type) ) points(n).merge(read(n.in(1),n),_work);
    }

    private void cend(CallEndNode cend) {
        CallNode call = cend.call();
        if( Intrinsic.pure(call) ) return;
        if( !(call.fptr()._type instanceof TypeFunPtr fp) ) return; // TypeCheck diagnoses bad calls.
        // Calls unknown functions?
        boolean unknown = !fp.fidxs().isFinite();

        if( !(cend._type instanceof TypeTuple state) ) return;
        Type result = state.ret();

        // Can be here for Calls returning non-references, but to escaping functions
        Points p = reference(result) ? points(cend) : null;
        boolean progress = false;
        // Walk target functions
        for( int fidx=nextTarget(fp.fidxs(),0); fidx>=0; fidx=nextTarget(fp.fidxs(),fidx) ) {
            FunNode fun = _code._link(fidx);
            if( fun==null || fun._extern || fun.summary()!=null ) unknown=true;
            else if( p!=null ) {
                progress |= p.merge(read(fun.ret(),cend));
            }
        }

        if( unknown ) {
            // Might return some unknown allocation
            if( p!=null ) unknownResult(cend,result);
            // All arguments escape as well
            escapeCallArgs(call,firstArgument(fp),call.nIns()-1,cend);
        }
        if( progress )  p.changed(_work);
    }

    private static int firstArgument(TypeFunPtr sig) {
        return sig.nargs()>0 && sig.arg(0)==TypePtr.PTR ? 3 : 2;
    }

    private int nextTarget(TypeSet targets, int after) {
        return targets.isFinite() ? targets.next(after) : targets.nextKnown(after,_code._linker.len());
    }

    private void unknownResult(Node n, Type type) {
        if( type instanceof TypeMemPtr ptr && points(n).merge(_escapes.addDep(n),ptr._obj) )
            points(n).changed(_work);
    }

    // Summary inputs end at the signature's last argument; later FunPtrs are
    // call dependencies, not arguments. Calls end before their target input.
    private void escapeCallArgs(Node call, int first, int end, Node dep) {
        for( int i=first; i<end; i++ )
            if( reference(call.in(i)._type) ) escape(read(call.in(i),dep),dep);
    }

    private void escape(Points roots, Node dep) {
        _escapeWork.clear();
        for( Site site : roots._sites ) _escapeWork.push(site._node);
        boolean progress=false;
        Node n;
        while( (n=_escapeWork.popOnce())!=null ) {
            Site site=_sites.get(n);
            progress |= _escapes.merge(site);
            if( site._byFld==null ) continue;
            for( Field fld : site.type()._fields ) {
                Points field=site.field(fld._alias);
                if( field==null ) continue;
                // Watch empty fields too: a later Store can extend this graph
                // after the base site has already entered the escape set.
                field.addDep(dep);
                for( Site child : field._sites ) _escapeWork.push(child._node);
            }
        }
        if( progress ) _escapes.changed(_work);
    }


    // ---------------------------------
    /** Explicit test/debug check before later phases rewrite the graph.
     *  Normal compilation does not pay for this walk. */
    public boolean verify() {
        String before = toString();
        _code._start.walk( n -> {
                if( constraint(n) ) _work.push(n);
                return null;
            });
        solve();

        return before.equals(toString());
    }

    // Diagnostic only: unpinned points and global constants have no local CFG.
    public static FunNode function(Node node) {
        CFGNode cfg = node instanceof CFGNode c ? c : node.cfg0();
        return cfg==null ? null : cfg.fun();
    }

    @Override public String toString() {
        SB out = new SB("Points-to\n");
        // All allocation sites
        for( Site site : _sites.values().stream().sorted(Comparator.comparingInt(Site::nid)).toList() )
            site.str(out);
        _escapes.str(out.p("Escapes: "),null);
        // All Nodes' points-to
        for( Node n : _points.keySet().stream().sorted(Comparator.comparingInt(n -> n._nid)).toList() )
            getPts(n).str(out,n);

        return out.toString();
    }
}
