package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.TypeInteger;
import com.seaofnodes.simple.type.TypeMem;
import com.seaofnodes.simple.type.TypeMemPtr;
import com.seaofnodes.simple.type.Type;
import com.seaofnodes.simple.type.TypeSet;
import com.seaofnodes.simple.type.TypeStruct;
import com.seaofnodes.simple.type.Field;
import org.junit.Test;
import static org.junit.Assert.*;

public class BulkMemPhiTest {
    @Test public void testJoinedPrivateSliceSurvivesBulkPhi() {
        for( boolean borrow : new boolean[]{false,true} ) {
            CodeGen code=new CodeGen("");
            code._phase=CodeGen.Phase.Lower;
            Field field=Field.make("count",TypeInteger.I32,55,false);
            TypeStruct shape=TypeStruct.make("JoinedCount",false,field);
            Node defaults=code.con(TypeMem.START);
            Node priv=code.con(TypeMem.makePrivate(shape));
            MemJoinNode joined=new MemJoinNode(null,defaults)
                .join(field,defaults,priv,code.con(TypeMemPtr.make(shape)),borrow).init();
            Node ctrl=new CProjNode(code._start,0,"Ctrl").init();
            Node iff=new IfNode(ctrl,code.con(TypeInteger.BOOL)).init();
            RegionNode region=new RegionNode(null,null,
                new CProjNode(iff,0,"True").init(),
                new CProjNode(iff,1,"False").init()).init();
            BulkMemPhiNode bulk=new BulkMemPhiNode("$mem",region,joined,defaults).init();
            // The public input equals the default, but the private update must
            // still be split out before the bulk Phi bypasses the join.
            MemJoinNode split=(MemJoinNode)bulk.idealize();
            assertTrue(split.hasAlias(55));
            assertTrue(((BulkMemPhiNode)split.pub()).isSplit(55));
            assertEquals(55,((TypeMem)split.alias(55)._type)._alias);
        }
    }

    @Test public void testHighMemoryArmKeepsEscapeBound() {
        CodeGen code = new CodeGen("");
        code._phase = CodeGen.Phase.Lower;
        code.recordPublicAliases(TypeStruct.make("Visible",false,Field.make("method",Type.BOTTOM,55,true)));
        Node defaults = code.con(TypeMem.START);
        Node method = code.con(TypeMem.make(55,Type.BOTTOM,false,false,false,TypeSet.of(4),TypeSet.EMPTY));
        MemJoinNode fields = new MemJoinNode(null,defaults);
        fields.alias(55,method);
        fields.init();
        Node ctrl = new CProjNode(code._start,0,"Ctrl").init();
        NeverNode never = new NeverNode(1.2f,ctrl).init();
        RegionNode region = new RegionNode(null,null,
            new CProjNode(never,0,"True").init(),
            new CProjNode(never,1,"False").init()).init();
        BulkMemPhiNode bulk = new BulkMemPhiNode("$mem",region,fields,code.con(Type.TOP)).init();
        MemJoinNode split = (MemJoinNode)bulk.idealize();
        assertTrue("Splitting a synthetic exit must not widen memory",split._type.isa(bulk._type));
        assertSame(TypeSet.of(4),((TypeMem)split.alias(55)._type)._escFs);
    }

    @Test public void testUnescapedSliceKeepsItsOwnEscapes() {
        CodeGen code = new CodeGen("");
        code._phase = CodeGen.Phase.Lower;
        Node defaults = code.con(TypeMem.START);
        Node method = code.con(TypeMem.make(55,Type.BOTTOM,false,false,false,TypeSet.of(4),TypeSet.EMPTY));
        MemJoinNode fields = new MemJoinNode(null,defaults);
        fields.alias(55,method);
        fields.init();
        assertSame("A private unescaped slice does not publish its contents",
                   TypeSet.EMPTY,((TypeMem)fields._type)._escFs);
        Node ctrl = new CProjNode(code._start,0,"Ctrl").init();
        Node iff = new IfNode(ctrl,code.con(TypeInteger.BOOL)).init();
        RegionNode region = new RegionNode(null,null,
            new CProjNode(iff,0,"True").init(),
            new CProjNode(iff,1,"False").init()).init();
        BulkMemPhiNode bulk = new BulkMemPhiNode("$mem",region,fields,defaults).init();
        MemJoinNode split = (MemJoinNode)bulk.idealize();
        Node precise = split.alias(55);
        assertTrue("A new slice must not inherit an escape bound that excludes its method",
                   precise.compute().isa(precise._type));
        precise.peephole();
        assertTrue(((TypeMem)precise._type)._escFs.contains(4));
    }

    @Test public void testPublicOrReachableSlicePublishesContents() {
        CodeGen code = new CodeGen("");
        code._phase = CodeGen.Phase.Opto;
        code.recordPublicAliases(TypeStruct.make("Visibility",false,
            Field.make("method",Type.BOTTOM,55,true),Field.make("_method",Type.BOTTOM,56,true)));
        for( int alias : new int[]{55,56} ) {
            Node method = code.con(TypeMem.make(alias,Type.BOTTOM,false,false,false,TypeSet.of(4),TypeSet.EMPTY));
            for( boolean reachable : new boolean[]{false,true} ) {
                Node defaults = code.con(TypeMem.START.makeFrom(TypeSet.EMPTY,reachable ? TypeSet.of(alias) : TypeSet.EMPTY));
                MemJoinNode fields = new MemJoinNode(null,defaults);
                fields.alias(alias,method);
                fields.init();
                assertEquals(alias==55 || reachable,((TypeMem)fields._type)._escFs.contains(4));
                assertTrue(((TypeMem)fields.alias(alias)._type)._escFs.contains(4));
            }
        }
    }

    // Reduced from Capitalize's Lower-phase failure. A precise MemJoin slot
    // may still be supplied by bulk memory which covers the requested alias.
    @Test public void testBulkInPreciseSlot() {
        CodeGen code=new CodeGen("");
        code._phase=CodeGen.Phase.Lower;
        Node m0=code.con(TypeMem.START), m1=code.con(TypeMem.BOT);
        Node ctrl=new CProjNode(code._start,0,"Ctrl").init();
        Node iff=new IfNode(ctrl,code.con(TypeInteger.BOOL)).init();
        RegionNode region=new RegionNode(null,null,
            new CProjNode(iff,0,"True").init(),
            new CProjNode(iff,1,"False").init()).init();
        BulkMemPhiNode bulk=new BulkMemPhiNode("$mem",region,m0,m1).init();
        // A later init check proves its call arm dead. Its precise Phi can
        // collapse before the surrounding aggregate gets another peephole.
        RegionNode done=new RegionNode(null,null,region,code.XCTRL).init();
        MemPhiNode precise=new MemPhiNode("$4",4,done,bulk,m1).init();
        MemJoinNode merge=new MemJoinNode(null,m0);
        merge.alias(4,precise);
        merge.init();
        Node folded=precise.peepholeOpt();
        assertSame(bulk,folded);
        precise.subsume(folded);

        assertFalse(bulk.isSplit(4));
        assertSame(bulk,merge.alias(4));
        // Splitting this still-covered alias must tolerate the direct bulk use.
        Node mem = bulk.idealize();
        bulk.subsume(mem);
    }
}
