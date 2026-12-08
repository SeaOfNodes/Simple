# Allocation: points-to checkpoint and next experiment

## Implemented boundary

`Allocation` computes `PointsTo` and does not choose storage or rewrite the IR.
The existing runtime allocation remains in use. PointsTo is a field-sensitive,
flow-insensitive inclusion analysis with one site per NewNode/static pointer,
weak field updates, and shared function parameters/results. Its tests and
verification hooks remain. The call/loop graph is an on-demand diagnostic view,
not an allocation lifetime proof.

## Why the first strategy prototype was removed

The prototype gathered allocation and pointer-use locations, took their LCA in
the global call-graph dominator tree, propagated holder lifetimes to field
contents, and estimated allocation counts along call/loop paths. It then matched
fixed-stack, growing-tip, and buddy candidates. Replacement matches were only
provisional, not proofs of safe recycling. There was no explicit deletable-object
contract to match to a free list.

The decisive counterexample was BubbleSort's scanner:

```text
parseAryI64:
    s = new scan(input)
    s.match('[')       // match calls skip
    ...               // s is used only while parsing
```

The scanner should fit in parseAryI64's frame. PointsTo did not mark this site
escaping, but Allocation mapped uses in match/number to their shared function
vertices. Those vertices have other/default callers, so the global LCA reached
START. An unrelated caller of match has its own self; it cannot acquire this
scanner merely by executing the same code. Global graph dominance loses which
invocation carries the pointer. Removing all external edges is not the fix:
publication, returned allocations, and retention through longer-lived holders
must still propagate lifetime requirements outward.

There is a related precision limit in the current PointsTo: merged parameters
and results can make returning an argument from a public function look like
publishing a local caller's object. Returning self to its own caller is not the
same as returning that object to every other caller. PointsTo is retained as a
conservative baseline; it is not a context-sensitive lifetime analysis.

The ten-example survey had 88 reachable allocation sites: 7 fixed-stack choices,
36 provisional buddy choices, and 45 unmatched sites. These were prototype
diagnostics, not a demonstrated inability to allocate those programs. In
particular, the label "outside/native retention unknown" also covered public
returns and was too broad. The survey, strategy tests, decision annotations,
and implementation were removed rather than made into a permanent framework.

Other lessons:

- Weak points-to field sets are not unique-ownership proofs. Grouping replacement
  buffers by such sets admitted unrelated arrays.
- A dependency of new capacity on old capacity does not prove monotonic growth,
  exclusive use of the stack tip, or the end of old-buffer borrows.
- Tuple/linkage users are not all pointer users. Return/CallEnd/Summary pointer
  components must not drag unrelated memory/control/linkage uses into lifetimes.
- A NewNode set records possible referents, not mutual exclusion. Conditional
  allocations can share a maximum-sized slot when their lifetimes permit;
  separately allocated, simultaneously live objects cannot share merely because
  a Phi's points-to set contains both.
- Dijkstra's local runtime-sized dist array suggests a possible additional
  strategy: one-shot dynamic stack reservation. It was not implemented.

## Proposed experiment: polymorphic allocation signatures

The next direction is an H-M-style structural allocation type, freshened at each
call. NewNodes provide allocation provenance; allocation variables can contain
sets of NewNodes. Field aliases are constant structural labels. Function types
transform open rows of required points-to facts, preserving an implicit
unaffected remainder. Illustrative notation, not a finalized grammar:

```text
{ [P.fld -> A] | rho }
    -> replace(P.fld, A -> New#n)
    -> { [P.fld -> New#n] | rho }
```

Rows can contain multiple facts such as `[P.fld1 -> B], [Q.fld2 -> C]`.
Composition matches output facts to the next operation's input requirements.
The shared row variable rho preserves facts outside the affected portion.
Retain use/replace/drop relationships as structural information: endpoint rows
alone lose both accesses that leave facts unchanged and replacement order.

For scan.match, a symbolic self is used during the invocation, including by
scan.skip. Instantiating that signature with a local scanner must not connect it
to unrelated callers' self values. A returned reference follows the caller's
result uses; a retained reference follows its holder; publication remains an
explicit outward constraint. The standalone type-variable core below is now
available for experiments; inference of allocation signatures is not implemented.

Replacement is a specific ordered pattern, often within one basic block:

```text
A = P.fld
B = new ...
copy(A,B)
P.fld = B
// Drop A once no remaining references require it.
```

Recognizing `replace(P.fld, A -> B)` need not require general flow-sensitive
points-to analysis. It removes the old field reference; reclaiming A additionally
requires the end of other borrows/retention. Capacity doubling is not required.
A drop is a lifetime-end constraint to check, not permission to discard uses.

