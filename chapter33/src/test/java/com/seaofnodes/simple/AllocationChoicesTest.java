package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.*;
import com.seaofnodes.simple.codegen.AllocationChoices.Reason;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.Type;
import java.util.IdentityHashMap;
import org.junit.Test;
import static org.junit.Assert.*;

public class AllocationChoicesTest {
    private static final String BOX = """
        struct Box { i64 x; new Box={i64 x -> self.x=x;}; };
        """;

    private static AllocationChoices choices(String source) {
        return new CodeGen(source).driver(CodeGen.Phase.Allocation)._allocation.choices();
    }
    private static AllocationChoices.Choice site(AllocationChoices choices, String function, String type) {
        return choices._order.stream()
            .filter(c -> c._function._name.endsWith(function) && c._allocation._ts._name.endsWith(type))
            .findFirst().orElseThrow();
    }

    @Test public void testLocalBorrowAndRepeatedCallers() {
        AllocationChoices choices = choices(BOX+"""
            {
                val read_noInline={Box b -> b.x;};
                val work_noInline={i64 x -> read_noInline(new Box(x));};
                i64 sum=work_noInline(arg);
                for( int i=0; i<arg; i++ ) sum+=work_noInline(i);
                return sum;
            }
            """);
        var local = site(choices,"work_noInline","Box");
        assertTrue(choices.toString(),local.fixedStack());
        assertSame(local._function,local.frame());
        assertTrue(local._bytes>0);
    }

    @Test public void testReturningObjectAndTransitiveField() {
        AllocationChoices choices = choices(BOX+"""
            struct Holder { Box box; new Holder={i64 x -> box=new Box(x);}; };
            {
                val make_noInline={i64 x -> new Holder(x);};
                val read_noInline={Holder h -> h.box.x;};
                return read_noInline(make_noInline(arg));
            }
            """);
        var holder = site(choices,"make_noInline","Holder");
        assertTrue(choices.toString(),holder._reasons.contains(Reason.RETURNED));
        var box = site(choices,"make_noInline","Box");
        assertTrue(choices.toString(),box._reasons.contains(Reason.RETURNED));
        assertNull(holder.frame());
        assertNull(box.frame());
    }

    @Test public void testStoreIntoParameter() {
        AllocationChoices choices = choices(BOX+"""
            struct Holder { Box? !box=null; };
            {
                val put_noInline={!Holder h,i64 x -> h.box=new Box(x); return x;};
                val h=new Holder;
                put_noInline(h,arg);
                return h.box ? h.box.x : 0;
            }
            """);
        var box = site(choices,"put_noInline","Box");
        assertTrue(choices.toString(),box._reasons.contains(Reason.INPUT_OR_STATIC));
        assertFalse(box.fixedStack());
    }

    @Test public void testRepeatedAllocationAndVariableSize() {
        AllocationChoices choices = choices(BOX+"""
            {
                val read_noInline={Box b -> b.x;};
                val first_noInline={i64[] a -> a[0];};
                i64 sum=0;
                for( int i=0; i<arg; i++ ) sum+=read_noInline(new Box(i));
                val a=new i64[arg+1]; a[0]=sum;
                return first_noInline(a);
            }
            """);
        assertTrue(choices.toString(),choices._order.stream().anyMatch(c -> c._reasons.contains(Reason.REPEATED)));
        assertTrue(choices.toString(),choices._order.stream().anyMatch(c -> c._reasons.contains(Reason.VARIABLE_SIZE)));
    }

    @Test public void testNativeRetentionAndUnresolvedEffects() {
        AllocationChoices choices = choices(BOX+"""
            {Box -> i64} native="C";
            {
                val call_noInline={i64 x -> native(new Box(x));};
                return call_noInline(arg);
            }
            """);
        var box = site(choices,"call_noInline","Box");
        assertTrue(choices.toString(),box._reasons.contains(Reason.RETAINED));
        assertTrue(box._reasons.contains(Reason.INCOMPLETE));
        assertFalse(box.fixedStack());
    }

    @Test public void testInventoryAndUnchangedIR() {
        CodeGen code = new CodeGen(BOX+"""
            { val read_noInline={Box b -> b.x;}; return read_noInline(new Box(arg)); }
            """).driver(CodeGen.Phase.Allocation);
        var types = new IdentityHashMap<Node,Type>();
        var inputs = new IdentityHashMap<Node,Node[]>();
        code._start.walk(n -> { types.put(n,n._type); inputs.put(n,n._inputs.asAry()); return null; });
        AllocationChoices choices = code._allocation.choices();
        int[] count = {0}, allocs = {0};
        code._start.walk(n -> {
            assertSame(types.get(n),n._type);
            assertArrayEquals(inputs.get(n),n._inputs.asAry());
            count[0]++;
            if( n instanceof NewNode && !n._type.isHigh() ) {
                assertTrue(choices._choices.containsKey(n));
                allocs[0]++;
            }
            return null;
        });
        assertEquals(types.size(),count[0]);
        assertEquals(allocs[0],choices._order.size());
        assertTrue(code._iter._work.isEmpty());
    }
}
