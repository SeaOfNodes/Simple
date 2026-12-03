package com.seaofnodes.simple.codegen;

import com.seaofnodes.simple.parser.Parser;
import com.seaofnodes.simple.parser.Lexer;
import com.seaofnodes.simple.node.*;
import com.seaofnodes.simple.print.*;
import com.seaofnodes.simple.type.*;
import com.seaofnodes.simple.util.*;
import java.io.File;
import java.io.IOException;
import java.util.*;

// Parse a given file, and all its dependencies
public abstract class ParseAll {

    static void parse(CodeGen code, String src) {
        Parser.TYPES.clear();
        Parser.TYPES.putAll(Parser.INIT_TYPES);
        if( src != null ) {
            // No source file, just the source itself.
            parseSource(code,code._srcName==null ? "Test" : code._srcName,src);
        } else {
            // Path from module root to source file
            parsePath(code,code._srcName);
        }
    }

    // Worklist of symbols to search and files to parse
    private static final Ary<CompUnit> WORK = new Ary<>(CompUnit.class);

    private static final Ary<CompUnit> NEEDS_LOAD = new Ary<>(CompUnit.class);
    private static final HashMap<String,Lexer> REQUIRED_TYPES = new HashMap<>();

    // Return a compilation unit (cached or new).  If new, it does not necessarily
    // need to be compiled.
    public static CompUnit makeCUnit( CodeGen code, CompUnit par, String name ) throws IOException {
        return makeCUnit(code,par,name,null,false);
    }

    private static CompUnit makeCUnit( CodeGen code, CompUnit par, String name, File obj ) throws IOException {
        return makeCUnit(code,par,name,obj,obj!=null);
    }

    private static CompUnit makeCUnit( CodeGen code, CompUnit par, String name, File obj, boolean external ) throws IOException {
        // Slashed file name?  Move leading parts into parent CUs.
        int idx = name.indexOf("/");
        if( idx >= 0 ) {
            String head = name.substring(0,idx);
            CompUnit sub = makeCUnit(code,par,head,external ? externalObj(code,par,head) : null,external);
            return makeCUnit(code,sub,name.substring(idx+1).intern(),obj,external);
        }

        String fname = par==null ? name : (par._fname + "/" + name).intern();
        CompUnit cunit = code._compunits.get(fname);
        if( cunit != null ) return cunit;
        String cname = par==null ? name : (par._cname + "." + name).intern();
        code._compunits.put(fname, cunit = external ? new CompUnit(obj,par,fname,cname,name) : new CompUnit(par,fname,cname,name));
        return cunit;
    }

    // Parse a top-level string, used for e.g. testing
    static void parseSource( CodeGen code, String src ) {
        parseSource(code,"Test",src);
    }

    // Parse a top-level string with an explicit compilation-unit name.
    static void parseSource( CodeGen code, String fname, String src ) {
        CompUnit cunit = new CompUnit(fname,src);
        code._compunits.put(cunit._fname,cunit);
        parseAll(code,cunit);
    }

    // module_root/.../src.smp is source file name.
    static void parsePath(CodeGen code, String fname) {
        try {
            // Split and build the parent-path down to the source file.
            CompUnit cu = makeCUnit( code, null, fname );
            // Compile this CompUnit
            parseAll(code,cu);
        } catch( IOException ioe ) {
            throw new RuntimeException(ioe);
        }
    }

    private static void enqueue(CompUnit cu) {
        if( cu._par!=null && (cu._par._src!=null || (cu._par._obj!=null && cu._par._obj.exists())) ) enqueue(cu._par);
        if( cu._start==null && WORK.find(cu)==-1 ) WORK.add(cu);
    }

