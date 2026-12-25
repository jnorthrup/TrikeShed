# Ring 1: XACML 3.0 policy → `deontic.gate` with AMQP link-credit backpressure (G2)

25 December 2026 · @JimN's brief
Read-only look at TrikeShed `6008d56ca9f8` and mlir-nix `f58ba1c50800`.
Standards: *eXtensible Access Control Markup Language (XACML) Version 3.0*, OASIS Standard,
22 January 2013 (`[XACML-V3.0]`); *OASIS Advanced Message Queuing Protocol (AMQP) Version 1.0*,
Part 2: Transport, §2.6.7 Flow Control (`[AMQP-1.0]`).

## 1. What exists today

- No XACML code in either repository: `grep -rEn "XACML|AMQP"` over both trees returns 0 lines.
- The word "deontic" in TrikeShed is legal-text extraction, not this dialect:
  `src/commonMain/kotlin/borg/trikeshed/narsese/NormClauses.kt` (`data class NormClause`, line 21;
  `enum class NormConditionIssue`, line 41; `object NormClauses`, line 43), `utils/enproof/enproof/deontic.py`
  (`DOCTRINE`, line 34; Hohfeld statuses O, F, P, W, I, C, L and breach axioms), and
  `docs/cgifclif/tiers/deontic-root.clif` (ISO/IEC 15414 tokens `burden`, `permit`, `embargo`
  and their correlatives, lines 4-9). None of these names a CCEK key, a cap or a ring.
- No `deontic` dialect in mlir-nix: `grep -rEn "Deontic|deontic\.gate|deontic\.cap|
  deontic\.outcome"` over `include lib test utils docs` returns 0 lines (see 08-gap-ledger.md).
- What exists to hook into: `mach`'s full-port behaviour (`Mach.td` "a send to a full port
  first FIRES it ... Nothing is refused and nothing waits") is the opposite of backpressure: a
  full ring in the Ring 1 gate produces the `ChannelFull` outcome instead of firing. The
  `trikeshed` dialect's `!trikeshed.lane<ring q, ...>` and `trikeshed.drained` are the ring's
  count/head witnesses (`TrikeShedCore.td` lines 251-269, 356-368; `CursorLowering.cpp` lines
  1341-1378).

## 2. XACML 3.0's actors, as the harness uses them

XACML 3.0 §3.1 "Data-flow model" (Figure 1) names the actors and the data flow. The mapping:

| XACML 3.0 actor or term (clause) | In the harness | Where |
|---|---|---|
| PAP — writes policies and policy sets and makes them available to the PDP | The author of the module; a policy is a `deontic.policy` symbol holding the PolicySet's canonical XML | `include/NixDialect/DeonticOps.td` (specified in 02-deontic-ods.md) |
| PDP — evaluates the policy and returns the authorization decision | Evaluated where the IR is built; its rule/target/condition tree is compiled to constants and arith/scf ops | `DeonticDialect.cpp`, pass `deontic-to-trikeshed` |
| PEP — sends the access request to the context handler, fulfils obligations, permits or denies access | `deontic.gate`: one PEP site at a bounded edge | one op per edge |
| Context handler / PIP — obtains attributes from the environment | The CCEK context and the function's SSA arguments: attributes are the gate's `value`/`credit`/operands, never a run-time lookup | `PRELOAD.md` lines 225-275 |
| `Request` (5.42) — subject, resource, action, environment attributes | The SSA operands of the gate and the static constants of the compiled policy; no `Request` XML is carried at run time | lowered away |
| `Response` / `Result` / `Decision` (5.47, 5.48, 5.53) | `!deontic.outcome<Ok, !deontic.failure>` | 02-deontic-ods.md §4 |
| `Obligations` (5.32, 5.34, 5.37) and `AssociatedAdvice` (5.33, 5.35, 5.38) | Refused in the bounded subset; a policy with them fails `deontic.policy` verification at build time | 02-deontic-ods.md §4.3 |

## 3. The bounded XACML 3.0 subset

