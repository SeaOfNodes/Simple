package com.seaofnodes.simple.codegen;

import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.node.cpus.x86_64_v2.SubX86;
import com.seaofnodes.simple.node.cpus.x86_64_v2.x86_64_v2;
import com.seaofnodes.simple.type.TypeInteger;
import static org.junit.Assert.*;

// Small scheduled machine graphs isolate register constraints from peepholes.
public class RegAllocTestSupport {
    private static final RegMask A = new RegMask(0), B = new RegMask(1);
    private static class Op extends MachConcreteNode {
        final RegMask _def, _use, _kill;
        final boolean _clone;
        Op(RegMask def, RegMask use, RegMask kill, boolean clone, Node... ins) {
            super(ins); _def=def; _use=use; _kill=kill; _clone=clone; _type=TypeInteger.BOT;
        }
        @Override public String op() { return "testOp"; }
        @Override public RegMask outregmap() { return _def; }
        @Override public RegMask regmap(int i) { return _use; }
        @Override public RegMask killmap() { return _kill; }
        @Override public boolean isClone() { return _clone; }
        @Override public Node copy() { return new Op(_def,_use,_kill,_clone,(Node)null); }
        @Override public void encoding(Encoding enc) { throw new AssertionError(); }
    }
    private static CodeGen graph() {
        CodeGen code = new CodeGen("");
        code._mach = new x86_64_v2(code);
        code._cfg.add(code._start);
        return code;
    }

    private static SplitNode testSplit(CodeGen code, MachNode def) {
        LRG lrg = new LRG((short)0,null);
        lrg._machDef = def;
        return code._mach.split(lrg,"test",(byte)0);
    }

    public static void uncoloredFixedNeighbor() throws Exception {
        CodeGen code = graph();
        RegAlloc alloc = new RegAlloc(code);
        Op def = new Op(new RegMask(3L),null,null,false,code._start);
        LRG lrg = alloc.newLRG(def,null);
        LRG neighbor = new LRG((short)99,null);
        neighbor._mask = A;
        lrg.addNeighbor(neighbor); // Uncolored, but its only possible color is A.
        var bias = IFG.class.getDeclaredMethod("biasColorNeighbors",RegAlloc.class,Node.class,RegMask.class);
        bias.setAccessible(true);
        assertEquals((short)1,bias.invoke(null,alloc,def,new RegMaskRW(3L,0L)));
    }

    public static void masks() {
        for( int reg : new int[]{0,63,64,65,127} ) {
            RegMask mask = new RegMask(reg);
            assertEquals(reg,mask.firstReg());
            assertEquals(1,mask.size());
        }
        assertEquals(-1,new RegMask(0L).firstReg());
        assertFalse(new RegMask(0L).size1());
        RegMask boundary = new RegMask(Long.MIN_VALUE,Long.MIN_VALUE|1);
        assertEquals(64,boundary.nextReg((short)63));
        assertEquals(127,boundary.nextReg((short)64));
        assertEquals(-1,boundary.nextReg((short)127));
    }

    public static void union() {
        CodeGen code = graph();
        Op use = new Op(null,B,null,false,code._start);
        LRG a = new LRG((short)1,null), b = new LRG((short)2,null);
        a._mask = new RegMask(3L);
        b._mask = new RegMask(6L);
        b.machUse(use,(short)2,true);
        LRG both = a.union(b);
        assertNotNull(both._mask);
        assertEquals(1,both._mask.firstReg());
        assertEquals(1,both._mask.size());
        assertSame(use,both._machUse);
        assertEquals(2,both._uidx);
    }

    public static void killWithoutResult() {
        CodeGen code = graph();
        Op def = new Op(A,null,null,false,code._start);
        new Op(null,null,A,false,code._start); // Clobbers A, produces no value.
        new Op(null,A,null,false,code._start,def);
        RegAlloc alloc = new RegAlloc(code);
        assertTrue(BuildLRG.run(0,alloc));
        assertFalse("A live value cannot survive a register kill",new IFG().build(0,alloc));
    }

    public static void nullUseMask() {
        CodeGen code = graph();
        Op def = new Op(A,null,null,false,code._start);
        new Op(null,null,A,false,code._start); // The dependency must not keep A live across this kill.
        new Op(null,null,null,false,code._start,def); // Scheduling dependency only.
        RegAlloc alloc = new RegAlloc(code);
        assertTrue(BuildLRG.run(0,alloc));
        assertTrue(new IFG().build(0,alloc));
    }