    private static void parseAll(CodeGen code, CompUnit cunit) {
        WORK.clear();           // Cleanup from prior tests
        NEEDS_LOAD.clear();
        REQUIRED_TYPES.clear();
        // Prime the pump with the first CompUnit
        enqueue(cunit);
        // Work through all unparsed compilation units and parse
        while( !WORK.isEmpty() ) {
            CompUnit cu = WORK.remove(0);
            // No source code?  Means we do not need to parse, but instead need to load the symbols as-if we parsed
            if( cu._src==null || cu._src.isEmpty() )
                loadDeps(code,cu); // Load recursive dependents
            else
                parseOne( code, cu ); // Parse
        }

        // All source units have now allocated their aliases, FIDXs and RPCs.
        // Only now import type tables and summaries, so a remote cofinite set
        // can exclude identities which belong solely to this compilation.
        for( CompUnit cu : NEEDS_LOAD )
            loadSummaries(code,cu);

        // Many types will have been declared cyclically either internally or
        // across multiple compilation units.

        // Close over all recursive types, and upgrade TYPES
        Ary<TypeStruct> ary = new Ary<>(TypeStruct.class);
        for( Type t : Parser.TYPES.values() )
            if( t instanceof TypeStruct ts )
                ary.add(ts);
        TypeStruct[] tss = Type.closeOver(ary.asAry(),Parser.TYPES);
        for( TypeStruct ts : tss )
            Parser.TYPES.put(ts._name,ts);
        for( var required : REQUIRED_TYPES.entrySet() )
            if( !(Parser.TYPES.get(required.getKey()) instanceof TypeStruct ts) || ts._fref )
                throw Parser.error("Unknown type '"+required.getKey()+"'",required.getValue());
        for( CompUnit cu : code._compunits.values() )
            if( cu._ext==null )
                cu._clz = (TypeStruct)Parser.TYPES.get(TypeStruct.addClzPrefix(cu._cname));
    }

    // Parse one Simple source code file.  Add all the FRefs produced to the worklist.
    private static void parseOne( CodeGen code, CompUnit cunit ) {
        cunit.setStart(code);
        // Parse a source file, return missing external references
        Ary<FRefNode> frefs = code.P.parse(cunit);

        // Find all missing external references, or complain.  This can trigger more parses.
        while( !frefs.isEmpty() ) {
            FRefNode fref = frefs.remove(0);
            // Symbol not found in source code (or we would not be here).
            // Search the module for the fref
            try {
                CompUnit xcunit = findCUnitModule(code,cunit,fref._name);
                if( xcunit == null )
                    xcunit = findCUnitExternalSimple(code,fref._name);
                if( xcunit != null ) {
                    // Replace the FRef with the discovered class name.
                    fref._name = TypeStruct.addClzPrefix(xcunit._cname);
                    cunit.addDep(xcunit);
                } else {
                    throw fref.err();
                }
            } catch( IOException ioe ) {
                throw new RuntimeException(ioe);
            }
        }
        addRequiredTypes(code,cunit);
    }

    private static void addRequiredTypes(CodeGen code, CompUnit cunit) {
        for( var required : code.P._requiredTypes.entrySet() ) {
            String typeName = required.getKey();
            // A forward use can have been resolved later in this source file.
            if( Parser.TYPES.get(typeName) instanceof TypeStruct ts && !ts._fref ) continue;
            try {
                CompUnit xcunit = findRequiredType(code,cunit,typeName);
                if( xcunit != null ) {
                    cunit.addDep(xcunit);
                    if( !typeName.equals(xcunit._cname) || (xcunit._obj!=null && xcunit._src==null) )
                        REQUIRED_TYPES.putIfAbsent(typeName,required.getValue());
                } else
                    throw Parser.error("Unknown type '"+typeName+"'",required.getValue());
            } catch( IOException ioe ) {
                throw new RuntimeException(ioe);
            }
        }
    }

