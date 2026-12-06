# mlir-nix and TrikeShed plan: CLIF, CGIF and Quads alongside Raptor equivalence

Dec 5, 2026 · @JimN

Every format in this plan is a facet or projection of one Confix index. Confix scans a text once into flat parse geometry, and CLIF, CGIF, KIF, Turtle/TriG and N-Quads become Confix syntaxes whose logic and RDF readings are typed facets of that index. The existing Raptor-equivalence layer stays and stays the default for RDF. SUO-KIF stops being an authoring format: CLIF plus IKL is the logic source of truth, and KIF is one flag on the S-expression scan.

Grounded in a read-only look at GitHub jnorthrup/mlir-nix (commit c2a409a, 2026-12-05) and jnorthrup/TrikeShed (commit 079edba2, 2026-12-06). The sumo-nix repository was not reachable from this session, and the Hugging Face account holds models and datasets, not these codebases.

## One Confix index, many facets

TrikeShed's Confix already works this way. `Syntax.scan0`, `scanCbor0` and `scanYaml0` scan bytes once into a flat index, and `ConfixIndex` is a `FacetedRow` whose typed facets (`ConfixIndexK`) are Spans, Tags, Depths, DirectChildren, TreeCursor, KeyToChild, StructuralNodes (a CID per structural node) and Columns. The README's rule is one immutable source and Confix index, with Cursors as range and projection views.

Projections already exist: ConfixIsamIsomorphism puts the geometry into ISAM columns, ConfixRdfAdapter turns Confix rows into quads with the document as the graph, and mlir-nix carries the same scanner as the `confix` dialect over LLVM IR. So the plan's five codecs become syntaxes and facets.

| Layer | What it is | Pieces |
| --- | --- | --- |
| Syntax (scan) | New `Syntax` cases producing the same flat geometry | S-expression (CLIF, with a KIF flag for ?x and @row), CGIF, Turtle/TriG, N-Quads |
| Generic facets | Exist today; work unchanged on new syntaxes | Spans, Tags, Depths, DirectChildren, TreeCursor, StructuralNodes |
| Logic facets | New `ConfixIndexK` keys | Symbols (codes in QuadStore's pool), Binders (quantifier scope, KIF's implicit ?x), Contexts (text, module, CGIF context, cut, named graph), Atoms (predicate plus ordered arguments) |
| Projections | Views of the logic facets | Quads (loads QuadStore and SPARQL), Roaring ancestor tables, ISAM columns, CAS keys |
| Emitters | Text written from Atoms and Contexts | CLIF, CGIF, Turtle, TriG, N-Quads; KIF only while callers need it |

What the facet view does not erase:

- Confix scans only JSON, CBOR and YAML today. The S-expression, CGIF, Turtle and N-Quads scans are new work, in TrikeShed's Kotlin. Carrying them into the mlir-nix confix IR is later, if ever: the TrikeShed induction work doesn't need it.
- Geometry is syntax-bound: one assertion in CLIF and in CGIF has different spans and StructuralNodes CIDs. Cross-format identity comes from the Atoms facet hashed over interned codes.
- Atoms to Quads drops n-ary arity, negation and cl.that unless they are reified, so the round-trip tests still define what must survive.
- Writing text is an emitter, not a facet; each output format still needs one.

Raptor equivalence under this view: TurtleRdf and QuadStore stay as they are and stay the default. A Confix Turtle syntax is added beside TurtleRdf, and both must produce the same QuadStore codes before anything routes through the Confix path.

## What changed from the pasted plan