    public static void independentFunctions() {
        for( boolean reverse : new boolean[]{false,true} ) {
            CodeGen code = graph();
            code._cfg.clear();
            code._callerSave = RegMask.FULL; // These graphs only test local constraints.
            FunNode masks = new FunNode(null,com.seaofnodes.simple.type.TypeFunPtr.BOT,
                                        "masks",null,null,code._start);
            Op a = new Op(A,null,null,false,masks);
            Op b = new Op(null,B,null,false,masks,a); // Fails BuildLRG.
            ReturnNode ret1 = new ReturnNode(masks,null,null,null,masks);
            masks.setRet(ret1);

            FunNode kills = new FunNode(null,com.seaofnodes.simple.type.TypeFunPtr.BOT,
                                        "kills",null,null,code._start);
            Op c = new Op(A,null,null,false,kills);
            new Op(null,null,A,false,kills);
            Op d = new Op(null,A,null,false,kills,c); // Fails IFG, independently of masks.
            ReturnNode ret2 = new ReturnNode(kills,null,null,null,kills);
            kills.setRet(ret2);
            code._cfg.add(reverse ? kills : masks);
            code._cfg.add(reverse ? ret2 : ret1);
            code._cfg.add(reverse ? masks : kills);
            code._cfg.add(reverse ? ret1 : ret2);
            RegAlloc alloc = new RegAlloc(code);
            alloc.regAlloc();
            assertEquals(0,alloc.regnum(a));
            assertEquals(1,alloc.regnum(b.in(1)));
            assertEquals(0,alloc.regnum(c));
            assertEquals(0,alloc.regnum(d.in(1)));
            int splits = 0;
            for( Node n : kills.outs() )
                if( n instanceof SplitNode split ) {
                    assertEquals("Another function's mask failure must not delay this split",0,split._round);
                    splits++;
                }
            assertTrue("Preserving A across the kill requires transfers",splits>0);
        }
    }

    public static void cloneRegisterClass() {
        for( RegMask required : new RegMask[]{B,new RegMask(6L)} ) {
            CodeGen code = graph();
            Op def = new Op(A,null,null,true,code._start);
            Op use = new Op(null,required,null,false,code._start,def);
            Op use2 = new Op(null,required,null,false,code._start,def);
            RegAlloc alloc = new RegAlloc(code);
            alloc.regAlloc(); // Re-cloning an A-only value cannot satisfy B/C uses.
            assertEquals(0,alloc.regnum(def));
            assertTrue(required.test(alloc.regnum(use.in(1))));
            assertTrue(required.test(alloc.regnum(use2.in(1))));
            assertTrue(use.in(1) instanceof SplitNode);
        }
    }

    public static void commutativePhi() {
        CodeGen code = graph();
        Op a = new Op(A,null,null,false,code._start);
        Op b = new Op(A,null,null,false,code._start);
        Op add = new Op(A,A,null,false,code._start,a,b) {
            @Override public boolean commutes() { return true; }
        };
        RegionNode region = new RegionNode(null,code._start,code._start);
        new PhiNode("sum",region,add,a);
        code._cfg.add(region);
        assertTrue(BuildLRG.run(0,new RegAlloc(code)));
    }

    public static void commutativeLoop() {
        for( String op : new String[]{"+","*","^","&","|"} )
            for( boolean reversed : new boolean[]{false,true} ) {
                String src = "val hash = { u8[] data -> int h = 1; for(int i = 0; i < data#; i++) " +
                    "h = ((h<<5)-h) "+op+" data[i]; return h; };";
                CodeGen code = new CodeGen(src).driver(CodeGen.Phase.LocalSched,"x86_64_v2","SystemV");
                // Exercise both destructive operands regardless of ideal-node
                // numbering. The shifted value overlaps the old loop hash.
                int found = 0;
                for( CFGNode bb : code._cfg )
                    for( Node n : bb.outs() )
                        if( n instanceof MachNode mach && mach.commutes() && mach.twoAddress()==1 &&
                            (n.in(1) instanceof SubX86 || n.in(2) instanceof SubX86) ) {
                            if( (n.in(1) instanceof SubX86)==reversed ) n.swap12();
                            found++;
                        }
                assertEquals(op,1,found);
                code.driver(CodeGen.Phase.RegAlloc,"x86_64_v2","SystemV");
                checkRegisters(code);
                assertEquals(op+" reversed="+reversed,24,code._regAlloc._spillScaled);
                code.encode();
            }
    }

