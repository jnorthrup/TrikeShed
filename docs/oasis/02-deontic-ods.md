# The deontic and linear dialects: the ODS specification (G0)

25 December 2026 · @JimN's brief
Read-only look at TrikeShed `6008d56ca9f8` and mlir-nix `f58ba1c50800`.
**This document is the specification of the next concrete artifact (G0) of the shortest sum.**

## 1. Decision and scope

The next artifact to produce is the clean-room MLIR ODS specification of the deontic and linear
primitives: two TableGen files in mlir-nix,

- `include/NixDialect/DeonticOps.td` — the `deontic` dialect: `!deontic.cap<T>`,
  `!deontic.failure`, `!deontic.outcome<Ok, Fail>`, `deontic.policy`, `deontic.gate`,
  `deontic.outcomeFold`, `deontic.failure_kind`, `deontic.with_layer`, `deontic.yield`;
- `include/NixDialect/UringLease.td` — the `mvs` dialect (`!mvs.borrow<T>`, `mvs.borrow`,
  `mvs.read`, `mvs.write`, `mvs.end`) and the `uring` dialect (`!uring.lease<ring q, T...>`,
  `uring.acquire`, `uring.window`, `uring.release`), both carrying the `MustConsumeOnce` trait.

Nothing in either repository defines any of these names today. The searches over both trees
(`grep -rEn` for `deontic\.cap`, `deontic\.outcome`, `deontic\.gate`, `deontic\.with_layer`,
`mvs\.borrow`, `uring\.lease`, `MustConsumeOnce`) return 0 lines each. The exact commands and
counts are in [08-gap-ledger.md](08-gap-ledger.md).

This document specifies the types, the ops, their verifiers and their lowerings well enough to
write the TableGen and the C++ without another design decision. It does not add the files: the
deliverable of this task is the specification, not the dialect.

## 2. What exists that this follows

The `mach` dialect is the pattern, because it is the first dialect that lowers whole into
`trikeshed`:

- `mlir-nix/include/NixDialect/Mach.td`: `!mach.receive<q, [T...]>`,
  `!mach.send<q, [T...], @subscriber>`, and `mach.port_allocate`, `mach.make_send`,
  `mach.msg_send`, `mach.flush`, `mach.msg_receive`, `mach.msgcount`, `mach.seqno`. Its port is a
  ring; a send to a full port fires the port's subscriber instead of refusing or blocking.
- `mlir-nix/lib/Dialect/MachDialect.cpp`: the op verifiers, e.g. `PortAllocateOp::verify` refuses
  a qlimit that is not a power of two and cells that are not integers or floats; `MakeSendOp::verify`
  checks the right is to the same port; `MakeSendOp::verifySymbolUses` resolves the subscriber.
- `mlir-nix/lib/Dialect/MachToTrikeShed.cpp`: the `mach-to-trikeshed` pass and its map of every
  op to `trikeshed` ops. It uses `composite::LaneType::get(context, columns, qlimit)` for a port's
  ring.
- Registration: `include/NixDialect/CMakeLists.txt` (tablegen for `Mach.h.inc`, `Mach.cpp.inc`,
  `MachDialect.h.inc`, `MachDialect.cpp.inc`, `MachTypes.h.inc`, `MachTypes.cpp.inc`, lines
  86-93), `lib/CMakeLists.txt` (lines 19-20 add `MachDialect.cpp` and `MachToTrikeShed.cpp` to
  `MLIRNix`), and `include/NixDialect/ToolDialects.h` (line 12 includes `NixDialect/Mach.h`,
  line 27 registers `mach::MachDialect`).
- Tests: `test/mlir/mach.mlir` (round trip, `--mach-to-trikeshed`, `--trikeshed-lower-cursors`,
  then LLVM lowering and `mlir-runner`; RUN lines 49-52), `test/mlir/mach-invalid.mlir`
  (`--split-input-file --verify-diagnostics`), `test/mlir/mach-feedback.mlir`.

The ring this builds on is `composite::LaneType` (`include/Composite/TrikeShedCore.td`,
`TS_LaneType` line 221, "The ring" at line 251): `!trikeshed.lane<ring q, T...>`, lowered to a
count at offset 0, a head at offset 1, and rows at `(head + i) & (q - 1)`
(`lib/Composite/CursorLowering.cpp` lines 445-455). Its room must be a power of two
(`lib/Composite/TrikeShedDialect.cpp` lines 45-48); `RingSeries` in TrikeShed enforces the same
(`src/commonMain/kotlin/borg/trikeshed/collections/RingSeries.kt` lines 32-35).

## 3. File plan