Open representation questions for the experiment:

- A and B can originate at the same NewNode in different iterations. Preserve
  distinct incoming/new symbolic objects while retaining the shared provenance.
- Branch joins must combine possibilities without making conditional
  replacements or drops unconditional. The first experiment can decline these
  replacement proofs.
- An unnamed fact is preserved only if unaffected. If Q aliases P, updating
  P.fld must account for Q.fld too. A distinct surviving reference to A can
  prevent its drop. May-points-to rows alone do not establish disjointness.
- Specify how signature uses, returns, and retention become frame requirements;
  print the relationship responsible for any outward lifetime extension.

Start by placing the scanner in parseAryI64 using composed use/field/return
signatures. Keep storage-strategy heuristics and eventual lowering separate.
Recursion/SCC treatment remains deferred. The intended later strategy basket
includes fixed singleton slots, explicit growable arrays at an available stack
tip, hand-over-hand arrays with buddy allocation, explicitly deletable objects
with a free list, and actionable errors where no strategy applies.

Cliff's AA implementation also supports overloading: select the unique term in a
bag that permits unification; multiple matches are ambiguous, no match is a
unification failure. Keep this available as a possible structural-pattern tool;
it is not required for the first experiment or automatically the policy for
ranking multiple valid allocation strategies.

## Standalone structural core

The `com.seaofnodes.simple.tvar` package distills AA's TV3 implementation into
six classes. It is not called by Allocation and has no Node/CodeGen dependency.

- `TVar` supplies representative lookup, destructive structural unification,
  memoized fresh copying, and printing that displays cycles and shared terms.
  Matching constructors are linked before descending into their saved children,
  so recursive pairs terminate without global visited tables.
- `TVLeaf` supplies unconstrained variables and constrained row variables.
- `TVBase` holds finite NewNode provenance sets using immutable TypeSets. Copies
  share the set payload, not the mutable variable. Two symbolic objects can have
  identical site sets without being the same variable.
- `TVPtr` and `TVLambda` provide pointer and input/output constructors. The latter
  can take rows of facts as input and output; no runtime calling convention is
  built into it.
- `TVStruct` provides rows with sorted, interned labels and a shared remainder
  edge named `<rho>`. That spelling is reserved and cannot be an ordinary source
  field name; a field called `rho` remains valid. The `rho()` accessor follows
  the remainder, which can be unresolved or bound to another row. Null closes
  the row. Closed rows match exactly, unlike AA's closed-struct intersection.

`P.buf` and `Q.buf` are distinct opaque labels. There is no automatic parsing,
alpha-renaming, or owner-alias resolution based on their spelling. A future
allocation-signature builder must map owners/fields into a common label scheme
before matching signatures, or replace these labels with structural owner/field
keys. Merely spelling a qualified name does not prove that P and Q are distinct.

Freshening uses one identity map across the whole graph, entering each copy
before visiting children. Repeated variables stay shared within the copy;
separate calls get independent instances. Optional non-generic roots and their
reachable subgraphs retain their identity. A completed signature is assumed:
later refinements are not propagated into earlier instances. There is no fused
fresh-unify, delayed dependency machinery, widening, nil inference, or overload
resolution in this core. Unification errors abort the attempted inference;
there is no rollback for speculative overload trials.

Row variables remember excluded prefix labels, so later bindings cannot add a
duplicate field or a non-row term. Recursive field values are allowed; cyclic
rho spines are rejected. These are structural row constraints, not proofs of
heap disjointness, ownership, replacement, or safe drop. `TVarTest` exercises
cycles, fresh sharing, independent instantiation, non-generic references,
site-set union, and the shared-rho input/output pattern with an unchanged fact.

## References

- Cliff Click, *A Hindley-Milner Intuition*, July 2024:
  `Dropbox/Presentations/2024_HM/2024_07_HM.odp` (also PDF). Structural types,
  unification over union-find, and freshening at polymorphic uses are the shared
  starting point. AA contains a more extended implementation.
- Talpin and Jouvelot, [Polymorphic type, region and effect inference](https://www.cambridge.org/core/journals/journal-of-functional-programming/article/polymorphic-type-region-and-effect-inference/CC658A8BA695A47E0113BE4DD3BBB4CB).
- Tofte and Talpin, [Implementation of the typed call-by-value lambda-calculus using a stack of regions](https://doi.org/10.1145/174675.177855).
- Cornell, [Separation Logic](https://www.cs.cornell.edu/courses/cs6115/2024fa/lectures/lec14_separation_logic.html):
  the frame rule supplies relevant background for preserving an unaffected heap
  remainder; ordinary points-to rows do not automatically satisfy its premises.