    private static class CallOp extends CallNode implements MachNode {
        CallOp(Node ctrl, Node def) { super(null,ctrl,null,def,def); }
        @Override public RegMask regmap(int i) { return i==2 ? A : i==3 ? B : null; }
        @Override public RegMask outregmap() { return null; }
        @Override public void encoding(Encoding enc) { throw new AssertionError(); }
    }

    public static void popularUses() {
        for( int calls=0; calls<=2; calls++ ) {
            CodeGen code = graph();
            RegAlloc alloc = new RegAlloc(code);
            RegionNode block = new RegionNode(null,code._start,code._start);
            Op def = new Op(new RegMask(7L),null,null,false,block);
            LRG lrg = alloc.newLRG(def,null);
            lrg._machDef = def;
            lrg._mask = new RegMask(0L);
            Op ab = new Op(null,new RegMask(3L),null,false,block,def);
            Op bc = new Op(null,new RegMask(6L),null,false,block,def);
            Op a = new Op(null,A,null,false,block,def,def);
            Op b = new Op(null,B,null,false,block,def);
            Op dep = new Op(null,null,null,false,block,def);
            CallOp call = calls>0 ? new CallOp(block,def) : null;
            if( calls==2 ) new CallOp(block,def);
            boolean split = alloc.splitEmptyMaskByUse((byte)0,lrg);
            assertEquals(calls<2,split);
            if( !split ) { assertSame(def,a.in(1)); assertSame(def,b.in(1)); continue; }
            // Two shared copies, even with overlapping masks and repeated inputs.
            assertTrue(a.in(1) instanceof SplitNode);
            assertTrue(b.in(1) instanceof SplitNode);
            assertNotSame(a.in(1),b.in(1));
            assertSame(a.in(1),a.in(2));
            assertSame(b.in(1),ab.in(1));
            assertSame(b.in(1),bc.in(1));
            assertSame(def,dep.in(1)); // A scheduling dependency has no register.
            assertEquals(3,def.nOuts()); // Two copies and the dependency.
            if( call!=null ) {
                assertSame(a.in(1),call.in(2));
                assertSame(b.in(1),call.in(3));
            }
        }
    }

    // Check the scheduled graph before encoding adds untyped branches or rewrites tail calls.
    public static class CheckedCodeGen extends CodeGen {
        public CheckedCodeGen(String src) { super(src); }
        public CheckedCodeGen(String modDir, String buildDir, com.seaofnodes.simple.util.Ary<String> externPaths,
                              String srcName, String src, long seed, boolean reset, TypeInteger arg) {
            super(modDir,buildDir,externPaths,srcName,src,seed,reset,arg);
        }
        @Override public CodeGen regAlloc() {
            super.regAlloc();
            checkRegisters(this);
            com.seaofnodes.simple.SpillStats.record25(this);
            return this;
        }
    }

    public static void topPhi() {
        // Either arm can be the synthetic exit.  Both predecessors share a
        // block here so making TOP live would conflict with the real value.
        for( int slot=1; slot<=2; slot++ ) {
            CodeGen code = graph();
            RegAlloc alloc = new RegAlloc(code);
            Op def = new Op(A,null,null,false,code._start);
            Node top = new ConstantNode(com.seaofnodes.simple.type.Type.TOP);
            RegionNode region = new RegionNode(null,code._start,code._start);
            PhiNode phi = new PhiNode("value",region,slot==1 ? top : def,slot==2 ? top : def);
            phi._type = TypeInteger.BOT;
            new Op(null,A,null,false,region,phi);
            code._cfg.add(region);
            assertTrue(BuildLRG.run(0,alloc));
            assertNull(alloc.lrg(top));
            assertSame(alloc.lrg(def),alloc.lrg(phi));
            assertTrue(new IFG().build(0,alloc));
            alloc.insertBefore(phi,slot,"test",(byte)0,alloc.lrg(phi));
            assertSame(top,phi.in(slot));
        }
    }