The gate is a **bounded** edge: the decision is a finite, non-recursive, non-suspending DAG with no
run-time PDP call. The subset is closed; anything outside it is a compile-time error, never an
`Indeterminate` or an exception at run time.

| XACML 3.0 element (clause) | Accepted | Lowering |
|---|---|---|
| `PolicySet` (5.1) | Yes; `PolicyCombiningAlgId` one of `deny-overrides`, `permit-overrides`, `first-applicable`, `only-one-applicable` (the `urn:oasis:names:tc:xacml:3.0:policy-combining-algorithm:` identifiers) | Combined decision table |
| `Policy` (5.14) | Yes; `RuleCombiningAlgId` one of `deny-overrides`, `permit-overrides`, `first-applicable` (the `urn:oasis:names:tc:xacml:3.0:rule-combining-algorithm:` identifiers) | Combined decision table |
| `Rule` (5.21) | Yes: `Effect` = `Permit` or `Deny`, `Target`, optional `Condition` | A bounded predicate over the gate's SSA operands |
| `Target` (5.6), `AnyOf` (5.7), `AllOf` (5.8), `Match` (5.9) | Yes | `arith.cmpi` / `arith.andi` / `arith.ori` over attribute values |
| `Condition` (5.26), `Apply` (5.27), `Function` (5.28) | Yes, for the closed function list below | `arith` comparisons and boolean ops |
| `AttributeDesignator` (5.29), `AttributeValue` (5.31) | Yes, when the attribute is a static CCEK constant or an SSA operand of the gate; `MustBePresent` is checked at build time | SSA operand or constant; never a call |
| `AttributeSelector` (5.30), XPath (`§6`) | **Refused** | — |
| `PolicySetIdReference` (5.10), `PolicyIdReference` (5.11) | **Refused** | — |
| `VariableDefinition` (5.23), `VariableReference` (5.24) | **Refused** (no mutable policy variables) | — |
| `Obligations`/`Obligation` (5.32, 5.34, 5.37), `Advice` (5.33, 5.35, 5.38) | **Refused** | — |
| `MultiRequests` (5.50) | **Refused** | — |
| `Status`, `StatusCode`, `StatusDetail` (5.54-5.57) with `MissingAttributeDetail` (5.58) | Accepted as the decision report: a missing attribute is `Indeterminate`, which becomes `EscalateToPony` | — |

Closed function list (XACML 3.0 Appendix A identifiers, all with the
`urn:oasis:names:tc:xacml:1.0:function:` prefix unless stated):

- equality: `string-equal`, `integer-equal`, `boolean-equal`;
- order: `integer-greater-than`, `integer-greater-than-or-equal`, `integer-less-than`,
  `integer-less-than-or-equal`;
- logical: `and`, `or`, `not`, `n-of`;
- bag: `string-is-in`, `integer-is-in`, `boolean-is-in`, `type-is-in`, `string-one-and-only`,
  `integer-one-and-only`, `boolean-one-and-only`, `string-bag-size`, `integer-bag-size`,
  `boolean-bag-size`;
- string: `string-concatenate`, `string-begins-with`, `string-ends-with`, `string-contains`.

The only attribute categories read are the standard four:
`urn:oasis:names:tc:xacml:1.0:subject-category:access-subject`,
`urn:oasis:names:tc:xacml:3.0:attribute-category:resource`,
`urn:oasis:names:tc:xacml:3.0:attribute-category:action`,
`urn:oasis:names:tc:xacml:3.0:attribute-category:environment`. Data types:
`http://www.w3.org/2001/XMLSchema#string`, `...#integer`, `...#boolean`.

## 4. Decision → outcome, and AMQP link credit

The decision order is fixed by the brief's Ring 1 law and by AMQP 1.0 §2.6.7:

1. `credit == 0` → `Fail(channel_full)` and the policy is **not** read. AMQP 1.0 §2.6.7:
   "If the link-credit is less than or equal to zero, i.e., the delivery-count is the same as or
   greater than the delivery-limit, a sender MUST NOT send more messages."
2. `credit > 0` and XACML decision `Permit` → `Ok(value)`.
3. `credit > 0` and decision `Deny` or `NotApplicable` → `Fail(on_deny)` (the gate's
   `on_deny` attribute is `drop` or `escalate_to_pony`).
