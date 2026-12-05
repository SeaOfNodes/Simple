package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.CodeGen;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class MemJoinTest {
    @Test public void testUnknownPrivateShapeBoundsStoredReferences() {
        CodeGen code=new CodeGen("return 0;").parse();
        TypeFunPtr callback=TypeFunPtr.make1((byte)2,true,TypeFunPtr.TEMPTY,TypeInteger.BOT,7);
        TypeStruct shape=TypeStruct.make("PrivateCallback",false,Field.make("callback",callback,21,true));
        Node base=ConstantNode.raw(TypeMem.makePrivate(Type.BOTTOM).makeFrom(TypeSet.EMPTY,TypeSet.EMPTY));
        StoreNode store=new StoreNode(null,"callback",21,callback,code._start,base,
            code.con(TypeMemPtr.make(shape)),code.con(TypeInteger.ZERO),code.con(callback),true).init();
        MemJoinNode mem=new MemJoinNode(null,base);
        mem.alias(21,store);
        Type bound=mem.compute();
        base._type=TypeMem.makePrivate(shape);
        store._type=store.compute();
        TypeMem precise=(TypeMem)mem.compute();
        assertTrue(precise._escFs.contains(7));
        assertTrue("Learning the private shape must refine the old result",precise.isa(bound));
    }

    @Test public void testDenseAliasesAndDefaults() {
        CodeGen code = new CodeGen("");
        Node defaults = code.con(TypeMem.START), value = code.con(TypeMem.BOT).keep();
        MemJoinNode mem = new MemJoinNode(null,defaults);
        mem.alias(10000,value);
        mem.alias(2,value);
        mem.alias(513,value);
        assertEquals(11,mem.nIns());
        assertEquals(2,mem.aliasAt(2));
        assertEquals(513,mem.aliasAt(5));
        assertEquals(10000,mem.aliasAt(8));
        assertSame(value,mem.alias(10000));
        assertSame(defaults,mem.alias(512));
        assertNull(mem.explicitAlias(9999));
        assertSame(value,mem.explicitAlias(10000));
        mem.alias(513,null);
        assertEquals(8,mem.nIns());
        assertEquals(10000,mem.aliasAt(5));
        assertSame(value,mem.alias(10000));
        mem.alias(2,defaults);
        assertSame(mem,mem.idealize());
        assertEquals(5,mem.nIns());
        assertSame(defaults,mem.alias(2));
        // Removing/reinserting colliding keys must not leave tombstones or stale slots.
        for( int i=0; i<100; i++ ) {
            mem.alias(100+i*8,value);
            mem.alias(100+i*8,null);
        }
        assertEquals(5,mem.nIns());
        mem.alias(10000,defaults);
        assertSame(mem,mem.idealize());
        assertEquals(2,mem.nIns());
        // Retain the sparse implementation's fold eligibility for this experiment.
        assertNull(mem.idealize());
        assertSame(defaults,new MemJoinNode(null,defaults).idealize());
        value.unkeep();
    }

    @Test public void testIndependentCopyMaps() {
        CodeGen code = new CodeGen("");
        Node defaults = code.con(TypeMem.START), value = code.con(TypeMem.BOT);
        MemJoinNode mem = new MemJoinNode(null,defaults);
        mem.alias(200,value);
        MemJoinNode copy = (MemJoinNode)mem.copyEmpty();
        for( Node in : mem._inputs ) copy.addDef(in);
        copy.alias(7,value);
        assertEquals(5,mem.nIns());
        assertEquals(8,copy.nIns());
        assertSame(defaults,mem.alias(7));
        assertSame(value,mem.alias(200));
        copy.alias(200,null);
        assertSame(value,mem.alias(200));
        assertSame(defaults,copy.alias(200));
        code._phase = CodeGen.Phase.Select;
        MemJoinNode selected = new MemJoinNode(mem);
        assertEquals(200,selected.aliasAt(2));
        assertSame(value,selected.alias(200));
    }

    @Test public void testStackedMergesKeepOverrides() {
        CodeGen code = new CodeGen("");
        Node defaults = code.con(TypeMem.START), value = code.con(TypeMem.BOT), override = code.con(TypeMem.TOP);
        MemJoinNode inner = new MemJoinNode(null,defaults);
        inner.alias(8,value);
        inner.alias(10000,value);
        MemJoinNode outer = new MemJoinNode(null,inner);
        outer.alias(10000,override);
        assertSame(outer,outer.idealize());
        assertEquals(8,outer.nIns());
        assertSame(defaults,outer.in(1));
        assertSame(value,outer.alias(8));
        assertSame(override,outer.alias(10000));
    }
}