    public static void checkRegisters(CodeGen code) {
        assertTrue(code._regAlloc.verifyFunctionLocalEdges());
        for( CFGNode bb : code._cfg )
            for( Node n : bb._outputs ) {
                if( n instanceof MachNode mach ) {
                    if( code._regAlloc.regnum(n)>=0 && mach.outregmap()!=null )
                        assertTrue(n.getClass().getSimpleName()+"#"+n._nid,code._regAlloc.regnum(n)>=0 && mach.outregmap().test(code._regAlloc.regnum(n)));
                    for( int i=n instanceof ParmNode ? 2 : 1; i<n.nIns(); i++ )
                        if( n.in(i)!=null && code._regAlloc.regnum(n.in(i))>=0 && mach.regmap(i)!=null )
                            assertTrue(n.getClass().getSimpleName()+"#"+n._nid+" input "+i,code._regAlloc.regnum(n.in(i))>=0 && mach.regmap(i).test(code._regAlloc.regnum(n.in(i))));
                    if( mach.twoAddress()!=0 )
                        assertEquals(code._regAlloc.regnum(n),code._regAlloc.regnum(n.in(mach.twoAddress())));
                }
                if( n instanceof PhiNode && code._regAlloc.regnum(n)>=0 )
                    for( int i=n instanceof ParmNode ? 2 : 1; i<n.nIns(); i++ )
                        if( n.in(i)._type==com.seaofnodes.simple.type.Type.TOP )
                            assertNull(code._regAlloc.lrg(n.in(i)));
                        else
                            assertEquals(code._regAlloc.regnum(n),code._regAlloc.regnum(n.in(i)));
            }
    }

    public static void copyClobber() throws Exception {
        for( boolean killed : new boolean[]{false,true} ) {
            CodeGen code = graph();
            RegAlloc alloc = new RegAlloc(code);
            Op def = new Op(A,null,null,false,code._start);
            alloc.newLRG(def,null)._reg=0;
            SplitNode hi = testSplit(code,def);
            hi.setDef(0,code._start); hi.setDef(1,def);
            alloc.newLRG(hi,null)._reg=1;
            new Op(null,null,killed ? A : null,false,code._start);
            SplitNode lo = testSplit(code,hi);
            lo.setDef(0,code._start); lo.setDef(1,hi);
            alloc.newLRG(lo,null)._reg=0;
            Op use = new Op(null,A,null,false,code._start,lo);
            var post = RegAlloc.class.getDeclaredMethod("postColor");
            post.setAccessible(true); post.invoke(alloc);
            assertSame(killed ? lo : def,use.in(1));
        }
        CodeGen pre = graph();
        RegAlloc uncolored = new RegAlloc(pre);
        Op def0 = new Op(A,null,null,false,pre._start);
        uncolored.newLRG(def0,null)._mask=A;
        Op fixed = new Op(A,null,null,false,pre._start);
        uncolored.newLRG(fixed,null)._mask=A;
        SplitNode copy = testSplit(pre,def0);
        copy.setDef(0,pre._start); copy.setDef(1,def0);
        assertFalse("A fixed definition clobbers even before coloring",uncolored.sameBlockNoClobber(copy));
    }

    public static void coldLoopSelfConflict() {
        for( boolean phiConflict : new boolean[]{false,true} ) {
            CodeGen code = graph();
            RegAlloc alloc = new RegAlloc(code);
            Op init = new Op(A,null,null,false,code._start);
            LoopNode loop = new LoopNode(null,null,code._start);
            PhiNode phi = new PhiNode("loop",loop,init,null);
            phi._type = TypeInteger.BOT;
            Op back = new Op(A,A,null,false,loop,phi);
            phi.setDef(2,back);
            Op use = new Op(null,A,null,false,loop,phi);
            loop.setDef(2,loop);
            LRG lrg = alloc.newLRG(phi,null);
            lrg._mask = A;
            alloc.union(lrg,init); alloc.union(lrg,back);
            lrg.selfConflict(back);
            if( phiConflict ) lrg.selfConflict(phi);
            assertTrue(alloc.splitSelfConflict((byte)0,lrg));
            assertSame(phi,use.in(1)); // First try leaves the hot definition alone.
            assertSame(back,phi.in(2));
            if( phiConflict ) assertTrue(phi.in(1) instanceof SplitNode);
            // Even if the first attempt made no graph change, retry must split.
            assertTrue(alloc.splitSelfConflict((byte)1,lrg));
            assertTrue(phi.in(2) instanceof SplitNode);
            if( phiConflict ) assertTrue(use.in(1) instanceof SplitNode);
        }
    }