    private static CompUnit findRequiredType(CodeGen code, CompUnit cunit, String typeName) throws IOException {
        for( CompUnit cu = cunit; cu != null; cu = cu._par ) {
            String symbol = typeName.startsWith(cu._cname+".")
                ? typeName.substring(cu._cname.length()+1)
                : typeName;
            CompUnit xcunit = findCUnitModule(code,cu,symbol);
            if( xcunit != null )
                return xcunit;
        }
        // Nested structs are declarations inside their owning object, not
        // necessarily separately published compilation-unit names. Validate
        // the full type only after that object's type table has been read.
        for( String name=typeName; ; ) {
            CompUnit cu = findCUnitExternalSimple(code,name);
            if( cu!=null ) return cu;
            int dot = name.lastIndexOf('.');
            if( dot<0 ) return null;
            name = name.substring(0,dot);
        }
    }

    // Load the public symbols for this CompUnit, and add dependent CompUnits to the NEEDS_LOAD list.
    private static void loadDeps(CodeGen code, CompUnit cunit) {
        // Load IR after parsing
        if( NEEDS_LOAD.find(cunit) != -1 )
            return;             // Already on the to-be-loaded list?
        for( CompUnit loaded : NEEDS_LOAD )
            if( loaded._obj.equals(cunit._obj) ) return; // Another class in the same object.
        try {
            NEEDS_LOAD.add(cunit);
            // Load dependent classes
            ElfReader elf = code.getElf(cunit._obj);
            elf.loadPublicSymbols();
            // Register bundled definitions before resolving dependencies or IR.
            for( String fname : elf._units )
                makeCUnit(code,null,fname,cunit._obj);
            for( String fname : elf._deps ) {
                // Check CompUnit for being up to date
                CompUnit sub = code._compunits.get(fname);
                if( sub==null ) sub=makeCUnit(code,null,fname,depObj(code,cunit,fname));
                // If not seen before or out of date, parse the new nested cunit
                if( sub._clz == null && WORK.find(sub)==-1 && NEEDS_LOAD.find(sub)==-1 )
                    enqueue(sub);
            }
        } catch( IOException ioe ) {
            throw new RuntimeException(ioe);
        }
    }

    private static File depObj(CodeGen code, CompUnit cunit, String fname) {
        File obj = CompUnit.dependencyObj(fname,cunit._smp!=null);
        if( obj == null )
            throw new RuntimeException("Cannot find Simple dependency '"+fname+"'");
        return cunit._smp!=null && obj.equals(new File(code._buildDir+"/"+fname+".o")) ? null : obj;
    }

    private static File externalObj(CodeGen code, CompUnit par, String name) {
        String cname = par==null ? name : par._cname + "." + name;
        ElfReader elf = code.findExternalSimple(TypeStruct.addClzPrefix(cname));
        return elf == null ? null : elf._file;
    }

    private static void loadSummaries(CodeGen code, CompUnit cu) {
        ElfReader elf = code.getElf(cu._obj);
        elf.loadPublicTypes(code);
        cu._clz = elf._clz;
        cu.setStart(code);
        new ProjNode(cu._start,1,"$mem").init();
        for( FunctionSummary summary : elf._functions ) summary.install(code,cu);
    }

