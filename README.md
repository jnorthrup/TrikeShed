
<img width="1536" height="2752" alt="image" src="https://github.com/user-attachments/assets/71d3a139-1f0b-40d4-8e4c-ad0e1252dd7f" />

 
# TrikeShed  

**Ontology integration:** TrikeShed's SUMO workflows use the upstream [Suggested Upper Merged Ontology](https://www.ontologyportal.org/) ([official repository](https://github.com/ontologyportal/sumo)). See [SUMO attribution and terms](NOTICE.md#sumo-ontology) for the pinned corpus and citation.

## tldr 
this is the backbone of the json scanner and the fast-enough single-threaded database within trappings.
```kotlin 
interface Join<A, B> {    val a: A;   val b: B;
    operator fun component1(): A = a//destructuring 1&2
    operator fun component2(): B = b
    val pair: Pair<A, B> get() = Pair(a, b); ...}

typealias Twin<T> = Join<T, T>
typealias Series<T> = Join<Int, (Int) -> T>
val <T> Series<T>.size: Int get() = a
/** index operator for Series*/
operator fun <T> Series<T>.get(i: Int): T = b(i)
[...] dozens of mix-ins and specializations

typealias JsElement = Join<Twin<Int>, Series<Int>> //(openIdx j closeIdx) j commaIdxs
typealias JsIndex = Join<Twin<Int>, Series<Char>> //(element j src)
typealias JsContext = Join<JsElement, Series<Char>> //(element j src)
typealias JsPathElement = Either<String, Int>
typealias JsPath = Series<JsPathElement>

typealias RowVec = Series2<Any, () -> RecordMeta>
/** Cursors are a columnar abstraction composed of Series of Joined value+meta pairs (RecordMeta) */
typealias Cursor = Series<RowVec>
 ```

---

## What's in it

The goal is lawyer-quality analysis of text: adaptively formed, CLIPS/Rete-level rules that mark trees of source fragments with meaning and analysis, with every conclusion traceable to the sentence it came from. Neural models (local BERT, LLM council seats) serve as System 1: they only propose. Kotlin Multiplatform on JDK 25 and GraalVM. The main parts:

- **Causal analytical text ingest:** drag a folder onto `/graal` and it becomes a project database. The curator extracts concepts and relations through CoreNLP, runs rule candidates through a Rete production-rule engine (agenda, salience and refraction, as in CLIPS) and NARS, and each rule firing links back to the quoted source sentences behind it.
- **Columnar core:** a lazy `Series`/`Cursor` algebra over zero-copy, memory-mapped I/O; one parser for JSON, YAML and CBOR (Confix); and an embedded content-addressed store with a write-ahead log and a copy-on-write B+tree.
- **No-code:** a visual node-graph editor (LCNC, `/panels`) whose programs run in the daemon. Nodes can be written in Kotlin, Java, Clojure, JavaScript, Groovy, Ruby or Python and stepped at node boundaries. In-process JavaScript, Python and Ruby also support stepping into guest source; whole-program runs leave immutable, content-addressed receipts. Live's receipt-backed root controls and remaining limitations are described below.
- **Agent isolation harness:** AI agents, including the Python/Hermes sleeve, run as revocable guest processes with bounded, deadline-limited host calls. `council.seat` nodes put the same evidence to several models as separate parties and keep each model's identity and refusals. Model output stays a proposal and never becomes a command; `--airgap` keeps models local.
- **Oroboros:** the daemon underneath absorbs worktree, git, agent-environment and runtime changes as content-addressed, peer-replicable history, and hot-swaps code while it runs.
- **Durable job nexus:** jobs and a Kanban board on a write-ahead log. Kill the daemon mid-flight and restart without losing work; the board is open to any MCP client (`POST /api/mcp`).
- **Userspace Btrfs:** common-Kotlin native image creation and file operations, file-backed volume growth/profile conversion, Zstd/LZ4 metadata storage, and a macFUSE adapter. See [commands, compatibility and current limits](docs/btrfs-userspace.md).
- **Tests:** the old suite was deleted when it was holding the project back. AI coding agents have rebuilt it from about 20 `@Test` cases in February 2026 to about 4,400 in October 2026.

---

## Run it in anger — please

The best thing you can do for this project is point it at your **real** mess and
tell us where it creaks. Not a polite demo folder — the 2GB Telegram export,
the directory with spaces and emoji in the names, the repo with 40k files.
That's the workload it's built for, and every place it stumbles is a bug we
want to hear about.

**Quickstart (one paste, one port):**

```bash
# brings the latest GraalVM (JDK 25) if you don't have one, then starts the daemon.
# after this paste Gradle owns the versions: the wrapper pulls the current Gradle
# release and the build resolves the Kotlin toolchain and libraries itself.
if ! (java -version 2>&1 | grep -q GraalVM && java -version 2>&1 | grep -q '"25\.'); then
  case "$(uname -sm)" in
    Darwin\ arm64)  plat=macos-aarch64 ;;
    Darwin\ *)      plat=macos-x64 ;;
    Linux\ aarch64) plat=linux-aarch64 ;;
    Linux\ *)       plat=linux-x64 ;;
  esac
  jdk="$HOME/.trikeshed/graalvm-jdk-25"
  mkdir -p "$jdk"
  curl -fL "https://download.oracle.com/graalvm/25/latest/graalvm-jdk-25_${plat}_bin.tar.gz" |
    tar -xz -C "$jdk" --strip-components=1
  export JAVA_HOME="$jdk"
  export PATH="$JAVA_HOME/bin:$PATH"
fi
[ -d TrikeShed ] || git clone --recurse-submodules https://github.com/jnorthrup/TrikeShed.git
cd TrikeShed
./gradlew runOroborosDaemon  # stages jvmJar + build/staging/lib and launches the daemon, as utils/oroboros does
```

Hermes source lives in the `utils/hermes-trikeshed-graalpy` submodule, pinned to
the GraalPy port of upstream Hermes `v0.22.0`. For an existing checkout, install
the missing source with:

```bash
git submodule update --init --recursive utils/hermes-trikeshed-graalpy
```

The source pin is recorded in `utils/graalpy-sleeve/hermes.lock.json`. The daemon and
port CLIs use this checkout by default. GraalPy and its Python dependencies still
require the [port runtime setup](utils/hermes-trikeshed-graalpy/graalpy/README.md).

Then open **http://localhost:8888** and poke it where it counts:

