# Ring 1: the gate, and XACML 3.0's bounded subset (G2)

25 December 2026 · @JimN's brief; revised 26 December 2026
Standards: *eXtensible Access Control Markup Language (XACML) Version 3.0*, OASIS Standard,
22 January 2013 (`[XACML-V3.0]`); *OASIS Advanced Message Queuing Protocol (AMQP) Version 1.0*,
Part 2: Transport, §2.6.7 Flow Control (`[AMQP-1.0]`).

## 1. What a gate is

A function of one submission. It reads the submission's fields and gives a number: 0 lets the submission through, and a
negative one refuses it. A refused submission is completed with that number, so the caller reads a refusal where it reads
every other result. The gate decides nothing else:

- who may submit: whoever finds the ring in its context by its Key
  (`currentCoroutineContext()[FunctionalUringFacade]`). A context without that Element has no ring;
- when there is room: the ring is bounded, and the call that submits waits for a place in it (§5).

| Where it runs | How | State |
|---|---|---|
| Hosted | a program of phase `SUBMIT` in `FunctionalUringFacade`'s `ebpfPrograms` (`userspace/nio/ebpf/UringEbpf.kt`), run before the backend sees the submission (`FunctionalUringFacade.kt:716-726`) | Built, in TrikeShed |
| In the image | the same function, called where the submission is made, and inlined there. No bytecode is in the image | Not built |

Two facts about the hosted side, for whoever builds the image's half. `Liburing.attach` takes the same programs and reads them
the other way: it refuses on 0 (`Liburing.kt:177-185`), so a program written for one is wrong for the other. Nothing in TrikeShed
attaches a program there today, and this chapter follows the facade. And a program that is only `exit` is admitted by both.

## 2. One gate, run

On 26 December 2026 a gate was written in MLIR's shared dialects and compiled twice, natively and by LLVM's BPF backend, and the
bytecode was attached to `FunctionalUringFacade`. Over 20,000 submissions the two gave the same answers: 5,970 admitted, 14,030
refused. With one constant changed in the bytecode they differed on 125. The bytecode took one change by hand: the hosted checker
keeps R1 for the context where LLVM reuses it, so that value was moved to R9, in three instructions.

The same decision, with no dialect of its own (checked against that gate on 200,000 submissions):

```mlir
// read or write at most 4096 bytes at a 512-byte boundary, or fsync; anything else is refused with -13
func.func @gate(%op: i64, %len: i64, %offset: i64) -> i64 {
  %pass = arith.constant 0 : i64
  %refuse = arith.constant -13 : i64
  %read = arith.constant 22 : i64
  %write = arith.constant 23 : i64
  %fsync = arith.constant 3 : i64
  %most = arith.constant 4096 : i64
  %within = arith.constant 511 : i64
  %is_read = arith.cmpi eq, %op, %read : i64
  %is_write = arith.cmpi eq, %op, %write : i64
  %is_fsync = arith.cmpi eq, %op, %fsync : i64
  %moves = arith.ori %is_read, %is_write : i1
  %fits = arith.cmpi ule, %len, %most : i64
  %low = arith.andi %offset, %within : i64
  %aligned = arith.cmpi eq, %low, %pass : i64
  %sound = arith.andi %fits, %aligned : i1
  %moved = arith.andi %moves, %sound : i1
  %admitted = arith.ori %moved, %is_fsync : i1
  %result = arith.select %admitted, %pass, %refuse : i64
  return %result : i64
}
```

## 3. XACML 3.0's actors, as the harness uses them

XACML 3.0 §3.1 "Data-flow model" (Figure 1) names the actors and the data flow. The mapping:

| XACML 3.0 actor or term (clause) | In the harness |
|---|---|
| PAP: writes policies and makes them available to the PDP | The author of the policy's XML, which is an input of the image's build |
| PDP: evaluates the policy and returns the authorization decision | The function of §2's shape that the build writes from the policy |
| PEP: permits or denies access | The place that calls the gate and completes what it refuses |
| Context handler / PIP: obtains attributes | The submission's fields, and constants of the build. A gate looks nothing up while it runs |
| `Request` (5.42) | The submission |
| `Response` / `Result` / `Decision` (5.47, 5.48, 5.53) | 0, or the negative number the submission is completed with |
| `Obligations` (5.32, 5.34, 5.37), `AssociatedAdvice` (5.33, 5.35, 5.38) | Refused in the bounded subset |

