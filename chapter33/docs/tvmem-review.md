# TVMem implementation checkpoint

The cleanup checkpoint preserves the in-progress AllocSig2/TVar rewrite before
implementing memory rows. It is not a completed allocation-signature analysis.
Normal compilation still computes only PointsTo; no allocation strategy or
reclamation is enabled.

Kept: Timers' iterative grow/retry, Node's iterative graph walk (with cleanup
even when a callback throws), PointsTo's site-set accessor, tuple signatures,
the TypeMemPtr._pub TODO, editor indentation, and the design/review notes.

Removed: AllocationSignatures, AllocationChoices, their obsolete diagnostics
and tests, and TVReplace. Their flow-insensitive pointer-field equations and
local replacement matcher are superseded by memory-versioned AllocSig2. The
partially commented-out TVarTest also depended on that superseded API; the
memory implementation will add runnable structural and memory-row tests.
The pre-cleanup tracked diff is saved locally in
`build/review-checkpoint/before-cleanup.patch`; the earlier committed design is
also available in Git.

The checkpoint's AllocSig2 and tvar classes still contain implementation TODOs.
The next diff will implement excluding memory remainders, single-alias slices,
and Load/Store constraints, with the remaining inference boundaries documented.

Cleanup validation: `make -j8 --output-sync=target tests CTAGS=` passed, including
all four lattice partitions and native/library tests. This does not exercise
the incomplete AllocSig2 path. Log: `build/review-checkpoint/cleanup-tests.log`.