| Pasted plan said | Revised plan says | Why |
| --- | --- | --- |
| Replace Sesame/Raptor with native codecs | Keep the Raptor-equivalence layer; add CLIF, CGIF, N-Quads/TriG codecs alongside | Jim: adding to it, not replacing |
| Remove Sesame/Raptor and the minimal SPARQL/Turtle bridges | Keep TurtleRdf, QuadStore, SparqlQuery/SparqlSurface; route new formats into the same QuadStore pool | Same correction |
| New SymbolPool and LogicStore as the only store | LogicStore wraps QuadStore and reuses its term dictionary (PackedStringpool) as the one ID space | One ID space is what makes coexistence lossless |
| Replace SUO-KIF ?X / @ROW lexer rules | KIF dialect frozen; ?X / @ROW handled only by a kif-to-clif importer (@ROW becomes a CLIF sequence marker) | Moving past KIF without breaking existing .kif fixtures |
| Delete SumoOntology.kt and sumo-corpus.pins | Delete them once their callers move to OntologySpine; SUMO is not compiled into a Roaring Bitmap | KIF retirement; Jim dropped the SUMO bitmap |
| Emit CLIF, CGIF and N-Quads | Write once into LogicStore; Turtle, N-Quads, TriG, CLIF and CGIF are views of it | Avoids five divergent emitters |
| Four-step sequence | Five steps, with a coexistence and parity step before anything is removed | Nothing KIF-side goes until the new path matches it |

Unchanged: the clif dialect, the CAS trie spine, the Btrfs inode peg cache, the OCR router, the deontic and chancery extraction pipeline, and the citation harvester. Dropped: compiling SUMO into a Roaring Bitmap artifact, and loading a Nix manifest or Nix-built symbol table as the ontology graph at runtime. That was a stopgap for SUMO's size, and with SUMO gone it has no job. Roaring now serves only the ancestor overlay for the grown Deontic and Chancery classes.

**Kept as a benchmark: the Nix runtime stress test.** mlir-nix's docs/PRELOAD-DIALECTS.md and docs/REASONING-SPLIT.md record what loading sumo.full (78 files, 201,007 forms) through Nix cost, measured on Kali in cgroups with no swap:

- **kif.nix on mlnix:** OOM-killed at 12 GB until `++` wrote into a buffer's room; then 1.4 s and 845 MB.
- **sumo.nix's tables on `mlnix eval`:** 3.00 s and 902 MB, against 0.07 s and 78 MB for the same 90,404 ancestor links as compiled TrikeShed cursors.
- **mlnix-kif, text into kif IR:** 0.7 s and 201 MB.
- **nix-truffle:** Java OOM at 2 GB with copying `++`; with `++` as an immutable Join, 4.5 s and fine down to a 256 MB heap.

The lessons that carry over: concatenation as a Join instead of a copy keeps the heap small, and flat series and cursors beat a lazy graph by about 40 times in time and 11 times in memory. The Confix CLIF scan and facets should be measured against these numbers on a corpus of similar size.

## Where this plan departs from the end-to-end architecture

The fuller architecture adds the ingest pipeline, a polyadic LogicStore and inductive ontology growth, and all three are folded in below. Four of its claims are overridden by Jim's corrections or by what the repos show.

| Architecture says | This plan says | Why |
| --- | --- | --- |
| Eliminate Sesame and Raptor; strip them from TrikeShed | Raptor equivalence stays and stays the default; CLIF, CGIF and Quads are added beside it | Jim's correction |
| Replace SUMO, KIF and RDF with Common Logic plus Quads | Retire SUMO and KIF; RDF stays | Same correction, and moving past KIF |
| Lossless 1:1 codecs between CLIF, CGIF and N-Quads | CLIF and CGIF can round-trip losslessly; N-Quads is a 4-column projection that drops n-ary arity, cuts and `that` unless they are reified | A quad has one context, one predicate and two arguments |
| Separate interchange codecs and a separate LogicStore | Confix syntaxes plus facets; LogicStore is the Atoms and Contexts facets over retained Confix indexes, with QuadStore as their binary projection | Jim: these are Confix facets and projections |

## The Raptor-equivalence layer that stays

No file in either repo is named Raptor or Sesame, so this plan takes TrikeShed's `borg.trikeshed.rdf` package as the Raptor-equivalence layer (inferred; see open questions).