## 4. The bounded XACML 3.0 subset, and its decision

The decision is a finite, non-recursive, non-suspending DAG with no call. The subset is closed: anything outside it is a
diagnostic of the image's build, never an `Indeterminate` while the gate runs.

| XACML 3.0 element (clause) | Accepted | Lowering |
|---|---|---|
| `PolicySet` (5.1) | Yes; `PolicyCombiningAlgId` one of `deny-overrides`, `permit-overrides` (`urn:oasis:names:tc:xacml:3.0:policy-combining-algorithm:`), `first-applicable`, `only-one-applicable` (the same under `1.0`: the standard gives them no other) | Combined decision table |
| `Policy` (5.14) | Yes; `RuleCombiningAlgId` one of `deny-overrides`, `permit-overrides` (`urn:oasis:names:tc:xacml:3.0:rule-combining-algorithm:`), `first-applicable` (under `1.0`) | Combined decision table |
| `Rule` (5.21) | Yes: `Effect` = `Permit` or `Deny`, `Target`, optional `Condition` | A bounded predicate over the submission's fields |
| `Target` (5.6), `AnyOf` (5.7), `AllOf` (5.8), `Match` (5.9) | Yes | `arith.cmpi` / `arith.andi` / `arith.ori` over attribute values |
| `Condition` (5.26), `Apply` (5.27), `Function` (5.28) | Yes, for the closed function list below | `arith` comparisons and boolean ops |
| `AttributeDesignator` (5.29), `AttributeValue` (5.31) | Yes, when the attribute is a constant of the build or a field of the submission; `MustBePresent` is checked when the image is built | A field or a constant; never a call |
| `AttributeSelector` (5.30), XPath (`§6`) | **Refused** | — |
| `PolicySetIdReference` (5.10), `PolicyIdReference` (5.11) | **Refused** | — |
| `VariableDefinition` (5.23), `VariableReference` (5.24) | **Refused** (no mutable policy variables) | — |
| `Obligations`/`Obligation` (5.32, 5.34, 5.37), `Advice` (5.33, 5.35, 5.38) | **Refused** | — |
| `MultiRequests` (5.50) | **Refused** | — |
| `Status`, `StatusCode`, `StatusDetail` (5.54-5.57) with `MissingAttributeDetail` (5.58) | **Refused**: a gate gives a number, not a report. An attribute that is no constant and no field is a diagnostic of the build | — |

Closed function list (XACML 3.0 Appendix A identifiers, all with the
`urn:oasis:names:tc:xacml:1.0:function:` prefix unless stated):

- equality: `string-equal`, `integer-equal`, `boolean-equal`;
- order: `integer-greater-than`, `integer-greater-than-or-equal`, `integer-less-than`,
  `integer-less-than-or-equal`;
- logical: `and`, `or`, `not`, `n-of`;
- bag: `string-is-in`, `integer-is-in`, `boolean-is-in`, `string-one-and-only`,
  `integer-one-and-only`, `boolean-one-and-only`, `string-bag-size`, `integer-bag-size`,
  `boolean-bag-size`;
- string: `string-concatenate` (`2.0`); `string-starts-with`, `string-ends-with`, `string-contains`
  (`3.0`).

Each was looked up in the standard's text. `type-is-in`, which stood here, is only its pattern for the
functions of each type (`urn:oasis:names:tc:xacml:x.x:function:type-is-in`), and `string-begins-with`
is no function of XACML.

The only attribute categories read are the standard four:
`urn:oasis:names:tc:xacml:1.0:subject-category:access-subject`,
`urn:oasis:names:tc:xacml:3.0:attribute-category:resource`,
`urn:oasis:names:tc:xacml:3.0:attribute-category:action`,
`urn:oasis:names:tc:xacml:3.0:attribute-category:environment`. Data types:
`http://www.w3.org/2001/XMLSchema#string`, `...#integer`, `...#boolean`.

