# The deontic and linear dialects (G0)

25 December 2026 · @JimN's brief
Built in mlir-nix `ce22cc7`, the same day. The two `.td` files are the reference for syntax, types and laws; this chapter says
what they decided, what building them corrected in the specification that stood here (written against TrikeShed `6008d56ca9f8`
and mlir-nix `f58ba1c50800`), and what is still open.

## 1. What was built

| Path in mlir-nix | What it holds |
|---|---|
| `include/NixDialect/DeonticOps.td`, `Deontic.h`, `lib/Dialect/DeonticDialect.cpp` | `deontic`: `!deontic.cap<T>`, `!deontic.failure`, `!deontic.outcome<Ok, Fail>`; `policy`, `gate`, `outcomeFold`, `failure_kind`, `with_layer`, `yield` |
| `include/NixDialect/UringLease.td`, `UringLease.h`, `lib/Dialect/UringLeaseDialect.cpp`, `MvsDialect.cpp` | `uring`: `!uring.lease<ring q, T...>`; `acquire`, `window`, `release`. `mvs`: `!mvs.borrow<T>`; `borrow`, `read`, `write`, `end`. The pass `linear-to-trikeshed` |
| `include/NixDialect/LinearTraits.h` | The op traits `MustConsumeOnce` and `Consumes` |
| `include/NixDialect/CMakeLists.txt`, `ToolDialects.h`, `lib/CMakeLists.txt`, `lib/Dialect/NixDialect.cpp` | Generation and registration |
| `test/mlir/uring-lease.mlir`, `uring-lease-invalid.mlir`, `deontic.mlir`, `deontic-invalid.mlir` | §7 |

Not built, and part of G2 in [08-gap-ledger.md](08-gap-ledger.md): the reader of a policy's XACML, the lowering of
`deontic.gate`, and the FIR2 check of §6.

## 2. What it follows

The `mach` dialect is the pattern: the first that lowers whole into `trikeshed` (`include/NixDialect/Mach.td`,
`lib/Dialect/MachDialect.cpp`, `lib/Dialect/MachToTrikeShed.cpp`). The ring is `composite::LaneType`
(`include/Composite/TrikeShedCore.td`, "The ring"): `!trikeshed.lane<ring q, T...>`, a count, a head, and row `i` at
`(head + i) & (q - 1)`, its room a power of two as `RingSeries` has it
(`src/commonMain/kotlin/borg/trikeshed/collections/RingSeries.kt`).

## 3. What building it corrected

| The specification said | What is so | Now |
|---|---|---|
| `NativeOpTrait<"mlir::linear::MustConsumeOnce">` names the trait | It generates `::mlir::OpTrait::mlir::linear::MustConsumeOnce`, which names nothing | The trait's `cppNamespace` is set |
| One `.td` for two dialects needs only `-dialect=` | `-gen-op-defs` puts all seven ops in both lists, and a dialect may register no other's; two dialects' generated helpers also collide in one `.cpp` | `-op-include-regex` for each, and a `.cpp` for each |
| `failure_kind` is an `EnumAttr` over the `I32EnumAttr` | Both generate a class `FailureKindAttr` | The `I32EnumAttr` alone, written as a word: `else drop` |
| The lease's own uses are checked | A row read from a window after the release uses the window, not the lease, so nothing caught it | What a view gives is followed, through slices and branches |
| `uring.release` moves the head by the leased count, and that is the ring's drain | They differ when a row is appended in between: the drain lets it go unread; and an append to a full ring displaces a leased row | Between the two the ring is only read |
| `mvs.borrow` lends any value, and a write stores to "the owner's cells" | An SSA value has no cells, and does not change | An integer or a float is lent, and `mvs.end` gives back what the loan made of it |
| `deontic.with_layer` takes a cap and gives its body the element | Then no cap ever enters a scope, and a gate needs one | It takes the element, and its body holds the cap |
| `credit = 0` is `channel_full` | AMQP 1.0 §2.6.7 says "less than or equal to zero": a receiver may lower the limit below what was sent | `credit <= 0`, signed |

## 4. The `deontic` dialect

### 4.1 Types

| Type | Invariant | Checked by |
|---|---|---|
| `!deontic.cap<T>` | The authority to act over the CCEK element T. A scope holds it: `deontic.with_layer`'s body, or a function that was handed it | `GateOp::verify`, `WithLayerOp::verify` |
| `!deontic.failure` | One of `drop`, `escalate_to_pony`, `channel_full` (0, 1, 2) | the enum |
| `!deontic.outcome<Ok, Fail>` | `Fail` is `!deontic.failure`; `Ok` is no cap | `OutcomeType::verify` |

### 4.2 Syntax

```mlir
deontic.policy @ring1_net "<PolicySet/>"
%gate = deontic.gate %cap, %frame, %credit by @ring1_net else drop : !deontic.cap<T>, F -> !deontic.outcome<F, !deontic.failure>
```

### 4.3 Laws of the ops

