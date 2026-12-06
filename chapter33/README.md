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

Every class initializer (`<clinit>`) returns an `i64` status, including implicit
returns of its final expression. Simple ignores the result of internal class
initialization calls; the host exit boundary supplies any required truncation.
Integer values therefore need no narrowing in the IR. Floats convert to integers;
pointers become 0 for null and 1 otherwise, without publishing the pointer.
Ordinary functions retain their inferred return types.

Unloaded function summaries retain their possible callees through function-pointer
edges. These references keep a single default caller on each target without
publishing its function pointer. Loading a body connects its concrete calls before
releasing the summary references. Single-caller inlining therefore waits until
both escaped callers and live summarized callers have been accounted for.

From this directory, run `make -j8 tests` for the full suite, including the type
lattice, compiler regressions, library tests, and native integration tests.
Run `make -j8 release` to build the compiler and runtime.

See the [grammar](docs/33-grammar.md) and [examples](docs/examples/README.md).