    public static void tiedLoopBackedges() {
        CodeGen code = graph();
        RegAlloc alloc = new RegAlloc(code);
        Op init = new Op(A,null,null,false,code._start);
        LoopNode loop = new LoopNode(null,null,code._start);
        PhiNode first = new PhiNode("first",loop,init,null);
        PhiNode second = new PhiNode("second",loop,init,null);
        first._type = second._type = TypeInteger.BOT;
        Op back = new Op(A,A,null,false,loop,first);
        Op narrowed = new Op(A,A,null,false,loop,back);
        first.setDef(2,back);
        second.setDef(2,narrowed);
        new Op(null,A,null,false,loop,first,second);
        loop.setDef(2,loop);
        // Model the union created by two-address operations on the backedge.
        LRG lrg = alloc.newLRG(first,null);
        lrg._mask = A;
        for( Node n : new Node[]{second,init,back,narrowed} ) alloc.union(lrg,n);
        lrg.selfConflict(first);
        lrg.selfConflict(second);
        alloc.splitSelfConflict((byte)0,lrg);
        assertSame(back,first.in(2));
        assertSame(narrowed,second.in(2));
        alloc.splitSelfConflict((byte)1,lrg);
        assertTrue(first.in(2) instanceof SplitNode);
        assertTrue(second.in(2) instanceof SplitNode);
    }

    public static void copyForward() throws Exception {
        // Forwarding, fixed operand, two-address tie, intervening clobber,
        // another user, and a scheduling-only edge.
        for( int kind=0; kind<6; kind++ ) {
            CodeGen code = graph();
            RegAlloc alloc = new RegAlloc(code);
            Op def = new Op(A,null,null,false,code._start);
            alloc.newLRG(def,null)._reg=0;
            SplitNode copy = testSplit(code,def);
            copy.setDef(0,code._start); copy.setDef(1,def);
            alloc.newLRG(copy,null)._reg=1;
            if( kind==3 ) new Op(null,null,A,false,code._start);
            int twoAddress = kind==2 ? 1 : 0;
            RegMask mask = kind==1 ? B : kind==5 ? null : new RegMask(3L);
            Op use = new Op(null,mask,null,false,code._start,copy) {
                @Override public int twoAddress() { return twoAddress; }
            };
            if( kind==4 ) new Op(null,B,null,false,code._start,copy);
            var post = RegAlloc.class.getDeclaredMethod("postColor");
            post.setAccessible(true); post.invoke(alloc);
            assertSame("copy case "+kind,kind==0 ? def : copy,use.in(1));
            assertEquals(kind==0 ? 0 : 1,alloc._spills);
        }
    }

    public static void coalescing() {
        // Merge, incompatible masks, interference, capacity, and adjacency remapping.
        for( int kind=0; kind<5; kind++ ) {
            CodeGen code = graph();
            RegAlloc alloc = new RegAlloc(code);
            Op def = new Op(new RegMask(3L),null,null,false,code._start);
            SplitNode copy = testSplit(code,def);
            copy.setDef(0,code._start); copy.setDef(1,def);
            Op use = new Op(null,new RegMask(3L),null,false,code._start,copy);
            LRG from = alloc.newLRG(def,null), to = alloc.newLRG(copy,null);
            from._mask = kind==1 ? A : new RegMask(3L);
            to._mask = kind==1 ? B : new RegMask(3L);
            from.machDef(def,false); from.machUse(copy,(short)1,false);
            to.machDef(copy,false); to.machUse(use,(short)1,false);
            LRG left = new LRG((short)100,null), right = new LRG((short)101,null);
            if( kind==2 ) { from.addNeighbor(to); to.addNeighbor(from); }
            if( kind>=3 ) {
                from.addNeighbor(left); left.addNeighbor(from);
                if( kind==3 ) { to.addNeighbor(right); right.addNeighbor(to); }
                else { to.addNeighbor(left); left.addNeighbor(to); }
            }
            int fcnt=from.nadj(), tcnt=to.nadj();
            assertTrue(Coalesce.coalesce(0,alloc));
            if( kind==0 || kind==4 ) {
                assertSame(def,use.in(1));
                assertSame(alloc.lrg(def),alloc.lrg(copy));
                assertSame(use,alloc.lrg(def)._machUse);
                assertEquals(1,alloc.lrg(def)._uidx);
                if( kind==4 ) {
                    assertEquals(1,left.nadj());
                    assertSame(alloc.lrg(def),left._adj.at(0));
                    assertSame(left,alloc.lrg(def)._adj.at(0));
                }
            } else {
                assertSame(copy,use.in(1));
                assertNotSame(alloc.lrg(def),alloc.lrg(copy));
                assertEquals(fcnt,from.nadj());
                assertEquals(tcnt,to.nadj());
            }
        }
    }

}
