package com.seaofnodes.simple.codegen;

import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.BAOS;
import java.util.HashMap;
import static org.junit.Assert.*;

public class ImportTestSupport {
    public static void checkUniverses() {
        new CodeGen("return 0;");
        GlobalBits file = new GlobalBits(), local = new GlobalBits();
        int excluded = file.next("Library"), included = file.next("Library");
        int shared = file.next("Shared");
        // Cross word boundaries, including bit 31 and bit 63.
        for( int i=0; i<65; i++ ) local.next("Client");
        int localShared = local.next("Shared");
        TypeSet cofinite = TypeSet.of(excluded).dual();
        TypeFunPtr callback = TypeFunPtr.make(false,TypeFunPtr.TEMPTY,TypeInteger.BOT);
        TypeFunPtr value = TypeFunPtr.make((byte)2,true,new Type[]{callback},TypeInteger.BOT,cofinite);
        TypeTuple root = TypeTuple.make(TypeMem.START.makeFrom(cofinite,cofinite),TypeMem.BOT,
                                       value,TypeRPC.BOT,TypeRPC.constant(included));
        Type.ImportedTypes decoded = unpack(root,file,local);
        TypeTuple copy = (TypeTuple)decoded.values()[0];
        TypeTuple bounds = (TypeTuple)decoded.bounds()[0];
        TypeMem mem = (TypeMem)copy._types[0];
        TypeMem all = (TypeMem)copy._types[1];
        TypeFunPtr fun = (TypeFunPtr)copy._types[2];
        TypeRPC rpc = (TypeRPC)copy._types[3];
        int mappedExcluded=local.map(file,excluded), mappedIncluded=local.map(file,included);
        assertEquals(localShared,local.map(file,shared));
        for( TypeSet bits : new TypeSet[]{mem._escFs,mem._escAs,all._escFs,all._escAs,fun._fidxs,rpc._rpcs} ) {
            for( int i=2; i<localShared; i++ ) assertFalse("Local bit "+i,bits.contains(i,local.externalMask()));
            assertTrue(bits.contains(mappedIncluded,local.externalMask()));
            assertTrue(bits.contains(localShared,local.externalMask()));
            assertTrue("Unknown remote tail remains infinite",bits.contains(10000,true));
            assertFalse("Future private locals remain excluded",bits.contains(10000,false));
            int later = local.next("LaterClient");
            assertFalse(bits.contains(later,local.externalMask()));
        }
        assertFalse(mem._escFs.contains(mappedExcluded,local.externalMask()));
        assertFalse(mem._escAs.contains(mappedExcluded,local.externalMask()));
        assertFalse(fun._fidxs.contains(mappedExcluded,local.externalMask()));
        assertEquals(mappedIncluded,((TypeRPC)copy._types[4]).rpc());
        assertSame("Declarations remain universal",TypeMem.BOT,bounds._types[1]);
        assertSame(TypeRPC.BOT,bounds._types[3]);
        assertSame(TypeSet.FULL,((TypeFunPtr)fun.arg(0))._fidxs);
        assertSame("Decoding ALL never mutates the canonical RPC",TypeSet.FULL,TypeRPC.BOT._rpcs);
        for( int i=0; i<GlobalBits.RESERVED; i++ )
            assertEquals(cofinite.contains(i,local.externalMask()),mem._escFs.contains(i,local.externalMask()));

        // A re-export must preserve previous exclusions and narrow its new
        // receiving universe too, including generic cofinite RPC encoding.
        GlobalBits next = new GlobalBits();
        int newer = next.next("NextClient");
        TypeTuple again = (TypeTuple)unpack(copy,local,next).values()[0];
        TypeRPC againRPC = (TypeRPC)again._types[3];
        assertFalse(againRPC._rpcs.contains(newer,next.externalMask()));
        assertFalse(againRPC._rpcs.contains(next.map(local,2),next.externalMask()));
        assertTrue(againRPC._rpcs.contains(next.map(local,mappedIncluded),next.externalMask()));
        assertSame(TypeSet.FULL,TypeRPC.BOT._rpcs);
    }

    private static Type.ImportedTypes unpack(Type root, GlobalBits file, GlobalBits local) {
        Type.TAGOFFS();
        HashMap<Type,Integer> ids = new HashMap<>();
        root.gather(ids);
        Type[] types = new Type[ids.size()];
        for( var entry : ids.entrySet() ) types[entry.getValue()] = entry.getKey();
        BAOS out = new BAOS();
        HashMap<String,Integer> strings = new HashMap<>();
        strings.put("",0);
        file.gather(strings);
        String[] strs = new String[strings.size()];
        for( var entry : strings.entrySet() ) strs[entry.getValue()] = entry.getKey();
        file.packed(out,strings);
        for( Type t : types ) t.packed(out,strings);
        for( Type t : types )
            for( int i=0; i<t.nkids(); i++ ) out.packed4(ids.get(t.at(i)));
        BAOS in = new BAOS(out.toByteArray());
        GlobalBits saved = GlobalBits.packed(in,strs);
        return Type.packed(in,strs,types.length,saved,local,saved,local,saved,local);
    }
}
