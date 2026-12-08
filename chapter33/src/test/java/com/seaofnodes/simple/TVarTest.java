package com.seaofnodes.simple;

import com.seaofnodes.simple.tvar.*;
import com.seaofnodes.simple.type.TypeSet;
import org.junit.Test;
import static org.junit.Assert.*;

public class TVarTest {
    @Test public void testPointerSitesAndRecursiveFresh() {
        TVLeaf a = new TVLeaf(), b = new TVLeaf();
        TVPtr left = new TVPtr(TypeSet.of(10),row("next",a,null));
        TVPtr right = new TVPtr(TypeSet.of(20),row("next",b,null));
        a.unify(left);
        b.unify(right);
        left.unify(right);
        assertSame(TypeSet.of(10,20),left.sites());
        assertSame(left.find(),struct(left.target()).field("next"));
        TVPtr copy = (TVPtr)left.fresh();
        copy.unify(new TVPtr(TypeSet.of(30),new TVLeaf()));
        assertSame(TypeSet.of(10,20,30),copy.sites());
        assertSame(TypeSet.of(10,20),left.sites());
        assertSame(copy.find(),struct(copy.target()).field("next"));
    }

    private static TVStruct row(String field, TVar value, TVar rho) {
        return new TVStruct(new String[]{field},new TVar[]{value},rho);
    }
    private static TVStruct empty() { return new TVStruct(new String[0],new TVar[0]); }
    private static TVBase base(TVar var) { return (TVBase)var.find(); }
    private static TVStruct struct(TVar var) { return (TVStruct)var.find(); }

    private static void fails(String message, Runnable action) {
        try { action.run(); fail("Expected "+message); }
        catch( IllegalArgumentException e ) { assertTrue(e.getMessage(),e.getMessage().contains(message)); }
    }

    @Test public void testLeafAndSiteSets() {
        TVLeaf a = new TVLeaf(), b = new TVLeaf();
        assertTrue(a.unify(b));
        assertTrue(b.unify(new TVBase(3)));
        assertTrue(a.unify(new TVBase(7)));
        assertSame(a.find(),b.find());
        assertSame(TypeSet.of(3,7),base(a).sites());
        assertFalse(a.unify(b));
        fails("finite",() -> new TVBase(TypeSet.FULL));
    }

    @Test public void testFreshPreservesSharingAndSeparatesCalls() {
        TVLeaf a = new TVLeaf();
        TVLambda signature = new TVLambda(new TVPtr(a),new TVPtr(a));
        TVLambda first = (TVLambda)signature.fresh();
        TVLambda second = (TVLambda)signature.fresh();
        TVPtr input = (TVPtr)first.input(), output = (TVPtr)first.result();
        assertSame(input.target(),output.target());
        input.target().unify(new TVBase(11));
        assertSame(TypeSet.of(11),base(output.target()).sites());
        assertTrue(((TVPtr)second.input()).target() instanceof TVLeaf);
        assertSame(a,((TVPtr)signature.input()).target());
        assertSame(a,((TVPtr)signature.result()).target());
    }

    @Test public void testFreshCopiesMutableBaseContainer() {
        TVBase original = new TVBase(2);
        TVBase copy = (TVBase)original.fresh();
        assertNotSame(original,copy);
        assertSame(original.sites(),copy.sites());
        copy.unify(new TVBase(5));
        assertSame(TypeSet.of(2),original.sites());
        assertSame(TypeSet.of(2,5),copy.sites());
    }

    @Test public void testSameSiteDoesNotMergeOldAndNewObjects() {
        TVLambda replacement = new TVLambda(new TVBase(9),new TVBase(9));
        TVLambda call = (TVLambda)replacement.fresh();
        assertSame(base(call.input()).sites(),base(call.result()).sites());
        assertNotSame(call.input(),call.result());
        assertNotSame(replacement.input(),call.input());
        assertNotSame(replacement.result(),call.result());
    }