    public static void loadCompUnit(CodeGen code, CompUnit cunit) {
        // Expecting a previously compiled object file
        assert cunit._obj != null;
        // Extract published symbols and put them in the internal tables;
        // cross-references will pick them up there.
        ElfReader elf = code.getElf(cunit._obj);
        if( elf._nodes!=null ) return;
        StartCUNode oldStart = cunit._start;
        StopCUNode oldStop = cunit._stop;
        ProjNode oldMem = oldStart==null ? null : oldStart.proj(1);
        if( oldMem!=null ) code.releaseReplacedNode(oldMem);
        elf.loadSimple(code);
        cunit._clz = (TypeStruct)Parser.TYPES.get(TypeStruct.addClzPrefix(cunit._cname));
        StartNode lstart = (StartNode)elf._nodes.at(0);
        StopNode  lstop  = ( StopNode)elf._nodes.last();

        // Add all new loaded functions to the linker table
        for( Node n : lstop._inputs ) {
            StopCUNode  stop = (StopCUNode)n;
            StartCUNode start = stop.start();
            CompUnit cu = code._compunits.get(start._fname);
            cu._start = start;
            cu._stop  = stop ;

            for( Node ret : stop._inputs ) {
                FunNode fun = ((ReturnNode)ret).fun();
                FunNode old = code._link(fun.sig().fidx());
                code.link(fun);
                if( old!=null && old.summary()!=null && !old.isDead() ) {
                    old.ret().keep();
                    for( int i = 1; i<old.nIns(); i++ )
                        if( old.in(i) instanceof CallNode call ) {
                            call.unlink(old,i--);
                            call.link(fun);
                        } else if( old.in(i) instanceof CProjNode proj && proj.in(0) instanceof CLInitNode init ) {
                            init.unlink();
                            init.link();
                            i--;
                        }
                    old.ret().unkeep().subsume(fun.ret());
                }
            }
        }

        // Hook the new code into the existing code graph
        for( Node lstopcu : lstop._inputs )
            code._stop.addDef(lstopcu);
        lstart.subsume(code._start);
        if( oldStart!=null && oldStart!=cunit._start ) {
            code.releaseReplacedNode(oldStart);
            int idx = code._stop._inputs.find(oldStop);
            if( idx!=-1 ) code._stop.delDef(idx);
            oldStart.subsume(cunit._start);
        }
        // Saved types describe the library's original compilation.  Repair
        // only the newly loaded graph; ordinary dependencies carry changes
        // into its callers without restarting whole-program analysis.
        ProjNode startMem = cunit._start.proj(1);
        if( startMem!=null ) code.keepUntilFinalize(startMem);
        // Opto may have discarded declarations referenced by the saved body.
        // Restore its dependency closure, not every declaration in the library.
        restoreSummaries(code,elf);
        Iter.imports(code,elf._nodes);

        // Add the new top-level loaded class
        Parser.TYPES.put(cunit._clz._name,cunit._clz);
        // Layout belongs to the allocator's object result. An initializer's
        // private-memory return no longer promises initialized field values.
        Field inst = cunit._clz.field("<new>");
        if( inst != null && inst._t instanceof TypeFunPtr tfp && tfp._ret instanceof TypeMemPtr ptr )
            Parser.TYPES.put(cunit._cname,ptr._obj);
    }

    public static CompUnit findCompUnit(CodeGen code, CompUnit cu, String symbol) {
        // Symbol not found in source code (or we would not be here).
        // Search the module for the fref
        try {
            CompUnit local = findCUnitModule(code,cu,symbol);
            if( local != null )
                return local;
            return findCUnitExternalSimple(code,symbol);
        } catch( IOException ioe ) {
            throw new RuntimeException(ioe);
        }
    }

    private static void restoreSummaries(CodeGen code, ElfReader loaded) {
        BitSet needed=new BitSet();
        for( FunctionSummary summary : loaded._functions )
            for( int fidx : summary.classDependencyFIDXs() ) needed.set(fidx);
        boolean changed;
        do {
            changed=false;
            for( CompUnit cu : code._compunits.values() ) {
                if( cu._src!=null || cu._obj==null ) continue;
                ElfReader elf=code.getElf(cu._obj);
                if( elf._nodes!=null || elf._functions==null || !elf._units[0].equals(cu._fname) ) continue;
                for( FunctionSummary summary : elf._functions ) {
                    if( !needed.get(summary.sig().fidx()) ) continue;
                    FunNode old=code._link(summary.sig().fidx());
                    if( old!=null && !old.isDead() ) continue;
                    if( cu._start==null || cu._start.isDead() ) cu.setStart(code);
                    if( cu._start.proj(1)==null )
                        code.keepUntilFinalize(new ProjNode(cu._start,1,"$mem").init());
                    summary.install(code,cu);
                    for( int fidx : summary.classDependencyFIDXs() ) needed.set(fidx);
                    changed=true;
                }
            }
        } while( changed );
    }

