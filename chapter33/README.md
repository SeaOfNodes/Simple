# Chapter 33: Automatic Memory Management

English | [日本語](README.ja.md)

[Previous: Chapter 32 — Compiler Internal Speedups](../chapter32/README.md)

This chapter starts with the completed chapter 32 compiler. Automatic memory
management will be introduced in small steps, keeping the full test suite passing.
No new allocation analysis or reclamation is implemented yet.

From this directory, run `make -j8 tests` for the full suite, including the type
lattice, compiler regressions, library tests, and native integration tests.
Run `make -j8 release` to build the compiler and runtime.

See the [grammar](docs/33-grammar.md) and [examples](docs/examples/README.md).