    @Test public void testRecursiveFreshAndUnify() {
        TVLeaf a = new TVLeaf(), b = new TVLeaf();
        TVStruct left = new TVStruct(new String[]{"next","value"},
            new TVar[]{new TVPtr(a),new TVBase(1)});
        TVStruct right = new TVStruct(new String[]{"value","next"},
            new TVar[]{new TVBase(2),new TVPtr(b)});
        a.unify(left);
        b.unify(right);
        TVStruct copy = (TVStruct)left.fresh();
        assertNotSame(left,copy);
        assertSame(copy,((TVPtr)copy.field("next")).target());
        assertEquals(left.toString(),copy.toString());
        left.unify(right);
        assertSame(left.find(),right.find());
        assertSame(left.find(),((TVPtr)left.field("next")).target());
        assertSame(TypeSet.of(1,2),base(left.field("value")).sites());
        assertSame(TypeSet.of(1),base(copy.field("value")).sites());
        assertFalse(left.unify(right));
    }

    @Test public void testRecursiveParentsCanUnifyThroughChildren() {
        TVLeaf a = new TVLeaf(), b = new TVLeaf();
        TVPtr pa = new TVPtr(a), pb = new TVPtr(b);
        TVLambda left = new TVLambda(pa,new TVBase(1));
        TVLambda right = new TVLambda(pb,new TVBase(2));
        a.unify(right);
        b.unify(left);
        left.unify(right);
        assertSame(left.find(),right.find());
        assertSame(pa.find(),pb.find());
        assertSame(left.find(),pa.target());
        assertSame(TypeSet.of(1,2),base(left.result()).sites());
    }

    @Test public void testFreshNonGenericGraph() {
        TVLeaf owner = new TVLeaf();
        TVStruct global = row("next",new TVPtr(owner),null);
        owner.unify(global);
        TVLeaf local = new TVLeaf();
        TVLambda signature = new TVLambda(global,local);
        TVLambda call = (TVLambda)signature.fresh(global);
        assertSame(global,call.input());
        assertNotSame(local,call.result());
        assertSame(global,((TVPtr)struct(call.input()).field("next")).target());
    }

    @Test public void testFreshCanShareWithDestination() {
        // The AA criss-cross case: retain the non-generic leaf while copying
        // the enclosing structure, then unify the copy into that leaf.
        TVLeaf a = new TVLeaf();
        TVStruct original = row("next",a,null);
        TVStruct copy = (TVStruct)original.fresh(a);
        copy.unify(a);
        assertSame(copy.find(),copy.field("next"));
        assertSame(copy.find(),original.field("next"));
        assertNotSame(original.find(),copy.find());
    }

    @Test public void testQualifiedLabelsAndOrder() {
        TVLeaf p = new TVLeaf(), q = new TVLeaf();
        TVStruct lhs = new TVStruct(new String[]{"P.buf","Q.buf"},new TVar[]{p,q});
        TVStruct rhs = new TVStruct(new String[]{"Q.buf","P.buf"},
            new TVar[]{new TVBase(20),new TVBase(10)});
        lhs.unify(rhs);
        assertSame(TypeSet.of(10),base(p).sites());
        assertSame(TypeSet.of(20),base(q).sites());
        assertNotSame(p.find(),q.find());
        assertNull(lhs.field("buf"));
        fails("Missing row fields",() -> row("P.buf",new TVLeaf(),null).unify(empty()));
        fails("Duplicate row label",() -> new TVStruct(new String[]{"x","x"},
            new TVar[]{new TVLeaf(),new TVLeaf()}));
    }

    @Test public void testReplacementSignaturePreservesRho() {
        TVLeaf old = new TVLeaf(), rho = new TVLeaf();
        TVLambda signature = new TVLambda(row("P.buf",old,rho),row("P.buf",new TVBase(99),rho));
        assertEquals("{{[P.buf -> V2] | rho3} -> {[P.buf -> sites[ 99]] | rho3}}",signature.toString());
        TVLambda call = (TVLambda)signature.fresh();
        TVStruct input = struct(call.input()), output = struct(call.result());
        assertSame(input.rho(),output.rho());
        input.unify(new TVStruct(new String[]{"P.buf","Q.saved"},
            new TVar[]{new TVBase(4),new TVBase(8)}));
        assertSame(TypeSet.of(4),base(input.field("P.buf")).sites());
        assertSame(TypeSet.of(99),base(output.field("P.buf")).sites());
        assertSame(input.field("Q.saved"),output.field("Q.saved"));
        assertFalse(output.isOpen());
        assertTrue(struct(signature.input()).isOpen());
        assertNull(struct(signature.result()).field("Q.saved"));
        assertSame(old,struct(signature.input()).field("P.buf"));
        // A subsequent consumer learns the replacement and the same remainder.
        TVLeaf result = new TVLeaf(), rest = new TVLeaf();
        TVLambda consumer = new TVLambda(row("P.buf",result,rest),result);
        output.unify(consumer.input());
        assertSame(TypeSet.of(99),base(consumer.result()).sites());
        assertSame(output.field("Q.saved"),struct(rest).field("Q.saved"));
    }

