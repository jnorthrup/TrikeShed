# gaps-nal ledger: language and document stack

Slice `nal`, task `t_f718101d`, branch `goal/gaps-nal-20261127` cut from `master` at `41fb6262f`.
Paths owned: see `TRACKS.md` (narsese, nlp, kif, ontology, rdf, taxonomy, epistemic, causal, provenance, operator, lcnc, jeva,
agent, blackboard, docs, export, forge, hermes, mcp, modelmux, pdf, pi, tspy; `utils/{lcnc-demo,stanza,q4bert,enproof,sumo,
portable-datalake-handoff,verification}`; `docs/airgap`).

One row per gap: claim, evidence, measure, status. Status is `fixed` (red test first, then the change, both kept), `pinned` (a test
now holds what was already true), `open` (reproduced or measured, not changed), `blocked` (needs a human decision, or a path another
track owns; the owning task was commented). Numbers are what the named command printed.

## How the numbers were taken

- **direct** = `kotlinc` plus a JUnit launcher over the `jvmJar` that the `gaps` track's Gradle compiled from the same commit
  (`41fb6262f`), with the changed main files compiled on top (Compose plugin, runtime and module name matched, so `$stable` fields
  and internal-name mangling agree). It exists because another track's Gradle job held the machine's one slot at every `ps` check
  in this session (`gaps` at 53389, the maintainer's checkout at 8279; nothing of theirs was touched). **No number in this file is
  a Gradle number.** Run `./gradlew jvmTest --tests 'borg.trikeshed.{provenance,operator,epistemic,narsese,blackboard,kif,rdf,
  export,mcp,modelmux,ontology,docs}.*'` when the slot is free; the 180 tests below are the expected set.
- **python** = `/opt/homebrew/bin/python3.12` (stanza, lcnc-demo) and `~/.local/share/TrikeShed/bert/bin/python` (q4bert).
- The inventory baseline is `41fb6262f`, before any change of this branch.

## What changed (measured)

| | before (`41fb6262f`) | after (`HEAD`) | command |
|---|---|---|---|
| `@Test` in the slice's test packages | 811 | 993 | `git grep -h -E '^[[:space:]]*@Test' <rev> -- src/{commonTest,jvmTest,macosTest}/kotlin/borg/trikeshed/<pkg>` summed over the 23 packages |
| declared types no test names, 12 touched packages (440 declared) | 289 | 233 | name match over `src/*Test`, see N18 |
| stanza lane tests | 33 | 35 | `cd utils/stanza && python3.12 -m unittest discover -s tests` |
| lcnc-demo lane tests | 44 | 44 | same, `utils/lcnc-demo` (1.479 s) |
| new or restored Kotlin tests, direct run | 0 | 180 pass | 49 written or restored singly: 9 failed on the unfixed code (6 + 2 + 1), the 5 evaluator tests did not compile, 35 passed unchanged (pins); plus 131 restored in 21 files |

## Fixed (red first, both kept)

| id | claim | evidence | measure | status |
|---|---|---|---|---|
| N01 | `ProvenanceTrace` walks every production once, a production without a receipt being named by what it read and wrote | `trace` deduplicated by `label + inputs.a + outputs.a`, the cid COUNTS: two receiptless stages of one shape collapsed into one and the second one's outputs were never reached | `ProvenanceTraceTest.receiptlessProductionsOfTheSameShapeAreDistinct` expected 2 productions, saw 1; 3 of 3 after (direct, `a8f10ba00`). The package has no caller (4 of 4 declarations referenced by no other file): this repairs unfinished code | fixed |
| N02 | `BaseOperatorSdk.stop()` stops the operator | the body was empty, so reconcilers kept receiving events after stop | `BaseOperatorSdkTest.stoppedOperatorReconcilesNothingFurther`: expected 1 event, saw 2; 2 of 2 after. `start()` now keeps the collector Job and `stop()` is `cancelAndJoin` | fixed. Consequence for `k8s.operator.TrikeShedOperator` (serve): see B07 |
| N03 | An identity names what it reports (`RuleAdmissionReceipt`, `ContextBundle`, `bridgeToNal`) | the receipt CID left out its supporting and refuting receipts, the bundle CID the four context lists it carries, the bridge receipt the subject and object (one event bridging two statements under one predicate got one receipt) | three tests, each red (`expected: not equal`, bundle: 4 distinct expected, 1 seen), green after; none of the three types is referenced outside `ProductionDoctrine.kt` (no persisted CID changes) | fixed |
| N04 | An admission by declared policy names its policy (I12) | `RuleAdmissionReceipt.create(authority = DECLARED_POLICY, policyCid = null)` succeeded | `aDeclaredPolicyAuthorityNamesItsPolicy` red, green. Decision: a declared policy that names no policy is not a declaration, so `create` refuses it | fixed |
| N05 | `revise` keeps evidence in its 32-bit fields | `EvidenceCoord(a.positive + b.positive, ...)` with no bound: w- at 2^32-1 plus 1 carried into w+ (polarity flip), w+ at the limit wrapped to 0 | `EvidenceCoordTest`: 2 of 3 failed (w+ expected 4294967295 saw 0; w- carried: expected 0 saw 1); 3 of 3 after; `EvidenceCoord.MAX` added | fixed. Reach: 2^32/1000 independent revisions of one belief; a latent defect, not a seen one |
| N06 | I03 and I05 hold in both lanes, against one fixture | Only Python had a conditional evaluator (`ConditionalEvaluator`, 5 `EvidenceStateTests`); Kotlin had none, and `ConditionAssessment` is a reviewer's draft codec | `ConditionalEvaluatorFixtureTest` reads `utils/lcnc-demo/fixtures/f05-release-clause.json`, the file the Python tests read: red = `unresolved reference 'ConditionalClause'`; 5 of 5 after. Unknown contexts are unrepresentable (enum), where Python raises `ValueError` | fixed |
| N07 | `bridgeToRules` refuses a recognized format it cannot cross | KDoc: "unsupported statements in a recognized format refuse the whole crossing". `bridge` and `bridgeToRules` returned `[]` for JSON-LD, triplet JSON and RDF/XML while `ingestKg` refused them, so `nal.rules.fromKg` dropped such input silently | `KgNalBridgeFormatTest`: red `Expected an exception ... but was completed successfully with the result: <[]>`; 3 of 3 after. Decision: unrecognized text still crosses as nothing | fixed |
| N08 | The stanza summary can verify its own pin set (curation G-14) | `run.py:128` and `operators.py:123` wrote `corpus.pins.split('\n')[0:12]`: 9 header lines and 3 of 78 file lines | `PinRecordTests` red (`ImportError: pin_lines`), stanza lane 33 to 35 tests OK; one helper `legalframes.sumo.pin_lines` serves both writers | fixed. Retained summaries are not rewritten; a re-run changes only `sumo.pins` |

## Pinned (a test now holds what was already true)

| id | claim | evidence | measure | status |
|---|---|---|---|---|
| N09 | `DocumentQuotationCheck` has seven statuses and each is reachable (I01, I02, I04) | zero test named it (its test was deleted in `75eda0bad`) | `DocumentQuotationCheckTest`, 10 of 10 pass, one per status plus the surrogate-pair rule and `authentication = unverified` | pinned |
| N10 | A repeated or dependent receipt adds no evidence (I06); a rule set holds only admitted rules and a new version names its predecessor (I11, I12) | `OverlapSafeRevision`, `RuleSetVersion` had no test | `ProductionDoctrineTest`, 6 of these 10 pass unchanged | pinned |
| N11 | `EpistemicEdge.compose` never strengthens confidence and refuses paths the ontology refuses | test deleted in `75eda0bad`; the code has not changed since | `EpistemicEdgeTest`, restored unchanged, 7 of 7 | pinned |
| N12 | The NLP, model, grounding, ledger, bag pipeline holds I01, I04, I06, I07, I08 | `DocumentCuratorElement` (537 lines) had no test by name | `DocumentCuratorPipelineTest` 6 of 6: unretained source refused; a quote that is not a whole sentence is quoted but not admitted (1 belief, not 2); a repeat mints nothing; a non-JSON reply is retained and mints nothing; the reservation frame precedes the sent frame (2 frames, in that order); a restart replays both and retries nothing | pinned |
| N13 | Deleted suites whose subjects stand are restored | blackboard, kif, rdf, export, mcp, modelmux, ontology and docs hold no test of their own now | 21 files, 131 tests, 131 pass (direct), restored byte for byte from `75eda0bad^`; see N17 for the rest | pinned |
| N14 | Python and Kotlin agree on offsets only through `u16Begin`/`u16End` | `quotation()` in Python reports `begin`/`end` in code points and `u16*` in UTF-16 units; Kotlin counts UTF-16 only | `theUtf16OffsetsThePythonLaneEmitsAreTheOnesThisSideAccepts`: the Python vector (code points 6..12 are units 6..13) is accepted, 6..12 read as UTF-16 quotes another span | pinned. The field name `begin` means two units across the lanes |

## Open and blocked

| id | claim | evidence | measure | status |
|---|---|---|---|---|
| N15 | Each invariant I01..I15 has a test in each lane that implements it | matrix below | Python tests cover 12 of 15 (none for I09, I10, I15); Kotlin now has a test for I01-I08, I11, I12; none in Kotlin for I09, I13 (no withdrawal type), I14, I15 (no CPU/model cost split) | open |
| N16 | Skipped tests run where their precondition holds | 8 `assumeTrue` sites in `JevaSchemaTest` (3), `JevaNativeWorkerIntegrationTest` (1), `JevaNativeFootprintTest` (3), `SumoHyperarchyTest` (1); lcnc has none. All gated on env or a system property that no Gradle task sets by default | not run here: the 4-bit MLX checkpoint test needs the host's memory and the single GPU slot. Python side: the one q4bert skip (`MlxConformance`, `TRIKESHED_MLX_PYTHON` unset) passes when set to `~/work/Jeva/.venv/bin/python` (1 test, 4.1 s), so q4bert is 31 of 31 | open |
| N17 | The deleted test suites still guard what they guarded | `75eda0bad` (2026-11-02) removed every test source set: 2,860 `@Test` stood at its parent in this slice's packages; 2,743 of them are in 488 files that do not exist at `41fb6262f` (commonTest 264 files and 1,635 tests, jvmTest 224 and 1,108); 811 `@Test` stand at `41fb6262f` | the 264 commonTest files against `41fb6262f`: 248 compile (16 do not: stale API), 1,507 tests, 1,454 pass, 53 fail. By package (per-package runs): narsese 243/260, lcnc 628/649, agent 339/352, forge 97/99, hermes 10/10, the eight packages of N13 136/137. 23 of the 53 are explained by reading: 10 in `LcncCcekAssemblyTest` (11 of its 14 fail; each asserts `reactor.supervisor.children.any()` is false, stale since `29e75e51c` of 2026-11-03, one day after the deletion, made `MuxAdmission` a child of the reactor supervisor), 7 `SparqlError: unknown prefix 'ex:'` (undeclared prefixes the parser now rejects), 4 `Legacy KG triplets do not interpret scoped KIF formulas` (an intended tightening, in KgNalBridge KDoc) and 2 RDF terms now spelled with angle brackets (the RDF-kind-preserving `canonicalTerm`). The other 30 are leads: agent 13 (5 virtual-time timeouts, `503` expected and `502` seen, a 200 lobby body accepted as a completion), 2 `receiptCid required for an evidence revision` (revision now needs a receipt), 2 `IllegalAccessError` from an inlined `α` lambda (probably the harness, not the product), and the rest singletons jvmTest (224 files) not attempted: its classpath needs CoreNLP, Graal and the harness fixtures. Restoring more is the maintainers' call (they removed them on purpose); the command is `git show 75eda0bad^:<path>` | open; the 1,454 passing tests are a free regression net, the 53 failing are leads, not verdicts |
| N18 | Declared types are exercised and referenced | name scan over `src/*.kt` (540 declared types in narsese, nlp, kif, ontology, rdf, taxonomy, epistemic, causal, provenance, operator, jeva, blackboard, docs, export, mcp, modelmux, pdf, pi, tspy, hermes) | no test names 358 (66%); no other file names 139 (26%): narsese 59 (`ProductionDoctrine.kt` 15 of its types), taxonomy 17 of 18, nlp 14, rdf 8, hermes 7, export 6, kif 6, docs 4, provenance 4. After this branch the 12 touched packages go from 289 to 233 unnamed by a test (provenance 4 to 0, epistemic 1 to 0, ontology 10 to 4, mcp 21 to 12, modelmux 16 to 11, rdf 17 to 12, blackboard 4 to 1, operator 4 to 1, narsese 185 to 168). lcnc, agent, forge were not scanned | open. A name match is a proxy: it does not say the type is exercised |
| N19 | Restored `DocumentCurationSurfaceTest` (docs) | 1 of its 5 tests fails against `41fb6262f`: for a source with `project{project:"curation", id}` it expects no "Open current project document" link and the page renders one. Cause read in `506ec98ee` (2026-11-04, D3M checkpoint): the `it != CURATION_HASH` exclusion was removed from `DocumentSurface` on purpose and the link now goes through `projectFragment` | a stale assertion, not a regression; left unrestored (a restored failing test is not kept) | open: stale test, delete or update 
| N20 | `BlackboardFeed.accept` classifies a new epoch | an event of another epoch with `seq <=` the current one is `STALE` (ported "verbatim in behavior" from `harness.js`), so after a server restart the client ignores the new epoch until its sequence passes the old one, then gets `GAP` | the restored test pins `accept("epoch-b", 9) == STALE` on purpose | open: a design decision, not a defect to fix here |
| N21 | `BaseOperatorSdk` is a lifecycle, not only a stop | after N02: a reconciler that throws ends the collector inside the caller's scope (a plain Job), cancelling the scope `TrikeShedOperator` shares with its resource node; a second `start()` makes two collectors (every event reconciled twice); the 64-event replay would redeliver on a restart | reproduced by reading, not by a test | open |
| N22 | `utils/portable-datalake-handoff/k3s-cells.yaml` mounts the doctrine from the repository | it mounts `doc/portable-datalake-handoff/{SKILL.md,gaps-ledger.md,HANDOFF.md}` as "canonical in-repo"; `702774c32` removed all four files and `doc/` does not exist | 0 of 3 exist at `41fb6262f` | open: which doctrine a swarm mounts is a decision (`AGENTS.md` and `PRELOAD.md` are the standing ones) |
| N23 | `docs/airgap/README.md` release rows cite JVM check counts (219, 237, 247, 264, 287, 303, 310, 316) | those suites are in the 2,743 deleted tests; each row's evidence packet pins its own commit | not reproducible at `41fb6262f` | open |
| N24 | `jeva/JevaQ4Runner.kt` falls back to `/Users/jim/work/TrikeShed/utils/subvm/jeva-4b-mlx-q4g32-dist` | the only machine path literal in the slice's main sources (1 of 1); `AGENTS.md` names the same directory as this Mac's only Jeva build | left: it is the documented location, and worktrees do not hold the weights | open |
| N25 | Operators leave roles unresolved (curation G-13, baselines: enproof 1,425 of 4,022 operators, p1b 1,065 of 3,431 = 31.0%, `bearer` 591 = 17.2%; frames: `coordination-scope-not-established` 2,575 of 3,794) | These are the lane's declared "not established" markers (README Boundaries: scope is a stated convention, the parse is taken as given). On the question G-13 left open: copular, property-relation, definition and alias frames do not use `subjects`; they carry `subject`/`subjectFull` (copular, `frames.py:521`), `holders`/`arguments` (property-relation, `:560`), `term` (definition, `:482`) and `term`/`aliases` (alias, `:509`). Checked on run `20261120-074358`: 20 of 20 copular frames have `subject`, 2 of 2 property-relation have `holders` and `arguments`, 3 of 3 definition have `term`, 10 of 10 alias have `term` and `aliases` | the measure "frames with empty `subjects`" counts a key those rules do not write; resolving `bearer` or coordination scope needs coreference and scope rules, which are a design change to the lane | open, by design |
| B01 | Stanza frames and operators reach the Kotlin `DocumentCurator` (seed; lcnc-demo README Boundaries) | 0 references to `frames.jsonl`, `operators.jsonl`, `masks.jsonl` or `stanza` in `src/*.kt`. `DocumentModel` is a final class with a private constructor, reachable only through `ModelMux`, and `DocumentCuratorGrounding.ground` admits only 3-4-token noun-verb-noun clauses of a CoreNLP-shaped parse, so operators (modal, conditional, negated) could enter as quotations at most | not built. Deciding whether the curator gets a model-less ingress, or a Stanza `NlpReader`, is a design decision | blocked |
| B02 | A Kotlin-side conformance test of the Legal-BERT q4 worker's `classMass` | 0 Kotlin references to `q4bert`, `legal-bert` or `classMass`; `BertFill` returns top-k whole-word substitutes only; `fixtures/q4bert-pin.json` pins observations on a private capture named by path, so no public sentence reproduces them. Python pins them itself (31 tests; the q4 versus fp32 gap is in `utils/q4bert/README.md`) | not built: it needs a Kotlin q4 loader and a decision that Kotlin loads the bundle at all (README: "No Kotlin code loads the BERT bundle") | blocked |
| B03 | `EternalRule.ruleCid` identifies a rule | the preimage is `"$antecedent|$consequent|$copula|$evidence|$provenance"` with free text and `\|` as separator. Probe (scratch, not kept): `EternalRule("x\|y","z",...)` and `EternalRule("x","y\|z",...)` both give `sha256:ef8d1472233b8fe84a3b2e260dfb80de74caf8616b1ded19377ec3693bbfaf56` | not changed: `DocumentCuratorCodec.decode` checks the stored `ruleCid` against a recomputation (`stored axiom rule identity mismatch`), so a new preimage makes every retained axiom record refuse to decode. Needs a migration decision | blocked |
| B04 | Curation G-04: enproof extraction defects (81 orphan lines in 16 of 25 files, `ucc-1-304.txt` near empty, two Wikimedia 404 pages kept, `grupo-mexicano` never fetched) | The extractor is not in this repository: `~/work/enproof-corpus/fetch.py` calls `to_text` from `~/work/causality-heuristics/fetch_more.py` (neither is under git), and `utils/enproof` (named in `TRACKS.md`) has 0 tracked files at `41fb6262f`; it exists only untracked in the maintainer's checkout. Cause, by reading `to_text`: it drops every line under 25 characters, under 5 words and not ending in `.;:,` (a navigation-label filter), which also drops a justice's name on its own line and leaves `, J., delivered the opinion of the Court, in which`. Not reproduced: the original HTML is not retained | not changed: the fix is in code outside the repository and needs a re-fetch (network) | blocked |
| B05 | Curation G-05: the Hohenwald run failed | `rdf/hohenwald-charter.run.json`: guest module `corenlp` failed verification against `MANIFEST.tsv`, 7 jars missing. The manifest and the resolve task are `utils/subvm/{corenlp/MANIFEST.tsv,build.gradle.kts}` (task "Resolve every guest module into <module>/lib") | environment: the jars were never staged in that checkout. `utils/subvm` is gaps-serve's; commented on its task | blocked |
| B06 | Curation G-12: 24 queued operators with no disposition | journal seq 57 `review-queued` lists them (`cue-contested`); the journal has no per-operator decision kind and the harness takes no reviewer input (UC6 admits one operator found by marker) | a disposition is a reviewer's act (I04: review names its object and scope); recording one needs a reviewer surface the demonstrator does not have, and a method with no caller would be dead code. The measure 0 of 24 to 24 of 24 cannot close from code | blocked |
| B07 | `TrikeShedOperator.stop()` (serve, `k8s`) calls `resourceNode.stop()` before `super.stop()` | with N02 the base stop now ends the collector; until the node is stopped an event can still reach `sendSignal` on a stopped node | commented on `t_e8fa620a` | blocked (not my path) |
| B08 | `btrfsStorageCheck` (core, `build.gradle.kts`) | 13 `includeTestsMatching` patterns, 2 match a test file at `41fb6262f`; the other 11 name suites removed in `75eda0bad` | commented on `t_f4cb1c62` | blocked (not my path) |

## Invariant map (I01..I15 of `docs/lcnc/airgap-demonstrator/00-charter.md`)

| | Python lane (`utils/lcnc-demo/tests/test_lcnc.py`) | Kotlin |
|---|---|---|
| I01 original bytes immutable | `CasTests.test_roundtrip_and_identity`, `test_tamper_detected` | `DocumentCuratorPipelineTest.aSourceThatIsNotInTheCasIsRefusedBeforeAnythingIsMinted`; `DocumentSpansTest` (existing) |
| I02 identity is not authority | `QuotationTests.test_offsets_and_u16` (`authentication`) | `DocumentQuotationCheckTest.theSourceQuotationNamesWhatItDoesNotEstablish` |
| I03 explicit context | `GraphTests.test_bad_context_rejected`, `EvidenceStateTests` | `ConditionalEvaluatorFixtureTest`; `KgPropositionIdentityTest` (existing) |
| I04 review names object and scope | `ReviewTests.test_admit_requires_context` | `DocumentCuratorPipelineTest.aQuoteThatIsNotTheWholeSentenceIsQuotedButNotAdmitted`; `CurationReviewedReadTest` (existing) |
| I05 absence, opposition, contradiction differ | `EvidenceStateTests.test_four_states`, `test_missing_is_not_negative` | `ConditionalEvaluatorFixtureTest` (new lane) |
| I06 retrieval adds no evidence | `ReviewTests` (activations) | `ProductionDoctrineTest` (4), `DocumentCuratorPipelineTest.aRepeatedProposalAddsNothing`; `ExactRoleRecallTest`, `PropositionAttentionTest` (existing) |
| I07 proof names its fragment; a timeout is not unknown | `WorkerProtocolTests` (refusals) | `aModelReplyThatIsNotAProposalIsRetainedAsARefusalAndMintsNothing`; no timeout-versus-unknown test |
| I08 durable or refused | `JournalTests.test_emit_read_replay` | `DocumentCuratorPipelineTest` (frame order, replay); `KgRetentionTest` (existing) |
| I09 presentation clocks | none | none (spacegraph is another track) |
| I10 outstanding work has an owner | none | `BaseOperatorSdkTest` (stop joins); the curator's `drain` is exercised by every pipeline test |
| I11 config change is a new identity | `GraphTests.test_rescaffold_new_identity` | `ProductionDoctrineTest.aSupersedingRuleSetIsANewVersion...` |
| I12 authority is not confidence | `ReviewTests.test_lifecycle_and_revocation` | `ProductionDoctrineTest` (admission receipt, declared policy, rule set needs receipts) |
| I13 revocation dependencies | `ReviewTests.test_cannot_activate_withdrawn` | none: no Kotlin type withdraws an admission or suspends a `RuleSetVersion` |
| I14 airgap is a deployment property | `EgressTests` (7) | none |
| I15 CPU and model cost separate | none (`mint_receipt(cost={})` is never asserted) | none |

## Second pass: gap classes the first pass missed

The first pass looked for untested or unreferenced code and read the seed gaps. Re-running on the new state found these classes,
none of which a coverage scan reports:

1. **Identity preimages that under-commit** (N03, N01, B03): a CID built from a hand-joined string that leaves a field out, joins
   free text with a separator it can contain, or keys on a count. Found by reading `ContentId.of(...encodeToByteArray())` sites
   (130 in the slice's main sources); `DerivationReceipt` and `ProgramNavigator` are length-delimited and fine; the rest were not read.
2. **A documented refusal that is an empty success** (N07): a `when` over a recognized format whose `else` returns an empty
   result. The grep for `else -> emptyList()` is too noisy to use as a detector; it needs a KDoc-versus-behavior read.
3. **Lifecycle methods with an empty body** (N02): one in the slice (`grep` of `fun stop|close|drain|shutdown` with `{}`), plus
   the lifecycle residue of N21.
4. **Two lanes with one contract and one fixture** (N06, N14): the contract held by Python alone until a Kotlin reader of the
   same fixture existed; the fixture, not a comment, is what keeps them from drifting.
5. **Packed integers without a bound** (N05): `EvidenceCoord` factory still packs unchecked values; `revise` is the only
   accumulation site, now bounded. Open: `EvidenceCoord(positive, negative)` itself accepts out-of-range input.
6. **Tooling that other tracks' builds can erase** (process, not code): the direct harness read another track's `build/` at 11:40
   and found it emptied; only a copied jar was stable. Any later pass should snapshot, not read, a neighbour's build output.
7. **Gaps whose code lives outside the repository** (B04): the extractor and `utils/enproof` are untracked or elsewhere, so a
   "code gap" row can be unfixable from a worktree even when the cause is read.

## Decisions taken without asking

- A declared-policy admission without a policy is refused (N04). A recognized-but-unbridgeable KG format is refused, unrecognized
  text is empty (N07). The stanza pin record is the whole file (N08).
- Old tests are restored only where the subject is in this slice, the package holds no test, and the test passes today (N13);
  nothing was edited to make one pass, and failing ones are listed, not removed or fixed (N17, N19).
- `ruleCid` stays as it is (B03); `BlackboardFeed` stays as ported (N20); the Jeva fallback path stays (N24).
