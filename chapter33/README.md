# Chapter 33: Automatic Memory Management

English | [日本語](README.ja.md)

[Previous: Chapter 32 — Compiler Internal Speedups](../chapter32/README.md)

This chapter starts with the completed chapter 32 compiler. Automatic memory
management will be introduced in small steps, keeping the full test suite passing.
The `Allocation` phase follows loop normalization and computes points-to facts
through the separate `PointsTo` analysis. It does not change the IR, choose
storage, or insert reclamation.

`PointsTo` is a flow-insensitive, field-sensitive inclusion analysis: one site
per `NewNode` or static pointer constant, with weak field updates and one shared
element field per array. Calls share callee facts; earlier inlining supplies
context separation. Unloaded/native calls conservatively expose reference
arguments and may return unknown storage or compatible escaped sites. These
boundary approximations are not ownership or lifetime proofs.

Tests can stop at `CodeGen.Phase.Allocation`, inspect
`code._allocation._pointsTo`, and explicitly call `verify()` to recheck the
fixed point. Normal compilation does not run that extra verification walk.
Use `--dump-after-allocation` to print the facts, or set the JVM property
`-Dsimple.pointsTo.dump=true` when running tests. `PointsToTest` covers local
objects, fields, arrays, loops, recursion, escapes, and imported summaries.

`--dump-call-graph` prints the ASCII view at Allocation: functions,
distinct call sites, and loop-iteration frames, in topological order and indented
by their nesting dominator tree. Call edges include conditional class
initialization. This is activation nesting, not ordinary CFG dominance; a loop
frame lasts one iteration. Default callers, unloaded summaries, and native or
unknown targets remain explicit boundaries. Recursive cycles and vertices
downstream of them are listed separately, without claiming a topological order
or dominator. Recursion handling for allocation remains future work.

While stopped at Allocation, `code._allocation.callGraph().print("main",false)`
focuses the display on functions reachable from `main`, retaining full-graph
dominators and incoming caller IDs. Pass `true` to include individual allocation
sites and sizes instead of just counts. Pointer uses remain in the separate
PointsTo dump. The graph is built only when requested, not during normal
compilation. Its global dominators describe graph nesting, not object lifetimes:
unrelated callers of a shared function do not extend a local object's lifetime.
`CallGraphTest` checks nesting, shared
callees, class initialization, recursion boundaries, and dominators against
vertex removal.

The first lifetime/strategy prototype has been removed. The
[allocation design notes](docs/allocation-design.md) preserve why global
call-graph LCAs were too weak and the proposed next experiment with polymorphic
allocation signatures. The experimental `AllocationSignatures` walk now
instantiates callee signatures with fresh TVars at each call site. It is invoked
on demand with `code._allocation.signatures()` or
`--dump-allocation-signatures`; normal compilation still computes only PointsTo.
The standalone `tvar` package supplies structural unification and fresh copies,
including rows with a reserved `<rho>` remainder. Pointer variables carry site
sets and their own field rows, with field aliases distinguishing unrelated
classes' same-spelled fields. `AllocationSignaturesTest` checks caller isolation,
returned arguments, field retention, static sharing, and the source scanner.
Native/unloaded calls, recursion, and runtime class initialization remain
explicit incomplete boundaries. These signatures do not establish lifetimes
or prove replacement/drop safety.

`code._allocation.choices()` / `--dump-allocation-choices` applies the first
storage heuristic: a constant-size allocation, outside loops, that remains
local to a complete function signature can use a fixed slot in that function's
frame. Boundary reachability follows fields from parameters/statics, the result,
and retained pointers. Every NewNode is listed with either its frame and size
or the reasons no lifetime choice was found. Loop/caller placement, growing
tips, and hand-over-hand replacement remain deferred. Choices are diagnostic;
they do not alter generated allocation or reclamation code.

Every class initializer (`<clinit>`) returns an `i64` status, including implicit
returns of its final expression. Simple ignores the result of internal class
initialization calls; the host exit boundary supplies any required truncation.
Integer values therefore need no narrowing in the IR. Floats convert to integers;
pointers become 0 for null and 1 otherwise, without publishing the pointer.
Ordinary functions retain their inferred return types.

`TypeMem._inits` records the class `$init` flags definitely true at a memory
point. It is an interned `TypeSet` using existing field aliases, so imported
summaries use the ordinary alias renaming. Absence means unknown, not false.
Control-flow merges intersect guarantees; call returns preserve the caller's
guarantees and add those established by the callee. Unknown entry memory starts
with none. The flag retains its existing meaning and first-touch behavior;
this analysis neither pre-initializes classes nor hoists their initializers.

Precise memory slices carry only their own flag; bulk memory carries the
remaining flags. Splitting, joining, lowering, and inlining preserve this
division. A `$init` load consults its memory type rather than walking backward
through callers. Summary serialization includes the set (IR format 16), so
older object files must be rebuilt. This tracks one boolean fact per class,
without introducing a general type-per-alias memory map or a second identity
mapping just for class flags.

Classes with only final constant fields can start initialized in their static
data image. `StartCU.compute()` recognizes a narrow optimized initializer shape:
constant field-memory slices or constant Stores into final fields, plus the
class's own `$init = true` store, with no remaining calls, branches, or other
memory effects. Each stored value must be a subtype (`isa`) of its declared
field type. No separate analysis pass is needed. A nested
class also requires its parent to be preinitialized, so removing its check
cannot skip the parent's effects. `sys` qualifies under this rule.

The result is retained on the compilation unit, written into the object file,
and used to seed the entry memory's `$init` fact and remove redundant CLInit
nodes. The static data image contains the constant fields and `$init = true`.
Proven values are saved separately from declaration types: `i64 ~SECOND = 1000`
keeps its eight-byte slot while the image contains 1000. Stores with broad
declarations fold only after the whole initializer qualifies, so rejecting a
side-effectful initializer cannot lose its writes. Imports retain both the
declarations and the proven image values.
Mutable fields and final fields whose initialization still has runtime effects
remain on the ordinary first-touch path. This deliberately excludes more
general constant initial-state images and initializer hoisting.

An immutable native binding such as `i32 ~EIO = "C"` also needs no class
initialization work. Its value is supplied by native storage and remains
unknown to Simple; it has no slot in the class image. The final qualifier
survives imports and forbids Simple writes, including in the class initializer.
Unqualified numeric C bindings remain mutable. The CRT exports the error codes
as C `const` objects, allowing `sys.libc` to preinitialize too.

Unloaded function summaries retain their possible callees through function-pointer
edges. These references keep a single default caller on each target without
publishing its function pointer. Loading a body connects its concrete calls before
releasing the summary references. Single-caller inlining therefore waits until
both escaped callers and live summarized callers have been accounted for.

From this directory, run `make -j8 tests` for the full suite, including the type
lattice, compiler regressions, library tests, and native integration tests.
Run `make -j8 release` to build the compiler and runtime.

See the [grammar](docs/33-grammar.md) and [examples](docs/examples/README.md).