4. `credit > 0` and decision `Indeterminate` (including a missing `MustBePresent` attribute,
   XACML 3.0 §7.19.3) → `Fail(escalate_to_pony)`.

AMQP 1.0's four flow-control variables and their harness counterpart:

| AMQP 1.0 variable (§2.6.7) | Meaning in the spec | Harness counterpart |
|---|---|---|
| `delivery-count` | "not a count but a sequence number initialized at an arbitrary point by the sender"; the sender increments it whenever a message is sent; encoded as a 32-bit integer that wraps and compares by RFC 1982 | the monotonic delivery index of a bounded ring; `trikeshed.drained` (the ring's head, `TrikeShedCore.td` line 356) is the same witness in rows let go, and the gate's `credit` operand is already `limit - delivered` |
| `link-credit` | the current maximum legal amount the delivery-count can be increased by; only the receiver chooses it; the sender MUST set `link-credit_snd := delivery-count_rcv + link-credit_rcv - delivery-count_snd`, and decreases it by one per delivery | the gate's `credit: index` operand; one admitted frame is one delivery and reduces the caller's next credit by one |
| `available` | controlled by the sender: how much link-credit it could use; the receiver keeps a floor of zero | `trikeshed.size` of the producer's ring (rows waiting); the receiver's refill is its own turn's decision |
| `drain` | the receiver asks the sender to consume all remaining credit at the end of available messages | the outermost subnet's flush at the end of a turn (`SYNAPSE-KERNEL.md` §4): leftover credit is not carried across the turn as a promise |

The `ChannelFull` outcome is the harness's name for `credit == 0`: it is an ordinary SSA result
of `deontic.gate`, not an exception, not `errno`, not a blocking `send`. The sender's frame is
not consumed, and the ring is untouched.

## 5. Worked example

### 5.1 The XACML policy (bounded subset)

```xml
<PolicySet
    xmlns="urn:oasis:names:tc:xacml:3.0:core:schema:wd-17"
    PolicySetId="urn:trikeshed:policy:ring1-net"
    Version="1.0"
    PolicyCombiningAlgId="urn:oasis:names:tc:xacml:3.0:policy-combining-algorithm:deny-overrides">
  <Target/>
  <Policy
      PolicyId="urn:trikeshed:policy:ring1-net:frame"
      Version="1.0"
      RuleCombiningAlgId="urn:oasis:names:tc:xacml:3.0:rule-combining-algorithm:deny-overrides">
    <Target>
      <AnyOf><AllOf>
        <Match MatchId="urn:oasis:names:tc:xacml:1.0:function:string-equal">
          <AttributeValue DataType="http://www.w3.org/2001/XMLSchema#string">ring1</AttributeValue>
          <AttributeDesignator Category="urn:oasis:names:tc:xacml:1.0:subject-category:access-subject"
              AttributeId="urn:trikeshed:attr:subnet"
              DataType="http://www.w3.org/2001/XMLSchema#string" MustBePresent="true"/>
        </Match>
      </AllOf></AnyOf>
    </Target>
    <Rule RuleId="urn:trikeshed:rule:send" Effect="Permit">
      <Target>
        <AnyOf><AllOf>
          <Match MatchId="urn:oasis:names:tc:xacml:1.0:function:string-equal">
            <AttributeValue DataType="http://www.w3.org/2001/XMLSchema#string">send</AttributeValue>
            <AttributeDesignator Category="urn:oasis:names:tc:xacml:3.0:attribute-category:action"
                AttributeId="urn:trikeshed:attr:action-id"
                DataType="http://www.w3.org/2001/XMLSchema#string" MustBePresent="true"/>
          </Match>
        </AllOf></AnyOf>
      </Target>
      <Condition>
        <Apply FunctionId="urn:oasis:names:tc:xacml:1.0:function:integer-greater-than-or-equal">
          <AttributeDesignator Category="urn:oasis:names:tc:xacml:3.0:attribute-category:environment"
              AttributeId="urn:trikeshed:attr:credit"
              DataType="http://www.w3.org/2001/XMLSchema#integer" MustBePresent="true"/>
          <AttributeValue DataType="http://www.w3.org/2001/XMLSchema#integer">1</AttributeValue>
        </Apply>
      </Condition>
    </Rule>
  </Policy>
</PolicySet>
```

The subject subnet (`ring1`), the action (`send`) and the environment credit (`>= 1`) are the
policy's attributes. In the harness the subject subnet is a static constant (which subnet is
asking is decided by the call graph, not by data), the action is the edge's label, and the credit
is the gate's `credit` SSA operand.