| Decision | The gate gives |
|---|---|
| `Permit` | 0 |
| `Deny`, `NotApplicable`, `Indeterminate` | -13 (`EACCES`), or the negative number the policy's build was given |

Only `Permit` admits, which is XACML 3.0's deny-biased enforcement point (§7.2.2).

## 5. AMQP's link credit is the bounded channel

AMQP 1.0 §2.6.7: "If the link-credit is less than or equal to zero, i.e., the delivery-count is the same as or greater than the
delivery-limit, a sender MUST NOT send more messages." In CCEK the receiver's grant is the room of a bounded channel, and the
sender that has none waits in its send. Admission is that send (PRELOAD.md, "Lifecycle"). Credit is not an operand to be tested
first: between the test and the act another sender can take the room.

| AMQP 1.0 variable (§2.6.7) | In the ring |
|---|---|
| `delivery-count` | rows ever appended: `trikeshed.drained` plus `trikeshed.size` |
| `link-credit` | the channel's free room: its capacity, less what is admitted and not yet taken |
| `available` | the rows waiting |
| `drain` | the input is closed; the worker empties it and is joined |

A caller that cannot wait is answered at once: `Reiser4FileServer.admit` gives -EAGAIN when its ring is full.

## 6. Worked example

The policy permits `read` of at most 4096 bytes. It is inside the subset of §4:

```xml
<PolicySet xmlns="urn:oasis:names:tc:xacml:3.0:core:schema:wd-17"
    PolicySetId="urn:trikeshed:policy:ring1" Version="1.0"
    PolicyCombiningAlgId="urn:oasis:names:tc:xacml:3.0:policy-combining-algorithm:deny-overrides">
  <Target/>
  <Policy PolicyId="urn:trikeshed:policy:ring1:read" Version="1.0"
      RuleCombiningAlgId="urn:oasis:names:tc:xacml:3.0:rule-combining-algorithm:deny-overrides">
    <Target/>
    <Rule RuleId="urn:trikeshed:rule:read" Effect="Permit">
      <Target>
        <AnyOf><AllOf>
          <Match MatchId="urn:oasis:names:tc:xacml:1.0:function:string-equal">
            <AttributeValue DataType="http://www.w3.org/2001/XMLSchema#string">read</AttributeValue>
            <AttributeDesignator Category="urn:oasis:names:tc:xacml:3.0:attribute-category:action"
                AttributeId="urn:trikeshed:attr:op"
                DataType="http://www.w3.org/2001/XMLSchema#string" MustBePresent="true"/>
          </Match>
        </AllOf></AnyOf>
      </Target>
      <Condition>
        <Apply FunctionId="urn:oasis:names:tc:xacml:1.0:function:integer-less-than-or-equal">
          <Apply FunctionId="urn:oasis:names:tc:xacml:1.0:function:integer-one-and-only">
            <AttributeDesignator Category="urn:oasis:names:tc:xacml:3.0:attribute-category:resource"
                AttributeId="urn:trikeshed:attr:len"
                DataType="http://www.w3.org/2001/XMLSchema#integer" MustBePresent="true"/>
          </Apply>
          <AttributeValue DataType="http://www.w3.org/2001/XMLSchema#integer">4096</AttributeValue>
        </Apply>
      </Condition>
    </Rule>
  </Policy>
</PolicySet>
```

`op` and `len` are fields of the submission, so the function is `op == 22 and len <= 4096`, giving 0 or -13: two comparisons, an
`and` and a `select`, in §2's shape. No tool writes it from the XML yet.

## 7. The gap (G2) and where it lands

| Missing piece | Exact place | What closes it |
|---|---|---|
| A reader of the bounded subset | mlir-nix, a tool of the image's build; no external XACML library | §6's policy is read; every element outside §4 is a diagnostic |
| The policy as a function of a submission | the same tool, writing `func` and `arith` | §2's shape: no call and no loop; it agrees with the same function's bytecode run hosted |
| The gate in the image | where the submission is made (G1's driver) | a refused submission is completed with the gate's number and never reaches the device |

None of it changes TrikeShed. What §1 says of its two hosted gates is for their owner to weigh.
