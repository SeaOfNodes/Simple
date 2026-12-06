package com.seaofnodes.simple;

import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.TypeInteger;
import com.seaofnodes.simple.codegen.RegAllocTestSupport.CheckedCodeGen;

/** Compiler tests of arbitrary return values use an ordinary exported function.
 *  Class initialization itself still returns an integer status. All inspection and
 *  entry selection here is test-owned; production has no alternate semantics. */
public class TestFunction extends CheckedCodeGen {
    public TestFunction(String body) { super(source(body)); }
    public TestFunction(String body, long seed, boolean reset) {
        super(null,null,null,null,source(body),seed,reset,TypeInteger.BOT);
    }
    public static String source(String body) { return "val test = { i64 arg ->\n"+body+"\n};"; }

    public FunNode function() {
        for( FunNode fun : _linker )
            if( fun!=null && !fun.isDead() && "test".equals(fun._name) ) return fun;
        throw new AssertionError("Missing test function");
    }
    @Override public Node ctrl() { return function().ret().ctrl(); }
    @Override public Node expr() { return function().ret().expr(); }
    @Override public String print() { return function().ret().print(); }
}