| Component | What it does today | Role after this plan |
| --- | --- | --- |
| RdfModel.kt | RdfTerm (IRI, literal, blank node), RdfTriple, RdfQuad; has `toKif()` | Gains `toClif()`; `toKif()` kept until callers move |
| TurtleRdf.kt | Permissive parser plus a bounded strict profile | Unchanged; stays the default RDF reader |
| QuadStore.kt | G/S/P/O int code columns over one PackedStringpool, Turtle lexemes as keys | Shared term dictionary and binary-fact store for every format |
| SparqlQuery.kt, SparqlSurface.kt, SparqlResults.kt | SPARQL 1.1 protocol, Virtuoso-style, over QuadStore | Unchanged; sees CLIF-sourced binary facts automatically |
| NodeSerialization.kt | Row to Turtle subject block | Unchanged |
| CypherQuery.kt, ConfixRdfAdapter.kt | Other query and adapter surfaces | Unchanged |

## Part 1: mlir-nix absorbs sumo-nix

1. **Add a clif dialect beside kif and sumo, fed by the Confix scan.** Today mlir-nix has kif ops (atom, var, list, theory, fact, rule, derived, terms, facts, rules, atom\_row) and sumo ops (subclass, instance, domain, range, holds), with sumo-to-kif and kif-to-nix passes. The new dialect carries cl.text, cl.module, cl.imports, cl.forall and cl.exists with lexical binders, sequence markers (...), the connectives, cl.that for IKL reification of deontic modalities, and cl.not / cl.cut for CGIF negation contexts. Later, if ever: the TrikeShed CLIF scan and facets don't depend on this dialect.
2. **Verify scope, not spelling.** The current kif verifier only checks a leading ? and a nonempty name. The clif verifier checks that every variable is bound by an enclosing quantifier and that sequence markers sit only in argument tails.
3. **Retire KIF as a source format.** Freeze the kif dialect. Add kif-to-clif as a one-way importer for the existing test/kif fixtures and any pinned SUO-KIF corpus, then make sumo-to-clif the default lowering in place of sumo-to-kif. Translate test/kif/\*.kif to .clif and retire the importer once they pass.
4. **Lower clif to the targets TrikeShed reads.** Dropped: no clif-to-nix and no symbol table as a Nix derivation output, since nothing loads the ontology through Nix at runtime. SUMO is not compiled into a Roaring Bitmap; Roaring is used only for the ancestor overlay of the grown classes.
5. **Emit symbols in QuadStore's key form.** The symbol table keys each symbol by the same Turtle lexeme QuadStore interns, so TrikeShed loads symbol ids without a translation table.
6. **Build-time scanners.** Add the new Confix syntax kinds (S-expression, CGIF, Turtle/TriG, N-Quads) in the confix dialect, so build-time validation scans exactly as TrikeShed does (later, if ever; the TrikeShed scan doesn't wait on it); the existing Turtle path is not touched.
7. **Archive sumo-nix last.** TrikeShed still pins sumo-nix 1e2fb13 and the hash of its datalog.nix in utils/sumo-nix/upstream.pins, and run.nix imports it. With SUMO gone, run.nix's runtime evaluation goes with it. The pin stays only as a test oracle for the KIF flag until TrikeShed's own fixtures stand alone.

## Part 2: TrikeShed

### How the formats coexist

- **One ID space.** The Symbols facet interns into QuadStore.pool, so a term loaded from Turtle and the same term loaded from CLIF get the same code. That code is the SymbolId.
- **Polyadic atoms, no third store.** Each atom is a tuple of ContextId, PredicateId and an ordered list of SymbolIds. ContextId names a CLIF text or module, a CGIF cut, a `that` proposition, or the source page the atom came from.
- **Quads are the binary projection.** Binary atoms project into QuadStore with ContextId as the graph, so SPARQL and Turtle export see them. N-ary atoms, sequence rows, cuts and `that` stay as facets over the retained Confix index, with a reified quad projection so SPARQL never reads negated content as asserted.
- **Default path by media type.** Turtle, N-Triples and SPARQL keep going through TurtleRdf by default; the Confix Turtle syntax is opt-in until it matches. New formats are chosen by content type or extension, and export defaults to the format the data came in.
- **KIF is a flag.** The S-expression scan reads KIF with a flag, and its Binders facet resolves implicit quantification and @row. Kif.kt, KifSemantic.kt, CycLToKif.kt, SumoNixBridge.kt, SparqlKifMcpServer.kt and RdfTriple.toKif() move to reading the Confix facets, the default emitter becomes CLIF, and the KIF emitters go when no caller uses them.

### Round-trip tests that define coexistence

| Path | Expected |
| --- | --- |
| Turtle to QuadStore to N-Quads to QuadStore | Same quad set and same term codes |
| Turtle to QuadStore to CLIF to QuadStore | Same, for binary ground facts |
| CLIF to CGIF to CLIF | Lossless on a Deontic/Chancery slice, including cuts and coreference |
| CLIF to N-Quads to CLIF | Lossless for binary ground facts; a fixed expected-loss list for n-ary, negation and cl.that |
| mlir-nix test/kif fixtures through kif-to-clif | Same SUPPORTED/UNKNOWN results and proofs from run.nix as today |
| Existing SPARQL tests | Same rows whether the data was loaded as Turtle or as its CLIF equivalent |

### Ontology loader

Add an OntologySpine that reads class ancestry from the clif facets and from the Roaring overlay of grown Deontic and Chancery classes; there is no compiled SUMO bitmap to load. SumoOntology.kt, SumoCorpus.kt, SumoFrozen.kt and utils/sumo/\*.pins go once their callers move (OpenCycOntology, SparqlKifMcpServer, CycLToKif, EpistemicEdge, the curator impulse classes and OroborosDaemon). This is the KIF and SUMO retirement, not a Raptor change.

### CAS trie spine and Btrfs inode peg cache

As in the pasted plan, building on what exists: the btrfs package (BtrfsReflinkStore, BtrfsUringFileVolume, UserspaceBtrfs) and the cas package (ContentAddress, CursorTrie, LineCasSpineIsam). One addition for coexistence: CAS keys hash the canonical CLIF form after interning, so the same assertion loaded from Turtle or from CLIF lands on the same trie node.

### Curate and type hot path

Each page of the 70+ volumes from the Wayback Machine and Google Books goes through five stages, and every artifact is pegged in the Btrfs cache keyed by blake3 of the artifact and tool version.

1. **Render and layout:** Poppler renders at 300 dpi; DocLayout-YOLO keeps body, footnotes and marginalia and skips running headers and indexes.
2. **OCR:** spatial-full-tesseract reads clean body text; a compact tensor OCR handles low-confidence archaic print (long s), Latin maxims and marginalia.
3. **Structure:** Stanza extracts dependency frames: bearer, force, action, object, condition.
4. **Spans and candidates:** 1B-legal-bert tags legal and equity spans, harvests citations into the recursive fetch queue, and retrieves top-k candidate classes.
5. **Adjudication:** local jeva quant-4 verifies each norm (noul) and picks a class (choice), with "none of these" as an answer; NARS and Rete update, and the result is written once as atoms, with Turtle, N-Quads, TriG, CLIF and CGIF produced from them.

TrikeShed's narsese package already has BERT encoding, CitationLinks, Constellation, DocumentCurator and NAL truth functions for abduction and induction; Poppler and jeva are already in use.

Not yet in either repo, so these are new work: LogicStore, SymbolPool or SymbolId types, any CGIF code, DocLayout-YOLO. Poppler, jeva, Rete, Roaring series and io\_uring code already exist in TrikeShed.

### Inductive Deontic and Chancery ontology growth

The ontology starts from a minimal bootstrap and grows from the texts, instead of SUMO's physicalist classes or a fixed legal taxonomy. None of the bootstrap is in the repos yet.

- **Bootstrap:** relational observation frames `(obs ...)`, Hohfeldian correlatives (Obligation with ClaimRight, Privilege with NoRight) and a generic `defeats` hook, written in CLIF.
- **Downward growth (NAL abduction):** when an untyped term such as laches or unclean hands keeps drawing "none of these" from jeva while filling the same relational role, for example `(defeats ?X EquitableClaim)`, a subclass node is minted once NARS evidence w+ passes a threshold across several works.
- **Upward growth (NAL induction):** when clusters share a higher procedural or remedial pattern, such as bars pleaded by defendants that suspend remedies, a superordinate node is induced above them. Membership is graded by frequency and confidence, so a class like Estoppel can sit under more than one parent.
- **Naming:** when a treatise defines an umbrella term over existing members, NAL comparison binds that term as the class's label in the symbol table.
- **Bitmap hot-swap:** a change recomputes only the Roaring ancestor overlay, stored as a new CAS trie node. Pegged OCR, parses and jeva responses stay valid because their keys do not change.

In Confix terms, minted and induced classes are atoms in their own context, and the Roaring overlay is a projection of that context.

### Minimal CLIF deontic root

Use both, layered: the ISO/IEC 15414 deontic tokens (burden, permit, embargo) are the root the NAL loop grows from, and only two distinctions are borrowed from BFO-2020 (ISO/IEC 21838-2), role and generically dependent continuant, without importing the rest of BFO. Tokens carry the transfer and override behavior equity works by; the two BFO distinctions ground provenance.

| Claim in the research | Checked | Finding |
| --- | --- | --- |
| ISO/IEC 24707 has no deontic vocabulary | Consistent with the standard's scope | Common Logic is domain-neutral first-order logic |
| 15414 deontic tokens: burden, permit, embargo, held by active objects, passed by speech acts and delegation | Yes, via a 2024 paper on ODP; the 15414 previews did not show clause 6.4 | Tokens may carry guards such as time limits; a holder may pass a token on |
| 21838-2 ships a Common Logic axiomatization of BFO-2020 | Yes | CLIF modules in the standard's common-logic directory and the BFO-2020 repository |
| Generically dependent continuants exist in multiple copies | Yes | Fits one norm concretized in many pegged page scans |
| Roles are externally grounded, not dispositions | Not checked | BFO's own elucidation; the 21838-2 sample did not cover it |
| SBVR has an explicit mapping into 24707 | Overstated | SBVR is aligned with Common Logic and CL was adjusted to admit modal sentences, but no deontic-operator mapping is spelled out |

How the root fits the rest of the plan:

- **Hohfeld pairs are projections of tokens.** A burden held by x toward y over behavior p entails y's claim right against x; a permit entails the counterparty's no-right. An embargo is a burden over the negated behavior. Power and immunity, Hohfeld's second order, are the authority to create or pass tokens (15414 delegation).
- **`that` carries the behavior.** Each token is an atom: predicate burden, permit or embargo; arguments holder, counterparty and a `that` proposition naming the behavior, so the behavior is reified without asserting it.
- **ContextId carries provenance.** The norm's text is the generically dependent continuant and gets its own context; each pegged page scan is a concretization context. One norm read from five editions is one context with five sources.
- **Confix facets.** A Tokens facet selects atoms with a deontic predicate; correlatives are a derived projection, not stored atoms. Speech acts and delegations are events that move a token between holders, which is what NAL sees when equitable remedies such as subrogation, assignment or constructive trust shift a bearer's state.
- **defeats stays generic.** An override is an embargo, or a defeats atom over a token, so laches or unclean hands can be abduced as defeaters of an equitable claim.

```
(cl:text deontic-root
  (forall (x y p) (iff (burden x y p) (claim y x p)))
  (forall (x y p) (iff (permit x y p) (noright y x p)))
  (forall (t x) (if (holds t x) (role-bearer x))))
```

Sources: [ISO/IEC 21838-2:2021 sample](https://cdn.standards.iteh.ai/samples/74572/be58ae550435493ab98fd415134085f0/ISO-IEC-21838-2-2021.pdf), [BFO 2020 at NCOR](https://www.ncorwiki.buffalo.edu/index.php/BFO_2020), [ODP deontic tokens, Software and Systems Modeling 2024](https://link.springer.com/article/10.1007/s10270-024-01243-4), [SBVR on Wikipedia](https://en.wikipedia.org/wiki/SBVR).

### Concentric scopes in the logic graph

The concentric subnet algebra that routes agent work can also scope the logic graph, for visibility and authority but not for truth. In TrikeShed it lives in `context/nuid`: a Nuid is a Capability, a Nonce and a Subnet; a Subnet is a dotted path; `contains` is prefix containment; capability families match at the leaf or at a wildcard root; and NuidFanoutElement climbs at most `escalationBudget` levels to find a handler. PRELOAD.md itself only gestures at the capability-not-identity idea.

| Logic-graph piece | Fits? | How |
| --- | --- | --- |
| ContextId nesting | Yes, for visibility | ContextId becomes a dotted Subnet path (work, edition, page; or text, module, nested context), and `contains` decides which atoms a query sees |
| Deontic tokens | Yes | A token is a bearer like a Nuid: the modality and behavior are the capability, the jurisdiction is the subnet. Delegation only narrows, as authority flows inward, matching 15414's rule that a delegate passes on no more than it received |
| Jurisdiction and appeal | Yes | A question with no governing norm in its own court climbs up to N levels of jurisdiction, as dispatch escalates within its budget |
| Ontology growth | Yes, as rings of evidence | Core ring = the CLIF bootstrap; inner ring = classes you confirmed; outer ring = NAL-minted classes still gaining evidence. Each ring is its own Roaring overlay, and a query picks how far out to look |
| Class lineage | No | A dotted path is a tree, and grown classes are a poly-hierarchy (Estoppel under two parents); lineage stays in the Roaring ancestor DAG |
| Cuts and `that` | No | Containment gives scope, not polarity: an atom inside a cut or a `that` is not asserted, so polarity is its own facet (cut depth), never inferred from the path |
| CAS trie and Btrfs pegs | No | Their key prefixes are hash prefixes with no meaning to scope |
| Nonce | No | Legal tokens belong to a named holder, since Hohfeld correlatives depend on who holds them; the holder replaces the anonymous nonce |

Plan change: ContextId reuses `Subnet` and `contains` instead of a new scope type, tokens carry a jurisdiction Subnet, and the Roaring overlay is split into evidence rings.

ContextId now has a second coordinate: a sequence beside the scope, a successor index chained by `Nonce.Derived`, for time and ledger order. The [Confix CLIF scan and logic facets spec](https://claude.ai/artifact/PodQ1h3kHKJBbfUALjJv4U) sets this out with the scan, the facets and their tests.

## Execution sequence

1. Add the S-expression syntax (CLIF with a KIF flag) to Confix in TrikeShed with the Symbols, Binders, Contexts and Atoms facets. TrikeShed's KIF fixtures read the same through the KIF flag as through sumo-nix's kif.nix. This step is TrikeShed only; regenerating the mlir-nix confix IR and a clif dialect are later, if ever.
2. Add the CGIF, Turtle/TriG and N-Quads syntaxes and the Quads projection, and land the round-trip suite, including Confix Turtle against TurtleRdf on identical QuadStore codes. All existing Turtle and SPARQL tests stay green.
3. Switch the default logic emitter from KIF to CLIF, move SumoOntology's callers to OntologySpine, then remove SumoOntology and its pins. Drop run.nix's runtime bridge, and archive sumo-nix once the KIF fixtures no longer need its reader.
4. Bind the Btrfs inode peg cache to the Poppler, layout, Tesseract and legal-bert stages, and back NARS and the jeva cache with the CAS trie spine, keyed by Atoms hashes and StructuralNodes CIDs.
5. Write the CLIF bootstrap (obs frames, Hohfeld correlatives, defeats) and wire NAL abduction and induction to mint classes and hot-swap the Roaring overlay.
6. Turn on the recursive citation harvester to scale from 6 books to the 70+ volume corpus.

## Open questions for Jim

- [ ] Is the TrikeShed rdf package (TurtleRdf, QuadStore, the SPARQL surface) the Raptor equivalence you mean, or is it somewhere else?
- [ ] Sesame: I found no Sesame or RDF4J dependency in either repo. Does Sesame stay, go, or not exist any more?
- [ ] SUMO content: it no longer gets a bitmap. Does it stay as CLIF text that theories can import, or go entirely in favor of the grown Deontic and Chancery classes?
- [ ] Export default: the format the data came in, or CLIF as the canonical output everywhere?
- [ ] Once the Confix Turtle syntax matches, should TurtleRdf's API sit on top of it, or stay a separate path beside it?
- [ ] Minting classes: what w+ threshold and how many works, and do minted classes wait for your review before they enter the Roaring overlay?