### 5.2 Before lowering (the dialect-level IR)

```mlir
module {
  deontic.policy @ring1_net
      "<PolicySet xmlns=\"urn:oasis:names:tc:xacml:3.0:core:schema:wd-17\" ...></PolicySet>"

  func.func @ring1_send(%cap: !deontic.cap<!kir.type<"borg.trikeshed.userspace.FunctionalUringFacade">>,
                          %frame: !trikeshed.series<i8>,
                          %credit: index)
      -> !deontic.outcome<!trikeshed.series<i8>, !deontic.failure> {
    %gate = deontic.gate %cap, %frame, %credit
        {policy = @ring1_net, on_deny = #deontic.failure_kind<drop>}
        : !deontic.cap<!kir.type<"borg.trikeshed.userspace.FunctionalUringFacade">>,
          !trikeshed.series<i8> -> !deontic.outcome<!trikeshed.series<i8>, !deontic.failure>
    return %gate : !deontic.outcome<!trikeshed.series<i8>, !deontic.failure>
  }
}
```

### 5.3 The lowering

`deontic-to-trikeshed` does three things:

1. **Credit first.** `credit == 0` yields the `channel_full` failure with no policy read.
2. **Policy as a bounded boolean DAG.** The PolicySet's target and rules become a tree of
   comparisons and boolean ops over SSA operands. For the policy above, with the subject subnet
   and action known at build time, the condition is
   `credit >= 1`: `arith.cmpi sge, %credit, %one : index`. A dynamic action or subject operand
   would appear as an SSA value and its `string-equal` as a comparison, still with no call and
   no loop.
3. **Outcome as multi-result SSA.** The gate yields the admitted value and the failure kind,
   and `deontic.outcomeFold` becomes an `scf.if` chain. After lowering, the accepted frame is an
   alias of `%frame` (the lease window slice) and the refused frame is not touched.

```mlir
func.func @ring1_send(%frame: !trikeshed.series<i8>, %credit: index)
    -> !trikeshed.series<i8> {
  %zero = arith.constant 0 : index
  %one = arith.constant 1 : index
  %empty = trikeshed.series 0 { ^bb0(%i: index): ... } : !trikeshed.series<i8>
  %full = arith.cmpi eq, %credit, %zero : index
  %result = scf.if %full -> (!trikeshed.series<i8>) {
    // channel_full: the policy is not read and the frame is not consumed
    scf.yield %empty : !trikeshed.series<i8>
  } else {
    // XACML condition: $credit >= 1 as the policy's credit guard
    %credit_ok = arith.cmpi sge, %credit, %one : index
    %admitted = scf.if %credit_ok -> (!trikeshed.series<i8>) {
      scf.yield %frame : !trikeshed.series<i8>
    } else {
      scf.yield %empty : !trikeshed.series<i8>
    }
    scf.yield %admitted : !trikeshed.series<i8>
  }
  return %result : !trikeshed.series<i8>
}
```

### 5.4 Credit accounting, turn by turn