| Path | New or changed | Contents |
|---|---|---|
| `mlir-nix/include/NixDialect/DeonticOps.td` | new | Dialect `deontic`; types `cap`, `failure`, `outcome`; enum `FailureKind`; ops `policy`, `gate`, `outcomeFold`, `failure_kind`, `with_layer`, `yield` |
| `mlir-nix/include/NixDialect/Deontic.h` | new | Includes `DeonticDialect.h.inc`, `DeonticTypes.h.inc`, `DeonticEnums.h.inc`, `Deontic.h.inc`; declares `void registerDeonticToTrikeShedPass();` |
| `mlir-nix/include/NixDialect/UringLease.td` | new | Dialects `mvs` and `uring`; types `borrow`, `lease`; ops listed in §5; trait `Linear_MustConsumeOnce` |
| `mlir-nix/include/NixDialect/UringLease.h` | new | Includes `MvsDialect.h.inc`, `MvsTypes.h.inc`, `Mvs.h.inc`, `UringDialect.h.inc`, `UringTypes.h.inc`, `Uring.h.inc`, `NixDialect/LinearTraits.h`; declares `registerUringLeaseToTrikeShedPass()` |
| `mlir-nix/include/NixDialect/LinearTraits.h` | new | The `mlir::linear::MustConsumeOnce` op trait and its verifier |
| `mlir-nix/lib/Dialect/DeonticDialect.cpp` | new | Dialect `initialize`, type printers/parsers, op verifiers, `deontic-to-trikeshed` and `deontic-outcome-to-multiresult` passes |
| `mlir-nix/lib/Dialect/UringLeaseDialect.cpp` | new | Dialect `initialize` for `mvs` and `uring`, type printers/parsers, op verifiers, `uring-lease-to-trikeshed` and `mvs-borrow-to-trikeshed` passes |
| `mlir-nix/include/NixDialect/CMakeLists.txt` | changed | Tablegen blocks for the new `.td` files (below) |
| `mlir-nix/lib/CMakeLists.txt` | changed | Add `Dialect/DeonticDialect.cpp` and `Dialect/UringLeaseDialect.cpp` to `MLIRNix` next to `Dialect/MachDialect.cpp` (lines 19-20) |
| `mlir-nix/include/NixDialect/ToolDialects.h` | changed | Include `NixDialect/Deontic.h` and `NixDialect/UringLease.h`; `registry.insert<deontic::DeonticDialect, mvs::MvsDialect, uring::UringDialect>()` beside `mach::MachDialect` (line 27) |
| `mlir-nix/test/mlir/deontic.mlir`, `deontic-invalid.mlir`, `uring-lease.mlir`, `uring-lease-invalid.mlir` | new | FileCheck tests, §7 |
| `TrikeShed/src/kirPlugin/kotlin/borg/trikeshed/mlir/DeonticFirCheck.kt` | new | The FIR2 check and `deontic` IR emission, §6 |

The CMake tablegen entries follow the `Mach.td` block exactly:

```cmake
# Deontic policy points and linear resources (DeonticOps.td, UringLease.td): XACML's PEP,
# algebraic outcomes, lexical handlers, MVS borrows and uring leases
set(LLVM_TARGET_DEFINITIONS DeonticOps.td)
mlir_tablegen(Deontic.h.inc -gen-op-decls)
mlir_tablegen(Deontic.cpp.inc -gen-op-defs)
mlir_tablegen(DeonticDialect.h.inc -gen-dialect-decls -dialect=deontic)
mlir_tablegen(DeonticDialect.cpp.inc -gen-dialect-defs -dialect=deontic)
mlir_tablegen(DeonticTypes.h.inc -gen-typedef-decls -typedefs-dialect=deontic)
mlir_tablegen(DeonticTypes.cpp.inc -gen-typedef-defs -typedefs-dialect=deontic)
mlir_tablegen(DeonticEnums.h.inc -gen-enum-decls)
mlir_tablegen(DeonticEnums.cpp.inc -gen-enum-defs)

set(LLVM_TARGET_DEFINITIONS UringLease.td)
mlir_tablegen(UringLease.h.inc -gen-op-decls)
mlir_tablegen(UringLease.cpp.inc -gen-op-defs)
mlir_tablegen(MvsDialect.h.inc -gen-dialect-decls -dialect=mvs)
mlir_tablegen(MvsDialect.cpp.inc -gen-dialect-defs -dialect=mvs)
mlir_tablegen(MvsTypes.h.inc -gen-typedef-decls -typedefs-dialect=mvs)
mlir_tablegen(MvsTypes.cpp.inc -gen-typedef-defs -typedefs-dialect=mvs)
mlir_tablegen(UringDialect.h.inc -gen-dialect-decls -dialect=uring)
mlir_tablegen(UringDialect.cpp.inc -gen-dialect-defs -dialect=uring)
mlir_tablegen(UringTypes.h.inc -gen-typedef-decls -typedefs-dialect=uring)
mlir_tablegen(UringTypes.cpp.inc -gen-typedef-defs -typedefs-dialect=uring)
```

Note on tablegen with two dialects in one file: `-gen-op-decls` and `-gen-op-defs` emit every op
in `UringLease.td`, in both namespaces; the `-dialect=mvs` and `-dialect=uring` options select the
dialect class of each `-gen-dialect-*` file. `-gen-typedef-decls` with `-typedefs-dialect=` selects
each dialect's types. This is the same invocation shape as the existing blocks in
`include/NixDialect/CMakeLists.txt` (for example the `Mach.td` block, lines 86-93).

