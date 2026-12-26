# The linear dialects (G0)

25 December 2026 · @JimN's brief; revised 26 December 2026
Built in mlir-nix `ce22cc7`. `include/NixDialect/UringLease.td` is the reference for syntax, types and laws; this chapter says
what building it corrected, what holds it, and what was built beside it and taken out.

## 1. What was built

| Path in mlir-nix | What it holds |
|---|---|
| `include/NixDialect/UringLease.td`, `UringLease.h`, `lib/Dialect/UringLeaseDialect.cpp`, `MvsDialect.cpp` | `uring`: `!uring.lease<ring q, T...>`; `acquire`, `window`, `release`. `mvs`: `!mvs.borrow<T>`; `borrow`, `read`, `write`, `end`. The pass `linear-to-trikeshed` |
| `include/NixDialect/LinearTraits.h` | The op traits `MustConsumeOnce` and `Consumes` |
| `include/NixDialect/CMakeLists.txt`, `ToolDialects.h`, `lib/CMakeLists.txt`, `lib/Dialect/NixDialect.cpp` | Generation and registration |
| `test/mlir/uring-lease.mlir`, `uring-lease-invalid.mlir` | §5 |

The `mach` dialect is the pattern: the first that lowers whole into `trikeshed` (`include/NixDialect/Mach.td`,
`lib/Dialect/MachDialect.cpp`, `lib/Dialect/MachToTrikeShed.cpp`). The ring is `composite::LaneType`
(`include/Composite/TrikeShedCore.td`, "The ring"): `!trikeshed.lane<ring q, T...>`, a count, a head, and row `i` at
`(head + i) & (q - 1)`, its room a power of two as `RingSeries` has it
(`src/commonMain/kotlin/borg/trikeshed/collections/RingSeries.kt`).

## 2. What was taken out

`ce22cc7` also held a dialect named `deontic`: `!deontic.cap<T>`, `deontic.with_layer`, `!deontic.outcome`, `deontic.gate` with a
credit operand, and `deontic.policy`, whose text nothing read. No pass lowered it. It was removed on 26 December 2026, because CCEK
already has each thing it named ([README.md](README.md), "CCEK is carried, not translated"). The check that was to go with it, an
error in TrikeShed's own compile, is withdrawn too.

## 3. What building it corrected

| The specification said | What is so | Now |
|---|---|---|
| `NativeOpTrait<"mlir::linear::MustConsumeOnce">` names the trait | It generates `::mlir::OpTrait::mlir::linear::MustConsumeOnce`, which names nothing | The trait's `cppNamespace` is set |
| One `.td` for two dialects needs only `-dialect=` | `-gen-op-defs` puts all seven ops in both lists, and a dialect may register no other's; two dialects' generated helpers also collide in one `.cpp` | `-op-include-regex` for each, and a `.cpp` for each |
| The lease's own uses are checked | A row read from a window after the release uses the window, not the lease, so nothing caught it | What a view gives is followed, through slices and branches |
| `uring.release` moves the head by the leased count, and that is the ring's drain | They differ when a row is appended in between: the drain lets it go unread; and an append to a full ring displaces a leased row | Between the two the ring is only read |
| `mvs.borrow` lends any value, and a write stores to "the owner's cells" | An SSA value has no cells, and does not change | An integer or a float is lent, and `mvs.end` gives back what the loan made of it |

## 4. The `uring` and `mvs` dialects

### 4.1 Lowering

| Op | `linear-to-trikeshed` |
|---|---|
| `uring.acquire` | `trikeshed.size` of the ring: how many rows are leased |
| `uring.window` | `trikeshed.take`, a column. An `at` of the window is an `at` of the ring and allocates nothing; what takes the window whole (a fold, a call) takes a `trikeshed.series` of its rows, filled once |
| `uring.release` | `trikeshed.drain` to nowhere: two stores, and how many rows went |
| `mvs.borrow`, `write` | a ring with room for one row, in the function's entry block, and an append to it, which displaces the row before |
| `mvs.read`, `end` | `trikeshed.at` 0 |

### 4.2 The `MustConsumeOnce` trait

For each result of an op that has the trait (`linear::verifyMustConsumeOnce`):

1. only its own dialect's ops take it, so it is not returned, stored, yielded or handed to a call;
2. exactly one of them has the trait `Consumes`, and stands in the block that made the value;
3. nothing after that one reads the value, or anything but a number that a reader of it gave, however many ops on.

So the ring's head advances, in O(1), when every slice of the window has been read, and that is checked before anything runs.
`AcquireOp::verify` adds the ring's half: until the release it is only read, by whatever column of it it is named. A ring that a
caller hands over under two names is two rings to this check.

## 5. What the tests hold

- `uring-lease.mlir`, executed by `mlir-runner` against answers worked by hand: a ring leased four times, once across the end of
  its rows and once empty; loans written by a loop, begun anew in a loop, and two at once. It also checks that a window read by
  index allocates nothing.
- `uring-lease-invalid.mlir`, nineteen refusals.
- Mutants of the verifiers and the lowering were each caught ([evidence/g0-20261225/verification.json](evidence/g0-20261225/verification.json),
  which records `ce22cc7` as it was, `deontic` included). With `deontic` taken out the suite is 98 of 98 and the evaluator's
  language tests 488 of 488.

## 6. What is open

- A lease ends in the block that made it, so it cannot say that a buffer is out at a device. That takes a descriptor id and the
  completion that gives the buffer back (05-ring2-actors-storage.md §4).
- mlir-nix's rule is that its C++ only shrinks (`scripts/cxx-lines.py`). These two dialects add to it.