The ring starts with a link credit of 4 (the receiver's grant). The producer sends five frames in
one turn:

| Step | `credit` | Policy | Outcome | Ring holds |
|---|---|---|---|---|
| 1 | 4 | Permit | `Ok(frame1)` | 1 |
| 2 | 3 | Permit | `Ok(frame2)` | 2 |
| 3 | 2 | Permit | `Ok(frame3)` | 3 |
| 4 | 1 | Permit | `Ok(frame4)` | 4 |
| 5 | 0 | not read | `Fail(channel_full)` | 4 (frame5 is not consumed) |

The receiver then drains two frames (the ring's head advances by 2 in O(1) through
`uring.release`; `trikeshed.drained` is now 2) and publishes a new credit of 2 for the next
turn. The producer's next two sends are `Ok`; the third is `channel_full` again. Nothing was
dropped silently, nothing blocked, and no error code was invented: the failure is one of the
three values of `deontic.failure_kind`.

### 5.5 The AMQP-credit formula in this example

The AMQP 1.0 §2.6.7 identity is
`link-credit_snd := delivery-count_rcv + link-credit_rcv - delivery-count_snd`, i.e. the
receiver publishes a delivery-limit `delivery-count_rcv + link-credit_rcv` and the sender's
credit is that limit minus what it has already delivered (its own delivery-count). In this
example:

| Moment | `delivery-count_rcv` | `link-credit_rcv` | delivery-limit | `delivery-count_snd` | sender's credit |
|---|---|---|---|---|---|
| the receiver's first grant | 0 | 4 | 4 | 0 | 4 |
| after 4 sends, receiver has received all 4 | 4 | 0 | 4 | 4 | 0 |
| receiver drains 2 and grants 2 more | 4 | 2 | 6 | 4 | 2 |
| after 2 more sends | 4 | 2 | 6 | 6 | 0 |

The harness computes this identity in `index`/`i64` and keeps the gate's `credit` operand equal
to the sender's credit. The 32-bit RFC 1982 wrap of `delivery-count` is not needed while the
ring's count is a power of two and a turn's work is bounded; it is the only part of AMQP §2.6.7
the first cut does not implement.

## 6. The gap (G2) and where it lands

| Missing piece | Exact place | What closes it |
|---|---|---|
| `deontic` dialect types/ops (`!deontic.cap`, `!deontic.outcome`, `deontic.gate`, `deontic.policy`, `deontic.outcomeFold`, `deontic.failure_kind`, `deontic.with_layer`) | `mlir-nix/include/NixDialect/DeonticOps.td` (new), `lib/Dialect/DeonticDialect.cpp` (new), registered in `include/NixDialect/ToolDialects.h` and `lib/CMakeLists.txt` | G0, 02-deontic-ods.md |
| XACML 3.0 bounded reader and verifier for `deontic.policy` | `mlir-nix/lib/Dialect/DeonticDialect.cpp` (`PolicyOp::verify`) — a bounded XML reader over TrikeShed's Confix (the repo's scanner: `parse/confix/Confix.kt`, `Syntax.JSON/CBOR/YAML`, no XML syntax today) or a small hand-written reader; no external XACML library | The PolicySet XML parses into the subset of §3; every out-of-subset element is a diagnostic |
| `deontic-to-trikeshed` lowering | `mlir-nix/lib/Dialect/DeonticDialect.cpp` (the pass), with `test/mlir/deontic.mlir` | The §5.3 lowering, plus `deontic-invalid.mlir` for each refusal |
| FIR2 static CCEK resolution (`context(Cap<T>)`, `deontic.with_layer`) | `TrikeShed/src/kirPlugin/kotlin/borg/trikeshed/mlir/` (new `DeonticFirCheck.kt` beside `IrToKir.kt`; the plugin already runs after Fir2Ir, `IrToKirRegistrar` at line 1382) | The checker emits the `deontic` ops around the block and types the parameter `!deontic.cap<T>`; no cap is constructed at run time |
| AMQP link-credit plumbing | `DeonticOps.td` (`deontic.gate`'s `$credit` operand), and the Ring 2 ring's `trikeshed.drained` / `trikeshed.size` | `credit` is an `index`; the `ring1` seat computes it from the receiver's grant and the sender's deliveries as §5.4-5.5 |

Acceptance (not yet run): `mlnix-opt test/mlir/deontic.mlir --deontic-to-trikeshed` shows the
credit-first `scf.if`, the policy condition, and the multi-result ok/fail; a gate with
`credit = 0` returns `channel_full`; a gate with a policy outside the subset fails
verification; a `deontic.with_layer` that returns its cap fails verification.