    // Find the symbol in module, starting from cunit.  This searches up the nested
    // class chain and sideways 1 step, so that any prefix of the class chain can
    // be skipped as a shortcut.  Symbol can have dotted names, which then go
    // down into classes.  e.g.
    //   A/X/Y exists.
    //   A/B contains X.Y, which is a shortcut for A.X.Y

    // However if A/B contains "Y", the search would be for A.B.Y then A.Y both of
    // which do not exist.
    private static CompUnit findCUnitModule( CodeGen code, CompUnit cunit, String symbol ) throws IOException {
        if( cunit == null ) {
            // The module root is also a namespace. In particular, a root
            // client can resolve sys.text from source, without installed .o's.
            String fname=symbol.replace('.','/');
            if( !new File(code._modDir+"/"+fname+".smp").exists() ) return null;
            CompUnit root=makeCUnit(code,null,fname);
            if( root._clz==null && WORK.find(root)==-1 ) enqueue(root);
            return root;
        }

        // Check self
        if( cunit._name.equals(symbol) )
            return cunit;

        // If symbol is itself nested (has embedded dots), move the leading part
        // over to the CompUnit path.  So e.g.:
        //   CompUnit{A.B}, Symbol="X.Y"
        // becomes
        //   CompUnit{A.B.X}, Symbol="Y"
        int dotIdx = symbol.indexOf(".");
        if( dotIdx != -1 ) {
            String pre = symbol.substring(0,dotIdx);
            String rest = symbol.substring(dotIdx+1 );
            String fname = cunit._fname + "/" + pre;
            File f = new File( code._modDir + "/" + fname + ".smp" );
            if( f.exists() ) {
                CompUnit sub = makeCUnit(code,cunit,pre);
                // Note that "sub" itself is not put on the to-be-parsed-list.  We're
                // referring to a child class and do not need to parse the middles.
                CompUnit dcunit = findCUnitModule(code,sub,rest);
                if( dcunit != null )
                    return dcunit; // Nested dot search found cunit
            }
        }

        // Look in mod / fname / name / symbol.smp
        String fname = cunit._fname + "/" + symbol;
        File f = new File( code._modDir + "/" + fname + ".smp" );
        if( f.exists() ) {
            CompUnit sub = makeCUnit(code,cunit,symbol);
            // If not seen before or out of date, parse the new nested cunit
            if( sub._clz == null && WORK.find(sub) == -1 )
                enqueue(sub);
            return sub;
        }

        // Look up the scope
        return findCUnitModule( code, cunit._par, symbol );
    }

    // Search external Simple objects only.  C linkage uses explicit "C"
    // declarations, which produce ExternNodes and are resolved by the linker.
    public static CompUnit findCUnitExternalSimple( CodeGen code, String symbol ) {
        String clzName = symbol.startsWith(TypeStruct.CLZ) ? symbol : TypeStruct.addClzPrefix(symbol);
        String cname = clzName.substring(TypeStruct.CLZ.length());
        String fname = cname.replace('.','/');

        CompUnit cunit = code._compunits.get(fname);
        if( cunit != null )
            return cunit;

        ElfReader elf = code.findExternalSimple(clzName);
        if( elf == null )
            return null;

        try {
            cunit = makeCUnit(code,null,fname,elf._file);
        } catch( IOException ioe ) {
            throw new RuntimeException(ioe);
        }
        // Discover names during parsing; leave types and summaries on NEEDS_LOAD.
        // Reading them here would precede later local declarations.
        TypeStruct clz = (TypeStruct)Parser.TYPES.get(clzName);
        if( clz == null )
            Parser.TYPES.put(clzName,clz = TypeStruct.make(clzName,true));
        cunit._clz = clz;
        if( WORK.find(cunit) == -1 && NEEDS_LOAD.find(cunit) == -1 )
            enqueue(cunit);
        return cunit;
    }
}
