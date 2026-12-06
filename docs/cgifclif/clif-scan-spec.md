# Spec: Confix CLIF scan and logic facets

Dec 6, 2026 · @JimN

This spec adds an S-expression syntax to Confix. One scan reads CLIF, with IKL extensions, and reads KIF under a flag. A set of logic facets then reads the same index. Nothing here replaces the Raptor-equivalence layer: TurtleRdf and QuadStore stay the default read and store path, and the new facets share QuadStore's term pool. This is a spec only. It is TrikeShed work, for induction: nothing here needs mlir-nix or its build outputs, and its confix dialect is untouched. No repository has been changed.

## What exists today

These are the pieces the spec builds on, as read from TrikeShed.

- **`parse/confix/Confix.kt`:** `enum class Syntax` has `JSON`, `CBOR` and `YAML`, each with `scan` and `recognize(first: Byte)`. `scan0`, `scanCbor0` and `scanYaml0` return `Join<Cursor, FlatIndex>`, where `FlatIndex` holds `spans`, `tags` (`IOMemento`), `depths` and `childOf`.
- **`parse/confix/ConfixIndexK.kt`:** the facets `Spans`, `Tags`, `Depths`, `DirectChildren`, `TreeCursor`, `KeyToChild`, `StructuralNodes` (a content CID per node) and `Columns`, over `ConfixIndex = FacetedRow<Any>`.
- **`rdf/`:** TurtleRdf, QuadStore with its `PackedStringpool`, and ConfixRdfAdapter, which already turns Confix rows into quads.
- **`utils/sumo-nix`:** pins sumo-nix, whose `kif.nix` is the KIF reader the `kif` flag has to agree with: a parenthesis, a quoted string kept with its quotes, a `;` comment dropped, or a run of other characters is a token.
- **`context/nuid/Nuid.kt`:** `Subnet` with `level` and `contains`, and `Nonce.Derived`, which the ContextId below reuses.
- **`docs/airgap/evidence/confix-native-20261104`:** how JVM and Kotlin/Native scan results are compared today.

## Part 1: the scan

### Syntax and flag

Add one syntax, `SEXP`, to `Syntax` in Confix.kt. A flag picks the reading:

| Flag | Reads | Comments | Strings | Variables |
| --- | --- | --- | --- | --- |
| `clif` (default) | ISO 24707 CLIF plus IKL | CLIF lexical comments and `(cl:comment ...)` | `'quoted'` strings, `"enclosed"` names | bound by `forall` and `exists`; sequence markers start with `...` |
| `kif` | SUO-KIF as sumo-nix reads it | `;` to end of line | `"..."` strings | `?x` row-free variables, `@x` row variables, free variables closed per top-level form |

KIF is not a separate scanner. It is the same state machine with a different comment byte, string quote and variable rule, so sumo-nix's KIF token rules become one flag value. `recognize` returns true on `(` or a comment start. JSON still wins on `{`, `[` and `"`, so dispatch order puts `SEXP` before `YAML`.

### Rows and tags

The scan keeps Confix's flat layout: one row per list or token, its span, its depth and its children. It reuses `IOMemento` and adds no tag kinds:

| Element | Tag | How to tell it apart |
| --- | --- | --- |
| list `( ... )` | `IoArray` |  |
| name or atom | `IoString` | first byte of the span is not a quote |
| quoted string | `IoString` | first byte is `'` (CLIF) or `"` (KIF), kept as sumo-nix's kif.nix keeps it |
| enclosed name (CLIF) | `IoString` | first byte is `"` under `clif` |
| numeral | `IoLong` or `IoDouble` | as the JSON scan types numbers |

Comments make no rows, as in KifImport. `(cl:comment ...)` is a list like any other, and the logic facets skip it.

### Faults

An unterminated string or comment is a read past the end, as in the other scans. The scan adds one error, unbalanced, for a closer with no opener or input that ends with lists open, reported at its byte offset, so the KIF fixtures can be compared against sumo-nix's reader error for error.

### Build

The scanner is common Kotlin like the other three. JVM and Kotlin/Native results are compared the way `docs/airgap/evidence/confix-native-20261104` compares them today.

## Part 2: the logic facets

Each facet is a new `ConfixIndexK` key computed lazily from the index, the way `StructuralNodes` is. None of them copies text: they hold row numbers and pool codes.

| Facet | Type | What it holds |
| --- | --- | --- |
| `Symbols` | `Series<SymbolId>` | for each name row, its code in QuadStore's `PackedStringpool`, so Turtle, CLIF and KIF share one ID space |
| `Binders` | `(Int) -> Int?` | for each variable occurrence, the row of the `forall` or `exists` that binds it. Under `kif`, free variables bind to an implicit `forall` at the top-level form |
| `Contexts` | `Series<ContextId>` | for each sentence row, its context (below) |
| `Atoms` | `Series<Atom>` | each atomic sentence as `⟨ContextId, PredicateId, Indexed<SymbolId>⟩`, arity kept; a sequence marker is the tail |
| `Polarity` | `Series<Byte>` | `+`, `−` under an odd number of `not` or `cut`, `0` inside `that` (quoted, not asserted) |
| `Asserted` | `Series<Boolean>` | true for a top-level sentence of a text with polarity `+`, not inside a rule's antecedent or a `that`. Derived facts come later, from a chase, and are false here |
| `StructuralHash` | `Series<ContentId>` | `StructuralNodes`' CID over a normal form (below) |

### ContextId: scope plus sequence

A `ContextId` has two coordinates, so nesting depth is never read as time:

```
ContextId = Join<Scope, Seq>
Scope     = Subnet          // the dotted path from context/nuid/Nuid.kt
Seq       = Join<Int, ContentId>   // successor index n, and the key chained by Nonce.Derived from entry n-1
```

- **Scope:** a `cl:text` name or module adds a segment, and a nested text adds another. Visibility uses `Subnet.contains`: a sentence sees what is asserted at its own scope and at every prefix, so authority flows inward as NUID already says. `cl:imports` adds an edge between scopes and does not change either path.
- **Seq:** each ledger or time line is a chain. Entry n+1's key is derived from entry n's, so the chain is append-only and checkable. A token's create, transfer and discharge are entries n, n+1, n+2. NARS revisions and ontology revisions as CAS trie nodes use the same chain.
- **Merges:** two concurrent entries joined later make a DAG, not a chain. The proposal is that a merge entry takes `max(n) + 1` and derives its key from its predecessors' keys in sorted order. This needs your call.
- **Out of the ID:** era and register decay is a continuous weight, so it is a value on the atom, not a step. A token's holder is a named argument of the atom, never the nonce. The netmask embedding saturates past its widest rung, so Seq is a plain integer, not embedded bits.

### Normal form for structural hashing

`StructuralHash` is what lets the same sentence match across KIF, CLIF and, later, CGIF and reified Turtle:

1. Rename bound variables by binder position, so `(forall (x) ...)` and `(forall (y) ...)` hash the same.
2. Map KIF connectives to CLIF ones: `=>` to `if`, `<=>` to `iff`; `and`, `or`, `not`, `forall` and `exists` stay.
3. Close KIF free variables with an explicit `forall` at the top-level form.
4. Strip quotes to one form: a KIF `"text"` and a CLIF `'text'` hash as the same string.
5. Leave argument order and arity alone. A binary atom and its reified quad do not hash equal; the projection records the link instead.

### KIF to CLIF, term by term

| KIF | CLIF |
| --- | --- |
| `(=> a b)` | `(if a b)` |
| `(<=> a b)` | `(iff a b)` |
| `?x` free in a form | bound by a `forall` around the form |
| `@x` | sequence marker `...x` |
| `"text"` | `'text'` |
| `; comment` | dropped |

TrikeShed's KIF readers and emitters (Kif.kt, KifSemantic.kt, CycLToKif.kt, SumoNixBridge.kt and `RdfTriple.toKif()`) move to reading the `Atoms` and `Asserted` facets once TrikeShed's KIF fixtures read the same through the `kif` flag as through sumo-nix's `kif.nix`.

## Part 3: the deontic root

The root text uses the ISO/IEC 15414 deontic tokens as predicates and derives the Hohfeld pairs, as the plan doc sketches:

```
(cl:text deontic-root
  (forall (x y p) (iff (burden x y p) (claim y x p)))
  (forall (x y p) (iff (permit x y p) (noright y x p)))
  (forall (t x) (if (holds t x) (role-bearer x))))
```

`embargo` enters the same way once its correlative is settled. Each token is created, transferred and discharged as entries on one Seq line, and its holder is the `x` of `holds`. The root's scope is the top of the Subnet tree, so every inner context sees it.

## Part 4: projections

- **To QuadStore:** binary atoms go in as G/S/P/O with G from the context. N-ary atoms, cuts and `that` are reified, and each quad carries a flag saying it lost arity or polarity. TurtleRdf and QuadStore stay the default path, and nothing here changes how Turtle is read.
- **To induction:** NAL abduction and induction read `Atoms`, `Contexts` and `Asserted`, so an induced class is an atom in its own context and its revisions are entries on that context's Seq line.
- **To CGIF:** a later codec over the same facets. It is out of scope here.

## Part 5: tests

- **Scan fixtures:** TrikeShed test resources, one small file per edge case: balanced, unbalanced closer, unterminated string, comment hiding a paren, enclosed name with a space, sequence marker, `that` inside `not`, nested `cl:text`.
- **KIF parity:** TrikeShed's own KIF fixtures read with the `kif` flag give the same forms as sumo-nix's `kif.nix`, run through `utils/sumo-nix`. mlir-nix's `test/kif` files are a model for what to cover, not a dependency.
- **Hash parity:** each KIF rule in those fixtures, hand-written in CLIF, has the same `StructuralHash` as its KIF form.
- **Native parity:** JVM and Kotlin/Native give the same rows for every fixture, recorded as today's confix-native evidence is.
- **Turtle unchanged:** the existing TurtleRdf and QuadStore tests pass with no edits.

## Open questions

- [ ] Should a merge entry on a Seq line take `max(n) + 1` with a key derived from all its predecessors?
- [ ] Under `kif`, should free variables close per top-level form, as SUMO does, or per text?
- [ ] Should `Asserted` be false for a rule's consequent until a chase derives it?
- [ ] What is `embargo`'s Hohfeld correlative in the root text?
- [ ] Should CLIF's lexical comment forms be checked against Annex A before the fixtures are written?

## Out of scope

CGIF and N-Quads codecs, the CAS trie and Btrfs peg cache, the OCR pipeline, NAL ontology growth and the Roaring overlay. Each reads these facets later and gets its own spec.

## Later, if ever: mlir-nix

None of this piece touches mlir-nix. If it is ever wanted there: add `sexp` to the confix dialect's `SyntaxKind` and an `unbalanced` fault, regenerate `confix.ll` and its golden file from the Kotlin/Native scanner, check KifImport against the `kif` flag on `test/kif`, and feed `kif.theory` from the `Atoms` facet.