## 4. The `deontic` dialect (`DeonticOps.td`)

### 4.1 The complete TableGen

```tablegen
//===- DeonticOps.td - XACML's policy point as IR ------------*- tablegen -*-===//
//
// The clean-room deontic dialect of the OASIS-bounded harness (docs/oasis/README.md).
// The standard is XACML 3.0 (OASIS Standard, 22 January 2013): a PDP decision is made
// where the IR is built, the PEP is a lexical gate, and no attribute lookup or policy
// call happens at run time.
//
//   !deontic.cap<T>              the static CCEK element T that is the authority to act
//   !deontic.failure             a refusal: drop | escalate_to_pony | channel_full
//   !deontic.outcome<Ok, Fail>   Ok | Fail, one value
//   deontic.policy @id "..."     a bounded XACML 3.0 PolicySet, as its canonical XML
//   deontic.gate                  the PEP: AMQP link credit first, then the policy
//   deontic.outcomeFold           the two sides, as regions
//   deontic.failure_kind         which refusal a failure is
//   deontic.with_layer            the lexical handler: a CCEK element as a region argument
//   deontic.yield                 what a region returns
//
// Clean room: XACML 3.0 supplies the nouns (PolicySet, Policy, Rule, Target, Effect,
// combining algorithm, decision); the closed failure set is the brief's (Drop,
// EscalateToPony, ChannelFull) and has no external namesake.  TrikeShed's existing
// deontic code (narsese/NormClauses.kt, utils/enproof/enproof/deontic.py,
// docs/cgifclif/tiers/deontic-root.clif) is legal-text extraction (ISO/IEC 15414 tokens
// and Hohfeld's correlatives); it is not this dialect and nothing here calls it.
//
//===----------------------------------------------------------------------===//

#ifndef DEONTIC_OPS_TD
#define DEONTIC_OPS_TD

include "mlir/IR/OpBase.td"
include "mlir/IR/AttrTypeBase.td"
include "mlir/IR/EnumAttr.td"
include "mlir/IR/SymbolInterfaces.td"
include "mlir/Interfaces/SideEffectInterfaces.td"

def Deontic_Dialect : Dialect {
  let name = "deontic";
  let cppNamespace = "::mlir::deontic";
  let summary = "XACML's PEP, algebraic failure and lexical handlers as IR";
  let description = [{
    `!deontic.cap<T>` is the authority a function or region holds over the CCEK element T;
    `!deontic.outcome<Ok, Fail>` is one value of two; `deontic.gate` is a non-suspending inline
    filter that reads AMQP link credit before it reads policy.  Every type is a zero-cost tag:
    the lowering replaces them with SSA values and branches on the failure kind.
  }];
  let useDefaultTypePrinterParser = 1;
}

def Deontic_FailureKind : I32EnumAttr<"FailureKind",
    "why a bounded edge did not admit a value", [
  I32EnumAttrCase<"Drop", 0, "drop">,
  I32EnumAttrCase<"EscalateToPony", 1, "escalate_to_pony">,
  I32EnumAttrCase<"ChannelFull", 2, "channel_full">]> {
  let cppNamespace = "::mlir::deontic";
}
def Deontic_FailureKindAttr
    : EnumAttr<Deontic_Dialect, Deontic_FailureKind, "failure_kind">;

def Deontic_CapType : TypeDef<Deontic_Dialect, "Cap"> {
  let mnemonic = "cap";
  let summary = "a CCEK element resolved statically: the PEP's authority to act";
  let parameters = (ins "::mlir::Type":$element);
  let assemblyFormat = "`<` $element `>`";
  let genVerifyDecl = 1;
  let description = [{
    `!deontic.cap<T>` is the authority to act over the CCEK element T (TrikeShed PRELOAD.md,
    "Userspace async context algebra": an element is a `CoroutineContext.Element` with a
    companion object `Key : CoroutineContext.Key<T>`).  It is a token of the lexical scope: a
    function argument or a block argument of `deontic.with_layer`, never an op result, never
    stored, never returned.  The FIR2 plugin resolves the Key to the lexical parameter; the
    verifier checks the scope (GateOp::verify, WithLayerOp::verify).

    T is the element's MLIR type (in kir, `!kir.type<"borg.trikeshed.userspace.FunctionalUringFacade">`);
    the key is T's `companion object Key` and is not a second parameter.
  }];
}

def Deontic_FailureType : TypeDef<Deontic_Dialect, "Failure"> {
  let mnemonic = "failure";
  let summary = "a refusal: drop, escalate_to_pony or channel_full";
  let parameters = (ins);
  let assemblyFormat = "";
  let description = [{
    A value of this type is produced only by `deontic.gate` and read by
    `deontic.outcomeFold` and `deontic.failure_kind`.  Its kind is read with
    `deontic.failure_kind`: 0 drop, 1 escalate_to_pony, 2 channel_full (FailureKind).
  }];
}

def Deontic_OutcomeType : TypeDef<Deontic_Dialect, "Outcome"> {
  let mnemonic = "outcome";
  let summary = "Ok | Fail, one value";
  let parameters = (ins "::mlir::Type":$ok, "::mlir::Type":$fail);
  let assemblyFormat = "`<` $ok `,` $fail `>`";
  let genVerifyDecl = 1;
  let description = [{
    `!deontic.outcome<Ok, Fail>`: the result of a bounded edge.  The ok type is the admitted
    value's type; the fail type is `!deontic.failure` for a deontic gate.  The verifier checks
    that the fail type is `!deontic.failure` and that the ok type is not itself a cap type.
  }];
}

class Deontic_Op<string mnemonic, list<Trait> traits = []>
    : Op<Deontic_Dialect, mnemonic, traits>;

def Deontic_PolicyOp : Deontic_Op<"policy", [Symbol]> {
  let summary = "a bounded XACML 3.0 PolicySet, as its canonical XML";
  let arguments = (ins SymbolNameAttr:$sym_name, StrAttr:$document);
  let assemblyFormat = "$sym_name $document attr-dict";
  let hasVerifier = 1;
  let description = [{
    `deontic.policy @ring1_net "<PolicySet ...>"` holds one XACML 3.0 PolicySet in the
    bounded subset of 04-ring1-xacml-gate.md.  The verifier checks that `$document` is a
    PolicySet whose combining algorithm is one of the bounded set and that every rule,
    target, function, attribute designator and obligation/advice is in the subset.  The
    document is read when the IR is built (the PDP); the IR carries the compiled decision
    table, not the XML, after `deontic-to-trikeshed`.
  }];
}

def Deontic_GateOp : Deontic_Op<"gate",
    [Pure, DeclareOpInterfaceMethods<SymbolUserOpInterface>]> {
  let summary = "one XACML 3.0 PDP decision at a PEP site, before AMQP link-credit admission";
  let arguments = (ins Deontic_CapType:$cap,
                       AnyType:$value,
                       Index:$credit,
                       Deontic_FailureKindAttr:$on_deny,
                       FlatSymbolRefAttr:$policy);
  let results = (outs Deontic_OutcomeType:$outcome);
  let assemblyFormat =
      "$cap `,` $value `,` $credit attr-dict `:` type($cap) `,` type($value) `->` type($outcome)";
  let hasVerifier = 1;
  let description = [{
    Laws, in this order:
    1. `credit = 0`: outcome is Fail(ChannelFull) and the policy is not read.  AMQP 1.0 Part 2
       section 2.6.7: "If the link-credit is less than or equal to zero ... a sender MUST NOT
       send more messages."
    2. `credit > 0` and the PolicySet's decision is Permit: outcome is Ok(value).
    3. `credit > 0` and the decision is Deny or NotApplicable: outcome is Fail(on_deny).
    4. `credit > 0` and the decision is Indeterminate: outcome is Fail(EscalateToPony).

    The verifier checks: the outcome's ok type is `$value`'s type; the outcome's fail type is
    `!deontic.failure`; `on_deny` is Drop or EscalateToPony (ChannelFull is reserved for
    credit = 0); the `policy` symbol resolves to a `deontic.policy` op in the same symbol
    table.  The policy is evaluated where the IR is built; this op never calls out.
  }];
}

def Deontic_OutcomeFoldOp : Deontic_Op<"outcomeFold", [Pure]> {
  let summary = "the two sides of an outcome, as regions";
  let arguments = (ins Deontic_OutcomeType:$outcome);
  let results = (outs Variadic<AnyType>:$results);
  let regions = (region SizedRegion<1>:$ifOk, SizedRegion<1>:$ifFail);
  let assemblyFormat =
      "$outcome attr-dict `:` type($outcome) `->` type($results) $ifOk `,` $ifFail";
  let hasVerifier = 1;
  let description = [{
    Mirrors `trikeshed.eitherFold` (TS_EitherFoldOp, include/Composite/TrikeShedCore.td):
    the ok region takes the ok value, the fail region takes a `!deontic.failure`.  Each region's
    terminator is `deontic.yield` of the op's results.  This is how a sealed union becomes
    multi-result SSA: one result per alternative, and a branch on `failure_kind`; no tagged box
    is allocated.
  }];
}

def Deontic_FailureKindOp : Deontic_Op<"failure_kind", [Pure]> {
  let summary = "which refusal a failure is: 0 drop, 1 escalate_to_pony, 2 channel_full";
  let arguments = (ins Deontic_FailureType:$failure);
  let results = (outs Index:$kind);
  let assemblyFormat = "$failure attr-dict `:` type($failure) `->` type($kind)";
}

def Deontic_WithLayerOp : Deontic_Op<"with_layer",
    [SingleBlockImplicitTerminator<"YieldOp">]> {
  let summary = "the lexical handler: a CCEK element becomes the region's argument";
  let arguments = (ins Deontic_CapType:$cap);
  let results = (outs Variadic<AnyType>:$results);
  let regions = (region SizedRegion<1>:$body);
  let assemblyFormat = "$cap attr-dict `:` type($cap) `->` type($results) $body";
  let hasVerifier = 1;
  let description = [{
    The lexical handler of algebraic effects: the cap is the authority the region's one block
    argument has, and no cap escapes the region.  The body block has exactly one argument of
    the cap's element type.  The verifier checks that no result of the op is a
    `!deontic.cap<T>` and that every `deontic.gate` inside the region uses that block argument
    or a cap it received as an enclosing argument.
    Lowering: inline the body at the point of use (the sea of nodes devirtualizes the callee),
    replacing the block argument with the cap's SSA value; the op leaves no run-time code.
  }];
}

def Deontic_YieldOp : Deontic_Op<"yield",
    [Terminator, Pure, ParentOneOf<["WithLayerOp", "OutcomeFoldOp"]>]> {
  let summary = "what a deontic region returns";
  let arguments = (ins Variadic<AnyType>:$values);
  let assemblyFormat = "$values attr-dict `:` type($values)";
}

#endif // DEONTIC_OPS_TD
```