| Op | What the verifier refuses | Lowering |
|---|---|---|
| `deontic.policy` | nothing yet: the text is carried unread | G2 |
| `deontic.gate` | a cap that an op made or a block chose; `else channel_full`, which is the want of credit; a policy that is no `deontic.policy` of the module; an outcome that admits another type than the value's | G2: credit first, then the policy as a bounded DAG |
| `deontic.outcomeFold` | a region that does not take its side, or does not yield what the op gives | G2 |
| `deontic.with_layer` | a cap among its results; a body that does not take the cap of its element | G2: the body, in place |

Only Permit admits, which is XACML 3.0's deny-biased enforcement point (§7.2.2). A gate sees its own function: a cap that an op
made and a call handed on is for the lowering to refuse, as `mach-to-trikeshed` refuses such a right.

## 5. The `uring` and `mvs` dialects

### 5.1 Lowering

| Op | `linear-to-trikeshed` |
|---|---|
| `uring.acquire` | `trikeshed.size` of the ring: how many rows are leased |
| `uring.window` | `trikeshed.take`, a column. An `at` of the window is an `at` of the ring and allocates nothing; what takes the window whole (a fold, a call) takes a `trikeshed.series` of its rows, filled once |
| `uring.release` | `trikeshed.drain` to nowhere: two stores, and how many rows went |
| `mvs.borrow`, `write` | a ring with room for one row, in the function's entry block, and an append to it, which displaces the row before |
| `mvs.read`, `end` | `trikeshed.at` 0 |

### 5.2 The `MustConsumeOnce` trait

For each result of an op that has the trait (`linear::verifyMustConsumeOnce`):

1. only its own dialect's ops take it, so it is not returned, stored, yielded or handed to a call;
2. exactly one of them has the trait `Consumes`, and stands in the block that made the value;
3. nothing after that one reads the value, or anything but a number that a reader of it gave, however many ops on.

So the ring's head advances, in O(1), when every slice of the window has been read, and that is checked before anything runs.
`AcquireOp::verify` adds the ring's half: until the release it is only read, by whatever column of it it is named. A ring that a
caller hands over under two names is two rings to this check.

## 6. The FIR2 partner (TrikeShed)

TrikeShed today compiles Kotlin to `kir` with a K2 compiler plugin whose `IrGenerationExtension`
runs after Fir2Ir: `src/kirPlugin/kotlin/borg/trikeshed/mlir/IrToKir.kt`, `IrToKirRegistrar` at
line 1382, registered by
`src/kirPlugin/resources/META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar`
(and its option processor by `...compiler.plugin.CommandLineProcessor`); it emits `kir` text and
clears the module's files for the JVM backend (`moduleFragment.files.clear()`, line 1394).
`include/NixDialect/Kir.td` is its IR (`!kir.type<"kotlin.Int">` is a `StringAttr` parameter,
the pattern the cap element type follows).

There is no FIR2 checker in either repository today. The deontic check is added in the same
source set:

- `DeonticFirCheck.kt`: a FIR checker for the two source forms of the brief:
  `context(Cap<T>)` (a function parameter of the cap type) and `deontic.with_layer` (a block
  that supplies a cap). The checker resolves `T`'s singleton `companion object Key` against the
  enclosing CCEK context and reports an error when no enclosing scope supplies it. It emits
  `deontic.with_layer` around the block and types the parameter `!deontic.cap<T>`.
- The five CCEK obligations it enforces, from `PRELOAD.md` lines 396-421: keys are singleton
  objects; an element is a `CoroutineContext.Element` with `companion object Key`; no state enum
  guards a key; admission is a channel send; drain is close/join.
- Existing deontic code is not involved: `NormClause`/`NormClauses` (`narsese/NormClauses.kt`)
  read legal sentences; `enproof/deontic.py` runs Hohfeld doctrine over them; `deontic-root.clif`
  is a Common Logic module of ISO/IEC 15414 tokens. None of them names a CCEK key, a cap or a
  ring.

## 7. What the tests hold

- `uring-lease.mlir`, executed by `mlir-runner` against answers worked by hand: a ring leased four times, once across the end of
  its rows and once empty; loans written by a loop, begun anew in a loop, and two at once. It also checks that a window read by
  index allocates nothing.
- `uring-lease-invalid.mlir`, nineteen refusals, and `deontic-invalid.mlir`, eleven.
- `deontic.mlir`, a round trip: it is not executed, for nothing lowers it.
- 26 mutants of the verifiers and the lowering were each caught by one of these. The suite was 100 of 100 (96 before) and the
  evaluator's language tests 488 of 488.

## 8. What is open

- Whether the XACML reader lives in TrikeShed or in `DeonticDialect.cpp`; [04-ring1-xacml-gate.md](04-ring1-xacml-gate.md) has
  its subset.
- The FIR2 checker's compiler API is internal to Kotlin and versioned with it; the check belongs in the `kirPlugin` source set.
- mlir-nix's rule is that its C++ only shrinks (`scripts/cxx-lines.py`). The three dialects add 257 lines of it.