    @Test public void testOpenRowsExchangeMissingFields() {
        TVLeaf r = new TVLeaf(), s = new TVLeaf();
        TVStruct left = row("P.buf",new TVBase(1),r);
        TVStruct right = row("Q.buf",new TVBase(2),s);
        left.unify(right);
        assertSame(left.find(),right.find());
        assertSame(TypeSet.of(2),base(struct(r).field("Q.buf")).sites());
        assertSame(TypeSet.of(1),base(struct(s).field("P.buf")).sites());
        assertSame(struct(r).rho(),struct(s).rho());
        struct(r).rho().unify(row("Z.buf",new TVBase(3),null));
        assertSame(left.field("Z.buf"),right.field("Z.buf"));
        assertFalse(left.isOpen());
        assertNull(struct(r).field("P.buf"));
    }

    @Test public void testRhoRejectsDuplicateFieldsAndWrongConstructors() {
        TVLeaf rho = new TVLeaf();
        row("P.buf",new TVLeaf(),rho);
        fails("Duplicate row label",() -> rho.unify(row("P.buf",new TVBase(1),null)));
        fails("Expected a row",() -> rho.unify(new TVBase(1)));
        TVLeaf shared = new TVLeaf();
        TVStruct left = row("P.buf",new TVLeaf(),shared);
        TVStruct right = row("Q.buf",new TVLeaf(),shared);
        fails("shared row rho",() -> left.unify(right));
    }

    @Test public void testRhoNameIsReservedAndPrinted() {
        TVStruct row = row("rho",new TVBase(1),new TVLeaf());
        assertTrue(row.toString().contains("[rho ->"));
        assertTrue(row.toString().endsWith(" | }"));
        TVPtr buf = new TVPtr(new TVStruct(new String[0],new TVar[0],new TVLeaf()));
        TVPtr self = new TVPtr(row("alias72:buf",buf,new TVLeaf()));
        TVLambda skip = new TVLambda(row("arg2",self,null),row("return",self,null));
        assertEquals("{{[arg2 -> V2=ptr([], {[alias72:buf -> _] | })]} -> {[return -> V2]}}",skip.toString());
        buf.unify(new TVPtr(TypeSet.of(2693),new TVLeaf()));
        var sites = new java.util.HashMap<Integer,String>();
        sites.put(2693,"New#2693");
        assertEquals("{{[arg2 -> V2=ptr([], {[alias72:buf -> ptr([New#2693])] | })]} -> {[return -> V2]}}",skip.toString(null,sites));
        fails("Reserved row label",() -> row(new String(TVStruct.RHO),new TVLeaf(),null));
    }

    @Test public void testCyclicRhoRejectedButRecursiveFieldsAllowed() {
        TVLeaf rho = new TVLeaf();
        TVStruct row = row("P.buf",new TVLeaf(),rho);
        fails("Cyclic row rho",() -> rho.unify(row));
        TVLeaf self = new TVLeaf();
        TVStruct recursive = row("next",self,null);
        self.unify(recursive);
        assertSame(recursive,recursive.field("next"));
        assertEquals("V0={[next -> V0]}",recursive.toString());
    }

    @Test public void testEmptyRowWrappersAndConstructorMismatch() {
        TVStruct closed = empty();
        TVStruct wrapper = new TVStruct(new String[0],new TVar[0],closed);
        wrapper.unify(closed);
        assertFalse(wrapper.isOpen());
        assertSame(wrapper.find(),closed.find());
        fails("Cannot unify",() -> new TVPtr(new TVLeaf()).unify(new TVBase(1)));
        TVLeaf a = new TVLeaf();
        new TVPtr(a).unify(new TVPtr(new TVBase(2)));
        assertSame(TypeSet.of(2),base(a).sites());
    }
}
