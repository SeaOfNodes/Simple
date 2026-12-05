package com.seaofnodes.simple;

import com.seaofnodes.simple.codegen.*;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.type.TypeInteger;
import com.seaofnodes.simple.util.Ary;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

public class SeparateCompilationTest {
    @Test public void testGlobalReadAfterImportedInitializer() throws Exception {
        Path lib=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs/separate")),"global-read-");
        var paths=new Ary<>(new String[]{lib.toString()});
        new CodeGen(null,lib.toString(),paths,"Library",
            "val number_noInline={ ->7; };",123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        CodeGen code=new CodeGen(null,lib.toString(),paths,"Client","""
            var value=Library.number_noInline();
            val read_noInline={ ->value; };
            value=4294967297;
            return read_noInline();
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.TypeCheck);
        assertEquals("4294967297",Eval2.eval(code,0));
    }

    @Test public void testInferredImportedFieldStoreWidth() throws Exception {
        Path lib=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs/separate")),"inferred-store-");
        new CodeGen(null,lib.toString(),null,"Library",
            "val number_noInline={ -> 7; };",123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        var paths=new Ary<>(new String[]{lib.toString()});
        String src="""
            struct Box { var value=Library.number_noInline(); };
            val b=new Box;
            b.value=4294967297;
            return b.value;
            """;
        CodeGen code=new CodeGen(null,lib.toString(),paths,"Client",src,123,true,TypeInteger.BOT)
            .driver(CodeGen.Phase.TypeCheck);
        assertEquals("4294967297",Eval2.eval(code,0));
        TestC.run(src.replace("return b.value;","return b.value!=4294967297;"),
            "inferred_import_store",paths,TestC.CALL_CONVENTION,null,null,"",-1);
    }

    @Test public void testImportedNestedTypeOnlyReference() throws Exception {
        Path lib=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs/separate")),"nested-type-");
        new CodeGen(null,lib.toString(),null,"Library",
            "struct Box { i64 x=42; };",123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        var paths=new Ary<>(new String[]{lib.toString()});
        // No expression mentions Library: only this parameter requests its type table.
        CodeGen code=new CodeGen(null,lib.toString(),paths,"Client",
            "val read_noInline={ Library.Box b -> b.x; }; return 0;",123,true,TypeInteger.BOT)
            .driver(CodeGen.Phase.TypeCheck);
        assertEquals("0",Eval2.eval(code,0));
        for( String name : new String[]{"Library.Missing"} ) {
            try {
                new CodeGen(null,lib.toString(),paths,"Client",
                    "val read_noInline={ "+name+" b -> b.x; }; return 0;",123,true,TypeInteger.BOT)
                    .driver(CodeGen.Phase.TypeCheck);
                fail("Accepted nonexistent nested type "+name);
            } catch( com.seaofnodes.simple.parser.Parser.ParseException expected ) {
                assertTrue(expected.getMessage(),expected.getMessage().contains("Unknown type"));
            }
        }
    }

    @Test public void testNestedTypeInAnotherSourceUnit() throws Exception {
        Path root=Files.createTempDirectory(Files.createDirectories(Path.of("build/objs/separate")),"nested-source-");
        Files.createDirectories(root.resolve("Main"));
        Files.writeString(root.resolve("Main/Library.smp"),"struct Box { i64 x=42; };");
        CodeGen code=new CodeGen(root.toString(),root.resolve("obj").toString(),null,"Main",
            "val read_noInline={ Library.Box b -> b.x; }; return 0;",123,true,TypeInteger.BOT)
            .driver(CodeGen.Phase.TypeCheck);
        assertEquals("0",Eval2.eval(code,0));
        try {
            new CodeGen(root.toString(),root.resolve("obj").toString(),null,"Main",
                "val read_noInline={ Library.Missing b -> b.x; }; return 0;",123,true,TypeInteger.BOT)
                .driver(CodeGen.Phase.TypeCheck);
            fail("The owning file exists, but it does not define Missing");
        } catch( com.seaofnodes.simple.parser.Parser.ParseException expected ) {
            assertTrue(expected.getMessage(),expected.getMessage().contains("Unknown type"));
        }
    }

    @Test public void testSparseWideMemoryImport() throws Exception {
        Path build=Path.of("build/objs/separate");
        Files.createDirectories(build);
        Path lib=Files.createTempDirectory(build,"wide-memory-");
        StringBuilder source=new StringBuilder("int f0=7;\n");
        for( int i=1; i<300; i++ ) source.append("int f").append(i).append("=0;\n");
        source.append("val touch={int n -> f299=n; return f0+f299;};");
        new CodeGen(null,lib.toString(),null,"Wide",source.toString(),123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        var paths=new Ary<>(new String[]{lib.toString()});
        CodeGen code=new CodeGen(null,null,paths,"WideEval","return Wide.touch((arg<<32)>>32);",123,true,TypeInteger.BOT)
            .driver(CodeGen.Phase.TypeCheck);
        assertEquals("12",Eval2.eval(code,5));
        TestC.run("return Wide.touch(5)==12 ? 0 : 1;","wide_memory_client",paths,
            TestC.CALL_CONVENTION,null,null,"",-1);
    }

    @Test public void testOldObjectFormatRequestsRebuild() throws Exception {
        Path build=Path.of("build/objs/separate");
        Files.createDirectories(build);
        Path lib=Files.createTempDirectory(build,"old-format-");
        new CodeGen(null,lib.toString(),null,"Old","val value=7;",123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        Path file=lib.resolve("Old.o");
        ElfReader elf=ElfReader.load(file.toFile(),null);
        byte[] bytes=Files.readAllBytes(file);
        bytes[elf._bais.size()+3]='2'; // Previous format used packed XInt arrays.
        Files.write(file,bytes);
        try {
            ElfReader.load(file.toFile(),null).loadPublicTypes(new CodeGen(""));
            fail("old format accepted");
        } catch( IllegalArgumentException expected ) {
            assertTrue(expected.getMessage().contains("rebuild the object file"));
        }
    }

    @Test public void testImportedReadOnlyPrimitiveArray() throws Exception {
        Path build=Path.of("build/objs/separate");
        Files.createDirectories(build);
        Path lib=Files.createTempDirectory(build,"pixels-");
        new CodeGen(null,lib.toString(),null,"Pixels",
            "val first={ u32[~] pixels -> pixels[0]; };",123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        var paths=new Ary<>(new String[]{lib.toString()});
        CodeGen code=new CodeGen(null,"build/objs",paths,"PixelClient","""
            val pixels=new u32[2];
            pixels[0]=4294967295;
            return Pixels.first(pixels);
            """,123,true,TypeInteger.BOT).driver(CodeGen.Phase.TypeCheck);
        assertEquals("4294967295",Eval2.eval(code,0));
    }

    @Test public void testImportedNativeExposure() throws Exception {
        Path build=Path.of("build/objs/separate");
        Files.createDirectories(build);
        Path lib=Files.createTempDirectory(build,"callbacks-");
        String src="""
            val run={int n ->
                val power={int base,int exponent ->
                    if(exponent<=0) return 1;
                    return base*power(base,--exponent);
                };
                { {int int -> i64} -> int } retain="C";
                retain(power);
                return power(2,n);
            };
            """;
        new CodeGen(null,lib.toString(),null,"Callbacks",src,123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        CodeGen code=new CodeGen(null,null,new Ary<>(new String[]{lib.toString()}),
            "Client","return Callbacks.run(((arg<<32)>>32));",123,true,TypeInteger.BOT)
            .driver(CodeGen.Phase.Opto);
        // This assertion inspects a body, not just its saved summary.
        ParseAll.loadCompUnit(code,code._compunits.get("Callbacks"));
        assertNull(code._compunits.get("Callbacks")._src);
        ParmNode base=code._start.walk(n -> n instanceof ParmNode p && p._label.equals("base") ? p : null);
        assertNotNull(base);
        assertSame("Native code may call the saved callback with any base",TypeInteger.I32,base._type);
        code.driver(CodeGen.Phase.TypeCheck);
    }

    // The client root contains no library source. The saved constructor must
    // keep local loop values, and retained calls must use the library's storage.
    @Test public void testImportedConstructorAndState() throws Exception {
        Path fixtures=Path.of("src/test/smp/separate");
        Path build=Path.of("build/objs/separate");
        Files.createDirectories(build);
        Path lib=Files.createTempDirectory(build,"library-");
        Path client=Files.createTempDirectory(build,"client-");
        new CodeGen(fixtures.resolve("library").toString(),lib.toString(),null,
            "Counters",null,123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        assertTrue(Files.isRegularFile(lib.resolve("Counters.o")));
        assertFalse(Files.exists(fixtures.resolve("client/Counters.smp")));
        var paths=new Ary<>(new String[]{lib.toString()});
        for( long seed : new long[]{2,13,123} ) {
            CodeGen code=new CodeGen(fixtures.resolve("client").toString(),client.toString(),paths,
                "Main",null,seed,true,TypeInteger.BOT).driver(CodeGen.Phase.TypeCheck);
            CompUnit imported=code._compunits.get("Counters");
            assertNotNull(imported);
            assertNull("Library source must not be parsed",imported._src);
            assertEquals(lib.resolve("Counters.o").toRealPath(),imported._obj.toPath().toRealPath());
            assertEquals("0",Eval2.eval(code,0));
            assertEquals("107",Eval2.eval(code,3));
            assertEquals("131",Eval2.eval(code,5));
        }
        new CodeGen(fixtures.resolve("client").toString(),client.toString(),paths,
            "Main",null,123,true,TypeInteger.BOT)
            .driver(TestC.CPU_PORT,TestC.CALL_CONVENTION,false,false);
        Path driver=client.resolve("driver.c");
        Files.writeString(driver,"""
            #include <stdio.h>
            __attribute__((CALL_CONV)) extern long long run(long long);
            int main(void) {
                long long args[]={0,3,5,0,3}, expected[]={0,107,231,0,307};
                for(int i=0;i<5;i++) {
                    long long actual=run(args[i]);
                    if(actual!=expected[i]) {
                        printf("call %d: got %lld, expected %lld\\n",i,actual,expected[i]);
                        return 1;
                    }
                }
                return 0;
            }
            """);
        String exe=client.resolve(TestC.OS.startsWith("Windows")?"test.exe":"test").toString();
        TestC.linkExe(client.resolve("Main.o").toString(),
            TestC.CALL_CONVENTION.equals("win64")?"ms_abi":"sysv_abi",driver.toString(),
            new Ary<>(new String[]{lib.resolve("Counters.o").toString()}),exe);
        assertEquals("",TestC.exec(TestC.TEST_TIMEOUT_SECONDS,exe));
    }
}