### 4.2 Type-by-type laws

| Type | Syntax | Parameter invariants | Verifier |
|---|---|---|---|
| `!deontic.cap<T>` | `!deontic.cap<!kir.type<"borg.trikeshed.userspace.FunctionalUringFacade">>` | `T` is any MLIR type. The token's identity is the pair (T, the CCEK Key of T). | `CapType::verify` accepts every type (the key resolution is the FIR2 plugin's and the function-argument binding is the module verifier's). A cap is never a result type of non-block-argument producers: `GateOp::verify` and `WithLayerOp::verify` check the scope; `OutcomeType::verify` refuses a cap as an ok type. |
| `!deontic.failure` | `!deontic.failure` | none | no parameters. |
| `!deontic.outcome<Ok, Fail>` | `!deontic.outcome<!trikeshed.series<i8>, !deontic.failure>` | `Ok` is not a `!deontic.cap<...>`; `Fail` is `!deontic.failure` (the only failure type this dialect defines). | `OutcomeType::verify` checks both. |
| `#deontic.failure_kind<drop>` | parsed as `drop`, `escalate_to_pony`, `channel_full` | closed set (I32EnumAttr) | generated enum parser. |

### 4.3 Op-by-op verification rules

| Op | ODS traits | Verifier rules (C++) | Lowering |
|---|---|---|---|
| `deontic.policy` | `Symbol` | `$document` parses as a XACML 3.0 PolicySet in the bounded subset of 04-ring1-xacml-gate.md; its `PolicyCombiningAlgId` is one of `deny-overrides`, `permit-overrides`, `first-applicable`, `only-one-applicable`; every nested `Policy`'s `RuleCombiningAlgId` is one of `deny-overrides`, `permit-overrides`, `first-applicable`; every rule, target, match, function, attribute designator, obligation and advice is in the subset. A policy not in the subset is a compile-time error, never an `Indeterminate` at run time. | The policy table is compiled into the module as constants; the op is erased by `deontic-to-trikeshed`. |
| `deontic.gate` | `Pure`, `SymbolUserOpInterface` | (1) `outcome.ok == value.type`; (2) `outcome.fail` is `!deontic.failure`; (3) `on_deny` is `Drop` or `EscalateToPony`; (4) the `policy` symbol resolves to a `deontic.policy` op in the nearest symbol table (`verifySymbolUses`); (5) `$cap`'s element type is a type whose CCEK key is in scope (a function argument of the module entry or a block argument of an enclosing `deontic.with_layer`; the FIR2 plugin checks the source-level key, the IR verifier checks the lexical reach). | `deontic-to-trikeshed` replaces it by: `arith.cmpi eq, %credit, 0` → if true, `%failure = constant channel_full`; else evaluate the policy over the attribute values as a bounded `arith`/`scf` DAG and produce `%ok = %value` or `%failure = constant on_deny` (or `escalate_to_pony`). The result is a pair of SSA values (ok value, failure) selected by an `scf.if`. No call, no loop. |
| `deontic.outcomeFold` | `Pure` | one result type list shared by both regions; ok region block has one argument of `outcome.ok`; fail region block has one argument of `outcome.fail`; both terminators are `deontic.yield` with the op's result types. | Rewritten into `scf.if` on whether the ok path ran, with the ok-or-fail value passed to the respective region; after inlining, the result is the multi-result SSA value of the fold. |
| `deontic.failure_kind` | `Pure` | operand type is `!deontic.failure`. | Constant-folded to `arith.constant` of `index` with the enum ordinal once the failure kind is known; `arith.cmpi` on it otherwise. |
| `deontic.with_layer` | `SingleBlockImplicitTerminator<"YieldOp">` | body has one block and one argument of the cap's element type; the op's results are not a `!deontic.cap<...>`; no `deontic.cap` value may be captured in a region that outlives it (no store, no return). | Inlined: the body is moved to the point of the op, the block argument is replaced by the cap operand, and `deontic.yield` is replaced by the terminator of the surrounding block (the sea of nodes' inlining then removes the call boundary). |
| `deontic.yield` | `Terminator`, `Pure`, `ParentOneOf` | parent is `deontic.with_layer` or `deontic.outcomeFold`; operand count and types equal the parent's result types. | removed when the parent is inlined. |

## 5. The `mvs` and `uring` dialects (`UringLease.td`)

### 5.1 The complete TableGen

```tablegen
//===- UringLease.td - MVS borrows and linear ring windows --*- tablegen -*-===//
//
// Two dialects for the harness's linear resources:
//
//   mvs    mutable value semantics: `!mvs.borrow<T>` is a non-escaping loan of a value
//   uring  a ring's window: `!uring.lease<ring q, T...>` is a linear claim on the rows a
//          `!trikeshed.lane<ring q, T...>` holds; releasing it advances the ring's head by
//          the window's count in O(1) (CursorLowering.cpp, ring branch of DrainLowering)
//
// Both `mvs.borrow` and `uring.acquire` carry the MustConsumeOnce trait
// (include/NixDialect/LinearTraits.h): the value is consumed exactly once, by `mvs.end` or
// `uring.release`, after every view of it.
//
//===----------------------------------------------------------------------===//

#ifndef URING_LEASE_TD
#define URING_LEASE_TD

include "mlir/IR/OpBase.td"
include "mlir/IR/AttrTypeBase.td"
include "mlir/Interfaces/SideEffectInterfaces.td"

def Linear_MustConsumeOnce
    : NativeOpTrait<"mlir::linear::MustConsumeOnce">;

//===----------------------------------------------------------------------===//
// mvs: a borrow of a mutable value
//===----------------------------------------------------------------------===//

def Mvs_Dialect : Dialect {
  let name = "mvs";
  let cppNamespace = "::mlir::mvs";
  let summary = "Mutable value semantics: non-escaping borrows";
  let useDefaultTypePrinterParser = 1;
}

def Mvs_BorrowType : TypeDef<Mvs_Dialect, "Borrow"> {
  let mnemonic = "borrow";
  let summary = "a non-escaping loan of a value of type T";
  let parameters = (ins "::mlir::Type":$element);
  let assemblyFormat = "`<` $element `>`";
  let description = [{
    `!mvs.borrow<T>` is a loan of a value of type T for the enclosing lexical region.
    A borrow is read and written through `mvs.read` and `mvs.write`; it never escapes:
    it is not returned, stored, captured by a region that outlives its scope, or used
    after `mvs.end`.
  }];
}

class Mvs_Op<string mnemonic, list<Trait> traits = []>
    : Op<Mvs_Dialect, mnemonic, traits>;

def Mvs_BorrowOp : Mvs_Op<"borrow", [Linear_MustConsumeOnce]> {
  let summary = "borrow a value for the enclosing lexical region";
  let arguments = (ins AnyType:$owner);
  let results = (outs Mvs_BorrowType:$borrow);
  let assemblyFormat = "$owner attr-dict `:` type($owner) `->` type($borrow)";
  let hasVerifier = 1;
  let description = [{
    Laws: borrow.element == owner's type; the borrow is consumed exactly once by mvs.end,
    after every mvs.read and mvs.write (MustConsumeOnce); the owner is not accessed through
    another reference while the borrow is live (the memory effects of mvs.read / mvs.write
    are on the owner, so the sea of nodes orders them).
  }];
}

def Mvs_ReadOp : Mvs_Op<"read", [DeclareOpInterfaceMethods<MemoryEffectsOpInterface>]> {
  let summary = "read the borrowed value";
  let arguments = (ins Mvs_BorrowType:$borrow);
  let results = (outs AnyType:$value);
  let assemblyFormat = "$borrow attr-dict `:` type($borrow) `->` type($value)";
  let hasVerifier = 1;
}

def Mvs_WriteOp : Mvs_Op<"write", [DeclareOpInterfaceMethods<MemoryEffectsOpInterface>]> {
  let summary = "write the borrowed value";
  let arguments = (ins Mvs_BorrowType:$borrow, AnyType:$value);
  let assemblyFormat = "$borrow `,` $value attr-dict `:` type($borrow) `,` type($value)";
  let hasVerifier = 1;
}

def Mvs_EndOp : Mvs_Op<"end"> {
  let summary = "consume the borrow";
  let arguments = (ins Mvs_BorrowType:$borrow);
  let assemblyFormat = "$borrow attr-dict `:` type($borrow)";
  let hasVerifier = 1;
}

//===----------------------------------------------------------------------===//
// uring: a linear window over a TrikeShed ring lane
//===----------------------------------------------------------------------===//

def Uring_Dialect : Dialect {
  let name = "uring";
  let cppNamespace = "::mlir::uring";
  let summary = "linear windows over TrikeShed rings: the lease";
  let useDefaultTypePrinterParser = 1;
}

def Uring_LeaseType : TypeDef<Uring_Dialect, "Lease"> {
  let mnemonic = "lease";
  let summary = "a linear claim on the rows a ring lane holds";
  let parameters = (ins "unsigned":$qlimit,
                        ArrayRefParameter<"::mlir::Type">:$body);
  let assemblyFormat = "`<` `ring` $qlimit `,` $body `>`";
  let genVerifyDecl = 1;
  let description = [{
    `!uring.lease<ring q, T...>` is a linear claim on the window [head, tail) of a
    `!trikeshed.lane<ring q, T...>`: the rows the lane holds when acquire runs, the
    oldest first, as `trikeshed.size` and `trikeshed.at` read them.  The qlimit is a
    power of two (RingSeries's rule; TrikeShedDialect.cpp lines 45-48) and each cell is
    an integer or float type (Mach.td's rule for port cells).
  }];
}

class Uring_Op<string mnemonic, list<Trait> traits = []>
    : Op<Uring_Dialect, mnemonic, traits>;

def Uring_AcquireOp : Uring_Op<"acquire", [Linear_MustConsumeOnce]> {
  let summary = "claim the ring's held rows as one linear window";
  let arguments = (ins AnyType:$ring);
  let results = (outs Uring_LeaseType:$lease);
  let assemblyFormat = "$ring attr-dict `:` type($ring) `->` type($lease)";
  let hasVerifier = 1;
  let description = [{
    Laws: `$ring` is a `!trikeshed.lane<ring q, T...>` with q a power of two and
    q > 0; `$lease` is `!uring.lease<ring q, T...>` with the same q and cells.  The lease
    captures the ring's head and count at acquire; `uring.window` views exactly those
    rows and `uring.release` advances the head by that count.
  }];
}

def Uring_WindowOp : Uring_Op<"window", [Pure]> {
  let summary = "the rows of the window, one read-only series a column";
  let arguments = (ins Uring_LeaseType:$lease);
  let results = (outs Variadic<AnyType>:$columns);
  let assemblyFormat = "$lease attr-dict `:` type($lease) `->` type($columns)";
  let hasVerifier = 1;
  let description = [{
    Laws: the results are one per cell type of the lease, each
    `!trikeshed.series<T_i>`; result k reads only rows of the lease's window; a read
    after `uring.release` is forbidden (MustConsumeOnce).
  }];
}

def Uring_ReleaseOp : Uring_Op<"release"> {
  let summary = "consume the lease: advance the ring's head by the window's count";
  let arguments = (ins Uring_LeaseType:$lease);
  let results = (outs Index:$released);
  let assemblyFormat = "$lease attr-dict `:` type($lease) `->` type($released)";
  let hasVerifier = 1;
  let description = [{
    Laws: released = the lease's count; the ring's head becomes head + count and its count
    becomes 0 (the same stores as the ring branch of DrainLowering in
    lib/Composite/CursorLowering.cpp:1475-1478).  O(1): two stores and the retired count.
    The rows' indices of any window slice are stable until release and not after.
  }];
}

#endif // URING_LEASE_TD
```

### 5.2 The `MustConsumeOnce` verifier trait

`mlir-nix/include/NixDialect/LinearTraits.h`:

```c++
//===- LinearTraits.h - the MustConsumeOnce op trait --------------------------===//
#ifndef NIXDIALECT_LINEARTRAITS_H
#define NIXDIALECT_LINEARTRAITS_H

#include "mlir/IR/OpDefinition.h"

namespace mlir::linear {

/// An op whose results are linear: every result value is consumed exactly once by a
/// consumer op, after every view op that reads it.  The trait is on the producer
/// (`mvs.borrow`, `uring.acquire`).
template <typename ConcreteType>
class MustConsumeOnce
    : public OpTrait::TraitBase<ConcreteType, MustConsumeOnce> {
public:
  static LogicalResult verifyTrait(Operation *op) {
    return verifyMustConsumeOnce(op);
  }
};

/// The verifier: for each result of `op`:
///   1. it has at least one use and the users are all in `op`'s block, before the end
///      of the block (no escape through a return, a call, a region's yield or a store);
///   2. exactly one use is the consumer (`mvs.end` for `!mvs.borrow`,
///      `uring.release` for `!uring.lease`), and it is the last use of the value;
///   3. every other use is a view (`mvs.read` or `mvs.write` for a borrow,
///      `uring.window` for a lease).
/// A missing consumer is "a borrow/lease is not consumed"; a second consumer or a use
/// after the consumer is "consumed once, and after every view".
LogicalResult verifyMustConsumeOnce(Operation *op);

} // namespace mlir::linear
#endif // NIXDIALECT_LINEARTRAITS_H
```

The trait is used in ODS as `Linear_MustConsumeOnce` (defined in `UringLease.td`), which is
`NativeOpTrait<"mlir::linear::MustConsumeOnce">`. On `uring.acquire`'s result this is the rule the
brief states: the ring's head advances in O(1) iff all downstream `val` slices have completed,
because `uring.release` is the only consumer and it is verified to be the last use of the lease.

### 5.3 Op-by-op verification rules and lowering

| Op | Verifier rules | Lowering |
|---|---|---|
| `mvs.borrow` | `borrow.element == owner.type`; op in a function or region that owns the value (not the module top level). The trait checks the single consumer and the ordering. | `mvs-borrow-to-trikeshed`: the owner is its buffer/address; the borrow becomes a `Pair` of the owner's base pointer and its count (a `!trikeshed.join<!llvm.ptr, index>` or, before LLVM lowering, the SSA pair of the owner's buffers). |
| `mvs.read` | `value.type == borrow.element`; `borrow` is a `!mvs.borrow<T>`. | `memref.load` / `trikeshed.at` on the owner's cells at the borrowed position. |
| `mvs.write` | `value.type == borrow.element`; op has a write memory effect on the owner. | `memref.store` / `trikeshed.append` / store to the owner's cells. |
| `mvs.end` | operand is `!mvs.borrow<T>`; exactly one per borrow (the trait's consumer). | nothing: the lifetime is lexical, and the value's last use is here. |
| `uring.acquire` | `$ring` is `!trikeshed.lane<ring q, T...>`; q is a power of two and > 0; `$lease` is `!uring.lease<ring q, T...>` with the same q and cells. | no code: the lease is the (count, head) pair plus the columns' buffers; the lowering reads the lane's count at offset 0 and head at offset 1 (`CursorLowering.cpp` lines 445-447). |
| `uring.window` | one result per cell type, each `!trikeshed.series<T_i>`; no result is a mutable series. | for each column: `trikeshed.take %ring[k]` then a view of rows `[0, count)` of the ring in ring order, i.e. `ringPlace(head, i)` = `(head + i) & (q - 1)` (`CursorLowering.cpp` line 454); for a one-column lease, a single `trikeshed.take`. The views are reads, not copies. |
| `uring.release` | operand is `!uring.lease<...>`; result is `index`; the trait's consumer. | `head = head + count; count = 0` on the lane's state words (the ring branch of `DrainLowering`, `CursorLowering.cpp` lines 1472-1478), and the result is the old count. |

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

## 7. Test plan (to be written with the implementation)

Following `test/mlir/mach.mlir` (RUN lines 49-52) and `test/mlir/mach-invalid.mlir` (RUN line 9):

- `test/mlir/deontic.mlir`: a module with a `deontic.policy`, a function with
  `!deontic.cap<!kir.type<...>>` and `deontic.gate`, `deontic.outcomeFold` with both regions,
  and `deontic.with_layer`. RUN:
  - `mlnix-opt %s | mlnix-opt | FileCheck %s --check-prefix=ROUND`
  - `mlnix-opt %s --deontic-to-trikeshed | FileCheck %s --check-prefix=LOWERED`
  - `mlnix-opt %s --deontic-to-trikeshed | mlnix-opt --deontic-to-trikeshed | FileCheck %s --check-prefix=IDEMPOTENT`
- `test/mlir/deontic-invalid.mlir` (`--split-input-file --verify-diagnostics`), one case per
  verifier error: outcome ok type differs from value; unknown failure type; `on_deny = channel_full`;
  policy symbol missing; policy outside the bounded subset; a gate whose cap is not in lexical
  scope; a `with_layer` returning a cap; a `with_layer` body argument type differs from the cap's
  element; `outcomeFold` region arity/type mismatch.
- `test/mlir/uring-lease.mlir`: a ring `!trikeshed.lane<ring 8, i64>`, `uring.acquire`,
  `uring.window`, `uring.release`, plus a borrow of a `!trikeshed.lane<i64>`; RUN through
  `--uring-lease-to-trikeshed`, then `--trikeshed-lower-cursors`, then the LLVM pipeline and
  `mlir-runner` as mach.mlir does, checking the released count and the ring's drained count.
- `test/mlir/uring-lease-invalid.mlir`: a lease never released; two releases; a window after
  release; borrowing a value and returning the borrow; a lease whose ring room is not a power of
  two; a cell type that is neither integer nor float; a lease used outside its block.
- `test/mlir/lane-ring-lease.mlir`: the lease over the existing ring (`test/mlir/lane-ring.mlir`
  is the anchor) proving `released == size` before release and `size == 0` and `drained == old
  head + released` after.

## 8. What this specification does not settle

- Exact ODS code for the `deontic.policy` XACML subset reader (the parser lives in TrikeShed or
  in mlir-nix's `DeonticDialect.cpp`; the subset is in 04-ring1-xacml-gate.md). The choice is
  deliberately left to the implementation: the IR only requires that a policy outside the subset
  fails verification at build time.
- The lowering of `!deontic.outcome` to the LLVM dialect: it is the lowering of `scf.if` and
  `arith.cmpi`, which already exists.
- The FIR2 plugin's exact compiler APIs: the K2 FIR checker API is an internal Kotlin API and is
  versioned with the Kotlin compiler; the check is placed in the existing `kirPlugin` source set
  because that is where the plugin and its `META-INF/services` registrations already are
  (`build.gradle.kts` line 986, "the importer, a K2 compiler plugin, and its service
  registrations").