| Surface | What to try in anger |
|---|---|
| `/graal` | **Drag a real folder onto the terrain.** It becomes its own project database — cloned into the forge home (APFS/btrfs reflink, so it costs nothing), every file a CAS-backed attachment, a new territory on the map. Wheel-dive to any single byte of it. |
| `POST /api/lcnc/run` | Run a stored LCNC program in the daemon — `{"program":"preset-scope"}` executes a concentric scope call (bind → run → gather) and returns its `scope.out` values. `GET /api/lcnc/contracts` is the palette. |
| `/` | The board. Make cards, move them, kill the daemon mid-flight, restart it, and check that nothing you did was lost. (That's a promise we test; hold us to it.) |

**Network.** The board (`:8888`) and the pg wire (`:5433`) listen on `127.0.0.1` only: the daemon runs programs and
starts terminals, and `psql` needs no password. From another machine, `ssh` to the host (`utils/oroboros-launch --ssh HOST`
runs the launcher there and attaches on its loopback), or start the daemon with `OROBOROS_BIND=0.0.0.0` (every interface) or one
local address; it prints the address it bound at boot. A page of another site cannot post to the board: a request that changes
state and carries an `Origin` other than `localhost`, `127.0.0.1` or `[::1]` (any port) is refused with 403, and
`TRIKESHED_ALLOWED_ORIGINS` (comma-separated `http://host:port`) lists the others. Clients that send no `Origin` (curl, SDKs) are not asked.
A GET names its `Origin` only when the page asks in CORS mode, so the two GETs that write (`/api/beliefs/render`, `/api/graal/strength`) are also
refused when the browser says the request comes from another site (`Sec-Fetch-Site: cross-site` or `same-site`) and names no `Origin`; a browser
that sends no `Sec-Fetch-Site` is not asked.
A reply names the page that may read it (`Access-Control-Allow-Origin: <that origin>`, with `Vary: Origin`) when that origin passes the same rule,
and names none otherwise; a browser's preflight (`OPTIONS` with `Access-Control-Request-Method`) is answered the same way, so a panel on another local
port can post `application/json`. A daemon bound to the loopback also answers only a request whose `Host` is `localhost` or an IP address (or the host
of a listed origin), which keeps a DNS-rebinding page out.

**When it breaks — and somewhere it will — that's the good part:**

- 🐛 [It broke](https://github.com/jnorthrup/TrikeShed/issues/new?labels=quickstart-feedback,bug&title=%5Bquickstart%5D%20&body=**What%20I%20did:**%0A%0A**What%20happened:**%0A%0A**What%20I%20expected:**%0A%0A**Log%20tail%20(logs/oroboros-daemon.log):**%0A%60%60%60%0A%0A%60%60%60) — stack traces, log tails, and "it just sat there" reports are all equally welcome.
- 🧗 [It fought me](https://github.com/jnorthrup/TrikeShed/issues/new?labels=quickstart-feedback,friction&title=%5Bfriction%5D%20&body=**Where%20I%20got%20stuck:**%0A%0A**What%20I%20tried:**%0A%0A**What%20would%20have%20helped:**) — confusing moments count as defects here. If you had to read source to proceed, that's an issue.
- 💡 [It should also…](https://github.com/jnorthrup/TrikeShed/issues/new?labels=quickstart-feedback,idea&title=%5Bidea%5D%20&body=**The%20workload%20I%20care%20about:**%0A%0A**What%27s%20missing:**) — tell us about the workload you *wanted* to throw at it.

No issue is too small and none needs polish — two angry sentences and a log
line beat a week of silence. The Gradle daemon task forwards its output to
the terminal; the last thirty lines plus what you
dragged, clicked, or expected is a perfect report.

## Panels: assembly guides and network hosts

Open **Palette → Start with a use case** for a board, debate, grounded legal
review, nested rings, or model-driven construction. Each entry explains its
prerequisites, expected result and first edit. Opening a construction does not
run it. The node's robot button opens a keyboard- and touch-accessible guide:
ports, local connection diagnostics, bounded content previews, and nearby
compatible connections. Hover or focus a choice to trace its ports; selecting
it rechecks the current graph and adds that cable through ordinary undo/history.
Effect nodes remain explicit choices. Wiring never dispatches their effects.

**Provider keys & models**, also available from an agent's guide, drills into
the current KeyMux endpoint names and key-presence flags and ModelMux's exact
endpoint/model pairs. Select a chat or council seat, including a nested legal-panel seat,
and add routes in failover order. Apply changes only that seat's `models`
parameter. The runtime interprets these routes as an allowlist; key values
remain in KeyMux. Discovery does not request a model completion.

### Breadcrumb comparison and recall

`/modelmux` contains the ACE comparison reel; the **ACE** control on `/graal`
opens its desktop widget against the same live blackboard. A run freezes selected
Kotlin source files and compares a main-model full-source summary, main-model
hierarchical summaries, and local hierarchical summaries. Events link to faceted
Cursor sheets with source and child identities. The automatic comparison is a
blinded model judgment; human votes remain separate. Failed or truncated outputs
are visible and do not become summary parents.

Run history retains exact captured source, request, response, summary, assessment
and correction payloads in CAS before publishing their manifests. The inspector
can reopen a run after daemon restart and verify its payload hashes. Interrupted
runs remain interrupted; recovery does not repeat provider calls. A retention pin
selects a minimum byte fraction, up to 100%, within a half-open time window at a
fixed capture watermark. This guarantee covers the manifest's captured payloads,
not uncaptured conversations or HTTP-error bodies; selecting or rejecting a
summary never deletes the underlying evidence.

Reviews distinguish accuracy from selection and experiment rejection. A selected
summary or correction can explicitly inform the next run. Human accuracy grades
affect automatic main-model selection only for the same task, harness and known
model revision, after credential and observed quota filtering. Unknown revisions
remain inspectable but ungraded for routing. Explicit model selection still wins.
`GET /api/mux/reel` returns history and selection candidates; `/review`, `/retain`
and `/payload` beneath that route expose the same operations used by the UI.

Board claims similarly retain admission prompts, source snapshots, results and
grade receipts through CAS/WAL. The daemon restores them on boot. Claim admission
uses authored priority and lane order and rechecks current allocation before work
starts. The existing daemon observer owns claim/reaper cadence with the GUI closed;
the separate browser Live timer still belongs to its page.

The common Kotlin executive follows
[`onegood1/CELLULAR_KERNEL.md`](../onegood1/onegood1/CELLULAR_KERNEL.md):
parents retain removable lifecycle handles; bounded userspace channels dispatch
and collect work under owning supervisors; drain joins admitted work. Graal
pointcuts evaluate admission and publish actual dispatch/completion observations.
Child seats cannot admit model or interpreter capabilities. Trusted Kotlin
closures are not an untrusted-code sandbox.

Breadcrumbs retain full CAS identities, line-spine fingerprints, typed Confix
heritage and nested child references. Four-hex-digit references are short aliases;
collisions require the full CID. Models receive `search` and `recall` tools;
recall reports selected source ranges and omissions within a context heuristic.
`GET /v1/breadcrumbs?context=ID&view=index` exposes the same index to the inspector.
CAS blobs are shared across sessions; legacy checkpoint records still also retain
their content strings.

The local comparison endpoint is `http://127.0.0.1:18080/v1`, model
`breadcrumb-local`, with a 2048-token runtime context. The initial CPU model is
[Qwen3.5-2B Polaris INSTRUCT Q4_K_S](https://huggingface.co/mradermacher/Qwen3.5-2B-Polaris-HighIQ-INSTRUCT-GGUF),
attributed by its quantizer to DavidAU. Its 1,207,730,784-byte GGUF fits the
1.5 GB file limit; observed memory is workload-dependent. Source-summary trials
exposed omissions and invented behavior, so the comparison must retain originals
and report those quality failures.

The reel reserves 512 output tokens for local summaries, 2048 for main-model
summaries and 4096 for the assessment. Reasoning may consume that allowance;
truncated responses cannot become summary parents. Each run records these limits,
its harness version and actual provider usage. Request timeouts fail their lane;
owner cancellation still waits for admitted effects to drain.
For NVIDIA's Nemotron 3 Ultra endpoint, harness v3 explicitly disables optional
thinking in both summary and assessment requests: observed reasoning exhausted
the bounded output allowance before producing a complete parent summary. The
setting is retained in the run and request payloads; other endpoints retain their
provider defaults. A human preference requires an available completed output.

### Comprehension strata — proposed integration

Reuse the existing curator and evidence machinery in this order:

| Work | Owner | Escalation |
| --- | --- | --- |
| Exact identities, ranges, names and lexical lookup | CAS, Confix and Cursor views | Missing or ambiguous candidates |
| Entities, syntax, negation and relation candidates | CoreNLP/NER with source offsets and annotation revision | Unresolved bindings or sense |
| Domain sense and retrieval candidates | BERT variants with matched tokenizer and task calibration | Abstention or conflicting evidence |
| Explicit rule matches | RETE | Unmatched conditions |
| Support, revision and contradiction | NARS/Constellation with independent-source provenance | Unresolved questions |
| Titles and synthesis | Tiny summarizer, then main model as needed | Human comparison and correction |

Use CoreNLP for prose and comments. Kotlin syntax and executable invariants need
the language parser and recorded execution evidence; NER cannot validate a
condition such as `isNotBlank()` or establish that a cleanup path ran.

Adapt [Evoke's methodology](../Evoke/docs/architecture-and-design.md) over the
existing CAS/ISAM ownership: publish lexical postings immediately, enrich changed
content asynchronously, and publish immutable segments only after their closure
is durable. Keep document visibility separate from encoder completeness. Use
[reciprocal-rank fusion](../Evoke/docs/hybrid-fusion-engine.md) for independent
ranked sources, retaining their individual ranks and provenance. Evoke's current
PostgreSQL access method is not a drop-in dependency for this design.

Keep one immutable source and Confix index, with Cursors as range/projection views;
store per-model visibility and summaries separately. A summary or embedding is
a derived view and cannot supply independent evidence for its own source.
The next recall-size improvement is to coalesce adjacent source ranges and intern
their repeated CID/provenance fields once per source. The current line-oriented
JSON includes that metadata in its context budget, so it can spend much more on
coordinates than on original text. Preserve exact UTF-16 offsets and explicit
omissions when changing that wire representation.
For compact handles, a 16-bit slot allocated within an immutable context
generation would avoid truncated-hash collisions while the full CID remains the
identity. This is a proposed alternative to the current four-hex-digit hash
buckets. Keep ancestry depth separate from expansion size; an iterative lineage
walk with a continuation cursor could page deep recall without dropping ancestry.
[LegalBERT](https://huggingface.co/nlpaueb/legal-bert-small-uncased) is a candidate
domain encoder, not an installed NER head or a calibrated retrieval model here.
The shared stage policy, domain-task calibration and Evoke-style posting
publication remain proposed work.

The **Camel** popup on `/graal` maps Lucene segments and DocValues, Elasticsearch
refresh, and Solr update/commit stages onto Confix facets, Couch revisions and
ISAM projections. It links recorded pointcuts to their route documents and
Cursor sheets. Existing Camel `direct:` processors call local services with CID
envelopes; a search adapter would retain its writer/reader handles under the
owning lifecycle. No Lucene, Elasticsearch or Solr adapter is installed.

**Concentric work network** joins signed IPNS discovery over the existing
Kademlia DHT to the existing stored-program workgroup host:

1. In **Local registrations & subnet declaration**, assign the construction's
   subnet and store it with the existing toolbar action.
2. **Publish stored constructions** announces an HTTPS origin (HTTP is accepted
   for loopback) and the actual registered program names, content IDs and subnets.
3. **Resolve signed host** verifies its IPNS record through the DHT. Select an
   exact construction version, enter its requested subnet and JSON inputs, and
   explicitly run it.
4. Invocation resolves the host again, checks the host/program content IDs and
   subnet, then uses the common HTX transport and the remote workgroup admission
   path. The response retains the remote durable receipt. Changed identities are
   refusals; interrupted requests are not retried automatically.

The network directory has its own `lcnc-ipns.journal` identity, separate from
the daemon's existing site IPNS publication. `TRIKESHED_IPNS_BOOTSTRAP` selects
the bootstrap multiaddresses; the status view reports readiness and peer count.
DHT records contain the host directory, not prompts, invocation inputs or keys.
The browser calls `/api/lcnc/network/status`, `/publish`, `/resolve` and `/run`;
bounded IPNS admission, userspace I/O and workgroup ownership remain responsible
for completion and drain.

## Panels: retained party simulations

Medical and legal tuple-review results offer **Load retained simulation for
this receipt (no execution)**. The construction pins the curation receipt,
loads its canonical Stanford rule candidates through `document.sheet`, and
feeds the selected page to the existing Rete evaluator. Explicitly wired JSON
assumptions are carried over; otherwise the list starts empty. The assumptions
literal offers editable `subject` and `obj` (party identity) rows, including add
and remove controls. Editing does not execute; press Run explicitly. **JSON**
retains access to other fields and non-text values. Malformed values and numbers
outside the browser's safe range remain in the raw editor, not silently replaced
with an empty list. This is the existing `json.value` source with an optional
`columns` presentation parameter, not another evaluator. Saved constructions
without that parameter keep their raw editor. Save the construction to reopen the same
evidence without relying on transient canvas outputs or calling NLP/a model
again.

In the concentric evidence sheet, navigate to **Rule candidates**, choose index
groups or another row page, then **Load simulation from this rules page** (or
the AI deliberation action). This pins the visible page's receipt, offset,
page size and index selections, not the original node output. New assumptions
start empty for explicit editing. A changed sheet or canvas refuses an in-flight
load; neither browsing nor loading runs curation, inference or a model.

This is page-scoped: inspect `sourceOrdinals`, `selectedRows`, `rowCount`,
`pageSize` and `next`, and choose offset, limit or indexed groups explicitly.
An empty assumption list produces no firings. Positive and negative support
keep their rule/source identities and remain dependent hypothetical evidence,
not observations, votes, approval, or clinical/legal conclusions. The run
receipt records the consumed curation CID. No live rule admission or actuation
is wired by this construction.

The `nars.reteFire` result has a read-only simulation view: inspect assumptions,
filter firings by party/object, and page through 16 firings at a time. Positive
and negative milli-evidence remain separate, with dependence and floor status.
Expand a firing's source to see rule/source/firing IDs and every matching
retained quotation candidate, including its sentence and offsets. Missing
provenance is explicit; no quotation is inferred. Raw copy/drag values remain
available. Filtering or opening evidence does not execute the construction.

The rules-page and curation-result actions also offer **Load language-authored
document route (no execution)**. Select Kotlin common, Java, Clojure, JavaScript,
Groovy, Ruby or Python; availability is checked before replacing the canvas.
The language facet offers the same construction with a blank receipt. Review
the page, assumptions and OWN-trust source before Run. A scope packages the
receipt CID, returned page `selection` and original Rete `evaluation`; the
language authors a Confix Camel route while Camel carries that payload unchanged.
The default route sets the `CurationReceipt` header and chooses a local review
log, or a separate empty-firings log. Empty firings are not proof of absence;
neither route means approval. Source quotations are included in the local log,
so use synthetic records. No parser/model request, live admission, board task or
external endpoint is wired. `document.sheet.selection` contains the same page
identity, offset, size, source ordinals, axes and group selections shown in the
sheet, without duplicating its cells or index groups. Save the construction to
retain its authored source and page parameters; normal run receipts retain the
executed evidence, route and invocation ledger.

Collapsing a scope hides its interior while keeping its public ports and cables
visible. Named ports come from its immediate `scope.in` / `scope.out` children;
editing their name or kind updates the ring without silently renaming cables.
Nested formals remain local to their own ring. Expand to inspect the child nodes;
Enter or Space also toggles the focused collapse control. Folding changes
presentation only, not execution. A `scope.in` default is absent until **Use
default** is checked; checking it with an empty field explicitly supplies empty
text. Unchecking it removes that default. Loading or adding a formal does not
silently make a required binding optional.
The Evidence facet identifies interpreter-owned scope operations separately
from registry runners. A binding identifies dispatch ownership, not proof that
inputs, services or a named scope body are ready.

The result also offers **Load AI deliberation for this receipt (no execution)**.
It preserves the returned rules-page selection and explicitly wired assumptions,
then exposes the evidence and simulation prompt templates on the canvas. Three
existing `council.seat` nodes receive that same prompt as separate simulated
party-a, party-b and reviewer perspectives. Inspect their system charges, model
selection and token limits before Run. Use synthetic records: Run sends the
selected quotations and hypotheses to the configured model provider.

Turn records retain actual model identities and refusals; the normal run receipt
retains the consumed curation CID and node outputs. Agreement is not independent
evidence. Responses remain proposals, never rule admission, a council ruling,
task creation, clinical/legal conclusions or external actuation. Retained
simulation and document-quality task review remain separate constructions that
make no new model request.

The separate full-Council `council.record` sink retains missing or mismatched
turn CIDs as a mistrial, including the supplied evidence and mismatch count.
Mistrials never emit a `(ruling …)` fact for later evidence queries. Invalid
document CIDs are rejected before any durable write. A partial seat refusal
remains visible without automatically voiding an otherwise intact ruling.
Full Council and tribunal `legal.ingest` delegate to the same `document.curate`
owner as DocumentSurface. Their outputs expose the retained curation receipt,
sheet links, proposals, refusals and parser rule candidates; the brief includes
the entire source rather than an 8,000-character prefix. Curation model and token
budget belong to that shared owner, not the old `legal.ingest.maxTokens` setting.
An unavailable owner or unvalidated NLP reading refuses ingestion. Eyecite remains
an optional literal-citation aid, not verification of authority. New ingestion
does not turn substring matches into KIF holdings, party roles or legal truth;
`elements` now carries canonical proposals/refusals rather than those legacy
classifications. Historical KIF and prior rulings remain available to evidence
queries. This does not establish transactional full-Council sink durability.

Document curation startup requires the daemon's belief bag (always on), a
configured ModelMux chat model and the installed CoreNLP guest module. Opening the
document curator does not submit a document; curation remains an explicit
Run/Curate action. If the model is absent, `/api/documents` reports the
prerequisite, document
runners remain unbound, and curation/receipt requests return 503 without retaining
submitted source. An unavailable record store is not reported as an empty one.
Missing CoreNLP is also reported by the readiness surface without hiding retained
records from an opened curator.

The Curate page shows each saved attempt's recorded NLP, model, grounding and
axiomatics outcomes and stage receipt CIDs, plus the retained model-call receipt.
A completed LCNC run or HTTP 200 does not override a failed stage. Missing
historical receipts remain unavailable, not successful; reopening an attempt
does not retry its model call. These outcomes do not verify the source's claims.

`DocumentCurationWireTest` normally uses a deterministic model transport with
the installed CoreNLP guest. To exercise that same contract against an existing
Hermes profile, explicitly set `TRIKESHED_CURATION_PROFILE` to its directory and
`TRIKESHED_CURATION_BASE` / `TRIKESHED_CURATION_MODEL` to the expected configured
endpoint and model, then run
`./gradlew :jvmTest --tests 'borg.trikeshed.forge.server.DocumentCurationWireTest'`.
This sends one synthetic Acme/Beta passage through the production curator,
HTX and ModelMux, in temporary storage; it does not restart the daemon.
A mismatched destination or unresolved
credential fails before dispatch, with no provider fallback. Success requires
the exact uncached model receipt, retained source/CoreNLP provenance, rule
candidates, and read-back without another model call or write. Explicit live
runs are never served from Gradle's test cache or up-to-date results. It is not
evidence of medical/legal accuracy or of enabling curation in an already-running daemon.

For a local browser check of a retained model failure, run
`TRIKESHED_CURATION_UI=1 ./gradlew :jvmTest --tests 'borg.trikeshed.forge.server.DocumentCurationWireTest.failedModelStageRemainsVisibleThroughTheCanonicalRecordAndReadback' --rerun`.
The test prints a loopback document URL, serves the production Kotlin/JS page
and document routes over temporary storage, and waits up to three minutes for
`/_test/finish`. Its model transport returns a synthetic 503; no live provider
or running daemon is used. `/_test/observations` reports model calls and any
additional retention writes during inspection.

Council recording distinguishes `PREPARED`, `RECORDED` and `PUBLISHED` in its
Couch journal. CAS identities and retained bytes are checked; Couch conflicts
and rejected acknowledgements propagate. KIF publication follows the lifecycle
commit, and case read-back prefers the journal over a partially updated
blackboard index. An incomplete publication reads as `recording`; a retry uses
the retained lifecycle receipt. Published replays are read-only. Recorders
sharing the same services serialize admission, and different evidence cannot
overwrite an existing case ID. Legacy records remain readable but require a
distinct case ID or explicit migration before recording again.
A structured verdict still requesting clarification is not a completed ruling:
`council.record` refuses it before persistence unless the verdict explicitly
declares mistrial. Reaching the authored clarification bound does not turn an
unresolved request into a decision. An explicit mistrial suppresses further
clarification seats and cannot be replaced by their later ruling; the original
verdict fields remain retained. Execution failure is recorded in the run receipt
and invocation evidence, without publishing a council ruling or inferring mistrial.
The job nexus retains, verifies and syncs snapshot bytes before exposing an
accepted receipt, and rebuilds command receipts when opening a supplied log.
Active jobs can compare and replace a retained `stateCid` through `JobCommand.State`,
checking the revision and prior head. Acknowledgement requires fresh snapshot and
state reads after sync. Missing or corrupt accepted state fails reopening;
rejected commands' unused targets add no recovery dependency. Raw revisions are
parsed exactly, and State WAL must match its typed canonical bytes. Existing
headless CIDs and repository v1 reads remain compatible; v2 retains the full
snapshot. This supplies durable heads for the tribunal FSM.
Council's daemon wiring borrows the shared CAS and stores each case's ordered
command references in a revision-pinned Couch job log. Modules share one root-owned
case registry: callbacks pin their case until returning, and root shutdown stops
admission, drains its nexuses and joins their children. Command acknowledgements
carry the original request key, so a delayed same-job event cannot settle another
request. Reopening that log restores
the lifecycle and original terminal receipt; a retry after lifecycle commit but
before its journal acknowledgement does not advance the case again. Ruling
identity includes the transcript as well as the verdict; mistrial identity
includes the complete reason rather than its platform string hash. Stale log
writers and missing or corrupt command bytes fail rather than overwrite history.
Controlled disk-store reopen tests cover those interruption and partial-start
boundaries. These are still separate stores, not one transaction or an OS-crash
or cross-process exactly-once guarantee. Restart durability depends on the
host's configured CAS/Couch backing; a volatile host remains volatile.
Fresh recording, recorded/published replay and phased case read-back validate the
named lifecycle snapshot: retained bytes must match its CID, decode as a job
snapshot, name the same case, have a committed revision and carry the expected
terminal state. Invalid receipts fail before ruling publication; replay does not
repair missing or corrupt receipts. Published replay also verifies the evidence
blobs without writing them again.

In **Evidence → Recorded node outputs**, a successful seat response offers
**Load review task … (no execution)**. This separate construction pins the exact
run receipt and seat node. Write a review question, then Run to create an ordinary
local TODO card. Blank questions, refused/omitted responses, missing or mismatched
source content, and receipts not matching the board's persisted run command are
rejected. Repeating the same run/node/question returns the same card without
overwriting later card state; a different question creates a distinct card.

The card retains the frozen program, original model response, curation receipt
and operator question as content-addressed data. Neither model text nor the
question becomes `AGENT`, `MODELS` or other job directives. Creation does not
claim the card, run NLP/a model, admit rules or perform an external action.
The question records operator intent, not authenticated identity or medical/legal
approval. Ordinary board gestures govern subsequent work.

In Kanban, expand **Review document task (read-only)** on the created card to
reopen its question, model response and source identities without replaying the
construction. Links retain the original run, frozen program and curation receipt.
Inspection validates the retained content hashes, reports whether the source
version is still current, and never offers source correction for a model proposal.

## Panels: dense Couch compression

The **Confix & facets** source view indexes explicit, bounded Couch revision
batches into a separate ISAM projection. Its optional **Zstd dictionary CID**
selects a compression dictionary for that batch only; blank uses the portable
dictionary-free codec. This is distinct from dictionary-coded column values.
The commonMain codec supports raw-content and trained Zstd dictionaries on every
target. The JVM daemon may supply its native accelerator through the same leaf
codec interface. CAS resolves each file's recorded dictionary CID; missing or
corrupt dictionaries fail closed. An owner can explicitly disable dictionary
support by supplying a null dictionary factory; there is no silent fallback.

For embedded callers, `ConfixIsamCursorBridge.couch(name)` binds the dense
destination to the existing Couch protocol: writes publish dense geometry and
exact canonical CBOR before becoming visible, and reopen recovers revisions,
tombstones and destination-local replication checkpoints. The storage owner
must remain open; close it to release its writer lease. After binding, mutate
through the returned Couch, not the raw revision API. Heads and query indexes
are still memory projections. This adapter does **not** migrate an existing
database. `importFrames` copies revision
history explicitly; a separate destination does not inherit the source's
peer-local checkpoints.

The daemon can use this as its primary store with
`TRIKESHED_COUCH_FORMAT=confix-isam` on a new, durable forge home. The default
`commit` retains the existing representation. Selection refuses a home with a
Couch root in the other format; it never creates an apparently empty replacement
for an existing database. Both modes hold a shared format-selection lease.
Dense mode connects the same primary Couch to its attachments, document consumers,
Council logs and workspace inspection. Separately mounted project databases keep
their existing storage lifecycle. Panels reports **Primary dense storage** and omits the
Couch import button; explicit file-tree metadata indexing remains available.
The inspection lane drains before the primary owner releases its writer lease.
Existing homes require an explicit conversion procedure, not a format toggle.

For offline, same-database conversion, the commonMain API is
`CouchStorage.convert(cas, files, source, destination, operations)`. It takes an
existing commit-format database and a **new** destination, using the same durable
CAS. It holds the source's format and writer leases until a fresh destination
owner has recovered and verified every revision, canonical body, tombstone,
sequence and `_local` checkpoint. Local put/delete history is replayed, so local
revision numbering continues even when the most recently written checkpoint was
deleted. This differs from `importFrames`: it is not a new peer's replication
import. The returned receipt identifies the unchanged source HEAD and initial
dense destination HEAD, with revision and current-local-document counts.

Conversion publishes `destination/conversion.cbor` as pending before writing
dense artifacts; only successful fresh-owner verification marks it complete,
while that owner still holds the destination writer lease.
`CouchStorage.open` refuses pending or malformed receipts and a completed
destination whose dense HEAD is absent. Failure retains the destination for
inspection, releases leases, and does not overwrite it on retry. No automatic
rollback, source-root replacement or live daemon switch occurs. Retain the shared
CAS and any selected dictionary blobs. This API does **not** copy a forge home,
move attachments, convert separately mounted databases, or implement daemon
cutover; choosing and activating the verified destination is a separate explicit
operation. Do not run the source and converted copy as independent peers with
inherited checkpoints.

The POSIX file SPI supplies durable publication for this same commonMain storage
path: same-directory temporary files, complete writes, file fsync, atomic rename,
and parent-directory fsync. Newly created CAS directories are synced as well.
Writer leases use nonblocking open-file-description record locks, compatible
with traditional record locks without an unrelated descriptor close releasing
the lease. A platform that cannot acquire these locks fails closed.
macOS arm64 verification covers atomic replacement, failed publication, competing
and aliased leases, record-lock conflicts, and commit-to-dense conversion followed
by fresh-owner recovery and further writes with the source HEAD unchanged.
Native checks also cover raw-content and trained Zstd dictionaries through the
commonMain codec, including trained-dictionary conversion, fresh-owner recovery,
and refusal when the dictionary CAS blob is missing. This is not a power-loss
test or Linux runtime verification.

Publish trained Zstd or raw-content dictionary bytes through the existing Couch
CAS route (`POST /trikeshed/_cas`, raw binary body), then paste its returned
`sha256:…` CID into the source view. The equivalent workspace request is
`PUT /api/lcnc/workspace` with
`{"action":"index-couch","limit":32,"dictionaryCid":"sha256:…"}`.
The import receipt reports the selected dictionary; each leaf file records its
own CID. Reopening resolves historical dictionaries from the same CAS, even
when a later batch uses another dictionary or none. The receipt's `through`
sequence covers only the durable indexed prefix, not the unindexed source tail;
it is null for an empty projection. Retain dictionary CAS blobs for
the lifetime of the projection. Indexing neither rewrites old revisions nor
changes Couch bodies, replication checkpoints, or runs a panel graph.

For an indexed `vm-worlds/…` publication, **Index published file tree** follows
that exact revision's canonical manifest CID into the same owned projection
lane. This writes separate dense metadata (paths, extent CIDs and lengths),
using the selected optional Zstd dictionary; shared roots are indexed once.
**Inspect indexed file tree** exposes its Confix paths and cursor facets after
reopen. **Inspect publication document** returns to the Couch pointer document.
The corresponding requests are `PUT /api/lcnc/workspace` with
`{"action":"index-file-tree","source":{"kind":"couch","id":"vm-worlds/…","rev":"…"}}`
and `POST` with the same source plus `"facet":"file-tree"` inside `source`.
Indexing is explicit and capped at 1 MiB of manifest bytes. It neither opens
file payloads nor validates their availability, restores a guest, changes the
live mount, or implements canonical Btrfs disk compression. Missing or corrupt
metadata is refused, not silently replaced by the current guest world.

## Panels: language-authored Camel routes

Panel loads require every node contract, including nested ring children, before
replacing the canvas. Missing contracts, duplicate identities, malformed graph
arrays, or dangling wire endpoints refuse the load without dropping nodes or
cables, changing history, or overwriting the saved scratch. The persistent
refusal offers **Retry contracts**; then retry the load. Failed startup
hydration pauses restore/seeding and automatic execution. Kind-unsafe cables
remain editable (red/dashed); the daemon still owns semantic type validation.

In `/panels`, open the language facet and choose **Author Camel route in …**.
The construction loads for review; it does not execute until Run. Kotlin,
Java, Clojure, JavaScript, Groovy, Ruby and Python use the existing typed
language lane to return a Confix route definition. Wire that value to
`vm.camel`'s `route` input; the message goes to its separate `messages` input.
The older payload-transform construction remains available.

Source parameters on `vm.polyglot`, `vm.camel`, `vm.graalce` and `vm.eval`
offer **Edit source…** on the canvas and in the SpaceGraph inspector. The
focused editor keeps a draft until **Apply source**, which makes one undoable
change to the authored parameter. Cancel and unchanged Apply do not save.
Changed or replaced nodes refuse stale drafts without discarding the text;
page shutdown closes the editor. Editing does not execute code or change a
retained or paused run. Wired inputs still take precedence at execution.

Language availability comes from the registered `vm.polyglot` runner's service
bindings, using the same caller-over-mux-over-module-over-default precedence as
execution, not the global VM host. Missing runners or undeclared host bindings
remain unavailable. Discovery does not dispatch a node or create a guest; native
Java/Groovy Camel compiler discovery remains independent of the polyglot host.

This is data-defined Camel routing, **not native Camel DSL**. For example,
the route parameter accepts:

```json
{"from":"direct:review","steps":[
  {"setHeader":{"name":"ReviewParty","value":"reviewer"}},
  {"choice":{"when":[{"bodyEquals":"missing","steps":[{"setBody":"request-evidence"}]}],
             "otherwise":[{"setBody":"review-evidence"}]}},
  {"to":"mock:review"}
]}
```

The closed step set is `to`, `setBody`, `setHeader`, `choice` with literal
`bodyEquals` branches, and `stop`. Unknown steps and dynamic endpoint
indirection are refused. The module and reach gates inspect every branch
before a context starts. Execution owns and closes one Camel context; its
receipt retains the definition, reply and headers. OWN trust is required:
host Camel effects are not a sandbox. The example labels a reviewer, not an
approval or a clinical/legal decision.

Persistent `vm.camel.up` routes retain their declared `reach` alongside endpoints
and module in the runtime identity and blackboard lifecycle fact. Reusing an ID
requires the same declaration; a mismatch or missing/unknown stored reach
refuses without restarting, stopping or changing the existing route. An omitted
node parameter still defaults to `LOCAL`. Exact replay remains idempotent. Use
an explicit stop and new start to change the declaration.

The registered persistent-route controls use a host-owned `CamelRouteElement`
in `commonMain`: a bounded serial command lane and a separate backpressured
exchange-publication lane. Cancelling an invocation abandons its waiter, not
an admitted route start. Listing, explicit stop and `all=true` are scoped to
contexts acquired by that owner; matching an ID or declaration does not adopt
a DocumentFeed or another owner's route. Nested callbacks refuse commands or
drain against active ancestor owners, and publications refuse their active
ancestor publication lanes. Lifetime changes require the current owner's admitted
command; publications cannot borrow an ancestor's command authority.
Shutdown joins accepted commands,
attempts every owned consumer stop, then joins final publications before the
host closes its observation dependencies. Failed stops retain their cleanup
handles and publication lane for drain retry, with command admission closed.
The existing JVM Camel adapter still supplies the actual Camel contexts;
the common owner is lifecycle composition, not another route runtime.

For **native Java or Groovy Camel DSL**, use the corresponding **Native … Camel
DSL** action in the language facet, or the **Native … Camel review route** in
the Confix & facets construction gallery. Native availability checks the JDK
compiler and manifest-verified modules independently of the GraalJS function
adapter; loading never executes source. The same `vm.camel` node accepts
`authoring=native-dsl`, `language=java` or `groovy`, and a `source` containing a real `RouteBuilder.configure()`
body. `input` is the structured `messages` value; `id` is the invocation ID;
`entry` is the node's `from` parameter, which must name a declared `direct:`
consumer. `java.util.*`, Camel core, builder and model types are imported.
`source` and the Confix `route` input are mutually exclusive. Clearing native
source refuses execution; it never falls back to `from`/`to`. The preset uses
an actual Java processor or Groovy closure, header predicate, Simple expressions
and `toD`. Groovy compiles against a fresh invocation-owned runtime and class
cache, released after Camel shutdown. No shared Groovy metaclass state is intended.

Native source compiles in memory against the manifest-verified mounted jars,
not TrikeShed's implementation classpath. Static model endpoints are checked
before route startup; concrete dynamic URIs pass through the same reach and
module gate before Camel resolves their endpoints. `toD` component optimization
and eager component startup are disabled so that lookup remains observable.
Route error handlers cannot mask an admission refusal as node success.
The one-shot receipt records the source CID, actual routes, reply and headers;
return follows producer/context cleanup. Nothing enters the persistent registry.
Inputs and returned headers cross the common bounded Confix-value boundary;
opaque host objects are refused, never silently stringified as evidence.
Groovy decimal literals are `BigDecimal`; use an explicit `d` suffix for a
Confix floating-point header (for example `1.25d`). No implicit decimal coercion
or precision loss is applied at the boundary.

This is **OWN-trust host code**, not a sandbox: processors, preconstructed endpoints,
custom components and direct host I/O remain trusted code. Statement, call-count
and wall-clock limits are unsupported and refused when requested. Do not author
detached work and expect Camel shutdown to own it. Native DSL support currently
covers Java and Groovy; the seven-language Confix-authoring path remains separate.
The Groovy function adapter's cooperative loop checks do not apply to native DSL.

Typed guest values currently allow five nesting levels, so deeply nested
choices must enter through the route node's Confix parameter. Available
languages and their compiler/runtime limitations are reported in the facet;
the Kotlin source lane runs on JVM and does not prove cross-target portability.

**Run** admits the authored program once and retains its receipt. **Live** starts
with the same daemon run and arms root timer/SSE sources only after a completed
receipt. A root gesture submits one pulse against that receipt and the unchanged
authored definition. The commonMain runner selects its downstream work and reuses
the retained root frame; the browser does not walk the graph or supply cached
node outputs. Scope execution, authored order and failure behavior are the same
as Run, not an independent best-effort browser scheduler. Busy gestures are
refused without replay. A failed or unknown outcome stops sources; a changed
definition requires an explicit Run or Live. Loading and undo do not execute.
VM nodes retain trust/budget validation and refuse to reuse an existing VM ID
implicitly. The `js` expression adapter invokes the existing owned polyglot
function with typed input and releases its temporary guest; it has no browser DOM.
Single-node and whole-program dispatch use caller, then mux, then module service
bindings before runner defaults. Page gestures and DOM/media rendering remain
presentation boundaries. Media commands expire after their receipt transport;
media state is an observation from the element, not a headless runner's guess.
Nested control pulses still require an invocation-path implementation and are
refused. Forwarding through `merge`, `coalesce`, `pick`, `record.fold`, and
`list.groupBy` preserves executed data projections through service bindings.
Grouping keeps the executed buckets; list projections keep their original
occurrences during the walk. Bounded retention finalizes after actual execution,
so a later event read removes earlier aliases of that same binding. Earlier
execution snapshots and unavailable projections cannot seed new pulses.
Saved frames carry bounded occurrence-level root-binding origins through forwarding,
each/carry yields, and named rings. Pure selected work can retire a root binding
and remove its cached aliases before the next frame is saved; equal-valued ordinary
bindings survive. A dynamically skipped pure reader does not retire a binding.
Named-body admission and execution use the same receipt-pinned definitions.
Legacy or malformed frames cannot seed a pulse; Run again to create a current frame.
Selected effectful or opaque work that may newly read an unshadowed retained root
binding as an event is still refused before effects. Post-walk retention does not
change actual execution evidence or repair effects already performed.
Panels uses bounded page-action lanes and shares page-local picklist reads.
Close stops admission and awaits admitted actions and reads; late receipts
cannot remount outputs or reopen facets. A native stored-load check holds an
actual saved response across close and verifies unchanged graph, DOM and history;
its link view has autosave disabled. A real browser check holds node drag
and camera pan across close while an admitted read drains: further native
pointer movement leaves geometry fixed, and close cancels a pending camera
save before its deadline. A native one-second interval check observes two
pulses, then closes with a real completed pulse response held. It verifies the
cleared handle, awaited receipt and unchanged closed display/facets over bounded
quiet windows. Other producer paths under held queues remain unverified.
A native blackboard SSE check verifies an open vocabulary update rebuilds the
Panels palette. Close then joins a held contracts read without replacing the
closed palette or attaching new listeners; a later publication causes no reads
or reconnect during a bounded five-second observation.
Curator close joins an in-flight trail read and consumes its new execution data
before resolving. A real browser check verifies that subsequent polling stops
and native host resizing leaves the closed canvases' backing sizes fixed.

`kanban.update` edits an existing card's title and/or priority through the same
BoardIntake/CAS/WAL boundary. It requires `jobId`, `expectedRevision`, and a unique
`idempotencyKey`; omitted metadata stays unchanged. It preserves lifecycle,
attempt count, column, ordering, ownership, dependencies, and transition time.
Stale revisions, malformed values, and mixed metadata/lifecycle commands are
refused. LCNC execution-receipt cards remain managed by their execution owner.
The Kanban preset now authors a scalar parameter schema into `dom.board.fields?`
and binds `dom.events.source` to `events?`. Create/double-click emit create/edit
gestures; drag emits move. An authored expression maps those gestures into the
existing `job.batch` boundary. Submit still means create or resubmit (its lifecycle
determines the initial column); Update edits metadata, and Move remains a separate operation.
`job.batch.results` feeds `kanban.activeSheets.after?` before the board renders,
so commits and refusals both project current state in the same ordered pulse.
The form captures the opening item/revision, submits changed fields only, and
closes only for its matching committed verdict. No-op edits do not dispatch;
stale rejections stay open, unknown outcomes disable resubmission, and neither
path retries or reruns unrelated nodes. Scalar fields reuse `LcncParamSpec`
(`v`, `opts`, `ta`, `ph`, `optional`); dynamic options must be projected upstream.
Stored boards without an authored schema/event binding do not acquire a hidden
domain-specific form. Board forms use the page owner: close removes the modal and
its handlers while joining admitted requests. Late receipts cannot change the
detached form, and closed-page Create gestures cannot open another one. The
`TRIKESHED_PANELS_FORM_CLOSE_UI=1` browser check holds a real committed edit response
across close and verifies these boundaries without cancelling or repeating the
update. Move-result callbacks use the same close guard. A native
`TRIKESHED_PANELS_MOVE_CLOSE_UI=1` check holds an actual committed TODO→READY
response and verifies unchanged closed board/status DOM after joined close.
It verifies drag cleanup after the drop, not a pointer held across close.

`mux.chat` uses the shared dialog: authored token limits and
temperature are validated, and a nonempty `models` list restricts failover to
those endpoint-name/model pairs in their authored order. Unknown pairs fail
before provider dispatch; a configured destination change is refused. Empty
lists retain ordinary roster failover. Tokens default to 512 and temperature to
0.2; the former tribunal environment override no longer replaces authored limits.
Its `prompt` output retains the exact resolved text sent to the dialog, alongside
the returned content and actual model identity.
`kg.ingest` uses the same commonMain Turtle/KIF bridge and belief-bag intake in
Run, Live and `/api/beliefs/kg`. Return waits for processing, not just channel
admission. Its legacy `minted` count means processed assertions, not new resident
cells or a per-request fsync guarantee; the bag's bounded admission and WAL flush
policy still apply. Identical source bytes do not add independent evidence on replay.
An intake-processing failure stops the writer and fails pending acknowledgements;
it does not roll back effects already applied before that failure.
The existing minimal parser still skips unparseable statements; this is not full
Turtle/KIF validation. Disabled belief intake refuses rather than recording prose.

The two legacy tribunal presets use `tribunal.record`: verdict bytes are
synced and read back from CAS before the legacy lifecycle hook completes. This
does not verify a model verdict's truth or admit it as a belief. The legacy
process-local tribunal instance accepts one verdict, replays that exact verdict,
and refuses another after completion; multi-case persistence uses `council.record`.
Saved user programs are not rewritten: replace a legacy KG-as-verdict sink with
`tribunal.record` explicitly.

The two legacy tribunal presets run argue, rebut and judge, then at most one
structured clarification round with the same authored seats and model options. The extra
round receives the actual initial prompt and responses, the parsed question,
and the preceding clarification answers. The shared ruling parser keeps braces
and escaped quotes inside JSON strings as data. An unresolved final request
refuses before a verdict write or lifecycle completion; an explicit mistrial
skips the extra round and preserves the original verdict. The legacy callback
still completes `deliberate`. That legacy walk does not drive the case graph
transitions described below.

`preset-tribunal-case` and `preset-legal-tribunal-case` are separate constructions
with their own CIDs. Their original seats/options and graph are authored inside
false-default stage scopes. They support initialization, current readback and
`brief` → `argue` → `rebut` → `deliberate`, with one original seat per admitted
transition. Legal intake/evidence runs inside the argument scope. Running either
construction without case admission executes no seats; public `__case_` bindings
are refused. The original first-stage text in immutable `case.note` remains part
of the frozen construction; this section describes the host's current extent.

The explicit `preset-tribunal-case-v2` and `preset-legal-tribunal-case-v2`
offerings have distinct CIDs and support the authored `rebut` → `argue` LOOP up
to three times and `deliberate` → `argue` clarification LOOP once. Select the v2
name when initializing a fresh case; existing cases keep their frozen program.
The four provider scopes keep the original seat options. Legal intake/evidence
runs only for first argue; repeated argue uses its separate authored scope and
the full retained counsel record. Clarification preserves the actual grounded
prompt, answers and original judge question through further counsel loops.

Panels → Facets → Cases exposes these commands without request JSON. Select a
validated named case program and case ID explicitly; initializing needs a brief
and calls no model. Opening the facet runs no case command. **Read case** also
calls no model and advances no stage, but does record an ordinary run receipt.
Each new transition requires an explicit current read, a selected authored
target, and the observed revision/state CID; the selected program CID is pinned.
Targets are graph edges, not a client-side admission decision: the server owns
predicates, JOIN, LOOP limits and terminal settlement. These commands do not run
or modify the canvas. The case receipt links to immutable state, snapshot,
stage evidence and frozen program through Confix.
After reading an existing case, **Load frozen case program** loads its retained
construction and verifies the bytes against the observed program CID. Select
**Read case** again before transitioning. The retained choice remains usable
when its former name changes or disappears; commands submit those frozen bytes
without restoring the name or changing the canvas. If that name is already
absent, another available case program can carry the initial read of the case ID;
the returned case identifies its own frozen construction. Initialization requires
a named selection; choose one again to change the case ID.

An unknown response or pending settlement retains the exact submitted command
for an explicit retry. Readback preserves that saved command; new mutations
cannot replace it unless the operator explicitly dismisses it locally (which
cancels nothing). A retry may return historical evidence and never authorizes a
new transition; read the current head again. Closing the drawer does not cancel
an admitted command. Request/retry state is page-local, not durable recovery
storage, and nothing is automatically retried or advanced.
A saved named retry still uses its original named lookup; loading frozen bytes
does not rewrite that submitted command.

Use the existing `POST /api/lcnc/run` queue with
`{"program":"preset-tribunal-case","inputs":{"brief":"Motion: ..."},"case":{"intent":"initialize","caseId":"matter-42","idempotencyKey":"open-42"}}`.
Initialization performs no model work and returns `case.snapshotCid`, `revision`
and `stateCid`. A separate request supplies `case.intent="transition"`, the same `caseId`, a new
`idempotencyKey`, `expectedRevision` and `priorStateCid` from that response, and
`requestedTarget="argue"`.
The same path accepts `{"intent":"read","caseId":"matter-42"}` in `case`.
The brief remains the initialized one. Reusing an accepted request returns its
original retained result without another seat, including historical retries
after later stages and durable reopen. Current readback stays at the latest
committed head. Changed identities and stale revision/head/target requests
refuse before model work. An interrupted admitted
stage is readable as interrupted and cannot replay its provider effect to repair
settlement. Case intents cannot combine pulse or source-evidence execution.

Each successful stage retains its full joined prompt, response and model,
then commits its completed case head before the ordinary run receipt. Rebut and
judge prompts use full authenticated accepted results. Judge's `JOIN2` requires
the distinct successful argue and rebut receipts from the same counsel round,
retaining their exact snapshot/state references. Missing or corrupt source
references refuse before judge admission or model work; a failed rebut remains
interrupted and cannot supply a second accepted source. Bounded invocation
previews do not supply the full record.
For v2, each new argue admission retires the preceding round's eligible rebut
receipt. The two LOOP counters persist independently; an admitted failed loop
consumes its traversal, and exact retries advance neither counter. Fresh accepted
judge content supplies the clarification predicate; explicit mistrial suppresses
it. Exhaustion refuses another traversal of that loop; an unresolved final judge
remains active and readable.
The finite history holds at most twelve stages and twenty-five case heads.

The old case offerings keep their single counsel round. V2 also supports a
separate terminal transition: request `rule` after a completed resolved judge,
or explicitly request `mistrial` to abort an active nonterminal case. Rule uses the actual
retained judge text and shared parser, including plain prose; unresolved
clarification and explicit judge mistrial cannot become a ruling. An explicit
abort accepts IDLE, completed or recovered interrupted evidence after acquiring
the case mutex. It performs no provider replay or hard cancellation. A model
mistrial retains its full original text; other abort reasons derive from the
request, authored edge and retained source. Execution failure or exhaustion
never infers mistrial.

Terminal settlement retains and verifies outcome, transcript and source evidence,
then commits one `terminal-prepared` head while active. The same executor runs
the authored zero-provider record scope and accepts a real keyed `Complete` or
`Fail`. Its report's `recorded` is that terminal snapshot CID. No State follows
the lifecycle command. Readback distinguishes active `terminal-pending` from
`settled` with actual `closed` or `failed` lifecycle, preserving the prepared
`stateCid`, preparation snapshot and terminal receipt. This adds at most one
head: twenty-six heads and twenty-nine accepted case commands.

Only the exact prepared request may resume pending zero-provider delivery.
After acceptance, exact terminal retries return the original receipt without a
walk; reconstructed reports set `terminalWalkObserved=false` and supply no
invented invocation or cleanup evidence. Historical model and initializer
retries preserve their original results while current readback stays terminal.
Ordinary run receipts remain separate: reporting, cleanup or receipt persistence
can fail after the case settled. Reopened reads and exact retries authenticate
the case outcome before returning results; missing or corrupt source/final bytes
fail closed. Immutable
`case.note` text describes the offering's original host boundary; this section
describes current execution. The legacy preset walk keeps its separate automatic
clarification behavior.
Nested grouping uses the common
selection path, with literal keys taking precedence and missing values retained
in the empty-key bucket.

The Evidence facet reads immutable run receipts and their frozen programs. Exact
program CIDs include layout. When automatic output layout or manual positioning
changes that CID, the facet separately compares the authored definition while
ignoring node position, size, collapse and viewport. Parameters, wires and their
order, nested scopes, controls and Kanban remain compared. This read-only
comparison neither executes nor saves a program, and does not establish that
inputs, dependencies or results are still current.

The SpaceGraph node inspector's **Inspect recorded node evidence** opens that
same drawer with an exact node-ID filter. Choose a retained run there; the filter
does not assert that the current node matches its frozen definition. Repeated
calls remain separate by invocation ordinal, scope path, parent and iteration.
Confix links preserve their original ledger positions, and returning to Evidence
keeps the selected receipt. **Show all node evidence** removes the filter.
Missing outputs or omitted invocations are not proof of non-execution. Alignment
candidates remain separate from execution evidence and epistemic claims. None
of these inspection actions executes or changes the construction.

Expand **Node invocations** in a run receipt to inspect the guest used by a
`vm.polyglot` node, including failed calls. Its bounded snapshot retains VM ID,
language, tier, counters and up to eight root-return profiles before guest
release. These are copied from that guest's existing hypervisor profiles, not
matched against daemon-wide pointcuts. Missing/oversized observations and omitted
profiles are explicit. A tier without profiles reports unavailable, not zero
execution. JVM-language locations refer to the Graal invocation wrapper, not
the Java/Kotlin/Clojure/Groovy body. This is retained observation, not a full
trace, live breakpoint control or proof of successful cleanup; reading it
does not execute the program or call a model.

**Inspect output … in Confix** and **Inspect invocation … in Confix** open the
same workspace drawer at that retained record's path. The source is the exact
receipt or invocation-ledger CID, not the canvas, latest run, or live VM.
Path selection, token paging and independent cursor indexes operate on those
original bytes; omitted values stay omission markers. **Back to execution
evidence** returns to the existing evidence view. Choose **Current canvas** in
the source selector to leave retained-content inspection. Neither action loads,
runs or changes the construction.

The source view also accepts a **Retained content ID** directly, with explicit
**Inspect retained JSON** and **Inspect retained CBOR** actions. Its API is
`POST /api/lcnc/workspace` with
`{"source":{"kind":"cas","cid":"sha256:…"},"path":["lcncRun","outputs","function"]}`.
JSON remains the default; add `"syntax":"CBOR"` inside `source` for a canonical
CBOR artifact. Curate's saved attempts and individual stage receipts link directly
to this CBOR view. Both formats inspect existing, hash-verified bytes within the
workspace's 1 MiB, depth and token budgets. CBOR decoding is bounded before scanning;
trailing data and representations that cannot round-trip through canonical Confix
are refused, not normalized or guessed. Byte strings retain a typed preview.
No missing-content fallback, CAS write, model call or graph execution occurs.

Graal's blackboard lists CID-pinned **Receipt / Program / Invocations in Confix**
links for up to 32 LCNC run pointers. Kanban proposal-review cards also link the
original run and frozen program into this same drawer. A **Pinned Confix link**
in the drawer preserves the selected content ID, format and JSON-array path, not a moving
program name, token page or cursor-index selection.
`/panels?content=sha256:…&path=…` opens an inspection-only, ephemeral view: it
does not restore scratch, hydrate a construction, arm sources or execute nodes.
CBOR links carry `syntax=CBOR`; omitted syntax means JSON, never format detection.
Malformed, missing and conflicting source links stay inert with no fallback.
The ordinary **Open Panels editor (saved scratch)** link is a separate navigation.
These links expose existing retained bytes; they neither prove current run
liveness nor supply a source debugger for a released guest.

The Evidence view also lists up to eight recent named-program runs or inline
runs matching the frozen definition, including presentation-only differences
such as the viewport after reload. Exact CIDs remain distinct. Inline labels
do not establish saved-program membership. Discovery compares at most 32
distinct snapshots and reports when that limit prevents further matching;
older or edited versions remain inspectable by receipt CID. Definition matching
alone does not establish that inputs, dependencies or results are current.

**Debug nodes** admits one ordinary durable program run, initially paused before
its first non-annotation node. **Step into next node** executes the pending node
and stops at the next boundary, entering rings and each/carry iterations under
the existing common Kotlin executor. The panel shows bounded, copied parameters
and resolved wired inputs, the scope path, iteration, pause ordinal, run ID and frozen
program CID. A skipped/unfed node can still be inspected before the executor
decides to skip it. Ordinary node stepping runs a polyglot guest call to completion.

While paused, **Frozen program in Confix** opens that run's immutable program in
a separate inspection-only tab; the debugger keeps observing the same pause.
This does not load an executable canvas, advance the run or open saved scratch.
The link is retained at completion. Invalid or changed program identities are
refused rather than substituted.

At a `vm.polyglot` pause, **Into guest source** is enabled only when the effective
bound host supports the resolved language and trust tier. This capability check
does not create a guest or evaluate source. The command suspends the same call
through Truffle, then offers **Into guest source**, **Step over source** and
**Step out of source**. In-process JS, Python and Ruby expose bounded stack frames
and copied scalar locals at statement and function-entry/exit stops. Each pause
identifies its before/after anchor; object inspection does not invoke getters or
evaluate expressions. **Authored body** shows the function-body line numbers and
**Generated guest** shows the emitted declaration, including its language adapter.
The wrapper emitter supplies the mapping; adapter stops have no authored line.
The source window stays bounded, and stack-frame lines remain generated.
JVM-language wrappers and process
guests offer node stepping only; the guest execution boundary also refuses an
unsupported source-debug request before evaluation. **Step into next
node** from a source pause finishes the guest and stops at the next node.
**Run to line** resumes to a one-shot breakpoint in the current guest source,
without replaying earlier effects. The panel numbers a bounded source window;
enter any line within the selected coordinate system's reported length.
Authored targets translate against the current held snapshot; invalid targets
do not release the pause. The debug API's `source-line` command accepts
`coordinates: "authored"` or `"generated"`; omitting it retains generated-line
behavior. Other commands do not accept this selector. Truffle can resolve a
non-executable line to a nearby executable location: the next hit shows both
requested and stopped-at lines. A target that is never reached may complete
without another source pause. Resolution uses statement and function boundaries;
for example, a Ruby block's untagged tail expression can resolve to its block
entry. Variable editing is not implemented.

**Continue run** releases subsequent nodes, including their effects; **Cancel
run** uses the existing run cancellation route. Pauses count against the run's
timeout (120 seconds by default), and ordinary completion/failure/cancellation
retains the same receipt and invocation evidence. Module drain releases debug
holds and finishes admitted work. The controller is transient and removed on
exit; daemon restart marks started, unfinished runs interrupted. Original queued
runs can resume through recovery before their first Start transition. Closing a
browser is not a cancellation guarantee. A lost response must be checked in run
records before another execution is requested.

Once the first controller snapshot identifies the run, the address bar and
**Reconnect this run** link pin both its token and run ID. Reloading that link
opens an empty, execution-disabled observation page before scratch restoration,
contract hydration or timers. It does not submit a run, load its frozen program,
replay an effect or overwrite saved scratch. Stepping and cancellation remain
explicit actions on the observed run. **Stop observing** stops only the page's
poller; it does not release a pause or cancel the run. Pauses still consume the
original timeout. Observation failures disable controls until a fresh snapshot
arrives. An exited controller or reused token disables controls and shows only
the exact run's retained receipt pointers, when available, with Confix links.
A recorded `running` status without a controller is unresolved, not completion.
Reload before the first identified snapshot has no recovery identity yet;
check run records rather than resubmitting. Recovery links are not authenticated
session grants; they use the same local API access as the original debugger.
Live parameter picklists retain an empty choice until explicitly selected;
discovering a job does not select it for a command or save a new parameter value.

API: add a fresh UUID `debugToken` to `POST /api/lcnc/run` for a whole program.
Read `GET /api/lcnc/run/debug?token=…`, then include `&runId=…` to pin subsequent
observations. Send `POST /api/lcnc/run/debug` with
`{token, runId, ordinal, action}` for the observed pause, choosing from its `actions`
list (`step`, `continue`, `source-into`, `source-over`, `source-out`, `source-line`).
`source-line` also requires a positive integer `line` in the current source's
selected `coordinates` (`generated` by default, or `authored`). Malformed/out-of-range
lines return 400 without releasing the pause. Active
token collisions, run identity mismatches and stale/repeated pause commands
return 409; commands missing a valid run ID return 400. An exited controller
returns 404. A run-bound GET may include that exact run's compact `receipt`
projection with a 404/409; this does not make the controller live. The pause ordinal is distinct from the walk's
`invocationOrdinal`; nested callers cannot reuse a prior pause command. These
commands advance the existing run, never replay
it. The token is a correlation key, not an authentication boundary.

### Oroboros execution viewer

Open **Oroboros** beside the Panels execution controls, or from **Concentric work
network**. It observes executions owned by this host, including admitted network
work. Concentric networks retain their own admission and ownership. Remote work
must be inspected on its executing host. Opening the viewer does not start work.

Select a run, then enter its scopes and captured subprograms. The LCNC cards show
execution indicators and pointcuts; the inspector shows bounded inputs, scope
bindings, outputs and supported guest source state. Pause and cancel take effect
at execution boundaries; an in-flight node can finish first. Resume/step and
input or lexical binding edits use the observed pause ordinal. Edits apply on
resume and invalidate retained replay state; authenticated case runs refuse
edits. Automatic pointcuts stop after a failure or skipped invocation. Timeouts
include pauses. Closing the viewer stops observation without cancelling work.

The attachable monitor retains 256 detailed observations and 120 rate bins of
250 ms. Logging aggregates observations beyond 64 per bin; explicit spiking
retains the first observation per bin and counts the rest. Aggregation,
overwrites, value truncation and retention omissions are reported separately.
Only acknowledged durable receipt/evidence publications count as persistent
effects; this is not a complete guest or external mutation journal.

`GET /api/lcnc/oroboros` lists active and recent runs; `?runId=…` returns the
captured LCNC documents and live or retained state. POST commands use that run ID
and the advertised actions. Final receipts reference bounded debugger evidence
through `oroborosCid`. Source controls use the existing Truffle callback inside
supported OWN-trust guests. Other nodes remain host execution; this viewer adds
no native-image isolate or security boundary.

## Process-host callbacks

The VM terminal page uses the same `PanelsPage` owner as Panels and Hermes.
Its complete input requests use a bounded serial lane, pinning the VM ID and
input mode before queueing; background reads use the separate page lane.
`closeVmTerminal()` stops browser admission, removes listeners and timers,
closes terminal SSE and joins admitted HTTP requests including response bodies.
Late snapshots cannot repaint the closed page. Closing the page does not revoke
the VM or establish completion of guest work already accepted by the daemon.
`pagehide` initiates the same drain but cannot guarantee completion after the
browser destroys the document. The opt-in `TRIKESHED_VM_TERMINAL_UI=1` check in
`VmTerminalBrowserTest` holds a real snapshot across close, releases real GraalJS
output, and checks unchanged DOM and request counts beyond the polling interval.

The Python/Hermes sleeve's host callbacks and both JVM child workers use
`ProcessCalls` in commonMain userspace NIO: one owning SupervisorJob, bounded
admission and a joined reply channel. Python host callbacks have four execution
permits; restricted host callbacks and child guest operations have one.
Excess calls are refused before running.
Deadlines include queue time; an expired queued call cannot execute later.
A callback deadline initiates cancellation, then joins callback cleanup before
returning the failure reply. A callback that cannot finish cleanup can therefore
delay that reply; this is not a hard-kill guarantee for host code.

The JVM SPI adapts blocking callbacks with interruptible execution; it does not
own a separate callback pool or deadline scheduler. Drain closes admission,
finishes admitted calls, and joins reply delivery. A transport timeout or worker
revocation does not establish host-effect completion; closing the isolate still
joins admitted callbacks. Child operations retain process-main-thread affinity,
including Python thread locals and SQLite connections. Close reserves a final
operation even at capacity: admission stops, preceding operations finish, the
guest context closes, then its acknowledgement follows earlier replies. Ordinary
restricted-worker close no longer uses a one-second kill timer. Interrupt and
transport failure remain explicit revocation paths, not successful drain.
The parent `ProcessIsolate` transport uses `ProcessProtocolChannel` in commonMain
userspace NIO. It composes `ProcessFrameChannel`, also used by `SubVmMain` and
`PythonWorkerMain`: one shared UTF-8 framer, bounded acknowledged writes, an
independent reader and joined endpoint cleanup under owning SupervisorJobs.
Guest operations stay on the process main thread while protocol reads and replies
remain independently runnable. Construction output does not wait for the guest
request handler; close replies remain writable until the parent sends EOF.
The parent additionally owns terminal input, concurrent terminal output readers,
and the child lifetime. Physical stdin
backpressure does not block a protocol callback reply. Terminal EOF leaves the
protocol open for admitted operations; normal close awaits those operations and
the child exit, while explicit revocation reaps a failed or interrupted worker.
`JvmProcessProtocolPipes` binds process and socket effects at the userspace SPI;
explicit revocation (including failed/cancelled pipe I/O or closing a live
worker) snapshots its reachable descendants and terminates them deepest-first
before reaping the worker. Grace is shared across that snapshot; forced exits
are awaited and failures propagate. Normal protocol drain still has no kill
timer. This is not process-group containment: descendants that already detached
or fork after the snapshot are not covered by the JVM handle snapshot.
The stock-Python worker keeps its authenticated loopback protocol separate from
native terminal bytes. `JvmProcessProtocolStream` owns only a child's protocol
endpoint, never process termination. Its restricted stdio binding owns fd 0/1;
the stock-Python socket binding leaves native terminal descriptors alone.
This does not claim native SQE execution.

Hermes terminal lines acquire a host command identity when the donor input loop
admits them, not on each keystroke. That identity links terminal output, pen and
ModelMux receipts, and the validated completion or failure signal. A processed
slash command need not run a model; an attempted model turn needs an explicit
completed result, without failure, partial or interrupted flags. The console
snapshot updates after each processed input. Reset drains a live turn before
replacing its worker and resuming the saved conversation. An observed worker
exit or unfinished input remaining after close produces one failure receipt and
clears the retired identity; late results cannot complete the next worker's turn.

The Hermes browser sends line edits, normal Enter and restart requests through
one commonMain `PanelsElement` worker, with at most 64 admitted actions. A restart
cannot overtake locally queued input. A refused or unacknowledged edit stops
subsequent input; Enter then requests a restart with the saved conversation,
never execution of a truncated line. The “+ panel” control opens an independent
worker; native copy/paste remains browser-owned.

Hermes reuses the Panels/Curator `PanelsPage` browser owner, with separate input
and background lanes. Close removes listeners and timers, closes SSE without
reconnecting, and joins admitted requests and their response bodies. Late
responses cannot repaint or navigate the closed mount. `closeHermes()` returns
the same completion promise on repeated calls; `pagehide` initiates the same
drain but cannot guarantee completion after the browser destroys the document.
The opt-in `TRIKESHED_HERMES_INPUT_UI=1` lifecycle check holds a real snapshot,
observes a live SSE stream, and verifies pending drain, actual late guest output,
unchanged closed DOM and no further polling beyond ten seconds. Its minimal real
GraalPy diagnostic guest does not prove the installed donor or live ModelMux.

In that diagnostic console, `:eval` compiles Python statements for interactive
display in the existing supervised guest namespace. Expressions use Python's
`sys.displayhook`; the default hook displays `repr(value)` except for `None`.
Statements retain their effects and bindings, and stdout and failures keep the
current command's causal identity. Console parser/execution dependencies use
helper-local imports: assigning `exec`, `compile`, `globals` or `__import__` in
the editable namespace does not disable following commands, and those names
still resolve to the user's bindings inside their code. The console does not
print the module object
returned by raw non-interactive GraalPy evaluation. General VM evaluation and the
stock Hermes worker's command handling are unchanged.

Hermes and VM terminal events retain their emitted cells, cursor and geometry;
later output or resize cannot rewrite queued or replayed patches. Browser snapshots
carry a signal-sequence watermark, so old replay and delayed snapshots cannot
roll the screen back. Cursor-only output still advances that sequence even when
the cell revision is unchanged. Reconnection observes the existing terminal; it
does not replay commands or start a guest.

The standalone `ProcessVmHost`/`ProcessIsolateHost` path also uses common userspace
ownership through `ProcessVmChannel`. Its synchronous VM API waits through a
platform SPI binding; bounded requests, independent host callbacks and close
ordering remain common code. Delegate registration reaches the child before
returning. Close sends terminal EOF, finishes admitted requests, awaits the child
close acknowledgement, and joins transport and callbacks. Explicit revocation
bypasses the request queue so a blocked guest cannot prevent its own termination;
subsequent close still joins admitted host effects. Host close attempts every
child and propagates cleanup failures instead of silently accepting them.

The existing Teleported wire tree admits only finite `Real` values. Host and
Graal projections retain NaN and infinities as opaque number markers, including
inside nested values, rather than emitting invalid JSON and losing the reply.
The Node process backend uses the same markers for non-finite results and
host-call arguments instead of silently replacing them with null.
Finite doubles outside the Long range retain their value instead of saturating
during canonical encoding. Opaque markers do not make those values actionable
LCNC data.

## Curator — mostly done

The curator use case is mostly done. The hard work is in place: reading documents
and sections, extracting concepts and relations, and carrying that evidence
through NLPCORE, Rete and NARS. The remaining work is in the controls and polish,
not a replacement runtime.

<img width="1490" height="899" alt="TrikeShed curator" src="https://github.com/user-attachments/assets/2f655967-82a1-4faa-bc2e-e671c9f13950" />

**Ingest, briefly:** start the daemon, open `http://localhost:8888/graal`, and drag
a folder onto the terrain. That is the current folder-ingest entry point; the
files become a project database. Open `http://localhost:8888/curator` to work
through the curated volumes, sections, concepts and their relationships.

Volume/concept CRUD controls and editing tweaks are still missing. A focused
ingest GUI, or a Notion-like document workspace over the same machinery, is
future consideration—not something already shipped. The core is there; the
whole editing experience is not finished.

The **Ingest model** dropdown on `/graal` selects `jeva`, `jev`, or
`openai-decision` for the next folder drop. The choice travels with each queued
document and is retained for restart recovery. Explicitly selected ingest awaits
the provider's scoring before reporting completion; unavailable runtimes, missing
credentials, and failed judgments remain visible as failures. Provider availability
is reported by `GET /api/curation/providers`; per-provider progress is under
`GET /api/intake`.

The daemon default remains Jev. Set `TRIKESHED_CURATION_PROVIDER` (or JVM property
`trikeshed.curation.provider`) to any of the three IDs; the existing `openai` alias
is accepted. JEV uses `jev-latest` and `JEV_API_KEY`; OpenAI Decision uses
`gpt-6-luna`, `POST /v1/decisions`, and `OPENAI_API_KEY`, resolved through KeyMux.
Remote curation remains opt-in through `TRIKESHED_AIRGAP=off`. Answer caches,
section judgments, and sense memory remain separate by provider; existing JEV
and OpenAI cache paths are preserved. Section views follow the book's last
successfully scored provider, including after restart.

Jeva runs locally through a bounded, owned Python process. Configure
`TRIKESHED_JEVA_PYTHON` for the environment containing Jeva and its dependencies,
`TRIKESHED_JEVA_MODEL` for a local checkpoint or cached Hugging Face model, and
optionally `TRIKESHED_JEVA_SOURCE`, `TRIKESHED_JEVA_DEVICE`, and
`TRIKESHED_JEVA_REVISION`. Equivalent JVM properties use `trikeshed.jeva.` and
the lowercase suffix. Defaults are `python3`, `LIQIIIII/Jeva-4B`, and `cpu`.
Loading is offline only: selecting Jeva never downloads packages or weights.
Jeva stores are separated by configuration and resolved local model identity.
Native null outcomes retain their probability mass as the curator's `none` sense;
missing or malformed answers cannot become evidence.

For local-only model use, launch with `--airgap` (or `TRIKESHED_AIRGAP=1`). Jev
and other remote model calls are disabled even when credentials are configured.
BERT uses local weights and tokenizer files; missing assets or insufficient
retained labels remain unavailable, without a remote fallback. This is model
egress control, not a machine-wide network firewall.

---

# TrikeShed Concept Map — for the Kotlin Maintainer

> One place a new maintainer who only knows Kotlin can read end-to-end.
> Covers the architecture spine, data algebra, runtime contracts, and the integration seams you will touch.

---

## 0. Quick Orientation

```
TrikeShed/
├── src/                    ← single source root (KMP: JVM / JS / WASM / native)
├── utils/htxc/             ← standalone CLI (composite build, see 8.3)
├── utils/ingest/           ← catalog tool (composite build)
├── build.gradle.kts        ← locked: Kotlin 2.4.10, Gradle 9.6.1, JDK 25, GraalVM CE 25.0.2
├── settings.gradle.kts     ← compose plugin, prefer-project repos
├── gradle.properties       ← jvmargs, native ignore
├── docs/                   ← GitHub Pages output (./gradlew generateForgePages; -PforgePagesStages=jvm,js,wasm)
└── PRELOAD.md              ← kernel algebra cheatsheet (read first)
```

 **Toolchain** — JDK 25 (GraalVM CE 25.0.2), Kotlin 2.4.10, Gradle 9.6.1.
**No libs/ subprojects** — everything lives in `src/`.
**Confix** — owns JSON, YAML, and CBOR formats on every target, including JVM; `kotlinx-serialization-json` and `kotlinx-serialization-cbor` are not dependencies. `commonMain` explicitly depends on `kotlinx-serialization-core` for annotations and serialization contracts, with the `kotlin("plugin.serialization")` plugin generating serializers.
**License** — AGPLv3 (effective 2017). Do not change.
**Task ledger** — `doc/todo.md` is live flywheel intake; dated task lists elsewhere are historical unless explicitly refreshed. The current marketability/MCP board audit is `docs/marketability-kanban-mcp-audit.md`; its **MKT-001…015 market backlog remains inert until explicitly dispatched**, but its MCP implementation backlog (KMFSM-001/004/005/006/009/010) shipped 2026-08-30 — the board is projected to any MCP client at `POST /api/mcp` (`docs/guide-mcp-kanban.md`), with `scripts/demo-mcp-kanban.sh` as the runnable proof.
**Architecture docs** — `doc/rewire.md` (user-centric Forge workspace architecture, storage unification, K8s emulation via GraalVM pointcut server), `doc/taste.md` (high-performance hierarchical-UI engine principles, 10-point gap review).
**Compile coverage** — `classfile/slab/**` is on the `commonMain` compile path. Its remaining `TODO()` implementations are runtime gaps, not excluded source. The JS/native debt lists contain comments only; do not add exclusions to obtain a green build. Compilation does not prove that the unfinished slab operations work.
**Static assets** — `generateForgeAssets` bakes `src/commonMain/resources/web/index.html` and `styles.css` into `ForgeAssets`. Browser behavior is compiled Kotlin/JS, not a handwritten `web/script.js`; `ForgeApp` inserts the selected bundle tags through `{{BUNDLES}}`.
**Categorical idempotency** — the kernel maxim (see PRELOAD.md): if a structure is not mutated, it stays in the category it came from. `Series` that gets copied to `List` only to be read back is a type demotion. `LinearHashMap` (KMP-native) replaces `MutableMap` where the map is not mutated post-construction; CasStore uses it as the blob backing.
 
**Storage unification** — one CAS, five lenses (auxiliary CAS / materialized / reified Confix / btrfs content / graph trees). `doc/rewire.md` §0. Projection registry (`project(cid): Lens`) is the one new piece (T-CAS-PROJ-1).

---

## 1. Kernel Algebra (the mental model)

All shapes collapse to `Join<A,B>`:

```kotlin
interface Join<A, B> { val a: A; val b: B }
infix fun <A,B> A.j(b: B): Join<A,B> = object : Join<A,B> { override val a = this@j; override val b = b }

typealias Twin<T>    = Join<T, T>
typealias Series<T>  = Join<Int, (Int) -> T>          // size + index function
typealias Series2<A,B> = Series<Join<A,B>>             // split-storage specialization
typealias Cursor     = Series<RowVec>                  // columnar dataframe
typealias RowVec     = Series2<Any, () -> RecordMeta>  // value + metadata supplier
```

Key operators (in `lib/Join.kt`, `lib/Series.kt`):

| Symbol | Meaning |
|--------|---------|
| `a j b` | infix `Join` constructor |
| `s.α { it → it*2 }` | lazy projection (map) over a `Series` |
| `x.`↺`` | left-identity anchor — constant supplier `() -> x` |
| `s[i]` / `s[i0 until i1]` / `s[1,3,2]` | index, range, reorder |
| `s_ [1,2,3]` | Series literal |
| `join(c1,c2)` | widen columns (Series2) |
| `combine(c1,c2)` | concat rows |

**Cursor rules** — prefer projection over mutation; range selection is composition, not control flow; preserve metadata through transforms; widen/combine explicitly; keep transforms pure.

**Read** `PRELOAD.md` and `src/README.md` before touching code — they are the algebra contract.

---

## 2. Architecture Spine (runtime layers)

**Ultimate design:** the running CCEK reactor is the process city; LCNC is its
composition and facet grammar; one inclusive grand blackboard projects every
element, channel, flow, job, guest, store, pointcut, and receipt into a shared
causal dimension system. Kanban and the Graal RTS terrain are coherent views
through one zoomable fractal camera, never separate operational truths.
Oroboros is the absorber and replicator underneath it: worktree, git,
class/resource, agent/environment, and runtime deltas become CAS/Couch citizens,
ordered change facts, and peer-replicable state. See
`doc/rewire.md` § “North star — the CCEK city and the unified grand blackboard.”

**CCEK is the composition, not a layer.** CCEK (Coroutine, Context, Element, Key) is how every asynchronous
box below is built, not one of the boxes and not an option a surface picks. The element is the mutable,
constructed instance; its `companion object Key` is the static factory that returns only an opened element.
Admission is the bounded channel send, completion is the owning `SupervisorJob`, and drain closes the input,
lets the worker empty it, joins the worker, then completes and joins the supervisor. It is required in all
asynchronous code and in at least half the codebase, through the userspace NIO/uring facade in `commonMain`
(`PRELOAD.md` § CCEK composition mandate, § RULES). Every UI or protocol face (`/api/exports`, MCP, A2A,
OpenAI `/v1`, SpaceGraph) sits on these elements and reads from them; none is a tier that could skip CCEK.

```
┌──────────────────────────────────────────────────────────────────────┐
│  FORGE / KANBAN / BLACKBOARD   (user-facing surfaces)               │
│  - Forge Workspace: light-theme block editor (sidebar + doc + board)│
│  - ForgeDoc block tree (H1/H2/H3, P, TODO, BULLET, QUOTE, CODE)     │
│  - LCNC Kanban experience = user asset, runners, operational sheets│
│  - BoardStoreElement = its one durable card-state owner            │
│  - KanbanModule = Oroboros composition and route mount             │
│  - ForgeBoardFSM legacy UI; KanbanFSM reactor telemetry only       │
│  - ArticulatedNode: Forge signals in, SharedFlow projections out    │
│  - Gallery / blackboard 2.5D/3D spatial layout                      │
│  - BlackboardSurface projection: `confixDoc(persistedJson)` → `BlackboardSurface.project(...)` → seed rows; the `ForgeAppState` DTO family was removed (commit `1e8fd692`) │
│  - Static HTML/CSS/JS shell consolidated under src/commonMain/resources/web/; `generateForgeAssets` task bakes them into the `ForgeAssets` Kotlin object so `ForgeApp.kt` references the asset by symbol, not by resource lookup │
│  - ManimWM camera: momentum, tilt, 2.5D parallax + 3D orbit         │
├──────────────────────────────────────────────────────────────────────┤
│  NUID / CCEK FANOUT   (authorization + dispatch)                    │
│  - Nuid = Join<Capability, Join<Nonce, Subnet>>                     │
│  - NuidFanoutElement: concentric narrowing, escalation, CAS claim   │
│  - Workgroup: scope + TraitSpace → canHandle(request)               │
├──────────────────────────────────────────────────────────────────────┤
│  LITEBIKE LISTENER   (multiprotocol CCEK listener)                  │
│  - LitebikeListenerElement: protocol-keyed channel slots            │
│  - JvmLitebikeBindAdapter: sole socket bind, bytes → CCEK accept    │
│  - JvmMulticastAdapter: mDNS/SSDP join + SO_REUSEPORT fallback      │
│  - JvmKanbanServer: daemon, no framework, hand-rolled HTTP          │
├──────────────────────────────────────────────────────────────────────┤
│  JOB NEXUS   (durable work orchestration)                           │
│  - JobSupervisorElement — bounded command channel + reactor         │
│  - JobReducer (pure) — idempotency, optimistic revision, lifecycle  │
│  - CasStore (CAS), JobLog (WAL), JobIndex, Checkpoint              │
│  - ReteNetwork — production rule engine (alpha/beta/agenda/refraction)│
│  - JobKanbanProjection / ForgeKanbanJobSink — Kanban as projection  │
├──────────────────────────────────────────────────────────────────────┤
│  COUCH / ISAM / TREEDOC   (content-addressed persistence)           │
│  - CasStore — LinearHashMap<ContentId, ByteArray> (KMP-native)      │
│  - CouchStore (in-memory, pluggable persistence)                    │
│  - TreeDocPipeline — document archive over CAS (git-tree-shaped)    │
│  - DurableAppendLog / WalFrame — frame format with CRC32C           │
│  - JobRepository — recovery from checkpoint + tail replay           │
│  - ConfixDocStore, ViewServer cascade rollups                       │
│  - CowBPlusTree — COW pages in CAS, btrfs-style snapshot/send/recv  │
├──────────────────────────────────────────────────────────────────────┤
│  DAG / RETE   (causal + rule engine)                                │
│  - ReteWorkingMemory, Alpha/Beta memories, Agenda, Refraction       │
│  - BlackboardDagCausalGraph, BlackboardDagFabric                    │
│  - ReteAgent — CCEK bridge                                          │
├──────────────────────────────────────────────────────────────────────┤
│  COLLECTIONS   (index algebra)                                      │
│  - LinearHashMap, FunnelHashMap, ElasticHashIndex, RadixTree        │
│  - MultiIndexK (exact/order/range/prefix) with stable IndexSpecId   │
│  - COW B+Tree (btree/) — deterministic pages in CasStore            │
├──────────────────────────────────────────────────────────────────────┤
│  CONFIX   (schema-driven config oracle)                             │
│  - ConfixDoc / ConfixCell — index-first, reify-later                │
│  - ConfixFacetPlan — compiled from job-nexus.schema.json            │
│  - JSON / YAML / CBOR single parser (Syntax enum)                   │
├──────────────────────────────────────────────────────────────────────┤
│  CHOREOGRAPHY / REACTOR   (structured async)                        │
│  - AsyncContextElement (CREATED→OPEN→ACTIVE→DRAINING→CLOSED)        │
│  - NioSupervisor / LiburingElement / FanoutDispatcherElement        │
│  - FunctionalUringFacade — bounded submissions and completions      │
│  - MuxReactorElement — keymux/modelmux/taxonomy/kanban events       │
│  - ProcessReactorEndpoint — NUID-authorized exec (Capability.Process)│
├──────────────────────────────────────────────────────────────────────┤
│  TRANSPORT / HTX   (version-agnostic HTTP)                          │
│  - HtxMessage blocks (ReqSl·Hdr·EOH·Data·EOT·EOM)                   │
│  - HtxClientReactorElement — channelized client                     │
│  - DHTX_REQ/DHTX_RES for non-HTTP protocols                         │
├──────────────────────────────────────────────────────────────────────┤
│  KERNEL SURFACES   (expect/actual)                                  │
│  - FileImpl, LiburingImpl, FilesImpl, ChannelsImpl                  │
│  - FunctionalUringFacade wraps UserspaceChannelBackend              │
│  - ByteBuffer / ByteRegion / ByteSeries — zero-copy IO path         │
└──────────────────────────────────────────────────────────────────────┘
```

---

## 3. Job Nexus — the durable work spine

### 3.1 Command → Event Pipeline (in `JobSupervisorElement`)

```
JobCommand (Submit/Start/Complete/Fail/Retry/Progress/Block/Cancel/Move/Ack/Retract)
   │
   ├─ 1. Schema validation  (ConfixFacetPlan)
   ├─ 2. Canonical CBOR      (CanonicalCbor.encode → deterministic bytes)
   ├─ 3. CasStore.put        (SHA-256 CID, digest verification on get)
   ├─ 4. JobLog.append       (sequence + payload; monotonic)
   ├─ 5. Durability barrier  (flush/fsync contract)
   ├─ 6. JobReducer.reduce   (idempotencyKey + expectedRevision → JobSnapshot)
   └─ 7. Committed → JobEvent.Accepted/Rejected → channels
```
 
**Invariants**
- `idempotencyKey` deduplication (first wins, later rejected)
- `expectedRevision` optimistic concurrency (stale → Rejected)
- Commands enter **only** through the bounded `Channel<JobCommand>` (SUSPEND on overflow) 
- Failed step leaves **no visible snapshot** and does **not** advance committed sequence

### 3.2 Core Types (`job/IdentityTypes.kt`, `JobSnapshot.kt`)

```kotlin
@Serializable data class JobId(val value: String)
@Serializable data class Revision(val value: Long)
@Serializable data class KanbanColumnId(val value: String)
@Serializable data class Sequence(val value: Long)

data class JobSnapshot(
  val jobId: JobId,
  val revision: Long,
  val causalKey: String,
  val lifecycle: String,              // submitted | ready | active | blocked | failed | closed | moved | acknowledged | retracted
  val dependencies: List<JobId>,
  val attemptCount: Int = 0,
  val attemptId: String = "",
  val stateCid: String? = null
)
```

**Lifecycle derivation** — in `JobReducer.deriveLifecycle`; blocked if any dependency failed; ready if all deps closed.

### 3.3 ReteNetwork (production rule engine)

```
ReteWorkingMemory  ← assert/modify/retract by FactId + version CID
ReteAlphaMemory    ← shared single-condition nodes (predicate sharing)
ReteBetaMemory     ← equality join (leftFacetId = rightFacetId) with token memory
ReteAgenda         ← salience↓, sequence↑, activationId↑ deterministic pop
ReteRefraction     ← one firing per (ruleVersion, sorted supportCIDs)
ReteNetwork        ← owns all above; runs on bounded SendChannel<JobCommand>
```

**Rules currently encoded** (see `ReteNetwork.evaluateRules`):
- all deps `closed` → `Start` command
- any dep `failed`  → `Block` command with support evidence

Actions **never** mutate Kanban/Couch/snapshots directly — they enqueue `JobCommand` via the reactor ingress channel.

### 3.4 Projections (read models)

| Projection | Purpose |
|------------|---------|
| `JobKanbanProjection` | Kanban cards from committed snapshots (`applyCommit` + `rebuild`) |
| `ForgeKanbanJobSink`  | Monotonic sequence gate → projection |
| `CouchHeadProjection` | revision string stored raw; CID-derived `_id`/`_rev` implemented, MVCC |
| `CouchChangesProjection` | Strict monotonic `_changes` stream |
| `CowBPlusTree` | Persistent ordered/range index (pages in CasStore) |
| `JobCheckpoint` | Committed sequence + root CID + schema CID |

---

## 4. Confix — the config oracle

**Single parser** (`Syntax` enum: JSON, CBOR, YAML) → `ConfixIndex` (flat token array + `FlatIndex`) → lazy `reify()`.

```kotlin
typealias ConfixDoc  = Join<ConfixIndex, Series<Byte>>
typealias ConfixCell = Join<RowVec, Series<Byte>>
```

**Navigation** (`ConfixKit.kt`):
```kotlin
doc.value("operation")                 // scalar
doc.docAt("dependencies", 0)?.get("jobId")  // nested
cell.reify()                           // Any? with tag dispatch
doc.navigate(jsPath)                   // typed JsPath (String | Int steps)
```

**ConfixFacetPlan** — compiled from `src/commonMain/resources/confix/job-nexus.schema.json`:
- operation enums, frame families, required fields, primitive/array constraints
- stable facet/index IDs, exact/order/range/prefix index policies
- validation errors include schema/document path

**No second hand-maintained field table** — the schema resource is the contract.

---

## 5. Couch — content store + projections

```
CouchStore (in-memory, pluggable CouchPersistence)
  ├─ put/get/delete  → MutationEvent (Inserted/Updated/Deleted)
  ├─ query()         → Cursor (row = doc, cols = _id + fields)
  ├─ subscribeMutations → MutableSeries observer
  └─ CouchHeadProjection / CouchChangesProjection  (built from committed Job frames)
```

**Head/Changes semantics** — revision string stored raw by the projection; stale revision rejected; delete = tombstone; `_changes` resumes after sequence without gaps. CID-derived `_id`/`_rev` is implemented.

---

## 6. Collections — index algebra

| Component | Purpose |
|-----------|---------|
| `LinearHashMap` | open-addressing base (mixed hash bits, bounded probes) |
| `FunnelHashMap` / `FunnelHashIndex` | Krapivin 2025 funnel hashing (tiered geometry) |
| `ElasticHashIndex` | append-only, deterministic split |
| `RadixTree` / `Trie` | prefix queries, deterministic order |
| `MultiIndexK / MultiIndexContainer` | stable `IndexSpecId`, unique/non-unique, txn add/modify/retract, immutable snapshots |
| `CowBPlusTree` | COW pages in CasStore, deterministic page CID, checkpoint validation + tree hydration + tail replay |

**MultiIndex transition** — lambda-identity keys replaced by explicit `IndexSpecId`; incremental order/range (binary insert), no full-store resort.

---

## 7. Choreography / Reactor — structured async

### 7.1 Element lifecycle

```
CREATED → OPEN → ACTIVE → DRAINING → CLOSED
```

Typed `CoroutineContext.Key` identities resolve elements from the caller's
context. Some elements still inherit `AsyncContextElement` and use the states
above. `FunctionalUringFacade` and `NioSupervisor` implement
`CoroutineContext.Element` directly. Admission and awaited completion are
implementation obligations; the key and superclass do not establish them.

### 7.2 NioSupervisor (root registry)

`NioSupervisor` registers `platformNioProviders()` and resolves them through
`service<T>()`. It opens providers with an async lifecycle and drains them in
reverse registration order, retaining the cleanup outcome for concurrent callers.

### 7.3 Scoped submission and completion

`UringChannels.open(scope, entries)` creates a `FunctionalUringFacade` whose
bounded batch channel and completion worker belong to an owning `SupervisorJob`.
Callers await `batchEnqueue` results, correlated by `userData`, and await `drain`
before releasing the ring. `UringBenchmark.run` executes this path; the torrent
transport and file-volume implementation also submit batches through the facade.

`userspace.nio.channels.ChannelRunner` adapts socket and readiness SQEs into
bounded polling and dispatch stages under a supervisor parented to the caller's
job. `userspace.ChannelRunner` is a separate completion adapter over
`FunctionalUringFacade`. Neither currently has source callers in this repository;
their transport integration is unfinished. Concurrent drain can close the
readiness runner's ring twice, and a failed socket close can skip remaining
descriptors. `SplatChannelRunner` serves the separate motion-model API.

### 7.4 MuxReactorElement (keymux/modelmux/taxonomy/kanban events)

- Owns `ModelApiCache`, `SharedFlow<KanbanEvent>`, `StateFlow<MuxReactorState>`
- Kanban FSM **consumes** `kanbanEvents`; it never owns the stream
- External callers `ingestTaxonomyEvents` / `lookupModel` / `cacheModel` — reactor is the single writer

### 7.5 CCEK obligations and the elements that still miss them

CCEK (`Coroutine, Context, Element, Key`) is the required composition for all
asynchronous code (`PRELOAD.md`). The obligations below bind now; they are not a
target. The table lists elements that still miss them: debt being paid down, not
precedent to copy.

```
                      CCEK obligations (binding)
─────────────────────────────────────────────────────────────────────
1. Every blocking IO call has a JVM-level timeout
2. No ProcessBuilder().waitFor() without waitFor(N, TimeUnit)
3. No runBlocking { suspendCall() } inside a coroutine path
4. No CompletableFuture.get() without HttpRequest.timeout(...)
5. file/channel ops suspend through NioSupervisor (never File/Files.* sync)
6. CAS put/get/sync suspend through Mutex (never synchronized{})
7. Per-call reflink + dedup measurement suspend (never ProcessBuilder("du"|"cp"))
8. Volume.read/write/sync are the only LBA surface
9. Coroutine launch owns a SupervisorJob; never raw thread/Thread.start
10. Failure returns carry cause identity; never null sentinel
```

Current CCEK-role elements and their unfinished adaptation:

```
┌──────────────────────────┬────────────────────────────────────────────┬────────────────────────────────────────────┐
│ CCEK role (element)      │ Required reactor shape                     │ Current state (gap)                        │
├──────────────────────────┼────────────────────────────────────────────┼────────────────────────────────────────────┤
│ MuxReactorElement        │ suspend open()/close(); open fan-out         │ Mostly correct; some sync ingest helpers.   │
│ HtxReactorElement        │ suspend route/tls through NioSupervisor     │ Mostly correct; uses blocking waitFor().   │
│ NioSupervisor            │ open providers as suspend async elements    │ ✅ landed (NioCapabilityReport + probe)   │
│ FunctionalUringFacade    │ bounded batches and awaited terminal CQEs  │ Native benchmark exercises this path.      │
│ JvmReactorOperations     │ suspend select/epoll via java.nio           │ Uses blocking select() in coroutine path.  │
│ JvmFileOperations        │ suspend via NioSupervisor (io_uring/posix)  │ Mostly correct after NIO SPI cut.          │
│ LinuxFileOperations      │ suspend via PosixUringIO.fallback           │ ✅ suspend when uring present.            │
│ MmapCasStoreJvm          │ suspend put/get/sync; Mutex-only lock       │ ✅ landed (suspend create() + Mutex).     │
│ BtrfsCasStore            │ suspend reflink + suspend diskUsage         │ GAP: ProcessBuilder("cp") + "du" sync.    │
│ VolumeCasStore           │ suspend put/get/sync; Mutex-only lock       │ ✅ landed (suspend create() + Mutex).     │
│ FlywheelDriver           │ suspend cycle, no waitFor() without timeout │ Mostly correct; drafnThreeWay ok.          │
│ BrainClient              │ HttpRequest.timeout(...) + rotation         │ ✅ 15s timeout + 14 NIM rotation.         │
│ QaLaguna                 │ withTimeoutOrNull(45_000) on conflict body  │ ✅ landed.                                │
│ CycleBody                │ retransformClasses via javaagent            │ ✅ landed (rev marker accepted).          │
│ GapReducerCli            │ external producer, no daemon coroutine       │ ✅ landed.                                │
│ ForgeReactorExample      │ suspend runSyntheticCycle + SharedFlow      │ GAP: main() calls runBlocking; sync IO.   │
│ LcncIngestPipeline       │ suspend ingest; Reactor Mux model           │ GAP: Runtime/System sync helpers.         │
│ ModelCallLeaf            │ suspend onPut + flush                       │ GAP: Runtime/System/IO sync.             │
│ Blake3Hash               │ suspend hash                                  │ ✅ landed.                                │
│ ConfixEnvelopeCodec      │ suspend encode/decode + charset fns          │ GAP: java.lang.Character.                  │
│ ModelResponse            │ suspend persist                              │ GAP: java.*/System.                       │
│ AcpProtocol / Keymux     │ suspend key lease                            │ Correct.                                  │
└──────────────────────────┴────────────────────────────────────────────┴────────────────────────────────────────────┘
```

The reactor is single-source-of-truth, but several still-imperative call
sites slip through `ProcessBuilder.waitFor()`, `synchronized {}`, and
`System.*`/`java.*` references in `commonMain`. Each is a CCEK-role element
that needs to forward through the CCEK context (suspending coroutines)
instead of running on the caller's stack. The fix is not `withContext(Dispatchers.IO)`
around a blocking call: each operation moves behind the `commonMain` userspace
NIO/uring facade (`NioSupervisor`, `FunctionalUringFacade`) as a submitted op
that is a child Job of the element's supervisor, completed by its CQE or by the
emulated backend, so drain waits on the kernel (`PRELOAD.md` § Lifecycle,
§ uring gating).

---

## 8. Surfaces a maintainer will touch

### 8.1 Forge / Kanban / Blackboard (user-facing)

```
Forge Workspace   ← block-based document editor (light theme)
  src/commonMain/resources/web/
    index.html  ← shell (sidebar + document + board + slash menu)
    styles.css  ← light theme, 16px Inter, sidebar #f7f6f3, doc #fff
  src/jsForge/kotlin/borg/trikeshed/forge/
                  ← compiled Kotlin/JS editor, seed hydration and board view
ForgeApp.kt       ← placeholder substitution: {{STYLES}} {{SEED}} {{GALLERY}} {{BUNDLES}}
                    → ForgeAssets.indexHtml/stylesCss plus compiled bundle tags
generateForgeAssets ← Gradle task, 5000-byte ByteArray chunks
                      → borg.trikeshed.forge.generated.ForgeAssets

ForgeDoc          ← block tree (H1/H2/H3, P, TODO, BULLET, NUMBERED, QUOTE, CODE, DIVIDER)
ForgeBoardFSM     ← board/card FSM (BoardLoaded, CardMoved, CardCreated, Drag*)
ForgeKanbanIngest ← /tmp/hi markdown → Rete facts + causal nodes + Kanban cards
ForgeGalleryCatalog/Renderer ← widget catalog (sections LAYOUT..CAS, preview tokens)
ForgePersistenceJs.kt ← Kotlin/JS browser persistence
```

**Shell architecture** — the workspace shell is a pure client-side block
editor (no server at runtime). It hydrates from a baked seed JSON
(`<script id="forge-seed">`) and persists all edits to `localStorage`.
The seed is injected server-side by `ForgeApp.kt` via `{{SEED}}`
placeholder; `./gradlew generateForgePages` bakes the fully-baked HTML into
`docs/index.html` on the JVM (`ForgeBakePages`) for gh-pages deployment, and
with `-PforgePagesStages=jvm,js` also publishes the Kotlin/JS bundle to
`docs/kotlin/forge/forge.js` (`{{BUNDLES}}` slot). This static document export
is not a replacement runtime for the daemon-backed `/panels` surface.

**Block types and slash commands** — typing `/` at the start of a block
opens a slash menu with: Text, Heading 1/2/3, To-do, Bulleted list,
Numbered list, Quote, Code, Divider. Each block has hover affordances
(`+` to add below, `⋮⋮` to drag). Enter on a heading exits to paragraph;
Backspace on empty block deletes and focuses the previous block.

**Board view** — toggle between Document and Board views via the topbar.
The board shows kanban columns (To do / Doing / Done) populated from
seed cards (lcncEntities) or user-created cards. Cards cycle columns
on click. Same items as the document — different projection.

**Sidebar page tree** — left sidebar shows workspace pages with icons,
titles, and active highlighting. "+ Add a page" creates a new page.
Pages persist to `localStorage`.

**Seed hydration** — the baked seed carries `lcncEntities` (→ bulleted
list in the document + cards on the board), `causalNodes` (→ causal
graph), and `gallery` (→ widget catalog). The shell note in the sidebar
bottom shows the seed summary ("13 entities · 13 causal nodes · gallery").

**Host view / sub-VMs** — the common VM API (`borg.trikeshed.vm`: `VmHost` with
interface-default `discontinued(...)` chokepoints, providers per target, `Teleported` ABI)
surfaces in the PWA as the Host view and, when served by `./gradlew runKanbanHttpServerJvm`,
as `/api/vm` (`spawn`, `{id}/eval`, `{id}/revoke`, SSE `events`). Spec = `openapi/forge-host.openapi.yaml`
(parity-tested against the route table).

**Gallery on GitHub Pages** — `./gradlew generateForgePages` exports static
documentation: stage `jvm` bakes the seed, and `js`/`wasm` add compiled bundles.
Selecting export stages does not establish cross-target runtime coverage or
permit compile exclusions. The live construction surface is the daemon's `/panels`.

**Blackboard-as-Confix-cursor** — the target architecture. A single JSON
file is the blackboard; `confixDoc(json)` → `Cursor` →
`BlackboardSurface.project(cursor)` → UI renders cursor slices by
path/offset/facet. No parallel DTO truth. `BlackboardSurface` joins
`LcncEntitySurface` + `CausalGraphNodeIndex` into a deterministic
`Cursor` of `BlackboardSurfaceRow`s. Facet drilldown = child cursor
projections from the same doc.

**ManimWM 2.5D/3D surface** — `ForgeBlackboardCamera` carries momentum
(`vx`, `vy`, `vz`), tilt (2.5D parallax), and bounded zoom. The
blackboard is the VFS; cursors are the files; facets are drilldown
views. `ForgeBlackboard3D` adds true 3D orbit with per-section
elevation (gallery above board above page).

### 8.1a NUID / CCEK Fanout (authorization + dispatch)

```
Nuid = Join<Capability, Join<Nonce, Subnet>>
  - Capability: sealed hierarchy (Process/Cas/Wireproto/Sctp/Model/BlackBoard/Custom + wildcard family roots)
  - Subnet: dotted prefix containment (local contains local.review; core, process, local and lan are separate roots)
  - Nonce: RandomBytes + Derived (causal chaining)

NuidFanoutElement
  - Lifecycle: admission is the bounded inbox send, completion is the owning SupervisorJob; no lifecycle enum or flag
  - Concentric narrowing: matching capabilities and containing subnet prefixes, deepest prefix first
  - Escalation: a full or closed nearer inbox yields to an eligible ancestor within escalationBudget prefix edges
  - Claim: one bounded dispatcher admits each claim to one workgroup; admission alone is not completed work
  - Execution: register(workgroup, execute) owns a bounded handler inbox; DispatchResult.completion reports its result or failure
  - Drain: stop external admission, finish accepted handlers and their required child claims, then join the owner
  - Dependencies: retain actual parent claims and refuse live workgroup wait cycles before admission

Workgroup
  - name + scope: Subnet + traits: TraitSpace
  - canHandle(request: Nuid) = traits.can(capability) && (scope contains subnet)
```

`Claim.parent` retains the selected parent workgroup and claim;
`NuidInvocation.lineage` projects the complete claim ancestry. Accepted handlers
can dispatch required child work while external admission is stopped. Drain
waits for those children, including children whose parent has already returned.
Live dependency cycles fail with `NuidDispatchCycle`; a completed parent does
not block later reuse of its worker. A handler cannot drain its own fanout or
unregister its own active worker. When borrowing caller services, append the
selected invocation's `.context` last to retain its metadata and ownership.
Constructing or retaining invocation metadata does not grant admission after
its handler has finished.

Embedded LCNC callers can register a frozen construction with
`CcekReactorBinding.registerLcncWorkgroup(fanout, workgroup, program, runners)`
and call `fanout.runLcncWorkgroup(nuid, args)`. The result joins the dispatch
identity with the frozen program CID and actual scope results. Each claim gets
its own walker, typed `LcncWorkgroupKey` context, and drained assembly receipts
carrying workgroup, claim, subnet and program identities. Inline rings are supported; unresolved named
constructions are refused at registration. The program hash and in-memory
assembly signals alone do not persist the claim or its result.

Daemon callers can add `"subnet":"local.review"` to a named-program or inline
document request at `POST /api/lcnc/run`. Admission commits a `queued` receipt
with a stable run ID, frozen root program CID, inputs, options and declared scope
before dispatch. Each saved version executes through its
`lcnc/program/<name>@<CID>` workgroup; undeclared and inline constructions use
the `local` scope. Receipts retain the actual workgroup, claim, requested subnet
and claimed scope once execution starts. Eligible requests select a contained
subnet within three ancestor edges; malformed paths and unmatched scopes are
refused. Once admitted, execution belongs to the workgroup even if the HTTP
caller stops waiting. Rebuilds use this same queue and dispatch path.

On reopen, only an original queued receipt at revision one is eligible for
execution. A committed Start transition precedes effects; a run that reached
that transition is marked interrupted after restart and is never replayed.
Recovery feeds the owned bounded queue without waiting for the entire backlog
during attachment. Saved root versions and scopes survive declaration changes
or deletion. Explicit `pinnedVersions` must resolve to matching, readable,
type-valid CAS programs; unspecified subprograms freeze at first use. Version
bindings remain registered until module drain.

Nested daemon runs retain `parentRunId` and `executionFamily` alongside claim
ancestry. The service executes three root families at once; other admitted roots
wait in the owned queue. Descendants reserve their root's permit before queue
publication, retaining the family even if the parent finishes while they wait.
Each accepted claim owns a separate cleanup lease, and each run still has its
own card and receipt. Board WIP
counts each family as one unit and each ordinary card as another. Family
membership cannot change, and service-owned run receipts are not agent claims.
Board acknowledgments follow CAS sync and then WAL flush, so a committed
pointer is not published before its payload reaches the CAS durability barrier.
`queueDurability` is `DURABLE` only when both CAS and WAL provide durable
storage; an in-memory CAS reports `VOLATILE`. The common userspace file WAL
retains its existing framing, truncates incomplete final frames, and refuses
complete corrupt frames. Module drain joins queued and executing work before
closing the WAL handle.

An authored `http.post` node can call `/api/lcnc/run` with a child program,
subnet and inputs. The daemon dispatches that route in the current context,
retaining claim ancestry and the execution family. Accepted dependencies use
existing frozen registrations while a parent binding is replaced or the module
drains; independent callers still pass normal admission.

A stored construction can declare `"controls":{"subnet":"local.review"}`
alongside its existing controls. Publishing or saving that Confix document
projects a live `lcnc/program/<name>` workgroup with capability
`lcnc/program/<name>` and a frozen program CID. Named runs select that binding
automatically; an explicit request subnet can select a contained descendant.
Republishing replaces the latest declaration while accepted versions retain
their own workers. Removing the declaration or document withdraws it; inspection-only or invalid documents
are refused. Offered presets are not installed workgroups. The existing
attachment and program persistence restore declarations; the live projection
adds no separate registry log. `GET /api/lcnc/workgroups` returns registrations,
program CIDs and refusals, and `/api/lcnc/concentric` projects stored constructions.

To pollinate another construction, pass `"sourceReceiptCid":"<completed receipt CID>"`
to its whole-program run. The service verifies the immutable CAS bytes and the
local committed work-log identity, then binds
`inputs.evidence = {receiptCid, runId, programCid, returns}`. A caller-supplied
`inputs.evidence` conflicts with this reserved input. The recipient retains the
source pointer, effective inputs and consumed-receipt fingerprint in its normal
receipt; rebuilding it preserves that provenance. Source execution is not repeated.

Panels exposes these routes in **Confix & facets → Workgroups**. Apply or Clear
changes the canvas subnet declaration locally; close the drawer and use **Save
to store** to install that version. Reopen Workgroups to read the registry, then
explicitly choose a stored program and CID, requested subnet and JSON inputs.
**Run stored construction** executes that saved version. An optional **Source run
receipt CID** transfers a completed producer's evidence to the chosen recipient.
Refresh preserves the selected CID and shows it unavailable if replaced; it never
selects a replacement or retries a run automatically.

`agent.run` carries an optional task `jobId` and its full result receipt across
scope boundaries, refusing mismatched task, run or agent identities. Its final
receipt follows process completion and required scratch cleanup. A cleanup
failure sets `ok=false` while retaining the transcript, patch and summary.
A refusal before scratch admission does not delete the configured path.
`JvmAgentRunner` atomically creates scratch only at an absent entry. It requires
run IDs to consist of one path component and refuses an agents directory resolved
inside the source repository.

`panel.vote` requires explicit ballots, retains their transcript, exposes its quorum and
membership, and supports finite nonnegative weights. Invalid membership or a
malformed declared quorum refuses the vote. An explicit JSON `null` quorum is
rejected before parameter normalization in program documents and single-node
requests. A successful agent process does not cast an approval ballot. Scope outputs can carry gathered receipts, ballots and
summaries into another registered assembly without rerunning their producers.
Receipt transfer preserves provenance; it does not establish independent evidence.

### 8.1b Litebike Listener (clean-room Kotlin port — no FFI)

```
LitebikeListenerElement
  - CCEK element; registry keyed by Protocol.id (UByte)
  - register(protocol) → ChannelWorkgroupSlot; slot.consume() suspends for ChannelMessage
  - accept(protocol, bytes) → offers to slot, fires LitebikeFanoutEvent to CCEK subscribers
  - Protocol enum: Http(1) Socks5(2) Tls(3) Dns(4) Json(5) Http2(6) WebSocket(7) Bonjour(8) Upnp(9)
  - IDs 1-7 match litebike taxonomy.rs conceptually; 8-9 are TrikeShed-local extensions

JvmLitebikeBindAdapter
  - The ONLY place that opens AsynchronousServerSocketChannel
  - Reads bytes → ProtocolDetector.detect(head) → listener.accept(protocol, bytes)
  - No HtxReactorElement, no com.sun.net.httpserver, no RfxHttpServerJvm

JvmMulticastAdapter
  - Joins mDNS 224.0.0.251:5353 and SSDP 239.255.255.250:1900 via DatagramChannel
  - SO_REUSEPORT-first fallback for macOS mDNSResponder port conflict
  - Tracks Jobs + MembershipKeys; close() cancels all read loops and drops groups

JvmKanbanServer
  - Daemon entrypoint (--port, --donor)
  - Owns one LitebikeListenerElement; registers Http/Json/Socks5/Tls/Bonjour/Upnp slots
  - HTTP worker consumes httpSlot, hand-parses request line, routes to /api/health|cap|board|submit|donor
  - Bonjour/Upnp consumers parse minimal mDNS/SSDP headers, emit JSON to Json slot
  - No server framework; CCEK fanout all the way down
```

### 8.2 ArticulatedNode (Forge signals and projections)

```
ArticulatedNode
  signalIn: Channel<ForgeSignal> (AppendBlock/UpdateText/DeleteBlock/MoveCard)
  projections: SharedFlow<ForgeDocument>, <KanbanBoard>, <String>
  agents: Map<String, (ForgeSignal) -> Unit>
  fanOutJob: structured concurrency dispatch
```

Signals flow **into** `ArticulatedNode`; projections flow **out** via `SharedFlow`. No dual-mutable truth.
ArticulatedNode is one element. It sits beside `ccek/CCEK.kt`, the definition note, but CCEK is the composition
every asynchronous element follows (§2), not this package or this Forge choreography.

### 8.1c ProcessReactorEndpoint (NUID-authorized exec)

```
ProcessReactorEndpoint  ← ReactorEndpoint (commonMain)
  - Requires Capability.Process on the NUID; rejects other capabilities
  - Verb "exec" → ProcessOperations.exec(command, args)
  - Response verb: "ok" (stdout) when exit==0, "error" (stderr) otherwise
  - Fulfills T12 (Process worker) — wires ProcessOperations SPI into the reactor algebra
  - Lives in userspace/reactor/process/ (commonMain) — platform exec lives in ProcessOperations actuals
```

The endpoint is a thin Capability.Process dispatcher. It does not own a process pool; it is the reactor surface for one-shot exec. Long-lived processes belong to a future worker element on the same NUID/Capability contract.

### 8.3 HTX / htxc (CLI utility)

```
utils/htxc/          ← composite build (includeBuild("../.."))
  - bin/htxc         ← shell launcher, exact arg forwarding, preserves exit code
  - HtxAria2CliArgs  ← aria2-compatible switches (dir/out/split/max-conn/continue/checksum)
  - HtxAria2Engine   ← range/HEAD + chunked download via HtxClientReactorElement
```

---

## 9. Build & Deploy (what you will run)

```bash
# Environment
export JAVA_HOME=$HOME/.sdkman/candidates/java/25.0.4.1-graal
export PATH="$JAVA_HOME/bin:$PATH"

# Full build + test
./gradlew build --console=plain

# Focused test suites
./gradlew jvmTest --tests "borg.trikeshed.dag.*"
./gradlew jvmTest --tests "borg.trikeshed.job.*"
./gradlew jvmTest --tests "borg.trikeshed.collections.multiindex.*"

# GitHub Pages deploy (docs/ is the hosted directory on master)
./gradlew generateForgePages -PforgePagesStages=jvm,js   # bake docs/ (jvm seed + Kotlin/JS bundle)
git add docs && git commit -m "feat: deploy Forge workspace" && git push

# Verify deploy (Pages serves master:/docs directly — dump, commit, push; no CI)
gh api repos/jnorthrup/TrikeShed/pages/builds -X POST && gh api repos/jnorthrup/TrikeShed/pages/builds/latest
```

**Common tasks registered** (`build.gradle.kts`):
- `jvmBenchBenchmark` (and the other `<target>BenchBenchmark` tasks) — kotlinx-benchmark over `src/commonBench`
- `printForgeGallery` — JVM text grid of catalog + blackboard
- `runForgeJvm` — Compose Desktop shell
- `generateForgePages` — static documentation Sync task (stages `jvm`[,`js`,`wasm`] → docs/), not the live Panels runtime
- `runOroborosDaemon` (jvmJar + staged lib, like `utils/oroboros`), `runKanbanHttpServerJvm` (staged classpath) — launchers; `-Pjdwp=PORT[,suspend]` attaches a debugger
- `generateForgeAssets` — bakes `src/commonMain/resources/web/{index.html,styles.css}` into `borg.trikeshed.forge.generated.ForgeAssets` (ByteArray chunk objects, 5000 bytes each). `ForgeApp.kt` fills the `{{SEED}}`, `{{STYLES}}`, `{{GALLERY}}` and `{{BUNDLES}}` slots; browser code is supplied by the compiled Kotlin bundles, not a generated `scriptJs` field.

---

## 10. Reading / Recovery Paths (where to look next)

| Need | Files |
|------|-------|
| Algebra cheat sheet | `PRELOAD.md`, `src/README.md`, `lib/Join.kt`, `lib/Series.kt` |
| Job Nexus end-to-end | `JobSupervisorElement.kt`, `JobReducer.kt`, `JobNexusFactory.kt`, `JobNexusBindings.kt` |
| Rete rule engine | `dag/ReteNetwork.kt`, `dag/Rete*.kt`, `dag/BlackboardDag*.kt` |
| Schema → Confix plan | `resources/confix/job-nexus.schema.json`, `ConfixFacetPlan.kt`, `ConfixKit.kt` |
| Couch projections | `couch/CouchStore.kt`, `couch/*Projection.kt`, `couch/ConfixRepositoryView.kt` |
| COW B+Tree | `collections/btree/*`, `JobRepository.kt`, `JobCheckpoint.kt` |
| MultiIndex | `collections/multiindex/*.kt`, `collections/associative/trie/RadixTree.kt` |
| Forge surfaces | `forge/ForgeDoc.kt`, `forge/ForgeBoardFSM.kt`, `forge/ForgeKanbanIngest.kt`, `forge/ForgePersistenceScript.kt` |
| Reactor / choreography | `userspace/reactor/MuxReactorElement.kt`, `context/AsyncContextElement.kt`, `userspace/FunctionalUringFacade.kt` |
| NUID / CCEK fanout | `context/nuid/Nuid.kt`, `context/nuid/NuidFanoutElement.kt` |
| Litebike listener | `litebike/LitebikeListenerElement.kt`, `litebike/ProtocolDetector.kt`, `litebike/taxonomy/Taxonomy.kt`, `jvmMain/litebike/JvmLitebikeBindAdapter.kt`, `jvmMain/litebike/JvmMulticastAdapter.kt`, `jvmMain/litebike/JvmKanbanServer.kt` |
| Blackboard-as-cursor | `blackboard/BlackboardSurface.kt`, `parse/confix/Confix.kt`, `parse/confix/ConfixKit.kt` |
| ManimWM RTS camera | `forge/blackboard/ForgeBlackboardCamera.kt`, `forge/blackboard/ForgeBlackboardInteraction.kt`, `manimwm/` |
| Transport / HTX | `htx/Htx*.kt`, `cli/htx/HtxAria2*.kt` |
| Process reactor | `userspace/reactor/process/ProcessReactorEndpoint.kt`, `userspace/nio/channels/spi/ProcessOperations.kt` |
| Gallery / Pages | `forge/gallery/*.kt`, `ForgeApp.kt`, `resources/web/`, `build.gradle.kts` (`generateForgeAssets`, `generateForgePages`) |

---

## 11. Common Pitfalls (don't relearn these)

| Pitfall | Symptom | Fix |
|---------|---------|-----|
| `Series[T]` vs `MatchGroupCollection.get` collision | `Unresolved reference … receiver type mismatch` | `import borg.trikeshed.lib.get` + `import borg.trikeshed.lib.size` (or `.b(i)` for raw) |
| CursorDriven empty-page placeholder child | `first()` returns empty TEXT block | filter by `kind` (`HEADING_1`, `BULLET`) or add `pageHeading(state)` helper |
| Compose Desktop import fragility | 70-80 import lines; patch breaks | prefer `git checkout <file>` + tiny patches, or `write_file` full rewrite |
| Coroutine polling in `runBlocking` + `Dispatchers.Default` | Only 1 of N events fires | Replace with `Channel<T>` — `trySend` / `for (item in channel)` |
| Dual-truth (Kotlin state + JS mutation) | Silent fork | One runtime authoritative (JVM); other mirrors via reactor/event channel |
| Orphaned submodule (gitmode 160000, no .gitmodules) | CI checkout fails silently | `git rm --cached <path>` |
| `build.gradle.kts` checkout from ref | Local commits lost | Never `git checkout <ref> -- build.gradle.kts` |
| `rm -rf` untracked `??` dirs | Sibling Jules jobs destroyed | Never — they are active work, not stubs |
| macOS mDNS bind with only `SO_REUSEADDR` | `EADDRINUSE` on port 5353 | Try `SO_REUSEPORT` first (runCatching), fall back to `SO_REUSEADDR` |
| `Random.Default` / `nextBits` in commonMain | Native compile failure | Use `Random(0L)` + `nextInt(0, 256)` — KMP-safe |
| `System.currentTimeMillis()` in commonMain | Deprecated / KMP-unsafe | Use `kotlinx.datetime.Clock.System.now().toEpochMilliseconds()` |
| `@Volatile` / `synchronized` in commonMain | KMP compile failure | Use `Mutex` + `withLock` — kotlinx-coroutines is KMP-safe |
| `Charsets.US_ASCII` in commonMain | JVM-only constant | Use `CharArray(n) { bytes[i].toInt().toChar() }.concatToString()` |
| `for (msg in channel)` on `Channel<T>` | Ambiguous iterator / compile error | Use `while (true) { val msg = slot.consume() }` or `channel.consumeEach { }` |
| `runCatching { subscriber.javaClass.methods... }` in commonMain | `javaClass` unresolved on JS/Wasm | Use explicit interface (`LitebikeFanoutEventSink`), no reflection |
| `toSortedMap()` on `groupBy` result | JVM-only stdlib | Use `.keys.sorted()` explicitly |
| `String(bytes, 0, len, charset)` in commonMain | JVM-only constructor | Decode via `CharArray` + `concatToString()` |
| `HtxReactorElement` used as server listener | Exchange-only, does not bind | Use `LitebikeListenerElement` + `JvmLitebikeBindAdapter` — Htx is client-side only |
| `com.sun.net.httpserver` for Kanban server | Framework dependency, not CCEK | Hand-rolled HTTP worker on `LitebikeListenerElement` slot — zero framework |
| Parallel DTO truth (`ForgeAppState` vs Confix doc) | Dual-truth seam, silent fork | Single JSON file → `confixDoc()` → `Cursor` → `BlackboardSurface.project()` — one canonical source |

---

## 12. Contribution Contract (how work lands)

1. **Vertical slice** — failing contract test → minimal production wiring → adjacent/full verification.
2. **Exclusive file ownership** — Jules tasks declare owned paths + forbidden paths; no overlap.
3. **No libs/ references** — root-only, composite builds consume via `includeBuild("../..")`.
4. **No FFI / no Rust linkage** — litebike is conceptual inspiration only; ports are clean-room Kotlin with TrikeShed-local conventions.
5. **Pre-commit** — `git diff --check`, verify no `kotlinx-serialization-json/cbor` dependencies or frontend usage on any target (including JVM), run focused tests.
6. **Evidence** — real test output, generated artifact proof (HTML/WASM), branch + PR with exact commands.

---

## 13. Quick Start Checklist for Day 1

```bash
# 1. Toolchain
sdk install java 25.0.4.1-graal
sdk use java 25.0.4.1-graal
./gradlew --version   # Gradle 9.6.1

# 2. Read the algebra
cat PRELOAD.md
cat src/README.md

# 3. Run a focused test
./gradlew jvmTest --tests "borg.trikeshed.lib.JoinTest" --console=plain

# 4. Inspect the Job Nexus spine
cat src/commonMain/kotlin/borg/trikeshed/job/JobSupervisorElement.kt
cat src/commonMain/kotlin/borg/trikeshed/job/JobReducer.kt
cat src/commonMain/kotlin/borg/trikeshed/job/JobNexusFactory.kt

# 5. Inspect the gallery catalog without starting a server
./gradlew printForgeGallery
```

---

## Goals and ideals (original notes)

I've also written ideas that describe (some) goals and ideals of the library:  

* [x] strongly immmutable Join aka Pair,Twin,Series aka Array,Series2, Cursors, are all typealiases of Join
    * extending the language through index and other operators happens as a sideeffect of testing new expression
      economies.

    - `myseries[4,3,2,1]` will provide a mapped Series in any order specified, even dupes. similar range indexes are
      available for other types
    - `myseries<T>[(T)->Boolean]` is a shorthand filter expression
    - "banana".toSeries() / 'n' would split series into `s_['ba','a','a']`
    - combine(Series...), and join(Cursor...) will concatenate and widen respectively with underlying binary-search
      index remapping on y,x axis respectively where Cursors are concerned.
    - a handful of nonstandard symbols are used to hint the code for a quick read
        * _l,_a,_s,_m util objects provide e.g. `_l[1,2,3]` for a kotlin List; s_[] is a Series
            * CharSeries is a Series<Char> with ByteBuffer token manipulation methods
            * a LongSeries<T> exists to enable 64 bit indexing e.g. file-IO random access virtualization and other large
              contiguous or sparse things
            * some symbol liberties:
                - `(myseries as Series<T>)` __α__ `{it:T-> foo(it)}` is an infix, lazy .map analog of a series
                - `(myseries as Series<T>).`\`▶\` visually noticable forward-iterator accessor denoting kotlin stdlib
                  collections/functional facade for a given purpose, typically filters, maps, or folds
                - left identity anchors, respectively __\`↺\`__ e.g. "columnname".\`↺\` to functionalize a constant or
                  other
                  value in situations where sometimes a lambda might be generative but constant can be distinctly picked
                  out
                  from in the code

* [x] Cursor lazy and memory-resident Dataframes lending strongly typed columns, with names, splittability,
  combinability, transforms,

* [x] ISAM Columnar Dataframes Storage @see http://github.com/jnorthrup/columnar
    - now with a native port. the jvm rewrite of columnar is also a full rewrite, streamlined and simplified.
    - the kotlin-native ISAM uses linux mmap with readonly memory, compatible with macOS posix until liburing integration.
    - the columnar project has a lot more bells and whistles and is battle hardened
    - the default construction of an IsamVolume are tested to be correct in a single threaded environment
        - [x] the JVM version employs a lock-seek-read-unlock strategy
        - [x] the native version uses [linux] `mmap` with readonly memory.
            - [x] in practice this is compatible with macOS posix until you look into liburing integration, so the uring
              attempt was made a separate linux-only class from the IsamVolume
            - [x] the posix code holds up well under mingw however the mmap calls are significantly different so this
              may warrant a seperate lock-seek-read-unlock strategy for windows, or someone with ambition to port the
              mmap calls (resolved by MingwIsamOperations using seek-read-write)

* [x] Duck-typing CSV-Cursor which includes varchar
  width sizing and narrowing numerical of types and float/integer detection on imported columns. supports
  explicit ISAM transcription on initial scan. heap stores only index to first records for CSV cursors.


* [x] JSON indexer/reifier/path-selector written for simplicity and speed. This is not a serdes library.
    * ~300 lines at time of writing this. no external deps. no reflection.
    * JsonParser.index(Series<Char>) will return a JsElement with CharSeries segments of the top level element.  
      each segment is the complete json object, array, or value including the open/close brackets to recreate
      the json and act as discriminators for the type of the segment.
        * optional depth list param will record how deep each segment is during the single-level scan of the input
        * optional field cutoff param will parse only the first n fields of the top level element. A very specific
          tabular use case drives this and the unparsed elements all come back in one abandoned segment with undefined
          behavior
    * JsonParser.reify(Series<Char>) parse and return the expression as nested maps and arrays and values
        * Js Arrays return as Series<Any?>, Js Objects return as Map<String,Any?> ; all Js Values return as Any?
        * for better or worse, non-string ParseDoubleOrNull not only does a cheap withotu string allocation costs but is
          also the source of parsed nulls when the Double parser falls through.
    * JsonParser.jsPath(Series<Char>,JsPath) ~~ghetto jq~~ will traverse the index to the depth of the path provided.
        * JsPathElement is an Either<String,Int> created by List<*>::toJsPath() extension function
        * optional reified param will return the value at the path reified as a kotlin type else just a segment JsIndex
        * String keys will abort on Arrays but Int keys will fetch the nth index from either a json object or Array


* [x] linux-biased Posix IO utils exist for kotlin-common, jvm, and native (linux only)
    * [x] IO-Uring has been brought in and many tests ported, but not applied knowledgably as yet nor updated to keep
      current with liburing.


* [x]  a handful of missing kotlin-common collections are scattered about, these would be about as warrantable as the
  unit
  tests you might find for them.

---

*End of concept map. When you land a change, update the relevant section above — this doc is the maintenance lineage.*


# build

Toolchain via SDKMAN (preferred when its broker — JFrog — is behaving; it has
had outages, and the Oracle-direct fallback below covers those):

```sh

set -e
export SDKMAN_DIR="$HOME/.sdkman"

if [[ ! -s "$SDKMAN_DIR/bin/sdkman-init.sh" ]]; then
curl -s "https://get.sdkman.io?ci=true" | bash
fi

set +u
source "$SDKMAN_DIR/bin/sdkman-init.sh"

sdk install java 25.0.4.1-graal || echo 'feed down? use the Oracle-direct path in the next section'
sdk install kotlin 2.4.20
sdk install gradle 9.7.0
hash -r
set -u

```

### Linux without SDKMAN (SDKMAN's GraalVM feed has gone dead before)

Download Oracle GraalVM straight from Oracle and lay it into the same
`JAVA_HOME` the build expects. glibc distros (Debian/Ubuntu/Fedora):

```sh
set -e
mkdir -p "$HOME/.sdkman/candidates/java"
curl -fL https://download.oracle.com/graalvm/25/latest/graalvm-jdk-25_linux-aarch64_bin.tar.gz -o /tmp/graalvm.tgz
# x86_64 instead: https://download.oracle.com/graalvm/25/latest/graalvm-jdk-25_linux-x64_bin.tar.gz
mkdir -p "$HOME/.sdkman/candidates/java/25.0.4.1-graal"
tar xzf /tmp/graalvm.tgz -C "$HOME/.sdkman/candidates/java/25.0.4.1-graal" --strip-components=1
ln -sfn 25.0.4.1-graal "$HOME/.sdkman/candidates/java/current"

export JAVA_HOME="$HOME/.sdkman/candidates/java/25.0.4.1-graal"
export PATH="$JAVA_HOME/bin:$PATH"
java -version   # Oracle GraalVM 25.0.4+7.1
```

musl distros (Alpine): the Oracle binaries are glibc-linked and will NOT run
under plain musl or gcompat. Extract a glibc sidecar and shim the JVM tools
through its loader — this is the verified recipe:

```sh
set -e
apk add --no-cache binutils curl

# 1. GraalVM, same layout as above
curl -fL https://download.oracle.com/graalvm/25/latest/graalvm-jdk-25_linux-aarch64_bin.tar.gz -o /tmp/graalvm.tgz
mkdir -p "$HOME/.sdkman/candidates/java/25.0.4.1-graal"
tar xzf /tmp/graalvm.tgz -C "$HOME/.sdkman/candidates/java/25.0.4.1-graal" --strip-components=1
ln -sfn 25.0.4.1-graal "$HOME/.sdkman/candidates/java/current"

# 2. glibc sidecar (Debian libc6, extracted to /opt/glibc — no base-image swap)
curl -fL https://deb.debian.org/debian/pool/main/g/glibc/libc6_2.43-5_arm64.deb -o /tmp/glibc.deb
# x86_64: .../libc6_2.43-5_amd64.deb
mkdir -p /tmp/libc /opt/glibc
cd /tmp && ar x /tmp/glibc.deb && tar xf data.tar.xz -C /tmp/libc
cp -a /tmp/libc/usr/lib/aarch64-linux-gnu/* /opt/glibc/
cp -a /tmp/libc/usr/lib/ld-linux-aarch64.so.1 /opt/glibc/   # x86_64: ld-linux-x86-64.so.2

# 3. Shim every JVM launcher through the glibc loader
G="$HOME/.sdkman/candidates/java/25.0.4.1-graal/bin"
LD=/opt/glibc/ld-linux-aarch64.so.1   # x86_64: /opt/glibc/ld-linux-x86-64.so.2
for b in java javac jar keytool; do
  [ -f "$G/$b" ] && [ ! -f "$G/$b.real" ] && mv "$G/$b" "$G/$b.real"
  printf '#!/bin/sh\nexec %s --library-path /opt/glibc %s/%s.real "$@"\n' "$LD" "$G" "$b" > "$G/$b"
  chmod +x "$G/$b"
done

# 4. Persist and verify
export JAVA_HOME="$HOME/.sdkman/candidates/java/25.0.4.1-graal"
export PATH="$JAVA_HOME/bin:$PATH"
java -version   # Oracle GraalVM 25.0.4+7.1 — verified working on Alpine aarch64
```

kotlin/gradle SDKMAN installs are unaffected by the feed outage; when SDKMAN
itself is unreachable, pin them by hand the same way or use each project's
official installer — the build only needs `JAVA_HOME` (gradlew); every other
version is pinned in `build.gradle.kts` (kotlin comes from the build, not the
toolchain).

## Build, in anger

For anyone who doesn't want to know Kotlin lore, doesn't care that `Join<A,B>` is
standing in for half the type system above, and just needs this thing to compile,
test, and run today:

```sh
git clone https://github.com/jnorthrup/TrikeShed && cd TrikeShed

export JAVA_HOME="$HOME/.sdkman/candidates/java/25.0.4.1-graal"
export PATH="$JAVA_HOME/bin:$PATH"

# JVM compilation checkpoint only; this does not verify JS/WASM/native or runtime behavior.
./gradlew jvmMainClasses --console=plain

# One real, fast test, to confirm the toolchain (not just the compiler) works:
./gradlew jvmTest --tests "borg.trikeshed.lib.JoinTest" --console=plain

# The daemon (Couch-shaped store + Graal console + VM host), foreground.
# Open /panels at the address it reports for the live construction surface.
./gradlew runOroborosDaemon --console=plain
```

There is no framework here — no Spring, no DI container, no annotation
processors, no generated code you can't read in the same file it's used. It's
Gradle + the Kotlin/JVM compiler + hand-rolled HTTP and NIO, full stop. If
`jvmMainClasses` is green, the JVM half of the tree compiles; that is the only
claim that checkpoint supports. Verify the affected targets and behavior separately.
`focusedTransportSlice` no longer changes test exclusions: its conditional block
is empty. Neither source nor test exclusions are permitted by `PRELOAD.md`.

If you're here because someone handed you this repo and said "just get it
running," the three checks above are the starting path: JVM compilation, one test,
then the live daemon. They are not a cross-target completion gate. The rest of
this document is for when you
want to know *why* it's shaped this way — start with [§1 Kernel
Algebra](#1-kernel-algebra-the-mental-model) and `PRELOAD.md`.

<img width="1168" height="784" alt="image" src="https://github.com/user-attachments/assets/8af71944-b802-4a2d-883d-7e25208cbc5f" />
