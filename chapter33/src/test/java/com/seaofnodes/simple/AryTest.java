package com.seaofnodes.simple;

import com.seaofnodes.simple.util.Ary;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class AryTest {
    @Test public void testInsertAfterClear() {
        // MemJoin copies exact-sized field arrays, removes entries, then
        // inserts again. An odd capacity can shrink to the exact new length.
        Ary<Integer> ary = new Ary<>(new Integer[]{1,2,3});
        ary.clear();
        ary.insert(2,0);
        assertEquals(List.of(2),ary);
        ary.insert(1,0);
        ary.insert(4,2);
        ary.insert(3,2);
        assertEquals(List.of(1,2,3,4),ary);
    }
}
