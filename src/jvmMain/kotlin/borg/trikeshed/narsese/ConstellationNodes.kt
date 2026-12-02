package borg.trikeshed.narsese

import borg.trikeshed.parse.reify
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.parse.jsonOf

import borg.trikeshed.collections.bits.RoaringSeries
import borg.trikeshed.graal.ConfixBlackboard
import borg.trikeshed.graal.subvm.CoreNlpRuntime
import borg.trikeshed.cas.SectionShelf
import borg.trikeshed.kif.KifKnowledgeBase
import borg.trikeshed.job.CasStore
import borg.trikeshed.job.BoundedCasReader
import borg.trikeshed.job.ContentId
import borg.trikeshed.job.CanonicalCbor
import borg.trikeshed.lcnc.CurationReviewCandidate
import borg.trikeshed.lcnc.CorpusOntologyNode
import borg.trikeshed.lcnc.LcncNodeRunner
import borg.trikeshed.ontology.CorpusOntology
import borg.trikeshed.ontology.SumoClassId
import borg.trikeshed.ontology.SumoCorpus
import borg.trikeshed.lib.*
import borg.trikeshed.rdf.RdfGraph
import borg.trikeshed.rdf.RdfQuad
import borg.trikeshed.rdf.RdfTerm
import borg.trikeshed.rdf.RdfVocab
import borg.trikeshed.rdf.TurtleRdf
import java.io.File
import java.lang.System
import borg.trikeshed.agent.modelmux.Airgap
import kotlinx.coroutines.sync.withLock

/**
 * `book.curate` and `constellation.join`: a book's text becomes a frozen [Book] (sections, statements,
 * support), and books join a named [Constellation] whose summaries land on the blackboard under
 * `constellation/<name>/…`. Books freeze to `<stateDir>/constellations/books/<book>.json`; a
 * constellation is its member list, `<stateDir>/constellations/<name>.members`.
 */
class ConstellationNodes(private val stateDir: File, private val blackboard: ConfixBlackboard, private val bank: KifKnowledgeBase? = null,
                         /** The daemon's live rete: sense rules minted before the rows replaced them are retracted from it. */
                         private val liveRete: CausalityReteElement? = null,
                         private val bert: BertSenseElement? = null,
                         private val files: borg.trikeshed.userspace.nio.file.spi.FileOperations =
                             borg.trikeshed.userspace.nio.file.spi.JvmFileOperations(),
                         val decisionProvider: DecisionProvider = DecisionProvider.JEV,
                         private val scope: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.CoroutineScope(
                             borg.trikeshed.userspace.nio.file.spi.fileIoContext),
                         private val owner: ConstellationNodes? = null,
                         private val modelIdentity: String? = null,
                         namespace: String? = null,
                         private val cas: CasStore? = null,
                         /** Host-only fresh corpus parsing selection; reduced parsing does not support retained snapshots. */
                         val corpusParserProfile: CoreNlpRuntime.Profile = CoreNlpRuntime.Profile.FULL) {
    private val wiki = File(stateDir, "wiki")
    val root = File(stateDir, "constellations").apply { mkdirs() }
    private val books = File(root, "books").apply { mkdirs() }
    private val live = HashMap<String, Constellation>()
    val decisionNamespace = namespace ?: namespaceOf(decisionProvider)
    private val tableSuffix = if (decisionProvider == DecisionProvider.JEV) "jev" else decisionNamespace
    private val bertCorpus = BertSenseCorpus(files, books.absolutePath, tableSuffix)
    private val sensePrefix = if (decisionProvider == DecisionProvider.JEV) "senses" else "senses.$decisionNamespace"
    private val decisionModel = modelIdentity ?: modelOf(decisionProvider)

    private fun modelOf(provider: DecisionProvider): String = if (provider == DecisionProvider.JEVA)
        scope.coroutineContext[JevaElement]?.metadata?.get("model_identity")?.toString() ?: provider.model
        else provider.model

    private fun namespaceOf(provider: DecisionProvider): String = provider.namespace +
        (scope.coroutineContext[JevaElement]?.takeIf { provider == DecisionProvider.JEVA }
            ?.let { "-${cid(it.config.identity + "\u0000" + modelOf(provider))}" } ?: "")

    val curation = CurationElement(scope)
    init { scope.coroutineContext[JevaElement]?.retain(curation) }

    private val providers = HashMap<String, ConstellationNodes>()
    private var draining = false
    private var drained = false

    private fun admitting(): Boolean {
        val family = owner ?: this
        return synchronized(family.providers) { !family.draining && !family.drained }
    }

    /** A queued ingest retains this immutable provider and its own judgment stores. */
    fun forProvider(provider: DecisionProvider): ConstellationNodes =
        providerNodes(provider, namespaceOf(provider), modelOf(provider))

    private fun providerNodes(provider: DecisionProvider, namespace: String, model: String, reading: Boolean = false): ConstellationNodes {
        owner?.let { return it.providerNodes(provider, namespace, model, reading) }
        return synchronized(providers) {
            check(!drained && (!draining || reading)) { "Curation is draining" }
            if (namespace == decisionNamespace) this else providers.getOrPut(namespace) {
                ConstellationNodes(stateDir, blackboard, bank, liveRete, bert, files, provider, scope, this, model, namespace, cas, corpusParserProfile)
            }
        }
    }

    /**
     * A book with a committed selection keeps its identity: Kali being available does not rescore it. A selection Kali itself
     * made does not hold the run on the MLX worker: it is the identity the run would rise to, and a run that mixed such books
     * with unscored ones used to go to the MLX worker, which Kali scoring never starts, and wait out its deadline on every question.
     */
    fun unscored(names: List<String>): Boolean {
        val held = kali?.identity
        return names.none { name ->
            val selection = File(books, "${safe(name)}.decision.json").takeIf { it.isFile } ?: return@none false
            held == null || reifyMap(selection.readText())["model"] != held
        }
    }

    /** The operator's Kali lane, when the switch is on, and the identity it answers under. */
    private val kali: JevaKali? get() = scope.coroutineContext[JevaElement]?.kali

    /** The Kali node (its own namespace and model identity) when Kali is admitted now and this ask may rise to it or is held by it. */
    private suspend fun kaliNodes(provider: DecisionProvider, rising: Boolean): ConstellationNodes? {
        val lane = kali?.takeIf { provider == DecisionProvider.JEVA } ?: return null
        if (!(rising || decisionModel == lane.identity) || !lane.admitted()) return null
        val element = requireNotNull(scope.coroutineContext[JevaElement])
        return providerNodes(provider, provider.namespace + "-" + cid(element.config.identity + "\u0000" + lane.identity), lane.identity)
    }

    /** Reading an ingested book uses its committed judgments, even when the provider is now offline. */
    fun forBook(name: String): ConstellationNodes {
        val selection = File(books, "${safe(name)}.decision.json").takeIf { it.isFile }
            ?.let { reifyMap(it.readText()) } ?: return this
        val provider = DecisionProvider.of(selection["provider"] as? String)
        val namespace = requireNotNull(selection["namespace"] as? String)
        require(namespace == provider.namespace || namespace.startsWith(provider.namespace + "-"))
        require(namespace.all { it.isLetterOrDigit() || it in "-_." })
        return providerNodes(provider, namespace, selection["model"]?.toString() ?: provider.model, reading = true)
    }

    private fun forBook(name: String, provider: String?): ConstellationNodes {
        val saved = forBook(name)
        val selected = provider?.let(DecisionProvider::of) ?: return saved
        return if (saved.decisionProvider == selected) saved else forProvider(selected)
    }

    fun scoring(): List<Map<String, Any?>> {
        owner?.let { return it.scoring() }
        return synchronized(providers) { listOf(this) + providers.values }.flatMap { it.scored.values.toList() }
    }

    suspend fun drain() {
        owner?.let { return it.drain() }
        synchronized(providers) { draining = true }
        val joined = HashSet<ConstellationNodes>()
        while (true) {
            val children = synchronized(providers) {
                (listOf(this) + providers.values).filter { it !in joined }.also { if (it.isEmpty()) drained = true }
            }
            if (children.isEmpty()) break
            for (child in children) child.curation.stopAdmission()
            for (child in children) { child.curation.drain(); joined.add(child) }
        }
        scope.coroutineContext[JevaElement]?.drain()
        bert?.drain()
    }

    private suspend fun requireDecisionAccess() { if (decisionProvider.remote) Airgap.requireRemote() }

    private suspend fun decisionKey(): String {
        requireDecisionAccess()
        if (!decisionProvider.requiresKey) return ""
        return kotlinx.coroutines.currentCoroutineContext()[borg.trikeshed.userspace.reactor.MuxReactorElement]
            ?.keyMux()?.get(decisionProvider.keyName)?.takeIf { it.isNotBlank() }
            ?: error("${decisionProvider.keyName} is not set")
    }

    /** Validate the selected provider before an explicitly selected ingest starts extracting. */
    suspend fun ingestAccess(provider: DecisionProvider = decisionProvider, rising: Boolean = true): ConstellationNodes =
        kotlinx.coroutines.withContext(scope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
        // Kali's identity has its own namespace and judgments; a node already held by MLX does not rise to it mid-book (rising = false).
        kaliNodes(provider, rising)?.let { return@withContext it.also { node -> node.decisionKey() } }
        if (provider == DecisionProvider.JEVA) {
            val local = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[JevaElement]) { "Jeva runtime is unavailable" }
            val status = local.availability()
            check(status["available"] == true) { status["error"]?.toString() ?: "Jeva runtime is unavailable" }
        }
        // Work admitted before drain may still ask within its already resolved provider lane.
        (if (provider == decisionProvider && namespaceOf(provider) == decisionNamespace) this@ConstellationNodes else forProvider(provider))
            .also { it.decisionKey() }
    }

    /** Explicit provider selection admits and awaits that book's judgments as part of ingest. */
    suspend fun ingestScore(name: String) = kotlinx.coroutines.withContext(scope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
        val selected = ingestAccess()
        selected.score(selected.decisionKey(), listOf(name))
    }

    /** Release inference storage after intake settles; curation lanes and committed readings stay available. */
    suspend fun releaseDecision() {
        scope.coroutineContext[JevaElement]?.release()
    }

    /** BERT annotates the existing reading; it neither creates Jev tables nor mints NARS observations. */
    suspend fun bertReading(name: String, reading: List<Map<String, Any?>>, evidenceBooks: List<String>,
                            evidence: Series<BertSenseLabel>? = null): List<Map<String, Any?>> {
        val lane = bert ?: return reading
        val targets = reading.flatMap { sentence ->
            (sentence["concepts"] as? List<*>).orEmpty().mapNotNull { c ->
                val lemma = (c as? Map<*, *>)?.get("lemma") as? String ?: return@mapNotNull null
                val menu = senseOptions(lemma)
                if (menu.size < 2) return@mapNotNull null
                val token = BertToken(lemma, sentence["text"] as String)
                BertSenseQuery(cid("$name\u0000${token.sentence}\u0000$lemma"), token, menu.toSeries())
            }
        }.distinctBy { it.token }
        val labels = evidence ?: bertCorpus.labels(evidenceBooks.distinct().map(::safe).toSeries(), targets.map { it.token.lemma }.toSet())
        val answers = HashMap<BertToken, Pair<BertSenseReading, Int>>()
        for (batch in targets.chunked(128)) {
            val result = lane.read(batch.toSeries(), labels)
            batch.forEachIndexed { i, q -> answers[q.token] = result to i }
        }
        return reading.map { sentence ->
            sentence + ("concepts" to (sentence["concepts"] as? List<*>).orEmpty().map concepts@ { value ->
                val concept = value as? Map<*, *> ?: return@concepts value
                val token = BertToken(concept["lemma"].toString(), sentence["text"] as String)
                val (read, ordinal) = answers[token] ?: return@concepts concept
                val answer = read.results[ordinal]
                LinkedHashMap<Any?, Any?>(concept).apply {
                    // A repeated reading must not present an earlier prediction as a new supported choice.
                    if (concept["by"] == "bert") {
                        val original = concept["read"]
                        put("class", original)
                        put("is", original?.toString()?.let { SumoCorpus.classifier.classId(it)?.value }
                            ?.let(::lineage).orEmpty())
                        remove("by"); remove("read")
                    }
                    // A reading no model made (no model, no error, no sense, no neighbors) is the absence of a BERT block, not a
                    // block saying so: 74,139 of 74,139 sampled blocks of the live forge were this one placeholder, 66% of its readings.
                    val none = read.model == null && read.error == null && answer.sense == null &&
                        answer.status == BertSenseStatus.InsufficientEvidence && answer.neighbors.size == 0
                    if (!none) put("bert", mapOf("model" to read.model, "status" to answer.status.name, "error" to read.error,
                        "scopeBooks" to evidenceBooks, "sense" to answer.sense,
                        "neighbors" to answer.neighbors.view.map { neighbor -> mapOf(
                            "source" to neighbor.evidence.source, "table" to neighbor.evidence.table,
                            "sense" to neighbor.evidence.sense, "cosine" to neighbor.cosine) }))
                    answer.sense?.let { sense -> SumoCorpus.classifier.classId(sense)?.value?.let { id ->
                        put("read", concept["read"] ?: concept["class"])
                        put("class", sense); put("is", lineage(id)); put("by", "bert")
                    } }
                }
            })
        }
    }

    /**
     * What words denote where: the sense rows Jev's judgments of CoreNLP's nouns fill, kept beside the books. The
     * per-class memory they replace (`senses.bag`) is not read; the rows are primed from the Jev tables themselves.
     */
    private val senseFile = File(root, "$sensePrefix.rows")
    @Volatile private var mem: SenseMemory? = null
    private val memLock = Any()
    /** Bumped whenever the sense memory changes, so a section read before it is read again. */
    @Volatile private var senseEpoch = 0L

    /**
     * The sense memory as last saved, else primed from every Jev table already answered. Books loaded while it primes
     * are typed without it, so they are loaded again once it stands.
     */
    private fun memory(): SenseMemory = if (!SENSES_ENABLED) SenseMemory() else mem ?: synchronized(memLock) {
        // Loaded or primed, the memory is traced once: the caps always answer to the rows as they stand.
        mem ?: (if (senseFile.isFile) senseFile.bufferedReader().useLines { SenseMemory.read(it) } else SenseMemory().also { prime(it); save(it) })
            .also { trace(it) }
            .also { mem = it; replant(); senseEpoch++; synchronized(loaded) { loaded.clear() }; live.clear() }
    }
    private val forge = borg.trikeshed.common.Path(stateDir.absolutePath)
    /** The caps the rows stood in at the last trace, condition → class, as [capsFile] holds them across restarts. */
    private val caps = HashMap<String, String>()
    private val capsFile = File(root, "$sensePrefix.caps")
    /** Every cap a row entered, rolled to or left, in trace order. */
    private val traceFile = File(root, "$sensePrefix.trace")
    /** The local tree over SUMO's: where the sense rows come to focus, rebuilt whenever the rows change. */
    @Volatile private var tree = ConceptTree(null)

    /** The overlay as of now. */
    private fun replant() { tree = ConceptTree(mem) }

    fun register(runners: MutableMap<String, LcncNodeRunner>) {
        runners[CURATE] = curate
        runners[SNAPSHOT] = snapshot
        cas?.let { CorpusOntologyNode.register(runners, it) }
        runners[JOIN] = join
        runners[RENDER] = render
        runners[WIKI_READ] = wikiRead
        runners[ASK] = ask
        runners[SETTLE] = settle
        // rdf.select is commonMain (RdfSelectNode in PureNodes.registry), planned by SparqlQuery over a QuadStore.
        runners[BRIEF] = brief
        runners.putAll(IngestStages.registry({ parser, texts ->
            val profile = CoreNlpRuntime.Profile.entries.firstOrNull { it.id == parser }
                ?: throw IllegalArgumentException("${IngestStages.TYPE}: no parser $parser; the parsers are ${CoreNlpRuntime.Profile.entries.map { it.id }}")
            CoreNlpRuntime(profile).use { nlp -> texts.map(nlp::analyze) }
        }, { c, nouns, known ->
            bearerClass(c, nouns.toList(), known.fold(RoaringSeries.EMPTY) { acc, id -> acc or SumoCorpus.closure(id) })
        }, { name -> constellation(name).bearing.keys.toSet() }, { c -> rdf(c) }, { id -> if (id < 0) "" else SumoCorpus.classifier.className(SumoClassId(id)) }))
    }

    /**
     * `constellation.brief`: the frontier as an outcome summary for the model-driven wiki passes
     * (`wiki.propose`'s `summary`): conflicts with the sections stating each side, open premises as
     * questions with the norms waiting on them, and restated norms with their truth. Deterministic:
     * the same constellation yields the same text, so its cid identifies the state it describes.
     */
    private val brief = LcncNodeRunner { node, _ ->
        val name = node.params["constellation"]?.takeIf { it.isNotBlank() } ?: error("constellation.brief: name the constellation")
        val c = constellation(name)
        fun sections(id: Int) = c.support[id].toIntArray().take(SECTIONS_PER_NORM)
            .joinToString("; ") { g -> sectionRef(c, g).let { "${it["book"]}: ${it["section"]}" } }
        val conflicts = c.conflicts()
        val open = c.open()
        val restated = c.restated().sortedByDescending { c.support[it].cardinality }
        // Membership files are retained for recovery and overwrite checks. They do not
        // themselves authorize every saved book to enter the live constellation.
        val accepted = c.books.map { it.name }.toSet()
        val excluded = members(name).filter { it !in accepted }
        val text = buildString {
            appendLine("Constellation '$name': ${c.books.size} books (${c.books.joinToString { it.name }}), ${c.statements.size} norms.")
            if (excluded.isNotEmpty()) appendLine("Excluded saved members (unavailable, identity mismatch, or require reviewed relationships): ${excluded.joinToString()}.")
            if (conflicts.isNotEmpty()) {
                appendLine(); appendLine("Conflicts (opposed force on one proposition):")
                for ((x, y) in conflicts.take(SAMPLE)) {
                    appendLine("- ${c.statements[x].sentence} [${sections(x)}]")
                    appendLine("  vs ${c.statements[y].sentence} [${sections(y)}]")
                }
            }
            if (open.isNotEmpty()) {
                appendLine(); appendLine("Open premises (no joined book states them):")
                for ((p, ids) in open.entries.sortedByDescending { it.value.cardinality }.take(SAMPLE))
                    appendLine("- ${question(p)} gates: " + ids.toIntArray().joinToString("; ") { c.statements[it].sentence })
            }
            if (restated.isNotEmpty()) {
                appendLine(); appendLine("Restated norms (stated in more than one section):")
                for (id in restated.take(SAMPLE)) {
                    val t = c.truth(id)
                    appendLine("- ${c.statements[id].sentence} f=${"%.2f".format(t.frequency)} c=${"%.2f".format(t.confidence)} [${sections(id)}]")
                }
            }
        }
        // `page=true` publishes the brief as the wiki pattern page the proposer maps a skill to.
        val page = if (node.params["page"] == "true") "patterns/constellation-$name.md".also { rel ->
            File(wiki, rel).apply { parentFile.mkdirs() }.writeText("# Constellation $name\n\n$text")
        } else null
        mapOf("summary" to text, "cid" to borg.trikeshed.job.ContentId.of(text.encodeToByteArray()).value,
            "page" to page, "excludedMembers" to excluded)
    }

    /**
     * `constellation.settle`: board items in (`board.get`'s json), `kanban.move` commands out: each
     * premise card of this constellation whose premise a joined book now states as a fact moves to
     * done, at the card's current revision. Idempotent: a done card yields no command.
     */
    private val settle = LcncNodeRunner { node, inputs ->
        val name = node.params["constellation"]?.takeIf { it.isNotBlank() } ?: error("constellation.settle: name the constellation")
        val board = (inputs["board"] ?: inputs["board?"]) as? Map<*, *> ?: error("constellation.settle: wire board.get's json into board")
        val c = constellation(name)
        val prefix = "constellation/$name/premise/"
        val answered = c.premised.keys.filter { it in c.facts }.map { prefix + it.replace(' ', '_') }.toSet()
        val moves = (board["items"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
            .filter { it["id"]?.toString() in answered && it["status"] != "done" && it["status"] != "archived" }
            .map { item ->
                val rev = (item["revision"] as Number).toLong()
                mapOf("jobId" to item["id"].toString(), "toColumn" to "done", "expectedRevision" to rev,
                    "idempotencyKey" to "${item["id"]}#answered#$rev")
            }
        mapOf("moves" to moves, "count" to moves.size)
    }

    /**
     * `constellation.ask`: the norms a SUMO class holds in a constellation: stated of it, or stated of
     * an ancestor and deduced down is-a, revised with its own evidence. Publishes only unconditional
     * `normHeld` assertions because the global KIF store has no place for this query's premises.
     * Only explicit caller-supplied premise arrays affect applicability; neither sign is verified.
     * The legacy `facts` text is parsed for inspection only and no longer activates a condition.
     */
    private val ask = LcncNodeRunner { node, inputs ->
        val name = node.params["constellation"]?.takeIf { it.isNotBlank() } ?: error("constellation.ask: name the constellation")
        val cls = ((inputs["class"] ?: inputs["class?"])?.toString() ?: node.params["class"])?.takeIf { it.isNotBlank() }
            ?: error("constellation.ask: name the class")
        val sumo = SumoCorpus.classifier
        val id = sumo.classId(cls)?.value ?: SumoCorpus.nounClassId(cls.lowercase()).takeIf { it >= 0 }
            ?: error("constellation.ask: '$cls' is neither a SUMO class nor a mapped noun")
        val c = constellation(name)
        // Legacy text is an unverified candidate source, never a premise in this query.
        val factText = ((inputs["facts"] ?: inputs["facts?"])?.toString() ?: node.params["facts"]).orEmpty()
        val candidates = if (factText.isBlank()) emptySet() else NormClauses.facts(CoreNlpRuntime().use { it.analyze(factText) })
        fun premises(key: String): Set<String> {
            val input = inputs[key] ?: inputs["$key?"] ?: return emptySet()
            val values = input as? List<*> ?: error("constellation.ask: $key must be an array of exact premise strings")
            require(values.size <= 256 && values.all { it is String && it.isNotBlank() && it.length <= 8192 }) {
                "constellation.ask: $key must contain at most 256 nonblank premise strings"
            }
            return values.map { it as String }.toSet()
        }
        val positiveFacts = premises("positiveFacts")
        val negativeFacts = premises("negativeFacts")
        val fired = c.fire(SumoCorpus.closure(id), positiveFacts, negativeFacts)
        val held = c.heldEligible(id, SumoCorpus.closure(id), fired.fires).sortedByDescending { Nal.truthOf(it.belief).confidence }
        fun addresses(ids: RoaringSeries) = ids.toIntArray().map { "constellation/$name/norm/${c.statements[it].id}" }
        fun q(s: String) = "\"" + s.replace("\"", "\\\"") + "\""
        val className = sumo.className(SumoClassId(id))
        val rows = held.map { h ->
            val t = Nal.truthOf(h.belief)
            val via = sumo.className(SumoClassId(h.via))
            if (h.statements.all { c.statements[it].premise == null })
                bank?.assertKif("(normHeld $className ${q(c.predicationNames[h.predication])} $via ${q("%.2f".format(t.frequency))} ${q("%.2f".format(t.confidence))})")
            mapOf("predication" to c.predicationNames[h.predication], "via" to via,
                "frequency" to t.frequency, "confidence" to t.confidence,
                "inherited" to h.inherited?.let { Nal.truthOf(it).let { d -> "%.2f/%.2f".format(d.frequency, d.confidence) } },
                "direct" to h.direct?.let { Nal.truthOf(it).let { d -> "%.2f/%.2f".format(d.frequency, d.confidence) } },
                "norms" to h.statements.map { "constellation/$name/norm/${c.statements[it].id}" })
        }
        mapOf("class" to className, "held" to rows, "count" to rows.size, "facts" to positiveFacts.toList(),
            "positiveFacts" to positiveFacts.toList(), "factsSource" to "caller-assumed-unverified",
            "positiveFactsSource" to "caller-assumed-unverified", "candidateText" to factText, "parsedCandidates" to candidates.toList(),
            "withheldReason" to "parsed-and-legacy-facts-are-unverified", "withheldLegacyFacts" to c.facts.toList(),
            "negativeFacts" to negativeFacts.toList(), "negativeFactsSource" to "caller-assumed-unverified",
            "fires" to addresses(fired.fires), "pending" to fired.pending.mapValues { addresses(it.value) },
            "blocked" to fired.blocked.mapValues { addresses(it.value) }, "conflicted" to fired.conflicted.mapValues { addresses(it.value) })
    }

    /**
     * `wiki.read`: the wiki's pages back as one text, each page opened by a `§ <path>. ` heading line,
     * a recurring shape `book.curate` finds as its sections, so it curates the wiki like any book and a constellation can join
     * it. `pages` lists the page paths with their content ids, so a caller sees which pages changed.
     */
    private val wikiRead = LcncNodeRunner { node, _ ->
        val under = node.params["dir"]?.takeIf { it.isNotBlank() }?.let { File(wiki, it) } ?: wiki
        require(under.canonicalPath.startsWith(wiki.canonicalPath)) { "wiki.read: ${node.params["dir"]} is outside the wiki" }
        val files = under.walkTopDown().filter { it.isFile && it.name.endsWith(".md") }.sortedBy { it.path }.toList()
        val pages = files.map { f ->
            val rel = f.relativeTo(wiki).path
            val body = f.readText()
            Triple(rel, body, borg.trikeshed.job.ContentId.of(body.encodeToByteArray()).value)
        }
        mapOf(
            "text" to pages.joinToString("\n\n") { (rel, body, _) -> "§ $rel. ${body.trim()}" },
            "pages" to pages.map { (rel, _, cid) -> mapOf("page" to rel, "cid" to cid) },
            "count" to pages.size,
        )
    }

    /**
     * True when [book] is curated from [source] (the content id of the text it was read from) and is a member
     * of [constellation]: what an intake needs no second reading for. A book read from other text — the source
     * re-extracted, its streams re-cut — is not held, and its next curation replaces it on join.
     */
    fun holds(constellation: String, book: String, source: String): Boolean = bookFile(book).isFile &&
        sourceFile(book).takeIf { it.isFile }?.readText()?.trim() == source &&
        File(root, "$constellation.members").takeIf { it.isFile }?.useLines { ls -> ls.any { it == book } } == true

    /**
     * [book]'s source was removed: it leaves [constellation]'s members, its saved reading is deleted, and the
     * constellation is rebuilt from the members that remain the next time it is read.
     */
    fun leave(constellation: String, book: String) {
        File(root, "$constellation.members").takeIf { it.isFile }?.let { f ->
            f.writeText(f.readLines().filter { it.isNotBlank() && it != book }.joinToString("") { it + "\n" })
        }
        for (f in listOf(bookFile(book), sourceFile(book), parserMarker(book), File(books, "${safe(book)}.sections.jsonl"))) f.delete()
        readingShelf(book).delete()
        for (suffix in judgmentSuffixes(book).view) SectionShelf(files, File(books, "${safe(book)}.$suffix").absolutePath).delete()
        invalidateSource(book)
    }

    /** The content id of the text a book was curated from, beside the book. */
    private fun sourceFile(name: String) = File(books, safe(name) + ".source")

    /** A book's file stem: its name in file-safe characters. A file name holds 255 bytes, its suffixes and staging copies
     *  included, so past [STEM] characters (a document filed deep in its citers' folders) the stem keeps the name's tail
     *  beside a digest of the whole name. */
    private fun safe(name: String): String {
        val s = name.replace(Regex("[^A-Za-z0-9._-]+"), "-")
        return if (s.length <= STEM) s else cid(name).take(16) + "-" + s.takeLast(STEM - 17)
    }
    private fun bookFile(name: String) = File(books, safe(name) + ".json")

    /** Every provider/configuration's active tables must leave with an obsolete source revision. */
    private fun judgmentSuffixes(name: String): Series<String> {
        val prefix = "${safe(name)}."
        val base = DecisionProvider.entries.map { it.tableSuffix }
        val held = books.listFiles { f -> (f.isDirectory || f.name.endsWith(SectionShelf.PACK)) && f.name.startsWith(prefix) && !f.name.endsWith(".history") }
            .orEmpty().map { it.name.removePrefix(prefix).removeSuffix(SectionShelf.PACK) }.filter { suffix ->
                base.any { suffix == it || suffix.startsWith("$it-") }
            }
        return (base + held + tableSuffix).distinct().toSeries()
    }

    /** A shared source revision invalidates every provider's derived book and sense state. */
    private fun invalidateSource(book: String) {
        val familyOwner = owner ?: this
        synchronized(familyOwner.providers) {
            val family = listOf(familyOwner) + familyOwner.providers.values
            for (member in family) synchronized(member.memLock) {
                val current = member.mem
                val memory = current ?: member.senseFile.takeIf { it.isFile }?.bufferedReader()
                    ?.useLines { SenseMemory.read(it) }
                if (memory != null) synchronized(memory) {
                    val before = memory.judgments
                    memory.replace(book)
                    if (memory.judgments != before) {
                        if (current != null) { member.trace(memory); member.save(memory) }
                        else member.files.writeAtomically(member.senseFile.absolutePath, memory.write().encodeToByteArray())
                    }
                }
                member.invalidateViews()
            }
            // Configurations not instantiated this boot still have persisted rows. Their next memory()
            // traces the corrected rows against the retained caps before exposing their classifications.
            val active = family.map { it.senseFile.name }.toSet()
            for (saved in root.listFiles { f -> f.isFile && (f.name == "senses.rows" ||
                f.name.startsWith("senses.") && f.name.endsWith(".rows")) && f.name !in active }.orEmpty()) {
                val memory = saved.bufferedReader().useLines { SenseMemory.read(it) }
                val before = memory.judgments
                memory.replace(book)
                if (memory.judgments != before)
                    files.writeAtomically(saved.absolutePath, memory.write().encodeToByteArray())
            }
            File(books, "${safe(book)}.decision.json").delete()
        }
    }

    private fun invalidateViews() {
        senseEpoch++
        synchronized(loaded) { loaded.clear() }
        synchronized(reified) { reified.clear() }
        live.clear()
    }

    private fun invalidateFamilyViews() {
        val familyOwner = owner ?: this
        synchronized(familyOwner.providers) {
            familyOwner.invalidateViews()
            for (member in familyOwner.providers.values) member.invalidateViews()
        }
    }

    /**
     * The book's rows in the CursorTrie under `<forge>/.oroboros/trie`: its sections and its citations of codified law
     * ([LawCites]), under the constellation's project, one document node per source text, so a re-curation of the same
     * source lands nothing twice and a new edition is a new document.
     */
    private fun landLanes(name: String, constellation: String, source: String, book: Book, sections: List<String>) = runCatching {
        val trie = laneTrie(stateDir)
        val project = trie.project(constellation)
        val document = trie.document(project, "$name@$source", linkedMapOf<String, Any?>("work" to book.work, "date" to book.date) + book.provenance)
        LawCites.land(trie, document, sections)
        trie.commit()
    }.onFailure { System.err.println("[CURATE] $name: CursorTrie lanes failed: ${it.message}") }

    /** The section texts beside a book, one JSON string per line in section order: what a section reading shows. */
    private fun saveSections(name: String, sections: List<String>) =
        File(books, "${safe(name)}.sections.jsonl").writeText(sections.joinToString("\n") { jsonOf(it) })

    private fun save(b: Book) = bookFile(b.name).writeText(jsonOf(mapOf(
        "name" to b.name, "work" to b.work, "date" to b.date, "headings" to b.headings,
        "statements" to b.statements.map { it.toMap() },
        "support" to b.support.map { it.toList() },
        "facts" to b.facts.toList(),
        "cites" to b.cites.map { listOf(it.first, it.second) },
        "sections" to b.sections,
        "paths" to b.paths,
        "provenance" to b.provenance,
        "reified" to b.reified.toList(),
    )))

    /** Books as last read, keyed by name; a book re-reads only when its file changes (length and mtime). */
    private val loaded = HashMap<String, Pair<Long, Book>>()

    fun load(name: String): Book? {
        val f = bookFile(name).takeIf { it.isFile } ?: return null
        val stamp = f.lastModified() * 31 + f.length()
        synchronized(loaded) { loaded[name]?.takeIf { it.first == stamp }?.let { return it.second } }
        return read(f)?.also { b -> synchronized(loaded) { loaded[name] = stamp to b } }
    }

    private fun read(f: File): Book? {
        val m = reifyMap(f.readText())
        fun str(v: Any?) = v?.toString()?.takeIf { it.isNotEmpty() }
        // A bearer the sense rete or NARS types where the book was crafted takes that class over the one curation froze.
        val customerOntology = (m["provenance"] as? Map<*, *>)?.get("ontologyCid") != null
        val at = if (customerOntology) null else mem?.let { located(m["name"].toString()).at }
        val statements = (m["statements"] as List<*>).map { s ->
            s as Map<*, *>
            val bearer = s["bearer"].toString(); val head = bearer.substringAfterLast(' ')
            val learned = at?.let { a -> (typed(head, a) ?: typed(head.removeSuffix("s"), a))?.let { SumoCorpus.classifier.classId(it.cls)?.value } }
            NormStatement(bearer, Modality.entries.first { it.key == s["modality"] },
                s["action"].toString(), str(s["object"]), str(s["condition"]), learned ?: (s["bearerClass"] as? Number)?.toInt() ?: -1)
        }
        val (judged, nouls) = if (customerOntology) LongArray(0) to FloatArray(0) else fidelity(m["name"].toString(), statements)
        return Book(
            m["name"].toString(), m["work"].toString(), m["date"].toString(),
            (m["headings"] as List<*>).map { it.toString() },
            statements,
            (m["support"] as List<*>).map { l -> (l as List<*>).map { (it as Number).toInt() }.toIntArray() },
            (m["facts"] as? List<*>)?.map { it.toString() }?.toSet() ?: emptySet(),
            (m["cites"] as? List<*>)?.map { p -> (p as List<*>).let { (it[0] as Number).toInt() to (it[1] as Number).toInt() } } ?: emptyList(),
            judged, nouls, if (customerOntology) emptySet() else established(m["name"].toString()),
            // A book frozen before section addresses takes them from the section texts saved beside it.
            (m["sections"] as? List<*>)?.map { it.toString() } ?: texts(m["name"].toString()).map(Book::urn),
            (m["paths"] as? List<*>)?.map { it.toString() }.orEmpty(),
            (m["provenance"] as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v.toString() }.orEmpty(),
            (m["reified"] as? List<*>)?.map { (it as Number).toFloat() }?.toFloatArray() ?: FloatArray(0),
        )
    }

    /** The premises a book's Jev tables found its pages state as fact. */
    private fun established(name: String): Set<String> = tablesOf(name).flatMap { (_, t) ->
        (t["establishes"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.get("premise")?.toString() }
    }.toSet()

    /** Jev's tables of a book, beside its readings: one shelf per provider and model. */
    private fun tableDirectory(name: String) = File(books, "${safe(name)}.${tableSuffix}")
    private fun tableShelf(name: String) = SectionShelf(files, tableDirectory(name).absolutePath)

    /** The saved readings of a book, section by section. */
    fun readingShelf(name: String) = SectionShelf(files, File(books, "${safe(name)}.readings").absolutePath)

    /**
     * Section [k]'s Jev table, reified once per version of its bytes: fidelity, establishes, locating a book, priming
     * NARS, the section view, the ring's replay, scoring and the oracle all read the same parse.
     */
    private fun tableOf(name: String, k: Int): Map<*, *>? = tableOf(tableShelf(name), k)

    private fun tableOf(shelf: SectionShelf, k: Int): Map<*, *>? {
        val key = shelf.directory + "/" + k
        val stamp = shelf.stamp(k)
        synchronized(reified) { reified[key]?.takeIf { it.first == stamp }?.let { return it.second } }
        val t = reifyMap((shelf.read(k) ?: return null).decodeToString())
        synchronized(reified) { reified[key] = stamp to t }
        return t
    }

    /** Every Jev table of a book, by section ordinal. */
    private fun tablesOf(name: String): List<Pair<Int, Map<*, *>>> =
        tableShelf(name).let { shelf -> shelf.ordinals().toList().mapNotNull { k -> tableOf(shelf, k)?.let { k to it } } }

    /** The links out of a book its tables hold referenced, each address once at its highest noul, in section order. */
    fun referenced(name: String): List<Map<*, *>> = tablesOf(name).sortedBy { it.first }
        .flatMap { (k, t) -> (t["links"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { l -> l + ("section" to k) } } }
        .filter { it["referenced"] == true }
        .groupBy { it["href"].toString() }.map { (_, ls) -> ls.maxBy { (it["noul"] as? Number)?.toDouble() ?: 0.0 } }

    /** Reified Jev tables by path, each with the stamp of the file version it was read from; at most [PARSED] kept. */
    private val reified = object : LinkedHashMap<String, Pair<Long, Map<*, *>>>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Map<*, *>>>) = size > PARSED
    }

    private val answering = Any()
    private fun cid(s: String) = borg.trikeshed.job.ContentId.of(s.encodeToByteArray()).hex

    /**
     * The selected provider over [state]: answers stand under provider/model, state and question content ids,
     * one file per state, and only questions with no standing answer go out, together in one request. A state that
     * changes (a truth revised, a premise consumed into the facts) is a new state, so its questions are asked anew.
     * The reply holds every answer, standing or new; `usage` is what went out, `asked` how many questions did.
     */
    suspend fun asked(key: String, state: Map<String, Any?>, questions: Map<String, Map<String, Any?>>): Map<String, Any?> {
        if (decisionProvider == DecisionProvider.JEVA) {
            val selected = ingestAccess(rising = false)
            if (selected !== this) return selected.asked(key, state, questions)
        }
        val stateId = "${decisionNamespace}/${cid(jsonOf(state))}"
        val requestId = "$stateId/${cid(jsonOf(questions.toSortedMap()))}"
        // Kali could not answer: the MLX root asks, and its answers stand under the MLX identity and store, not this one's.
        return try { curation.answer(requestId, stateId, ::admitting) { askedNow(key, state, questions) } }
        catch (down: KaliUnavailable) { (owner ?: this).asked(key, state, questions) }
    }

    private suspend fun askedNow(key: String, state: Map<String, Any?>, questions: Map<String, Map<String, Any?>>): Map<String, Any?> {
        val f = File(root, "decisions/${decisionNamespace}/${cid(jsonOf(state))}.json")
        val ids = questions.mapValues { (_, q) -> cid(jsonOf(q)) }
        fun standing(): Map<String, Any?> = synchronized(answering) {
            f.takeIf { it.isFile }?.let { reifyMap(it.readText()) }
                // The old store was exclusively jev-latest. Validate each reused answer below.
                ?: if (decisionProvider == DecisionProvider.JEV) File(root, "jev/${f.name}").takeIf { it.isFile }?.let {
                    mapOf("provider" to decisionProvider.id, "model" to decisionModel, "answers" to reifyMap(it.readText()))
                } ?: emptyMap() else emptyMap()
        }
        val had = standing()["answers"] as? Map<*, *> ?: emptyMap<Any?, Any?>()
        val missing = questions.filter { (id, q) ->
            runCatching { Jev.answerOf(mapOf(id to had[ids.getValue(id)]), id, q) }.isFailure
        }
        val reply = if (missing.isEmpty()) emptyMap() else if (decisionProvider == DecisionProvider.JEVA)
            kotlinx.coroutines.withContext(scope.coroutineContext.minusKey(kotlinx.coroutines.Job) +
                (if (decisionModel == kali?.identity) KaliLane else kotlin.coroutines.EmptyCoroutineContext)) {
                decisionProvider.ask(key, state, missing)
            } else decisionProvider.ask(key, state, missing)
        if (missing.isNotEmpty()) {
            if (decisionProvider == DecisionProvider.JEVA)
                check(reply["model"] == decisionModel) { "Jeva model identity changed while answering" }
            val got = reply["answers"] as? Map<*, *> ?: return reply
            synchronized(answering) {
                val all = LinkedHashMap<String, Any?>()
                (standing()["answers"] as? Map<*, *>)?.forEach { (id, answer) -> all[id.toString()] = answer }
                for ((id, q) in missing) got[id]?.let { all[ids.getValue(id)] = Jev.answerOf(got, id, q) }
                f.parentFile.mkdirs()
                val tmp = File(f.parentFile, "${f.name}.tmp").apply { writeText(jsonOf(mapOf(
                    "provider" to decisionProvider.id, "model" to (reply["model"] ?: decisionModel), "answers" to all))) }
                java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            }
        }
        val now = standing()
        val answers = now["answers"] as? Map<*, *> ?: emptyMap<Any?, Any?>()
        return mapOf("provider" to decisionProvider.id, "model" to (now["model"] ?: decisionModel),
            "usage" to (reply["usage"] ?: mapOf("input_tokens" to 0, "output_tokens" to 0)),
            "answers" to questions.mapValues { (q, _) -> answers[ids.getValue(q)] }, "asked" to missing.size)
    }

    /**
     * Every (statement, section) noul a book's Jev tables hold, as the book's `judged`/`nouls` columns: ascending
     * packInts(statement, section), and a pair judged in two windows of its section keeps the higher noul.
     */
    private fun fidelity(name: String, statements: List<NormStatement>): Pair<LongArray, FloatArray> {
        val byKey = statements.withIndex().associate { it.value.key to it.index }
        val best = HashMap<Long, Float>()
        for ((k, t) in tablesOf(name)) {
            for (row in (t["tuples"] as? List<*>).orEmpty()) {
                val r = row as? Map<*, *> ?: continue
                val i = byKey[r["key"].toString()] ?: continue
                val n = (r["noul"] as? Number)?.toFloat() ?: continue
                val at = packInts(i, k)
                best[at] = maxOf(best[at] ?: 0f, n)
            }
        }
        val keys = best.keys.sorted().toLongArray()
        return keys to FloatArray(keys.size) { best.getValue(keys[it]) }
    }

    /** A statement as CoreNLP read it into a section reading, keyed as the book keys it: force|bearer|action|object|condition. */
    private fun keyOf(st: Map<*, *>) = listOf(st["force"], st["bearer"], st["action"], st["object"] ?: "", st["condition"] ?: "").joinToString("|")

    /** The books a constellation joins, in join order. */
    fun members(constellation: String): List<String> =
        File(root, "$constellation.members").takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }?.distinct().orEmpty()

    /** A section's reading: as curation saved it, else parsed once now and saved beside the book. */
    private fun reading(name: String, k: Int, body: String): List<Map<*, *>> {
        val f = readingFile(name, k)
        return readingShelf(name).read(k)?.let { (reify(it.decodeToString()) as? List<*>)?.map { s -> s as Map<*, *> } }
            ?: sentences(body, CoreNlpRuntime().use { it.analyze(body) }).also {
                files.mkdirs(f.parentFile.absolutePath); files.writeAtomically(f.absolutePath, jsonOf(it).encodeToByteArray())
            }
    }

    /**
     * Jev's table for section [k] of [b], asked over the section's reading in windows of whole sentences. Per window:
     * whether the text is legible print rather than OCR garble; per tuple CoreNLP read there, whether the page states
     * that norm as read; per span CoreNLP tagged DATE, whether it names a date at all and whether it stands out of the
     * work's time. Once per section: whether it begins and ends whole. Code adds the exact check, a year past the book's
     * own date. The table is the page's judgment of its tuples: a page that does not state what was read from it is
     * the parse's failure, measured. Each window also carries the rete's [open] premises, speculatively: those the
     * page states as fact are the table's `establishes`, and join the facts. A noun the lexicon gives two or more SUMO
     * senses is asked once per section, in the window it first appears in: which sense its sentence uses, each sense
     * described by its WordNet gloss. The lexicon's preferred sense is one option; Jev's choice discounts it. Each link
     * out of the section (a markup page's anchors, [links]) is asked in the window carrying its words: whether the page
     * relies on the linked document for what it states (`referenced`), or the link is navigation or advertising.
     */
    private suspend fun table(key: String, b: Book, k: Int, body: String, read: List<Map<*, *>>, open: List<Pair<String, NormStatement>>,
                              prior: List<Pair<String, Double>>,
                              at: Locality, posited: Map<String, List<String>>, byKey: Map<String, Int>,
                              links: List<MarkupStreams.Link> = emptyList()): Map<String, Any?> {
        val era = Regex("\\b(1[5-9]|20)\\d\\d\\b").find(b.date)?.value?.toInt()
        val windows = ArrayList<List<Map<*, *>>>()
        var w = ArrayList<Map<*, *>>(); var chars = 0; var tuples = 0
        // A sentence the parser could not end (a table read as one run of words) goes to Jev cut: the page holds at most a
        // window of it, and a question that quotes it quotes its opening, so no request outgrows what Jev reads.
        fun said(s: Map<*, *>, cut: Int) = s["text"].toString().take(cut)
        for (s in read) {
            val n = minOf((s["text"] as? String).orEmpty().length, WINDOW_CHARS); val t = (s["statements"] as? List<*>).orEmpty().size
            if (w.isNotEmpty() && (chars + n > WINDOW_CHARS || tuples + t > TUPLES_ASKED)) { windows.add(w); w = ArrayList(); chars = 0; tuples = 0 }
            w.add(s); chars += n; tuples += t
        }
        if (w.isNotEmpty()) windows.add(w)
        fun id(c: Char, i: Int) = c + i.toString().padStart(2, '0')
        // The links out of this section (its blocks' anchors), each address once, asked in the window carrying its words.
        fun plain(s: String) = LINK_SPACES.replace(s.replace("**", "").lowercase(), " ").trim()
        val flat = plain(body)
        val linksAt = (links.filter { l -> plain(l.line).removePrefix("- ").trimStart('#', ' ').take(LINK_CONTEXT).let { it.isNotEmpty() && it in flat } } +
            CitationLinks.of(body))
            .distinctBy { it.href }.take(LINKS_ASKED).let { mine ->
                val pages = windows.map { win -> plain(win.joinToString(" ") { said(it, WINDOW_CHARS) }) }
                mine.groupBy { l -> pages.indexOfFirst { plain(l.anchor) in it }.coerceAtLeast(0) }
            }
        val cited = ArrayList<Map<String, Any?>>()
        val rows = ArrayList<Map<String, Any?>>()
        val dated = ArrayList<Pair<Int, Map<String, Any?>>>()
        val senses = ArrayList<Pair<Int, Map<String, Any?>>>()
        val legible = ArrayList<Double>(); val errors = ArrayList<String>(); val establishes = LinkedHashMap<String, Double>(prior.toMap())
        var whole: Double? = null; var tokens = 0L; var fresh = 0; var requests = 0
        class Sense(val lemma: String, val read: String?, val sentence: String, val options: List<String>, val posited: List<String>, val audit: Boolean)
        class Asked(val tuples: List<Pair<String, Map<*, *>>>, val dates: List<Pair<String, String>>, val premises: List<Pair<String, NormStatement>>,
                    val senses: List<Sense>, val links: List<MarkupStreams.Link>, val reply: Map<String, Any?>)
        // A word is asked once per window: each window is its own source of evidence for NARS, as one sense per
        // section capped a word at a few dozen judgments where a production needs one in fifty against it.
        fun sensesOf(x: Int, win: List<Map<*, *>>): List<Sense> {
            val out = ArrayList<Sense>()
            if (!SENSES_ENABLED) return out
            val sensed = HashSet<String>()
            for (s in win) for (c in (s["concepts"] as? List<*>).orEmpty()) {
                val m = c as? Map<*, *> ?: continue
                val lemma = m["lemma"]?.toString() ?: continue
                if (out.size >= SENSES_ASKED || lemma in sensed || lemma.length < 3 || !lemma.all { it in 'a'..'z' }) continue
                val read = m["class"]?.toString()
                // CoreNLP's lexicon proposes senses; NARS adds the classes it posits for a word the lexicon cannot type or Jev refused.
                val lexical = senseOptions(lemma)
                val more = posited[lemma].orEmpty().filter { it !in lexical }
                val options = lexical + more
                if (options.size < 2 && (options.isEmpty() || read != null)) continue
                // A sense a cap holds where this book was crafted is not asked again, but for an occasional audit.
                val audit = capped(lemma, at) != null
                if (audit && cid("$lemma\u0000${b.name}\u0000$k\u0000$x").take(4).toInt(16) % AUDIT != 0) continue
                sensed.add(lemma); out.add(Sense(lemma, read, said(s, SENTENCE_CHARS), options, more, audit))
            }
            return out
        }
        curation.windows(windows.size, ask = { x ->
            val win = windows[x]
            val sensesOf = sensesOf(x, win)
            val page = win.joinToString(" ") { said(it, WINDOW_CHARS) }
            val tuplesOf = win.flatMap { s -> (s["statements"] as? List<*>).orEmpty().map { said(s, SENTENCE_CHARS) to (it as Map<*, *>) } }
                .filter { (_, st) -> keyOf(st) in byKey }.distinctBy { keyOf(it.second) }.take(TUPLES_ASKED)
            val datesOf = win.mapNotNull { s -> ((s["entities"] as? Map<*, *>)?.get("DATE") as? List<*>)?.takeIf { it.isNotEmpty() }
                ?.let { said(s, SENTENCE_CHARS) to it.joinToString(" ") } }.take(DATES_ASKED)
            val state = linkedMapOf<String, Any?>("work" to b.work, "page" to page)
            if (x == 0 && windows.size > 1) state["section_end"] = body.takeLast(END_CHARS)
            state["tuples"] = tuplesOf.withIndex().associate { (i, p) -> id('T', i) to mapOf("bearer" to p.second["bearer"], "force" to p.second["force"],
                "action" to p.second["action"].toString().replace('_', ' '), "object" to p.second["object"], "condition" to p.second["condition"], "sentence" to p.first) }
            state["dates"] = datesOf.withIndex().associate { (i, d) -> id('D', i) to mapOf("sentence" to d.first, "tagged" to d.second) }
            val linksOf = linksAt[x].orEmpty()
            if (linksOf.isNotEmpty()) state["links"] = linksOf.withIndex().associate { (i, l) -> id('L', i) to mapOf("anchor" to l.anchor, "address" to l.href) }
            val q = LinkedHashMap<String, Map<String, Any?>>()
            q["legible"] = Jev.noul("Is `page` legible printed language, rather than OCR garble: words broken or run together, stray symbols, columns interleaved?")
            if (x == 0) q["whole"] = Jev.noul(if (windows.size > 1) "Does this section of `work`, which opens with `page` and closes with `section_end`, begin and end at natural boundaries (a heading, entry, paragraph or sentence) rather than mid-sentence?"
                else "Does `page`, one section of `work`, begin and end at natural boundaries (a heading, entry, paragraph or sentence) rather than mid-sentence?")
            for (i in tuplesOf.indices) q["t$i"] = Jev.noul("Does `page` state the norm `tuples.${id('T', i)}`: that bearer, bound with that force, to that action, object and condition?",
                "The page states this norm as read", "The page does not state it, or states it of another bearer, force, action or condition")
            for (i in datesOf.indices) {
                val d = "`dates.${id('D', i)}.tagged` in `dates.${id('D', i)}.sentence`"
                q["d$i"] = Jev.noul("Do the words $d name a calendar date, year or period, rather than a number of another kind (a proclamation, statute, section, page or sum)?")
                q["l$i"] = Jev.noul("Do the words $d place it later than the rest of `page` and `work` belong to, so the time named is out of its time?")
            }
            // The open premises whose every word the page carries, each in its own question rather than the state:
            // the page's standing answers survive the open set changing.
            val lower = page.lowercase()
            val premisesOf = open.filter { (p, _) -> askable(p) && p.split(' ').filter { it.length > 2 && it != "not" }.let { ws -> ws.isNotEmpty() && ws.all { lower.contains(it.dropLast(1)) } } }
                .take(PREMISES_TABLED)
            for ((i, p) in premisesOf.withIndex()) q["p$i"] = Jev.noul(mapOf("premise" to question(p.first), "norm" to p.second.sentence,
                "question" to "Does `page` state as fact what `premise` asks, so that `norm` applies?"),
                "The page states that the premise holds", "The page does not state it, or only names it as a condition")
            // Each sense in its own question, the word and its sentence beside it: the standing answer outlives the window.
            // Jev may refuse every sense offered, so the options never confine it to what CoreNLP and NARS expect.
            for ((i, s) in sensesOf.withIndex()) q["s$i"] = Jev.choice(mapOf("word" to s.lemma, "sentence" to s.sentence,
                "question" to "In which sense does `sentence` use the word `word`?"),
                s.options.associateWith { SumoCorpus.nounGloss(s.lemma, it) ?: SumoCorpus.nounGloss(s.lemma.removeSuffix("s"), it) ?: SumoCorpus.classGloss(it) } +
                    (NONE to "none of the other senses: the word is used here in a sense not listed"))
            // Each link is judged against the page that carries it: a document the page's terms rely on is referenced, the rest is waste.
            for (i in linksOf.indices) q["k$i"] = Jev.noul("Does `page` rely on the document it links to as `links.${id('L', i)}` for what it states: terms it incorporates or is governed by, terms defined there, or fees, rights or remedies it sends the reader to?",
                "The linked document is part of what the page states", "The link only navigates the site, opens the reader's account, or advertises")
            Asked(tuplesOf, datesOf, premisesOf, sensesOf, linksOf,
                runCatching { asked(key, state, q) }.getOrElse { e ->
                    if (e is Airgap.Rejection || e is kotlinx.coroutines.CancellationException || e is JevaDeadline.Expired) throw e
                    mapOf("error" to (e.message ?: e.toString()))
                }
            )
        }, collect = { x, a ->
            val tuplesOf = a.tuples; val datesOf = a.dates; val reply = a.reply
            val answers = reply["answers"] as? Map<*, *>
            if (answers == null) { errors.add(reply["error"]?.toString() ?: "no answers"); return@windows }
            if (decisionProvider == DecisionProvider.JEVA)
                check(reply["model"] == decisionModel) { "Jeva model identity changed while scoring" }
            tokens += ((reply["usage"] as? Map<*, *>)?.get("input_tokens") as? Number)?.toLong() ?: 0L
            fresh += (reply["asked"] as? Number)?.toInt() ?: 0
            if (((reply["asked"] as? Number)?.toInt() ?: 0) > 0) requests++
            while (legible.size <= x) legible.add(0.0)
            legible[x] = Jev.noulOf(answers, "legible")
            if (x == 0) whole = Jev.noulOf(answers, "whole")
            for ((i, p) in tuplesOf.withIndex()) rows.add(linkedMapOf("key" to keyOf(p.second), "sentence" to b.statements[byKey.getValue(keyOf(p.second))].sentence,
                "window" to x, "noul" to Jev.noulOf(answers, "t$i")))
            for ((i, d) in datesOf.withIndex()) {
                val years = Regex("\\b\\d{4}\\b").findAll(d.second).map { it.value.toInt() }.toList()
                dated.add(x to linkedMapOf("tagged" to d.second, "sentence" to d.first, "date" to Jev.noulOf(answers, "d$i"),
                    "late" to Jev.noulOf(answers, "l$i"), "after" to era?.let { e -> years.any { it > e } }))
            }
            for ((i, p) in a.premises.withIndex()) Jev.noulOf(answers, "p$i").takeIf { it >= HOLDS }?.let { n -> establishes[p.first] = maxOf(establishes[p.first] ?: 0.0, n) }
            for ((i, l) in a.links.withIndex()) Jev.noulOf(answers, "k$i").let { n ->
                cited.add(linkedMapOf("href" to l.href, "anchor" to l.anchor, "window" to x, "noul" to n, "referenced" to (n >= HOLDS)))
            }
            for ((i, s) in a.senses.withIndex()) {
                val answer = requireNotNull(answers["s$i"] as? Map<*, *>) { "No choice for question 's$i'" }
                val p = (answer["probabilities"] as? Map<*, *>).orEmpty()
                    .mapNotNull { (o, n) -> (n as? Number)?.let { o.toString() to it.toDouble() } }.toMap()
                val chosen = requireNotNull(answer["choice"] as? String) { "No selected sense for question 's$i'" }
                require(chosen in p) { "Selected sense is absent from probabilities" }
                val readP = s.read?.let { p[it] } ?: 0.0
                // The lexicon's sense is discounted where Jev holds it false, as a premise joins the facts where Jev holds it true.
                // The whole distribution goes to NARS: each sense offered is evidence for or against, from this sentence once.
                senses.add(x to linkedMapOf("lemma" to s.lemma, "sentence" to s.sentence, "read" to s.read, "sense" to chosen,
                    "p" to p.getValue(chosen), "readP" to readP, "discounts" to (chosen != s.read && chosen != NONE && readP <= 1 - HOLDS),
                    "refused" to (chosen == NONE), "posited" to s.posited, "audit" to s.audit, "probabilities" to p,
                    "source" to cid("${b.name}\u0000$k\u0000$x\u0000${s.sentence}")))
            }
        })
        val mine = b.support.indices.count { k in b.support[it] }
        return linkedMapOf("provider" to decisionProvider.id, "model" to decisionModel,
            "section" to k, "windows" to windows.size, "legible" to legible, "whole" to whole, "tuples" to rows.sortedBy { it["window"] as Int },
            "unasked" to mine - rows.map { it["key"] }.distinct().size, "dates" to dated.sortedBy { it.first }.map { it.second },
            "senses" to (if (SENSES_ENABLED) senses.sortedBy { it.first }.map { it.second } else tableOf(b.name, k)?.get("senses") ?: emptyList<Any?>()),
            "establishes" to establishes.toSortedMap().map { (p, n) -> mapOf("premise" to p, "question" to question(p), "noul" to n) },
            "links" to cited.sortedBy { it["window"] as Int },
            "tokens" to tokens, "asked" to fresh, "requests" to requests, "errors" to errors)
    }

    /** The scoring run per book: sections tabled, of how many, Jev requests sent, questions asked, and input tokens spent. */
    val scored = java.util.concurrent.ConcurrentHashMap<String, Map<String, Any?>>()

    /**
     * Tables every section of [names] with Jev, smallest book first. Every window is put to Jev again, and only its
     * questions with no standing answer go out: a table stands until its state is consumed (a premise the corpus states
     * joins the facts), then updates. Each scored book reloads, and its constellation rejoins on the weighed evidence and
     * the premises its pages established, so the next book is asked only what is still open.
     */
    suspend fun score(key: String, names: List<String>) {
        check(admitting()) { "Curation is draining" }
        if (decisionProvider == DecisionProvider.JEVA) {
            val selected = ingestAccess(rising = unscored(names))
            if (selected !== this) return selected.score(key, names)
        }
        curation.submit(admissible = ::admitting) { scoreNow(key, names) }.await().getOrThrow()
    }

    suspend fun admitScore(key: String, names: List<String>, context: kotlin.coroutines.CoroutineContext): kotlinx.coroutines.Deferred<Result<Unit>> {
        check(admitting()) { "Curation is draining" }
        val selected = if (decisionProvider == DecisionProvider.JEVA) ingestAccess(rising = unscored(names)) else this
        return selected.curation.submit(context, { System.err.println("[JEV] scoring failed: $it") }, selected::admitting) { selected.scoreNow(key, names) }
    }

    private suspend fun scoreNow(key: String, names: List<String>) {
        requireDecisionAccess()
        val m = memory()
        synchronized(m) { m.tick() }
        var failed: Exception? = null
        for (name in names.sortedBy { File(books, "${safe(it)}.sections.jsonl").length() }) {
            val b = load(name) ?: continue
            val sectionFile = File(books, "${safe(name)}.sections.jsonl")
            val count = b.headings.size
            val c = constellationOf(name)?.let(::constellation)
            val open = c?.open()?.entries?.sortedByDescending { it.value.cardinality }?.map { (p, ids) -> p to c.statements[ids.toIntArray().first()] }.orEmpty()
            // Where the book was crafted, and the classes NARS posits for the words its lexicon cannot type.
            val at = located(name).at
            val posited = c?.let(::posits).orEmpty()
            val tokens = java.util.concurrent.atomic.AtomicLong()
            val requests = java.util.concurrent.atomic.AtomicInteger(); val questions = java.util.concurrent.atomic.AtomicInteger()
            val began = System.currentTimeMillis()
            // Sections staged so far, the ones a standing stage already held (resumed) among them.
            val staged = java.util.concurrent.atomic.AtomicInteger(); var resumed = 0
            fun progress(tabled: Int) = mapOf("provider" to decisionProvider.id, "model" to decisionModel,
                "book" to name, "tabled" to tabled, "resumed" to resumed, "of" to count, "requests" to requests.get(),
                "questions" to questions.get(), "tokens" to tokens.get(), "open" to open.size)
            scored[name] = progress(0)
            // One statement index per book: built per section, every section of a dictionary held its own copy at once.
            val byKey = b.statements.withIndex().associate { it.value.key to it.index }
            // The document's links stream, read once per book: a markup page's anchors, filed by the miner beside its extract.
            val links = constellationOf(name)?.let { File(root.parentFile, "files/$it/$name${borg.trikeshed.lcnc.ProjectNodes.LINKS_SUFFIX}") }
                ?.takeIf { it.isFile }?.let { MarkupStreams.linksOf(it.readText()) }.orEmpty()
            // Stage on disk: bounded parsing/model queues never retain a whole book's texts, readings or replies.
            // Nothing replaces standing tables until every section of the book has succeeded. The stage is named for what
            // its tables were asked over: the book, the model's namespace, its sections file, and the state every section's
            // questions read (the open premises, the posited classes, where the book was crafted). It outlives a failure,
            // cancellation or restart: a section staged there is not asked again. A stage of another signature is stale.
            val kept = ".${safe(name)}.${decisionNamespace}."
            val stage = File(root, kept + cid(listOf(sectionFile.length(), sectionFile.lastModified(), open.map { it.first }.sorted(),
                posited.toSortedMap().toString(), at.toString()).joinToString("\u0000")))
            for (old in root.listFiles { f -> f.isDirectory && f.name.startsWith(kept) && f.name != stage.name }.orEmpty())
                files.deleteRecursively(old.absolutePath)
            files.mkdirs(stage.absolutePath)
            // A write cut short leaves a temp file, never a half table; only whole `k.json` tables count.
            fun stagedAt() = files.listDir(stage.absolutePath).filter { it.endsWith(".json") }.mapNotNull { it.substringAfterLast('/').removeSuffix(".json").toIntOrNull() }.filter { it < count }.toSet()
            val standing = stagedAt()
            resumed = standing.size; staged.set(resumed)
            scored[name] = progress(resumed)
            data class Section(val ordinal: Int, val body: String)
            data class Reading(val section: Section, val read: List<Map<*, *>>)
            try {
                curation.sections<Section, Reading, Pair<Int, Map<String, Any?>>>(
                    source = { send ->
                        if (files.isFile(sectionFile.absolutePath)) {
                            var k = 0
                            for (line in files.streamLines(sectionFile.absolutePath)) {
                                val ordinal = k++
                                if (ordinal !in standing) send(Section(ordinal, (reify(line.b.decodeToString()) as? String).orEmpty()))
                            }
                        }
                    },
                    parse = { section -> Reading(section, reading(name, section.ordinal, section.body)) },
                    table = { parsed ->
                        val k = parsed.section.ordinal
                        val prior = (tableOf(name, k)?.get("establishes") as? List<*>).orEmpty()
                            .mapNotNull { e -> (e as? Map<*, *>)?.let { it["premise"].toString() to ((it["noul"] as? Number)?.toDouble() ?: 0.0) } }
                            .filter { askable(it.first) }
                        val t = table(key, b, k, parsed.section.body, parsed.read, open, prior, at, posited, byKey, links)
                        requireDecisionAccess()
                        check((t["errors"] as? List<*>).isNullOrEmpty()) { "Curation questions failed: ${t["errors"]}" }
                        k to t
                    },
                    collect = { (k, t) ->
                        files.writeAtomically(File(stage, "$k.json").absolutePath, jsonOf(t).encodeToByteArray())
                        tokens.addAndGet(t["tokens"] as Long); requests.addAndGet(t["requests"] as Int); questions.addAndGet(t["asked"] as Int)
                        scored[name] = progress(staged.incrementAndGet())
                    },
                )
                check(stagedAt().size == count) { "Book section count changed while scoring" }
                requireDecisionAccess()
                tableShelf(name).publish(stage.absolutePath, count)
                files.deleteRecursively(stage.absolutePath)
            } catch (failure: Exception) {
                // The stage stays: the next score of this book resumes from it.
                scored[name] = progress(staged.get()) + ("error" to (failure.message ?: failure.toString()))
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                // A book that failed does not end the run: the books after it are still scored, and the first failure is raised once they were tried.
                System.err.println("[JEV] $name failed, the run goes on: ${failure.message}")
                failed = failed ?: failure
                continue
            }
            // The book's tables as they stand are its judgments: its rows are read again from them, so a section judged
            // again replaces its earlier judgment rather than counting the same text twice.
            val tabled = tablesOf(name)
            val traced = synchronized(m) {
                m.replace(name)
                for ((k, t) in tabled) observe(m, name, k, at, t)
                trace(m).also { save(m) }
            }
            senseEpoch++
            System.err.println("[JEV] $name: $count sections, ${requests.get()} requests, ${questions.get()} questions, ${tokens.get()} tokens, " +
                "${System.currentTimeMillis() - began}ms; senses at $at: ${m.rows} rows, ${m.judgments} judgments, ${traced.caps} caps: " +
                "${traced.entered} entered, ${traced.rolled} rolled, ${traced.left} left")
            scored[name] = progress(count) + ("ms" to System.currentTimeMillis() - began)
            files.writeAtomically(File(books, "${safe(name)}.decision.json").absolutePath,
                jsonOf(mapOf("provider" to decisionProvider.id, "namespace" to decisionNamespace,
                    "model" to decisionModel)).encodeToByteArray())
            invalidateFamilyViews()
        }
        failed?.let { throw it }
    }

    private fun constellation(name: String): Constellation = live.getOrPut(name) {
        Constellation(name).also { c ->
            File(root, "$name.members").takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }?.distinct()
                ?.forEach { b ->
                    // Legacy membership names are not permits for customer-ontology books.
                    // A reviewed release admits selected relationships, not a whole book.
                    if (File(books, "${safe(b)}.curation").exists()) return@forEach
                    val book = try {
                        val selected = forBook(b)
                        if (SENSES_ENABLED) selected.memory()
                        selected.load(b)?.takeIf { it.name == b && !selected.customerOntologyBook(b, it) }
                    } catch (_: Exception) { null }
                    if (book != null) c.join(book)
                }
        }
    }

    /** A sidecar also keeps a damaged or replaced provenance field from making a customer book legacy. */
    private fun customerOntologyBook(name: String, book: Book): Boolean =
        book.provenance.containsKey("ontologyCid") || File(books, "${safe(name)}.curation").exists()

    /** Review authority is installed once by the host's durable review ledger. */
    var reviewRelease: (suspend (ContentId) -> Map<String, Any?>)? = null

    fun reviewCandidate(receiptCid: ContentId, selection: List<String>): CurationReviewCandidate =
        BookCurationReceipt.candidateVerified(requireNotNull(cas), receiptCid, selection)

    fun reviewSource(receiptCid: ContentId): DocumentSource = BookCurationReceipt.verified(requireNotNull(cas), receiptCid).source

    fun reviewCurrent(candidate: CurationReviewCandidate): Boolean {
        val store = cas ?: return false
        return try {
            val receipt = BookCurationReceipt.verified(store, candidate.curationReceiptCid)
            if (!receipt.matches(candidate)) return false
            val selected = forBook(receipt.book)
            val sourcePath = selected.sourceFile(receipt.book).absolutePath
            val receiptPath = File(selected.books, "${safe(receipt.book)}.curation").absolutePath
            val reader = store as? BoundedCasReader ?: return false
            val ontology = reader.getBounded(candidate.ontologyCid, BookCurationReceipt.MAX_REVIEW_RECEIPT_BYTES) ?: return false
            ContentId.of(ontology) == candidate.ontologyCid && selected.files.isFile(sourcePath) &&
                selected.files.readString(sourcePath) == receipt.source.extractedTextCid.value &&
                selected.files.isFile(receiptPath) && selected.files.readString(receiptPath) == candidate.curationReceiptCid.value
        } catch (_: Exception) { false }
    }

    fun curationBookName(base: String, ontologyCid: ContentId): String =
        curationBookName(base, ontologyCid, corpusParserProfile)

    private fun parserMarker(name: String) = File(books, "${safe(name)}.parser.json")

    /** Legacy projections have no parser identity and remain FULL-only. Reduced profiles always parse fresh. */
    private fun retainedParserCompatible(base: String, sourceCid: ContentId): Boolean {
        if (corpusParserProfile != CoreNlpRuntime.Profile.FULL || safe(base).contains("-parser-no-kbp-v1-")) return false
        val marker = parserMarker(base)
        if (!files.isFile(marker.absolutePath)) return true
        return runCatching {
            require(marker.length() <= 65_536)
            val fields = reifyMap(files.readString(marker.absolutePath))
            fields["state"] == "complete" && fields["profile"] == CoreNlpRuntime.Profile.FULL.id &&
                fields["configuration"] == CoreNlpRuntime.Profile.FULL.configuration && fields["extractedTextCid"] == sourceCid.value
        }.getOrDefault(false)
    }

    private val snapshot = LcncNodeRunner { node, inputs ->
        val ontology = (inputs["ontologyCid"] ?: inputs["ontologyCid?"] ?: node.params["ontologyCid"])?.toString()
            ?.takeIf(String::isNotBlank) ?: error("book.snapshot requires a retained ontologyCid")
        corpus(node, inputs, ContentId(ontology), true)
    }

    /** Retained snapshots use bounded answers; fresh parsing keeps the owned publication lane. */
    private suspend fun corpus(node: borg.trikeshed.lcnc.LcncNode, inputs: Map<String, Any?>,
        ontologyCid: ContentId, snapshotOnly: Boolean): Map<String, Any?> {
        if (snapshotOnly) {
            require(corpusParserProfile == CoreNlpRuntime.Profile.FULL) { "NO_KBP book.snapshot is unsupported; reduced corpus parsing is fresh-only" }
            val source = corpusSource(node, inputs)
            val base = corpusBook(node, inputs, source)
            require(retainedParserCompatible(base, source.extractedTextCid)) { "book.snapshot requires a compatible FULL parser reading" }
            val markerAtAdmission = parserMarker(base).absolutePath.let { if (files.isFile(it)) files.readString(it) else null }
            val identity = ContentId.of(CanonicalCbor.encodeMap(mapOf("book" to base, "ontologyCid" to ontologyCid.value,
                "source" to (DocumentCuratorCodec.source(source) - "text"),
                "parserProfile" to corpusParserProfile.id, "parserMarker" to markerAtAdmission?.let {
                    ContentId.of(it.encodeToByteArray()).value }))).value
            val state = "$SNAPSHOT/${safe("$base@${ontologyCid.hex.take(16)}")}"
            val answer = curation.answer("$SNAPSHOT/$identity", state, ::admitting) {
                curateCorpus(node, inputs + ("source" to DocumentCuratorCodec.source(source)), ontologyCid, true)
            }
            require(retainedParserCompatible(base, source.extractedTextCid) &&
                parserMarker(base).absolutePath.let { if (files.isFile(it)) files.readString(it) else null } == markerAtAdmission) {
                "Retained parser generation changed during snapshot answer"
            }
            return answer
        }
        if (kotlinx.coroutines.currentCoroutineContext()[CurationElement] === curation)
            return curateCorpus(node, inputs, ontologyCid, snapshotOnly)
        var result: Map<String, Any?>? = null
        curation.submit(admissible = ::admitting) { result = curateCorpus(node, inputs, ontologyCid, snapshotOnly) }
            .await().getOrThrow()
        return requireNotNull(result)
    }

    private fun corpusSource(node: borg.trikeshed.lcnc.LcncNode, inputs: Map<String, Any?>): DocumentSource {
        val store = requireNotNull(cas) { "Book curation requires retained CAS" }
        val doc = (inputs["doc"] ?: inputs["doc?"]) as? Map<*, *>
        return ((inputs["source"] ?: inputs["source?"]) as? Map<*, *>)?.let(DocumentCuratorCodec::decodeSource)
            ?: run {
                val text = (inputs["text"] ?: inputs["text?"]) as? String ?: error("Book source is required")
                val textCid = store.put(text.encodeToByteArray())
                val original = doc?.get("originalCid")?.toString()?.let(::ContentId) ?: textCid
                DocumentSource(original, textCid, text, doc?.get("id")?.toString() ?: textCid.hex,
                    if (original == textCid) "text/plain" else "application/pdf", node.id)
            }
    }

    private fun corpusBook(node: borg.trikeshed.lcnc.LcncNode, inputs: Map<String, Any?>, source: DocumentSource): String =
        node.params["book"]?.takeIf(String::isNotBlank) ?: (inputs["book"] ?: inputs["book?"])?.toString()
            ?: ((inputs["doc"] ?: inputs["doc?"]) as? Map<*, *>)?.get("id")?.toString() ?: source.name

    /** Customer classification consumes syntax only; no global lexical, learned, NER or SUMO fallback. */
    private suspend fun curateCorpus(node: borg.trikeshed.lcnc.LcncNode, inputs: Map<String, Any?>,
        ontologyCid: ContentId, snapshotOnly: Boolean): Map<String, Any?> {
        val store = requireNotNull(cas) { "Book curation requires retained CAS" }
        val ontology = CorpusOntology.read(store, ontologyCid)
        val source = corpusSource(node, inputs)
        require(store.get(source.originalCid) != null &&
            store.get(source.extractedTextCid)?.contentEquals(source.text.encodeToByteArray()) == true) { "Book source is not retained" }
        val base = corpusBook(node, inputs, source)
        val name = curationBookName(base, ontology.cid)
        val sourcePath = sourceFile(base).absolutePath
        val sectionsPath = File(books, "${safe(base)}.sections.jsonl").absolutePath
        val compatibleParser = retainedParserCompatible(base, source.extractedTextCid)
        val sectionText = files.takeIf { compatibleParser && it.isFile(sectionsPath) }?.readString(sectionsPath)
        val savedSections = sectionText?.lineSequence()?.filter(String::isNotEmpty)?.map { (reify(it) as? String).orEmpty() }?.toList().orEmpty()
        val parserMarkerText = parserMarker(base).absolutePath.let { if (compatibleParser && files.isFile(it)) files.readString(it) else null }
        val retained = compatibleParser && files.isFile(sourcePath) && files.readString(sourcePath) == source.extractedTextCid.value &&
            savedSections.isNotEmpty() && readingShelf(base).let { shelf -> savedSections.indices.all(shelf::has) }
        require(!snapshotOnly || retained) { "book.snapshot requires the retained parser reading of this exact source" }
        val sections = if (retained) savedSections else SectionShapes.sections(source.text).texts
        val parserIdentities = mutableListOf<Pair<Int, ContentId>>()
        val pendingReadings = if (snapshotOnly) mutableListOf<Pair<Int, ByteArray>>() else null
        val spans = ArrayList<BookClause>()
        val clauses = ArrayList<List<NormClause>>()
        val unresolved = ArrayList<Map<String, Any?>>()
        val generic = ((node.params["generic"] ?: "").split(',', ' ') + ontology.mappings.keys)
            .filter(String::isNotBlank).map(String::lowercase).toSet()
        val quotations = BookQuotationIndex(source.text)
        var searchFrom = 0
        fun quotation(sentence: String, section: Int, found: List<NormClause>, parserReceipt: ContentId) {
            if (found.isEmpty()) return
            val match = quotations.span(sentence, searchFrom)
            if (match == null) {
                unresolved.add(mapOf("section" to section, "sentence" to sentence,
                    "reason" to "No exact source span after whitespace normalization", "statements" to found.map { NormStatement.of(it).toMap() }))
                return
            }
            searchFrom = match.b
            found.forEach { spans.add(BookClause(it, match.a.first, match.a.last + 1, section, parserReceipt)) }
        }
        fun clause(m: Map<*, *>, sentence: String): NormClause {
            val force = m["force"]?.toString() ?: "presumed"
            return NormClause(m["bearer"].toString(), if (force == "presumed") "generic" else force,
                force != "must-not", m["action"].toString(), m["object"] as? String, null, sentence, m["condition"] as? String)
        }
        // Publish invalidity before touching any final projection: an interrupted generation must never reuse an old source/marker.
        require(files.durability == borg.trikeshed.userspace.nio.file.spi.StorageDurability.DURABLE) {
            "Corpus parser publication requires durable filesystem markers"
        }
        val publicationLease = files.acquireExclusiveLease(File(books, "${safe(name)}.parser.lock").absolutePath)
        try {
        val generation = java.util.UUID.randomUUID().toString()
        val inProgressMarker = jsonOf(mapOf("state" to "in-progress", "generation" to generation,
            "selectedProfile" to corpusParserProfile.id, "extractedTextCid" to source.extractedTextCid.value))
        files.writeAtomically(parserMarker(name).absolutePath, inProgressMarker.encodeToByteArray())
        files.mkdirs(File(books, "${safe(name)}.readings").absolutePath)
        fun retainReading(k: Int, reading: List<Map<String, Any?>>) {
            val projected = reading.map { s ->
                val concepts = (s["concepts"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.map { c ->
                    val term = c["lemma"]?.toString() ?: c["word"]?.toString().orEmpty()
                    mapOf("word" to c["word"], "lemma" to term, "ontologyMapping" to ontology.mapping(term))
                }
                s + mapOf("concepts" to concepts, "ontologyCid" to ontology.cid.value,
                    "statements" to (s["statements"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.map { st ->
                        st.entries.filter { it.key != "class" }.associate { it.key.toString() to it.value } +
                            mapOf("ontologyMapping" to ontology.mapping(st["bearer"].toString()))
                    })
            }
            val bytes = jsonOf(projected).encodeToByteArray()
            if (pendingReadings != null) pendingReadings.add(k to bytes)
            else files.writeAtomically(readingFile(name, k).absolutePath, bytes)
        }
        if (retained) for ((k, _) in sections.withIndex()) {
            val parserText = requireNotNull(readingShelf(base).read(k)) { "Retained parser reading $k of $base is missing" }.decodeToString()
            val parserReceipt = store.put(parserText.encodeToByteArray())
            parserIdentities.add(k to parserReceipt)
            @Suppress("UNCHECKED_CAST")
            val reading = reify(parserText) as List<Map<String, Any?>>
            val found = ArrayList<NormClause>()
            for (s in reading) {
                val sentence = s["text"] as String
                val inSentence = (s["statements"] as? List<*>).orEmpty().map { clause(it as Map<*, *>, sentence) }
                found.addAll(inSentence); quotation(sentence, k, inSentence, parserReceipt)
            }
            clauses.add(found); retainReading(k, reading)
        } else CoreNlpRuntime(corpusParserProfile).use { nlp ->
            for ((k, section) in sections.withIndex()) {
                val parsed = nlp.analyze(section)
                require(parsed.metadata?.runtime?.get("profile") == corpusParserProfile.id &&
                    parsed.metadata?.configuration == corpusParserProfile.configuration) { "Fresh parser metadata differs from selected host profile" }
                val parserReceipt = store.put(CanonicalCbor.encodeMap(DocumentCuratorCodec.nlp(parsed)))
                val found = NormClauses.extract(parsed, generic)
                clauses.add(found)
                val bySentence = found.groupBy { it.sentence }
                val reading = parsed.sentences.values().map { sentence ->
                    val exact = section.substring(sentence.begin, sentence.end)
                    val normalized = exact.replace(Regex("\\s+"), " ").trim()
                    val inSentence = bySentence[normalized].orEmpty()
                    quotation(normalized, k, inSentence, parserReceipt)
                    mapOf("text" to normalized, "tokens" to sentence.tokens.size,
                        "concepts" to sentence.tokens.values().filter { it.tag.startsWith("NN") }.map {
                            mapOf("word" to it.word, "lemma" to it.lemma.lowercase()) },
                        "statements" to inSentence.map { c -> val st = NormStatement.of(c)
                            mapOf("bearer" to st.bearer, "force" to st.modality.key, "action" to st.action,
                                "object" to st.obj, "condition" to st.condition) })
                }
                retainReading(k, reading)
            }
        }
        if (retained) {
            require(retainedParserCompatible(base, source.extractedTextCid) &&
                parserMarker(base).absolutePath.let { if (files.isFile(it)) files.readString(it) else null } == parserMarkerText &&
                files.isFile(sourcePath) && files.readString(sourcePath) == source.extractedTextCid.value &&
                files.isFile(sectionsPath) && files.readString(sectionsPath) == sectionText &&
                parserIdentities.all { (k, cid) -> readingShelf(base).read(k)?.let { ContentId.of(it) } == cid }) {
                "Retained book source or parser reading changed during snapshot"
            }
            if (pendingReadings != null)
                for ((k, bytes) in pendingReadings) files.writeAtomically(readingFile(name, k).absolutePath, bytes)
        }
        require(files.readString(parserMarker(name).absolutePath) == inProgressMarker) { "Output parser generation changed before publication" }
        // Legacy projections do not attest a parser: preserve that unknown identity rather than promote the host selection into provenance.
        val parserProvenance = mapOf("profile" to if (retained) "unknown-retained" else corpusParserProfile.id,
            "configuration" to if (retained) emptyMap<String, String>() else corpusParserProfile.configuration,
            "selectedProfile" to corpusParserProfile.id, "selectedConfiguration" to corpusParserProfile.configuration,
            "freshOnly" to (corpusParserProfile != CoreNlpRuntime.Profile.FULL),
            "retainedParser" to retained, "retainedProjectionIdentityUnverified" to retained)
        val receiptCid = BookCurationReceipt.retain(store, name, source, ontology, spans.toSeries(),
            if (retained) "retained-book-parser" else "CoreNLP/NormClauses", unresolved, parserProvenance)
        val book = Book.of(name, base, ontology.version, sections, clauses,
            provenance = mapOf("ontologyCid" to ontology.cid.value, "ontologyVersion" to ontology.version,
                "curationReceiptCid" to receiptCid.value, "parserProfile" to parserProvenance["profile"].toString(),
                "parserConfiguration" to jsonOf(parserProvenance["configuration"]),
                "selectedParserProfile" to corpusParserProfile.id))
        save(book); saveSections(name, sections)
        files.writeAtomically(sourceFile(name).absolutePath, source.extractedTextCid.value.encodeToByteArray())
        files.writeAtomically(File(books, "${safe(name)}.curation").absolutePath, receiptCid.value.encodeToByteArray())
        readingShelf(name).seal()
        require(files.readString(parserMarker(name).absolutePath) == inProgressMarker) { "Output parser generation changed during publication" }
        files.writeAtomically(parserMarker(name).absolutePath, jsonOf(parserProvenance +
            mapOf("state" to "complete", "generation" to generation, "extractedTextCid" to source.extractedTextCid.value)).encodeToByteArray())
        if (snapshotOnly) synchronized(loaded) { loaded.remove(name) } else invalidateFamilyViews()
        val receipt = BookCurationReceipt.read(store, receiptCid)
        return mapOf("book" to name, "sections" to sections.size, "statements" to book.statements.size,
            "curationReceiptCid" to receiptCid.value, "ontologyCid" to ontology.cid.value,
            "ontologyVersion" to ontology.version, "sumoAlignmentCid" to ontology.alignment?.cid?.value,
            "relationships" to receipt["relationships"], "unresolved" to unresolved,
            "retainedParser" to retained, "parserProvenance" to parserProvenance, "reviewStatus" to "unreviewed")
        } finally { publicationLease.close() }
    }

    private val curate = LcncNodeRunner { node, inputs ->
        val suppliedText = inputs["text"] ?: inputs["text?"]
        val suppliedSource = inputs["source"] ?: inputs["source?"]
        if (suppliedText != null && suppliedSource != null) {
            val source = requireNotNull(suppliedSource as? Map<*, *>) { "book.curate source must be a DocumentSource" }
            require(suppliedText is String && source["text"] == suppliedText) {
                "book.curate text differs from source text"
            }
        }
        val ontologyCid = (inputs["ontologyCid"] ?: inputs["ontologyCid?"] ?: node.params["ontologyCid"])
            ?.toString()?.takeIf(String::isNotBlank)
        if (ontologyCid != null) return@LcncNodeRunner corpus(node, inputs, ContentId(ontologyCid), false)
        // The legacy path has no retained-source/ontology review boundary. Refuse before
        // it invalidates or writes a book rather than silently curating empty text.
        val text = requireNotNull(suppliedText as? String) { "book.curate requires text without an ontology" }
        // The book is the document it was read from: a wired doc's id, else the text's own content id.
        val doc = (inputs["doc"] ?: inputs["doc?"]) as? Map<*, *>
        // Conventions bind late: the document's curation notes, then the node's params, then the text itself.
        val notes = ((inputs["conventions"] ?: inputs["conventions?"]) as? Map<*, *>).orEmpty().entries
            .associate { (k, v) -> k.toString().lowercase() to v.toString() }
        fun convention(key: String) = node.params[key]?.takeIf { it.isNotBlank() } ?: notes[key]?.takeIf { it.isNotBlank() }
        val name = convention("book") ?: doc?.get("id")?.toString()
            ?: borg.trikeshed.job.ContentId.of(text.encodeToByteArray()).value.takeLast(16)
        val generic = (convention("generic") ?: "").split(',', ' ').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val cut = SectionShapes.sections(text)
        val shape = cut.shape; val sections = cut.texts
        // The parties the work defines for itself, as each section's parse finds them (a preamble's come first): its
        // pronouns read as those nouns, so "you may …" is a party's norm.
        val parties = LinkedHashMap<String, PartyAliases.Party>()
        val partyClass = HashMap<String, Int>()
        val cites = SectionShapes.cites(cut)
        // The notes' prose, read by the same parser: what the curator holds the work to. Its statements are
        // conventions for the reading (their bearers' classes steer senses) and the measure of conformance.
        val notesProse = ((inputs["notes"] ?: inputs["notes?"]) as? String)?.takeIf { it.isNotBlank() }
        val noted = notesProse?.let { np -> CoreNlpRuntime().use { nlp -> NormClauses.extract(nlp.analyze(np), generic) } }.orEmpty()
            .map { NormStatement.of(it, ::bearerClass) }
        // What is already believed: the classes a named constellation's bearers and the notes' bearers resolve to, with ancestors.
        val believed = (convention("constellation")?.let { n -> constellation(n).bearing.keys }.orEmpty() + noted.map { it.bearerClass }.filter { it >= 0 })
            .fold(RoaringSeries.EMPTY) { acc, c -> acc or SumoCorpus.closure(c) }
        val typed = java.util.IdentityHashMap<NormClause, Int>()
        val facts = LinkedHashSet<String>()
        val began = System.currentTimeMillis()
        // Where the work was crafted: what the sense rete and NARS have learned of its words there types its bearers.
        memory()
        val crafted = Locality.of(convention("date")?.let { Regex("\\b(1[4-9]|20)\\d\\d\\b").find(it)?.value?.toInt() }
            ?: FrontMatter.titleYear(name).takeIf { it > 0 }
            ?: FrontMatter.paged(text)?.let { f -> (FrontMatter.years(f) + FrontMatter.romanYears(f)).toList().groupingBy { it }.eachCount().maxByOrNull { it.value }?.key }
            ?: 0, Register.CURRENT)
        // Pointcuts into the activity ring: the book is a trunk under the run, each section a leaf that
        // begins at its parse and ends with what it yielded, so /curator and /api/lcnc/trail show the reading.
        val trail = borg.trikeshed.lcnc.LcncTrail.live
        val run = trail.lastRun()
        val bookNode = listOf("book.curate", name)
        val secNodes = IntArray(sections.size) { -1 }
        val secKeys = sectionKeys(cut.headings ?: sections.map(Book::heading))
        // Old judgments remain available as labelled evidence, but never as this revision's table.
        val retained = bertCorpus.retain(safe(name), "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}",
            judgmentSuffixes(name))
        invalidateSource(name)
        files.mkdirs(File(books, "${safe(name)}.readings").absolutePath)
        val evidenceBooks = (convention("constellation")?.let(::members).orEmpty() + name).distinct()
        // Read labels once per book, not once per section of a large document.
        val evidence = if (bert == null) emptySeriesOf() else bertCorpus.labels(evidenceBooks.map(::safe).toSeries())
        val clauses = CoreNlpRuntime().use { nlp -> sections.mapIndexed { k, sec ->
            if (k % 25 == 0) System.err.println("[CURATE] $name: section $k/${sections.size}, ${(System.currentTimeMillis() - began) / 1000}s")
            val at = trail.node(bookNode[0], listOf(bookNode[1]), secKeys[k], "book.section")
            secNodes[k] = at
            trail.emit(run, borg.trikeshed.lcnc.LcncTrail.Kind.BEGIN, at)
            val t0 = System.currentTimeMillis()
            val doc = nlp.analyze(sec)
            for ((alias, party) in PartyAliases.of(doc)) parties.putIfAbsent(alias, party)
            // A party's class is the noun sense every one of its aliases shares ("user" and "customer": Human), else
            // its named-entity tag's: the contract's own definition picks the sense, no guess among the lexicon's.
            for ((noun, aliases) in parties.entries.groupBy({ it.value.noun }, { it.key })) if (noun !in partyClass) {
                val shared = aliases.map { SumoCorpus.nounSenses(it).toSet() }.filter { it.isNotEmpty() }.reduceOrNull { a, b -> a intersect b }
                val ner = parties.values.first { it.noun == noun }.ner
                (shared?.firstOrNull() ?: NER_CLASS[ner]?.let { SumoCorpus.classifier.classId(it)?.value })?.let { partyClass[noun] = it }
            }
            val read = bertReading(name, sentences(sec, doc, parties), evidenceBooks, evidence)
            files.writeAtomically(readingFile(name, k).absolutePath, jsonOf(read).encodeToByteArray())
            val found = NormClauses.extract(doc, generic, parties)
            trail.emit(run, borg.trikeshed.lcnc.LcncTrail.Kind.END, at,
                "${found.size} statements, ${doc.sentences.a} sentences, ${sec.length} chars, ${System.currentTimeMillis() - t0}ms · ${k + 1}/${sections.size}")
            // The section's other nouns are the context a bearer's sense is read in.
            val nouns = doc.sentences.values().flatMap { s -> s.tokens.values().filter { it.tag.startsWith("NN") }.map { it.lemma.lowercase() } }.distinct()
            val bySentence = read.associateBy { it["text"] }
            for (c in found) {
                val neural = (bySentence[c.sentence]?.get("concepts") as? List<*>).orEmpty()
                    .filterIsInstance<Map<*, *>>().firstOrNull { it["lemma"] == c.head && it["by"] == "bert" }
                val learned = this@ConstellationNodes.typed(c.head, crafted) ?:
                    this@ConstellationNodes.typed(c.head.removeSuffix("s"), crafted)
                partyClass[c.head]?.let { typed[c] = it; continue }
                typed[c] = if (learned == null && neural != null)
                    SumoCorpus.classifier.classId(neural["class"].toString())?.value ?: bearerClass(c, nouns, believed, crafted)
                else bearerClass(c, nouns, believed, crafted)
            }
            // The reading into the ring: each statement a node under its section, each concept a hub in the
            // shared pool, and the predicate as links statement → bearer (subject) and → object (relation).
            // An atom is a noun the parse tagged (a lemma, alphabetic, not a stray letter): numbers, pronouns
            // and fragments of an object phrase are not concepts.
            val nounLemmas = doc.sentences.values().flatMap { s -> s.tokens.values().filter { it.tag.startsWith("NN") }.map { it.lemma.lowercase() } }.toSet()
            fun atom(phrase: String?): String? = phrase?.split(' ')?.lastOrNull { it.length > 2 && it.all(Char::isLetter) && it in nounLemmas }
            for ((j, c) in found.withIndex()) {
                val st = NormStatement.of(c) { typed[it] ?: -1 }
                val sNode = trail.node(bookNode[0], listOf(bookNode[1], secKeys[k]), "s$j", "book.statement")
                trail.emit(run, borg.trikeshed.lcnc.LcncTrail.Kind.END, sNode,
                    listOfNotNull(st.bearer, st.modality.key, st.action.replace('_', ' '), st.obj, st.condition).joinToString(" · "))
                ring(trail, run, sNode, st, atom(st.bearer), atom(st.obj), at = crafted)
            }
            facts.addAll(NormClauses.facts(doc))
            found
        } }
        // Bridges between sections: what the book's own prose cites.
        for ((from, to) in cites) if (secNodes.getOrElse(from) { -1 } >= 0 && secNodes.getOrElse(to) { -1 } >= 0)
            trail.link(run, secNodes[from], secNodes[to], "cites")
        val book = Book.of(name, convention("work") ?: name, convention("date") ?: convention("edition") ?: doc?.get("seq")?.toString() ?: "", sections, clauses, { typed[it] ?: bearerClass(it) }, facts, cites,
            cut.headings, cut.paths.orEmpty(), notes)
        val senses = book.statements.filter { it.bearerClass >= 0 }.associate { it.bearer to SumoCorpus.classifier.className(SumoClassId(it.bearerClass)) }
        save(book)
        saveSections(name, sections)
        val source = borg.trikeshed.job.ContentId.of(text.encodeToByteArray()).value
        sourceFile(name).writeText(source)
        landLanes(name, convention("constellation") ?: name, source, book, sections)
        readingShelf(name).seal()
        invalidateFamilyViews()
        // Conformance: each noted statement is held (the text states it), contradicted (the text states the
        // opposing force on its proposition), or unstated.
        val byProposition = book.statements.withIndex().groupBy({ it.value.proposition }, { it.index })
        fun where(i: Int) = book.support[i].take(3).map { book.headings.getOrElse(it) { "#$it" } }
        val conformance = noted.map { n ->
            val same = byProposition[n.proposition].orEmpty()
            val held = same.filter { book.statements[it].modality == n.modality }
            val against = same.filter { book.statements[it].modality.opposes(n.modality) }
            mapOf("note" to n.sentence, "verdict" to when { against.isNotEmpty() -> "contradicted"; held.isNotEmpty() -> "held"; else -> "unstated" },
                "sections" to (against.ifEmpty { held }).flatMap(::where))
        }
        mapOf("book" to name, "sections" to sections.size, "clauses" to clauses.sumOf { it.size }, "statements" to book.statements.size,
            "senses" to senses, "facts" to facts.size,
            "shape" to shape?.let { mapOf("key" to it.key, "lines" to it.lines.size, "counts" to it.counts.toString(), "heads" to it.heads.toString(),
                "belief" to it.belief.expectation()) },
            "cites" to cites.size, "conformance" to conformance, "retainedReadings" to retained.toList())
    }

    /**
     * One section of a curated book, read whole: its text and shape (line kinds, Shannon bits, LZ
     * description length and normalized K-complexity), every statement it supports with force, SUMO
     * class and book-wide truth, the facts it states, the sections it cites and that cite it, and the
     * conflicts it takes part in with the opposing section. [section] is an ordinal or a heading prefix.
     */
    fun section(bookName: String, section: String): Map<String, Any?> {
        val b = load(bookName) ?: return mapOf("error" to "book '$bookName' is not curated")
        val k = section.toIntOrNull()?.takeIf { it in b.headings.indices }
            ?: sectionKeys(b.headings).indexOf(section).takeIf { it >= 0 }
            ?: b.headings.indexOfFirst { it.startsWith(section) }.takeIf { it >= 0 }
            ?: return mapOf("error" to "no section '$section' in '$bookName'")
        // A section is parsed once per reading of its book: turning pages back, or a second viewer, reads the parse kept.
        val seen = "$bookName\u0000$k\u0000${File(books, "${safe(bookName)}.source").takeIf { it.isFile }?.readText().orEmpty()}\u0000${tableShelf(bookName).stamp(k)}\u0000$senseEpoch"
        synchronized(parsed) { parsed[seen] }?.let { return it }
        return read(b, bookName, k).also { v -> synchronized(parsed) { parsed[seen] = v } }
    }

    /** Sections read whole, most recent last: at most [PARSED] kept. */
    private val parsed = object : LinkedHashMap<String, Map<String, Any?>>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, Any?>>?) = size > PARSED
    }

    private fun read(b: Book, bookName: String, k: Int): Map<String, Any?> {
        val text = File(books, "${safe(bookName)}.sections.jsonl").takeIf { it.isFile }?.useLines { ls -> ls.drop(k).firstOrNull() }
            ?.let { reify(it) as? String }
        b.provenance["curationReceiptCid"]?.let { cid ->
            val receipt = BookCurationReceipt.read(requireNotNull(cas), ContentId(cid))
            val relationships = (receipt["relationships"] as List<*>).filter { ((it as Map<*, *>)["section"] as Number).toInt() == k }
            return mapOf("book" to b.name, "work" to b.work, "date" to b.date, "ordinal" to k,
                "of" to b.headings.size, "heading" to b.headings[k], "text" to text,
                "provenance" to b.provenance, "ontologyCid" to receipt["ontologyCid"],
                "ontologyVersion" to receipt["ontologyVersion"], "curationReceiptCid" to cid,
                "sentences" to readingShelf(bookName).read(k)?.let { reify(it.decodeToString()) },
                "statements" to relationships, "relationships" to relationships,
                "unresolved" to receipt["unresolved"], "reviewStatus" to "unreviewed")
        }
        val lines = (text ?: b.headings[k]).split(Regex("(?<=[.;:])\\s+")).toSeries()
        val metrics = borg.trikeshed.cas.textualMetrics(lines)
        val sig = borg.trikeshed.cas.kolmogorovSchemaSignature(lines, metrics)
        val mine = b.support.indices.filter { k in b.support[it] }
        val sumo = SumoCorpus.classifier
        val byProp = b.statements.indices.groupBy { b.statements[it].proposition }
        fun ev(i: Int): Map<String, Any?> {
            // Book-wide truth: each supporting section one source, opposed force negative.
            val s = b.statements[i]
            val same = byProp[s.proposition].orEmpty()
            // Each section's unit weighed by Jev's noul that it states the statement, where Jev has judged it.
            fun units(j: Int) = b.support[j].sumOf { b.weight(j, it) }
            val pos = same.filter { b.statements[it].modality == s.modality }.sumOf(::units)
            val neg = same.filter { b.statements[it].modality.opposes(s.modality) }.sumOf(::units)
            val t = Nal.truthOf(EvidenceCoord(pos, neg))
            return linkedMapOf("id" to s.id, "sentence" to s.sentence, "bearer" to s.bearer, "force" to s.modality.key,
                "action" to s.action, "object" to s.obj, "condition" to s.condition,
                "class" to if (s.bearerClass >= 0) sumo.className(SumoClassId(s.bearerClass)) else null,
                "sections" to b.support[i].size, "f" to t.frequency, "c" to t.confidence,
                "opposed" to same.filter { b.statements[it].modality.opposes(s.modality) }.flatMap { o -> b.support[o].take(4).map { b.headings.getOrElse(it) { "#$it" } } })
        }
        // The parse's reading, as curation saved it; a book curated before readings were saved is parsed once here.
        // Each concept takes the class the sense rete or NARS holds for its word where the book was crafted; where neither
        // holds one, the page's own Jev table, where it chose a sense, discounts the lexicon's preferred one in every
        // sentence of the section (one sense per discourse). The lexicon's stays as `read`.
        val jev = tableOf(bookName, k)
        val sensed = discounting(jev)
        val at = if (SENSES_ENABLED) located(bookName).at else Locality.of(0, Register.CURRENT)
        val sentences = text?.let { reading(bookName, k, it) }.orEmpty().map { s -> discount(s, sensed, at) }
        val classes = sentences.flatMap { s -> (s["concepts"] as List<*>).mapNotNull { (it as Map<*, *>)["class"] } }
            .groupingBy { it.toString() }.eachCount().entries.sortedByDescending { it.value }.map { mapOf("class" to it.key, "n" to it.value) }
        return linkedMapOf(
            "book" to b.name, "work" to b.work, "date" to b.date, "ordinal" to k, "of" to b.headings.size,
            "heading" to b.headings[k], "path" to b.paths.getOrNull(k), "urn" to b.sections.getOrNull(k), "provenance" to b.provenance,
            "text" to text, "sentences" to sentences, "classes" to classes,
            "shape" to mapOf("kinds" to sig.structuralKey, "lines" to metrics.lines, "chars" to metrics.characters,
                "tokens" to metrics.tokens, "uniqueTokens" to metrics.uniqueTokens, "shannonBitsPerByte" to metrics.shannonBitsPerByte,
                "lzPhrases" to sig.lzPhraseCount, "descriptionBits" to sig.descriptionBits, "k" to sig.normalizedComplexity),
            "statements" to mine.map(::ev).sortedByDescending { (it["sections"] as Int) },
            "cites" to b.cites.filter { it.first == k }.map { (_, to) -> b.headings.getOrElse(to) { "#$to" } },
            "citedBy" to b.cites.filter { it.second == k }.map { (from, _) -> b.headings.getOrElse(from) { "#$from" } },
            "prev" to b.headings.getOrNull(k - 1), "next" to b.headings.getOrNull(k + 1),
            "questions" to questions(bookName, k),
            "jev" to jev,
        )
    }

    /** The senses a Jev [table] holds against the lexicon's preferred one, by lemma. */
    private fun discounting(table: Map<*, *>?): Map<String, Map<*, *>> = if (!SENSES_ENABLED) emptyMap() else (table?.get("senses") as? List<*>).orEmpty()
        .mapNotNull { it as? Map<*, *> }.filter { it["discounts"] == true }.associateBy { it["lemma"].toString() }

    /**
     * Sentence [s] of a reading with each concept reclassed: by the sense rete or NARS where its book was crafted ([at]),
     * else by its section's Jev table ([sensed]); its class and lineage the learned sense, the lexicon's kept as `read`,
     * and `by` what typed it.
     */
    private fun discount(s: Map<*, *>, sensed: Map<String, Map<*, *>>, at: Locality): Map<*, *> {
        val sumo = SumoCorpus.classifier
        val concepts = (s["concepts"] as? List<*>).orEmpty().map { c0 ->
            val c = c0 as? Map<*, *> ?: return@map c0
            val lemma = c["lemma"]?.toString() ?: return@map c
            typed(lemma, at)?.takeIf { it.cls != c["class"] }?.let { t ->
                val id = sumo.classId(t.cls)?.value ?: return@let null
                LinkedHashMap<Any?, Any?>(c).apply { put("class", t.cls); put("is", lineage(id)); put("read", c["read"] ?: c["class"]); put("jev", t.e); put("by", t.by) }
            }?.let { return@map it }
            val j = sensed[lemma]?.takeIf { it["read"] == (c["read"] ?: c["class"]) } ?: return@map c
            val id = sumo.classId(j["sense"].toString())?.value ?: return@map c
            LinkedHashMap<Any?, Any?>(c).apply { put("class", j["sense"]); put("is", lineage(id)); put("read", j["read"]); put("jev", j["p"]); put("readP", j["readP"]); put("by", "jev") }
        }
        return LinkedHashMap<Any?, Any?>(s).apply { put("concepts", concepts) }
    }

    /** Class [id]'s three nearest ancestors by name. */
    private fun lineage(id: Int): List<String> = SumoCorpus.closure(id).toIntArray().filter { it != id }.sortedDescending().take(3)
        .map { SumoCorpus.classifier.className(SumoClassId(it)) }

    /** Section [k]'s parse reading, beside its book. */
    fun readingFile(name: String, k: Int) = File(books, "${safe(name)}.readings/$k.json")

    /** The constellation [book] is a member of, or null. */
    fun constellationOf(book: String): String? = root.listFiles { f -> f.isFile && f.name.endsWith(".members") }.orEmpty()
        .firstOrNull { f -> f.useLines { ls -> ls.any { it == book } } }?.name?.removeSuffix(".members")

    /** [text] in windows of whole sentences, at most [PASSAGE_CHARS] each; a longer sentence is cut at that length. */
    private fun windows(text: String): List<String> {
        val out = ArrayList<String>(); val w = StringBuilder()
        for (s in text.split(Regex("(?<=[.;:!?])\\s+"))) for (part in s.chunked(PASSAGE_CHARS)) {
            if (w.isNotEmpty() && w.length + part.length + 1 > PASSAGE_CHARS) { out.add(w.toString()); w.setLength(0) }
            if (w.isNotEmpty()) w.append(' ')
            w.append(part)
        }
        if (w.isNotEmpty()) out.add(w.toString())
        return out
    }

    /** A book's section texts, owned by the reading that requested them. */
    fun texts(book: String): List<String> {
        val f = File(books, "${safe(book)}.sections.jsonl").takeIf { it.isFile } ?: return emptyList()
        return f.useLines { lines -> lines.map { (reify(it) as? String).orEmpty() }.toList() }
    }

    /**
     * Questions the NARS state puts to section [k] of [bookName]: the open premises its norms wait on,
     * the conflicts it takes part in, and the force of the norms it states with the most support.
     */
    fun questions(bookName: String, k: Int): List<String> {
        val name = constellationOf(bookName) ?: return emptyList()
        val c = constellation(name)
        val b = c.bookOrdinal(bookName).takeIf { it >= 0 } ?: return emptyList()
        val g = (b shl 20) or k
        val mine = c.statements.indices.filter { c.support[it].contains(g) }.sortedByDescending { c.support[it].cardinality }
        val out = LinkedHashSet<String>()
        for (id in mine) c.statements[id].premise?.takeIf { it !in c.facts }?.let { out.add(question(it)) }
        for (id in mine) for (o in c.opponents(id)) {
            val s = c.statements[id]
            out.add("Must ${s.bearer} ${s.predicate.replace('_', ' ')}, or must ${s.bearer} not?")
        }
        for (id in mine.take(QUESTIONS)) c.statements[id].let { s ->
            out.add("When ${if (s.modality == Modality.MAY) "may" else "must"} ${s.bearer} ${s.predicate.replace('_', ' ')}?")
        }
        return out.take(QUESTIONS)
    }

    /**
     * Jev over the corpus a question reaches, preprocessed by the constellation's NARS state. The question
     * is parsed by CoreNLP: its nouns resolve to SUMO classes; premise-form text remains a candidate.
     * Code scoops the candidates: the open page, the sections of every member book sharing the most rare
     * lemmas with the question, and the norms its classes hold (stated, or deduced down is-a and revised)
     * with their NAL truth and opponents. One Jev request then answers, in parallel over that state: which
     * passage answers, whether any does, which norms bear, and which open premises the question suggests.
     * Neither parsed text nor model suggestions activate conditioned norms in this interface.
     */
    suspend fun oracle(key: String, bookName: String, k: Int, ask: String): Map<String, Any?> {
        requireDecisionAccess()
        val name = constellationOf(bookName) ?: return mapOf("error" to "book '$bookName' is in no constellation")
        val c = constellation(name)
        val sumo = SumoCorpus.classifier
        val doc = CoreNlpRuntime().use { it.analyze(ask) }
        val toks = doc.sentences.values().flatMap { it.tokens.values() }
        val lemmas = toks.filter { it.tag.startsWith("NN") || it.tag.startsWith("VB") || it.tag.startsWith("JJ") }
            .map { it.lemma.lowercase() }.filter { it.length > 2 && it.all(Char::isLetter) }.toSet()
        // Each noun in the sense its neighbours and the constellation's own bearer classes support, as curation reads bearers;
        // a noun whose lexicon sense the open page's Jev table discounts takes Jev's.
        val nouns = toks.filter { it.tag.startsWith("NN") }.map { it.lemma.lowercase() }.distinct()
        val believed = c.bearing.keys.fold(RoaringSeries.EMPTY) { acc, id -> acc or SumoCorpus.closure(id) }
        val sensed = discounting(tableOf(bookName, k))
        val classes = nouns.mapNotNull { l -> (sensed[l] ?: sensed[l.removeSuffix("s")])?.let { sumo.classId(it["sense"].toString())?.value }
            ?: (SumoCorpus.nounSense(l, nouns, believed).takeIf { it >= 0 } ?: SumoCorpus.nounSense(l.removeSuffix("s"), nouns, believed)).takeIf { it >= 0 } }
            .distinct()
        val mask = classes.fold(RoaringSeries.EMPTY) { acc, id -> acc or SumoCorpus.closure(id) }
        val stated = NormClauses.applicabilityFacts(doc)
        // Passages: windows of whole sentences over every member section; the open page's best windows first,
        // then the windows richest in the question's rarer lemmas.
        val all = c.books.flatMapIndexed { b, bk -> texts(bk.name).flatMapIndexed { s, t -> windows(t).map { Triple(b, s, it) } } }
        fun words(t: String) = t.lowercase().split(Regex("[^a-z]+")).filter { it.length > 2 }
        val df = HashMap<String, Int>()
        val bags = all.map { (_, _, t) -> words(t).filter { w -> lemmas.any { w.startsWith(it) } }.groupingBy { it }.eachCount() }
        for (bag in bags) for (l in lemmas) if (bag.keys.any { it.startsWith(l) }) df[l] = (df[l] ?: 0) + 1
        val scores = DoubleArray(all.size) { i -> lemmas.sumOf { l ->
            val tf = bags[i].entries.sumOf { (w, n) -> if (w.startsWith(l)) n else 0 }
            if (tf == 0) 0.0 else (1 + kotlin.math.ln(tf.toDouble())) * kotlin.math.ln((all.size + 1.0) / ((df[l] ?: 0) + 1))
        } }
        val open = c.bookOrdinal(bookName)
        val byScore = all.indices.sortedByDescending { scores[it] }
        val picked = (byScore.filter { all[it].first == open && all[it].second == k }.take(OPEN_PASSAGES) + byScore.filter { scores[it] > 0 })
            .distinct().take(PASSAGES)
        fun pid(i: Int) = "P" + i.toString().padStart(2, '0')
        val passages = picked.mapIndexed { i, a -> pid(i) to mapOf("book" to c.books[all[a].first].name,
            "section" to c.books[all[a].first].headings.getOrElse(all[a].second) { "#${all[a].second}" }, "text" to all[a].third) }.toMap()
        // Norms: held by the question's classes, then those sharing its lemmas, then the open page's.
        val held = classes.flatMap { c.held(it, SumoCorpus.closure(it)) }.flatMap { it.statements.toList() }
        val worded = c.statements.indices.filter { id -> c.statements[id].let { s -> lemmas.any { l -> l in s.bearer || l in s.action || s.obj?.contains(l) == true } } }
        val paged = if (open >= 0) c.statements.indices.filter { c.support[it].contains((open shl 20) or k) } else emptyList()
        val norms = (held + worded.sortedByDescending { c.truth(it).expectation() } + paged).distinct().take(NORMS_ASKED)
        fun nid(i: Int) = "N" + i.toString().padStart(2, '0')
        val normState = norms.mapIndexed { i, id -> val s = c.statements[id]; val t = c.truth(id)
            nid(i) to mapOf("norm" to s.sentence, "frequency" to t.frequency, "confidence" to t.confidence,
                "books" to c.booksStating(id).map { c.books[it].name }, "opposedBy" to c.opponents(id).map { c.statements[it].sentence }) }.toMap()
        val premises = norms.mapNotNull { c.statements[it].premise }.filter { askable(it) }.distinct().take(PREMISES_ASKED)
        val questions = LinkedHashMap<String, Map<String, Any?>>()
        questions["where"] = Jev.choice("Which passage in `passages` answers `question`? Choose none when no passage answers it.",
            passages.keys.associateWith { null } + ("none" to "No passage answers the question"))
        questions["exists"] = Jev.noul("Does any passage in `passages` state or directly imply the answer to `question`?",
            "At least one passage states or directly implies the answer", "No passage addresses the question")
        normState.keys.forEach { n -> questions["bears_$n"] = Jev.noul("Does the norm `norms.$n` bear on the answer to `question`?") }
        premises.forEachIndexed { i, p -> questions["premise_$i"] = Jev.noul("Does `question` state or presuppose this: ${question(p)}") }
        val state = mapOf("question" to ask, "passages" to passages, "norms" to normState)
        val reply = asked(key, state, questions)
        val answers = reply["answers"] as? Map<*, *> ?: return mapOf("error" to "Jev returned no answers", "reply" to reply)
        val where = Jev.answerOf(answers, "where", questions.getValue("where"))
        val p = (where?.get("probabilities") as? Map<*, *>).orEmpty()
        val ranked = passages.entries.sortedByDescending { (p[it.key] as? Number)?.toDouble() ?: 0.0 }
            .map { (id, v) -> v + mapOf("id" to id, "p" to ((p[id] as? Number)?.toDouble() ?: 0.0)) }
        val established = premises.filterIndexed { i, _ -> Jev.noulOf(answers, "premise_$i") >= HOLDS }
        // This interface has no explicit premise arrays. Parsed text and model suggestions do not fire conditions.
        val fired = c.fire(mask, emptySet())
        return mapOf(
            "question" to ask, "constellation" to name, "model" to reply["model"], "usage" to reply["usage"], "asked" to reply["asked"],
            "exists" to Jev.noulOf(answers, "exists"), "choice" to where?.get("choice"), "confidence" to where?.get("confidence"),
            "passages" to ranked.take(RANKED),
            "classes" to classes.map { sumo.className(SumoClassId(it)) }, "facts" to emptyList<String>(),
            "factsSource" to "no-explicit-assumptions", "parsedCandidates" to stated.toList(),
            "withheldReason" to "parsed-and-legacy-facts-and-model-suggestions-are-unverified", "withheldLegacyFacts" to c.facts.toList(),
            "modelSuggestedFacts" to established,
            "norms" to norms.mapIndexed { i, id -> normEntry(c, id) + mapOf("sentence" to c.statements[id].sentence, "bears" to Jev.noulOf(answers, "bears_${nid(i)}")) }
                .sortedByDescending { it["bears"] as Double },
            "premises" to premises.mapIndexed { i, pr -> mapOf("premise" to pr, "question" to question(pr), "holds" to Jev.noulOf(answers, "premise_$i")) },
            "fires" to fired.fires.toIntArray().take(RANKED).map { c.statements[it].sentence },
            "pending" to fired.pending.entries.take(RANKED).associate { (pr, ids) -> question(pr) to ids.toIntArray().map { c.statements[it].sentence } },
            "blocked" to fired.blocked.entries.take(RANKED).associate { (pr, ids) -> question(pr) to ids.toIntArray().map { c.statements[it].sentence } },
            "conflicted" to fired.conflicted.entries.take(RANKED).associate { (pr, ids) -> question(pr) to ids.toIntArray().map { c.statements[it].sentence } },
        )
    }

    /**
     * Per sentence, everything the parse [doc] of [body] registered: each noun a concept typed by SUMO (with its
     * nearest ancestors), each named entity, each predicate, and the statements read from it.
     */
    private fun sentences(body: String, doc: borg.trikeshed.nlp.NlpDocument, parties: Map<String, PartyAliases.Party> = emptyMap()): List<Map<String, Any?>> {
        val sumo = SumoCorpus.classifier
        val bySentence = NormClauses.extract(doc, parties = parties).groupBy { it.sentence }
        return doc.sentences.values().map { s ->
                val said = body.substring(s.begin, s.end).replace(Regex("\\s+"), " ").trim()
                val toks = s.tokens.values()
                val concepts = toks.filter { it.tag.startsWith("NN") }.map { t ->
                    val lemma = t.lemma.lowercase()
                    val id = SumoCorpus.nounClassId(lemma).takeIf { it >= 0 } ?: SumoCorpus.nounClassId(lemma.removeSuffix("s"))
                    linkedMapOf("word" to t.word, "lemma" to lemma, "class" to if (id >= 0) sumo.className(SumoClassId(id)) else null, "is" to if (id >= 0) lineage(id) else emptyList())
                }.distinctBy { it["lemma"] }
                val entities = toks.filter { it.ner != "O" }.groupBy { it.ner }.mapValues { (_, ts) -> ts.map { it.word }.distinct() }
                val predicates = toks.filter { it.tag.startsWith("VB") }.map { it.lemma.lowercase() }.distinct()
                val read = bySentence[said].orEmpty().map { c ->
                    val st = NormStatement.of(c) { bearerClass(it) }
                    linkedMapOf("bearer" to st.bearer, "force" to st.modality.key, "action" to st.action, "object" to st.obj,
                        "condition" to st.condition, "class" to if (st.bearerClass >= 0) sumo.className(SumoClassId(st.bearerClass)) else null)
                }
                linkedMapOf("text" to said, "tokens" to toks.size, "concepts" to concepts, "entities" to entities,
                    "predicates" to predicates, "statements" to read)
            }
    }

    /**
     * [c] stands in the ring under [runId]: a book read before this daemon started is not in the ring yet,
     * so its saved reading (sections, statements, concepts) goes in as it stands, with no parse, and the
     * constellation's conflicts bridge the sections stating each side.
     */
    private fun stand(c: Constellation, runId: Int) {
        val trail = borg.trikeshed.lcnc.LcncTrail.live
        for (bk in c.books) if (bk.headings.isNotEmpty() && !trail.known("$CURATE/${bk.name}/${sectionKeys(bk.headings)[0]}"))
            forBook(bk.name).replay(trail, runId, bk)
        val keysOf = c.books.map { sectionKeys(it.headings) }
        fun sectionNode(g: Int): Int? = keysOf.getOrNull(g ushr 20)?.let { ks ->
            ks.getOrNull(g and 0xFFFFF)?.let { h -> trail.node(CURATE, listOf(c.books[g ushr 20].name), h, "book.section") } }
        for ((x, y) in c.conflicts().take(CONFLICT_LINKS)) {
            val a = c.support[x].toIntArray().firstOrNull()?.let(::sectionNode) ?: continue
            val b = c.support[y].toIntArray().firstOrNull()?.let(::sectionNode) ?: continue
            if (a != b) trail.link(runId, a, b, "conflict: ${c.statements[x].predicate.replace('_', ' ')}")
        }
    }

    /** Every saved constellation stands in the ring again, as its members were last joined, and its RDF stands in [rdfSink]. */
    suspend fun restore() {
        // The sense memory stands before the books load, so their bearers and concepts are typed by the overlay.
        if (SENSES_ENABLED) memory()
        val saved = root.listFiles { f -> f.isFile && f.name.endsWith(".members") }.orEmpty()
        for (f in saved) {
            val c = constellation(f.name.removeSuffix(".members"))
            // Editions of one work align oldest → newest, as each join aligned them.
            for (i in c.books.indices) for (j in i + 1 until c.books.size) if (c.books[i].work == c.books[j].work) {
                if (c.books[i].date <= c.books[j].date) c.align(i, j) else c.align(j, i)
            }
            if (c.books.isNotEmpty()) {
                stand(c, borg.trikeshed.lcnc.LcncTrail.live.run("$JOIN/${c.name}"))
                publishRdf(c)
            }
        }
    }

    private val join = LcncNodeRunner { node, inputs ->
        val name = node.params["constellation"]?.takeIf { it.isNotBlank() } ?: error("constellation.join: name the constellation")
        val releaseCid = (inputs["releaseCid"] ?: inputs["releaseCid?"] ?: node.params["releaseCid"])
            ?.toString()?.takeIf(String::isNotBlank)
        if (releaseCid != null) {
            val admission = requireNotNull(reviewRelease) { "Authenticated curation review is unavailable" }(ContentId(releaseCid))
            val output = DocumentCurationFacts.reviewed(admission)
            val store = requireNotNull(cas)
            val cid = store.put(CanonicalCbor.encodeMap(mapOf("kind" to "reviewed-result", "constellation" to name,
                "releaseCid" to releaseCid, "relationships" to output.view.toList())))
            store.sync()
            return@LcncNodeRunner mapOf("constellation" to name, "outputCid" to cid.value,
                "relationships" to output.view.map { it + mapOf("outputCid" to cid.value) },
                "snapshotCid" to admission["snapshotCid"], "approvalCid" to admission["approvalCid"],
                "releaseCid" to releaseCid, "reviewStatus" to "approved", "synthetic" to admission["synthetic"])
        }
        val bookName = (inputs["book"] ?: inputs["book?"])?.toString() ?: node.params["book"] ?: error("constellation.join: no book")
        val selected = forBook(bookName)
        val checked = selected.load(bookName) ?: error("constellation.join: book '$bookName' is not curated")
        require(checked.name == bookName) { "constellation.join: saved book identity differs" }
        require(!selected.customerOntologyBook(bookName, checked)) {
            "Customer ontology relationships require a reviewed releaseCid"
        }
        if (SENSES_ENABLED) selected.memory()
        val book = selected.load(bookName) ?: error("constellation.join: book '$bookName' is not curated")
        require(book.name == bookName && !selected.customerOntologyBook(bookName, book)) {
            "constellation.join: saved book changed or requires reviewed relationships"
        }
        // A member curated again is read again: the constellation is cleared and rebuilt from its
        // members' saved books, so the new reading replaces the old one in statements, truth,
        // conflicts, alignment and tells — never kept stale, never counted twice.
        if (live[name]?.bookOrdinal(bookName)?.let { it >= 0 && live[name]!!.books[it].statements != book.statements } == true) live.remove(name)
        val c = constellation(name)
        val at = c.bookOrdinal(bookName).takeIf { it >= 0 } ?: c.join(book).also {
            File(root, "$name.members").appendText(bookName + "\n")
        }
        // Editions of one work align oldest → newest.
        for (other in c.books.indices) if (other != at && c.books[other].work == book.work) {
            val (older, newer) = if (c.books[other].date <= book.date) other to at else at to other
            c.align(older, newer)
        }
        val frontier = publish(c)
        stand(c, borg.trikeshed.lcnc.LcncTrail.live.lastRun())
        val admissible = c.admissible()
        val rules = admissible.map { id ->
            val s = c.statements[id]
            mapOf("antecedent" to s.antecedent, "consequent" to s.consequent, "copula" to "==>", "discount" to c.truth(id).confidence)
        }
        bank?.let { tell(it, c, admissible) }
        val turtle = rdf(c)
        publishRdf(c, turtle)
        mapOf("constellation" to name, "books" to c.books.size, "statements" to c.statements.size,
            "restated" to c.restated().size, "conflicts" to c.conflicts().size, "rules" to rules,
            "rdf" to turtle, "frontier" to frontier, "tasks" to tasks(c),
            "unresolved" to (c.conflicts().isNotEmpty() || c.open().isNotEmpty()))
    }

    /**
     * The frontier as board commands for `kanban.submit`: each conflict and each norm restated by
     * [RESTATED_TASK] or more books is a card whose id is its blackboard address, so a re-join
     * resubmits the same card and its idempotency key changes only when the statement's truth does.
     */
    private fun tasks(c: Constellation): List<Map<String, Any?>> {
        val prefix = "constellation/${c.name}"
        fun card(address: String, title: String, goal: String, truth: String, priority: Int) = mapOf(
            "jobId" to address, "title" to title, "priority" to priority, "tags" to listOf(LANGUAGE, c.name),
            "idempotencyKey" to "$address#$truth",
            "spec" to "GOAL: $goal\nMUST: Cite the sections under $address.\nSOURCE: $address",
        )
        val conflicts = c.conflicts().take(SAMPLE).map { (x, y) ->
            val a = c.statements[x]; val b = c.statements[y]
            card("$prefix/conflict/${a.id}~${b.id}", "conflict: ${a.sentence} / ${b.sentence}",
                "Decide which force holds for ${a.bearer} ${a.predicate.replace('_', ' ')}.",
                "${c.support[x].cardinality}:${c.support[y].cardinality}", 1)
        }
        val restated = c.restated().filter { c.booksStating(it).size >= RESTATED_TASK }
            .sortedByDescending { c.support[it].cardinality }.take(SAMPLE).map { id ->
                val s = c.statements[id]; val t = c.truth(id)
                card("$prefix/norm/${s.id}", "restated: ${s.sentence}", "Write the norm up for the ${c.name} wiki.",
                    "%.2f/%.2f".format(t.frequency, t.confidence), 2)
            }
        // A premise norms wait on is a question the next reading answers: "Is the rent due?".
        val premises = c.open().entries.sortedByDescending { it.value.cardinality }.take(SAMPLE).map { (p, ids) ->
            card("$prefix/premise/${p.replace(' ', '_')}", "premise: ${question(p)}",
                "Find the sections that state whether ${p.replace(" be ", " is ")}; ${ids.cardinality} norms wait on it.",
                "${ids.cardinality}", 3)
        }
        return conflicts + restated + premises
    }

    /** A premise with a subject and a predicate: a condition of one word ("if authorize") names no proposition to hold. */
    private fun askable(premise: String) = premise.split(' ').size >= 2

    /** A premise in fact form as a yes/no question: "rent be due" → "Is the rent due?". */
    private fun question(premise: String): String {
        val w = premise.split(' ')
        val be = w.indexOf("be")
        return if (be > 0) "Is the ${w.subList(0, be).joinToString(" ")} ${w.subList(be + 1, w.size).joinToString(" ")}?"
        else "Does the ${w.dropLast(1).joinToString(" ")} ${w.last()}?"
    }

    /**
     * `constellation.render`: the return edge. Statements become sentences and the sentences are read
     * back through the parser; a statement whose sentence parses to another key is drift. With `text?`
     * wired the statements are that text's; else the constellation's restated statements. A carried
     * loop over `text` reaches its fixed point when parse ∘ render is idempotent.
     */
    private val render = LcncNodeRunner { node, inputs -> CoreNlpRuntime().use { nlp ->
        val text = (inputs["text"] ?: inputs["text?"]) as? String
        fun read(t: String) = NormClausesNode.sections(t).flatMap { NormClauses.extract(nlp.analyze(it)) }.map { NormStatement.of(it, ::bearerClass) }
        val statements = if (text != null) read(text).distinctBy { it.key } else {
            val name = node.params["constellation"]?.takeIf { it.isNotBlank() } ?: error("constellation.render: name the constellation or wire text")
            constellation(name).let { c -> c.restated().map { c.statements[it] } }
        }
        val drift = statements.mapNotNull { s ->
            val back = read(s.sentence).map { it.key }
            if (s.key in back) null else mapOf("id" to s.id, "sentence" to s.sentence, "key" to s.key, "readBack" to back)
        }
        mapOf("text" to statements.joinToString("\n\n") { it.sentence }, "statements" to statements.size, "drift" to drift)
    } }

    /**
     * A saved book's reading into the activity ring, as curation laid it: each section a leaf of the
     * book, each statement a line of the sections that state it, its concepts linked into the shared
     * pool. The concept atom is the last lexicon noun of the bearer and object phrases (the parse's
     * noun tags are not saved with the book).
     */
    private fun replay(trail: borg.trikeshed.lcnc.LcncTrail, run: Int, b: Book) {
        val bySection = Array(b.headings.size) { ArrayList<Int>() }
        for ((i, secs) in b.support.withIndex()) for (k in secs) if (k in bySection.indices) bySection[k].add(i)
        fun atom(phrase: String?): String? = phrase?.split(' ')?.lastOrNull { it.length > 2 && it.all(Char::isLetter) && SumoCorpus.nounClassId(it) >= 0 }
        val keys = sectionKeys(b.headings)
        val crafted = if (SENSES_ENABLED && mem != null) located(b.name).at else null
        for ((k, heading) in keys.withIndex()) {
            // The section's Jev table, where one stands, files each concept under the sense Jev holds for it.
            val sensed = discounting(tableOf(b.name, k))
            val at = trail.node(CURATE, listOf(b.name), heading, "book.section")
            trail.emit(run, borg.trikeshed.lcnc.LcncTrail.Kind.END, at, "${bySection[k].size} statements · ${k + 1}/${b.headings.size}")
            for ((j, i) in bySection[k].withIndex()) {
                val st = b.statements[i]
                val sNode = trail.node(CURATE, listOf(b.name, heading), "s$j", "book.statement")
                trail.emit(run, borg.trikeshed.lcnc.LcncTrail.Kind.END, sNode,
                    listOfNotNull(st.bearer, st.modality.key, st.action.replace('_', ' '), st.obj, st.condition).joinToString(" · "))
                ring(trail, run, sNode, st, atom(st.bearer), atom(st.obj), sensed, crafted)
            }
        }
        for ((from, to) in b.cites) if (from in keys.indices && to in keys.indices)
            trail.link(run, trail.node(CURATE, listOf(b.name), keys[from], "book.section"),
                trail.node(CURATE, listOf(b.name), keys[to], "book.section"), "cites")
    }

    /**
     * Ring keys of a book's sections: the heading bounded for display, and a heading that repeats in the
     * book (two entries both headed "REG") carries its ordinal, so distinct sections never share a node.
     */
    fun sectionKeys(headings: List<String>): List<String> {
        val seen = HashSet<String>()
        return headings.mapIndexed { k, h -> h.take(48).let { if (seen.add(it)) it else "$it #$k" } }
    }

    /**
     * A statement's concepts into the activity ring. Concepts are one pool across every book (root
     * [POOL], one column per SUMO class): the same concept read in two books is one node, so its edges
     * reach into both and common concepts from uncommon sources meet in one place. A concept is filed under the class
     * the overlay types it as where its book was crafted ([at]), else under the sense its section's Jev table holds
     * against the class it would be filed under ([sensed], by lemma), else under that class.
     */
    private fun ring(trail: borg.trikeshed.lcnc.LcncTrail, run: Int, statement: Int, st: NormStatement, bearer: String?, obj: String?,
                     sensed: Map<String, Map<*, *>> = emptyMap(), at: Locality? = null) {
        val sumo = SumoCorpus.classifier
        fun hub(lemma: String, read: Int): Int {
            val learned = at?.let { a -> (typed(lemma.lowercase(), a) ?: typed(lemma.lowercase().removeSuffix("s"), a))?.let { sumo.classId(it.cls)?.value } }
            val j = (sensed[lemma.lowercase()] ?: sensed[lemma.lowercase().removeSuffix("s")])
                ?.takeIf { read >= 0 && it["read"] == sumo.className(SumoClassId(read)) }
            val cls = learned ?: j?.let { sumo.classId(it["sense"].toString())?.value } ?: read
            return trail.node(POOL, listOf(if (cls >= 0) sumo.className(SumoClassId(cls)) else "Unclassified"), lemma, "concept")
        }
        bearer?.let { b -> trail.link(run, statement, hub(b, if (st.bearerClass >= 0) st.bearerClass else SumoCorpus.nounClassId(b)), "subject") }
        obj?.let { o -> trail.link(run, statement, hub(o, SumoCorpus.nounClassId(o)), st.modality.key + " " + st.action.replace('_', ' ')) }
    }

    /**
     * The bearer's SUMO class: the class the sense rete or NARS holds for its head noun where the book was crafted
     * ([at]); else the sense of its head noun its [neighbors] and the [believed] classes support most (preferred sense
     * when both are silent); else its named-entity type.
     */
    private fun bearerClass(c: NormClause, neighbors: Collection<String> = emptyList(), believed: RoaringSeries = RoaringSeries.EMPTY,
                            at: Locality? = null): Int {
        val h = c.head
        at?.let { a -> (typed(h, a) ?: typed(h.removeSuffix("s"), a))?.let { t -> SumoCorpus.classifier.classId(t.cls)?.value?.let { return it } } }
        SumoCorpus.nounSense(h, neighbors, believed).takeIf { it >= 0 }?.let { return it }
        SumoCorpus.nounSense(h.removeSuffix("s"), neighbors, believed).takeIf { it >= 0 }?.let { return it }
        return NER_CLASS[c.ner]?.let { SumoCorpus.classifier.classId(it)?.value } ?: -1
    }

    /** The SUMO class names of [lemma]'s noun senses, as its reading names them: the lemma's own senses, else its singular's. */
    private fun senseOptions(lemma: String): List<String> {
        val sumo = SumoCorpus.classifier
        val ids = SumoCorpus.nounSenses(lemma).takeIf { it.isNotEmpty() } ?: SumoCorpus.nounSenses(lemma.removeSuffix("s"))
        return ids.map { sumo.className(SumoClassId(it)) }.distinct()
    }

    // ── Senses: CoreNLP proposes the word and the lexicon's senses, Jev judges them, the judgments are rows per locality,
    //    and a row standing in a cap types the word without asking. ──

    /** Where a book was crafted, and what placed its year: `notes`, `front` (roman-paged front matter), `jev`, `opening` or `none`. */
    class Located(val at: Locality, val year: Int, val by: String, val unmapped: Int, val nouns: Int)

    private val located = HashMap<String, Pair<Long, Located>>()

    /**
     * Where [name] was crafted. Its year: the curation notes' date; else the year its title states
     * ([FrontMatter.titleYear]); else the commonest year, in digits or uppercase roman numerals, of its roman-paged front
     * matter (title page, imprint, preface); else the latest year its Jev tables hold a date of the work's own time; else
     * the commonest year its opening states. Its register: the share of its lowercase nouns the lexicon does not map.
     */
    fun located(name: String): Located {
        val stamp = bookFile(name).lastModified() * 31 + tableShelf(name).stamp()
        synchronized(located) { located[name]?.takeIf { it.first == stamp }?.let { return it.second } }
        // The book's own record, read here rather than loaded: loading a book types its bearers where it is located.
        val record = bookFile(name).takeIf { it.isFile }?.let { reifyMap(it.readText()) }
        val sections = (record?.get("headings") as? List<*>)?.size ?: 0
        fun commonest(ys: IntArray) = ys.toList().groupingBy { it }.eachCount().entries.maxWithOrNull(compareBy({ it.value }, { it.key }))?.key ?: 0
        fun stated(t: String) = FrontMatter.years(t) + FrontMatter.romanYears(t)
        val notes = record?.get("date")?.toString()?.let { Regex("\\b(1[4-9]|20)\\d\\d\\b").find(it)?.value?.toInt() } ?: 0
        val front = constellationOf(name)?.let { File(root.parentFile, "files/$it/$name.extract.md") }?.takeIf { it.isFile }?.let { f ->
            f.bufferedReader().use { r ->
                val buf = CharArray(FrontMatter.FRONT_LIMIT); var n = 0
                while (n < buf.size) { val got = r.read(buf, n, buf.size - n); if (got < 0) break; n += got }
                String(buf, 0, n)
            }
        }?.let(FrontMatter::paged)?.let { commonest(stated(it)) } ?: 0
        val jev = tablesOf(name).flatMap { (_, t) ->
            (t["dates"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
                .filter { ((it["date"] as? Number)?.toDouble() ?: 0.0) >= HOLDS && ((it["late"] as? Number)?.toDouble() ?: 1.0) <= 1 - HOLDS }
                .flatMap { FrontMatter.years(it["tagged"].toString()).toList() }
        }.maxOrNull() ?: 0
        val openingText = File(books, "${safe(name)}.sections.jsonl").takeIf { it.isFile }
            ?.useLines { lines -> lines.firstOrNull()?.let { reify(it) as? String } }.orEmpty()
        val opening = commonest(stated(openingText.take(FrontMatter.FRONT_CHARS)))
        val (year, by) = listOf(notes to "notes", FrontMatter.titleYear(name) to "title", front to "front", jev to "jev", opening to "opening")
            .firstOrNull { it.first > 0 } ?: (0 to "none")
        var nouns = 0; var unmapped = 0
        // The register from a sample of the book's readings, at most REGISTER_SECTIONS of them spread evenly.
        val readings = readingShelf(name)
        for (k in 0 until sections step maxOf(1, sections / REGISTER_SECTIONS)) readings.read(k)?.let { bytes ->
            for (s in reify(bytes.decodeToString()) as? List<*> ?: emptyList<Any?>()) for (c in ((s as? Map<*, *>)?.get("concepts") as? List<*>).orEmpty()) {
                val m = c as? Map<*, *> ?: continue
                val w = m["word"]?.toString().orEmpty()
                if (w.length < 3 || !w.all { it in 'a'..'z' }) continue
                nouns++; if (m["class"] == null) unmapped++
            }
        }
        val out = Located(Locality.of(year, Register.of(unmapped, nouns)), year, by, unmapped, nouns)
        synchronized(located) { located[name] = stamp to out }
        return out
    }

    /**
     * Section [k]'s sense judgments into [m], each one judgment of its word in book [name], crafted in [at], under the
     * source its table names (a window of the section). A row without the judge's whole distribution over its menu (a
     * table kept before distributions were) is not a menu choice and is not read.
     */
    private fun observe(m: SenseMemory, name: String, k: Int, at: Locality, table: Map<*, *>): Int {
        if (!SENSES_ENABLED) return 0
        var n = 0
        for (row in (table["senses"] as? List<*>).orEmpty()) {
            val r = row as? Map<*, *> ?: continue
            val lemma = r["lemma"]?.toString() ?: continue
            val judged = (r["probabilities"] as? Map<*, *>)?.mapNotNull { (o, p) -> (p as? Number)?.let { o.toString() to it.toDouble() } }?.toMap() ?: continue
            if (m.observe(lemma, at, name, r["source"]?.toString() ?: cid("$name\u0000$k\u0000${r["sentence"]}"), judged)) n++
        }
        return n
    }

    /** Every member book's tables into [m]: what Jev already answered primes NARS. */
    private fun prime(m: SenseMemory) {
        for (f in root.listFiles { x -> x.isFile && x.name.endsWith(".members") }.orEmpty())
            for (name in f.readLines().filter { it.isNotBlank() }.distinct()) {
                val tables = tablesOf(name).takeIf { it.isNotEmpty() } ?: continue
                val at = located(name).at
                for ((k, t) in tables) observe(m, name, k, at, t)
            }
    }

    /** [m] to [senseFile], whole or not at all. */
    private fun save(m: SenseMemory) {
        if (!SENSES_ENABLED) return
        val tmp = File(root, "${senseFile.name}.tmp").apply { writeText(m.write()) }
        java.nio.file.Files.move(tmp.toPath(), senseFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    /**
     * The caps the rows stand in, traced against the last pass. Where a word is read, its row ([SenseMemory.sense]) comes
     * to focus in the most specific class whose nested cap holds it ([ConceptTree.focus]); at confidence T/(T + K/2) ≥
     * 49/50 ([SenseRow.eternal]) the word stands in that cap, and a word standing in a menu class's cap is typed without
     * asking Jev. Every test is an integer plane on the row's counts, so K, the classes the judge was offered, sets the
     * evidence a word needs: 24.5 judgments per class. Nothing is minted: the caps are a function of the rows, and the
     * trace records how the points moved between them since the last pass: `+` entered, `-` left, or rolled `up` to a
     * class above, `down` to one below, or `across` through the narrowest class above both. The first trace records the
     * move from the sense rules NARS minted before the rows, and retracts them from the rules ledger and the live rete.
     */
    private fun trace(m: SenseMemory): Traced {
        if (!SENSES_ENABLED) return Traced(0, 0, 0, 0)
        val now = HashMap<String, String>()
        for ((lemma, at) in m.held().view) {
            val row = m.sense(lemma, at)?.takeIf { it.eternal() } ?: continue
            ConceptTree.answer(row, m)?.let { now[condition(lemma, at)] = it.cls }
        }
        val before = synchronized(caps) {
            if (caps.isEmpty() && capsFile.isFile) capsFile.forEachLine { l -> l.split('\t').takeIf { it.size == 2 }?.let { caps[it[0]] = it[1] } }
            HashMap(caps)
        }
        val first = before.isEmpty() && !capsFile.isFile
        if (first) {
            val minted = NarsDurableLedger.readRules(forge).filter { it.provenanceCid == SENSES }
            for (r in minted) { before[r.antecedent] = r.consequent; NarsDurableLedger.appendRetraction(forge, r) }
            liveRete?.retract { it.provenanceCid == SENSES }
        }
        val sumo = SumoCorpus.classifier
        fun id(cls: String) = sumo.classId(cls)?.value ?: -1
        val log = StringBuilder(); val stamp = System.currentTimeMillis()
        var entered = 0; var rolled = 0; var left = 0
        for ((k, cls) in now.entries.sortedBy { it.key }) {
            val was = before[k]
            if (was == cls) continue
            if (was == null) { entered++; log.append(stamp).append("\t+\t").append(k).append('\t').append(cls).append('\n'); continue }
            rolled++
            val a = id(was); val b = id(cls)
            val way = when {
                a < 0 || b < 0 -> "across"
                SumoCorpus.closure(a).contains(b) -> "up"
                SumoCorpus.closure(b).contains(a) -> "down"
                else -> "across"
            }
            log.append(stamp).append('\t').append(way).append('\t').append(k).append('\t').append(was).append('\t').append(cls)
            if (way == "across" && a >= 0 && b >= 0) {
                var meet = -1; var ic = -1f
                (SumoCorpus.closure(a) and SumoCorpus.closure(b)).forEach { c -> val x = SumoCorpus.informationOf(c); if (x > ic) { ic = x; meet = c } }
                if (meet >= 0) log.append('\t').append(ConceptTree.name(meet))
            }
            log.append('\n')
        }
        for ((k, cls) in before.entries.sortedBy { it.key }) if (k !in now) { left++; log.append(stamp).append("\t-\t").append(k).append('\t').append(cls).append('\n') }
        if (log.isNotEmpty()) traceFile.appendText(log.toString())
        if (first || entered + rolled + left > 0) {
            val tmp = File(root, "${capsFile.name}.tmp").apply { writeText(now.entries.sortedBy { it.key }.joinToString("") { "${it.key}\t${it.value}\n" }) }
            java.nio.file.Files.move(tmp.toPath(), capsFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
        synchronized(caps) { caps.clear(); caps.putAll(now) }
        replant()
        return Traced(now.size, entered, rolled, left)
    }

    /** One trace: the caps standing, and the points that entered one, rolled between two, or left one. */
    class Traced(val caps: Int, val entered: Int, val rolled: Int, val left: Int)

    /** A sense's condition: the word read in a locality. */
    private fun condition(lemma: String, at: Locality) = ConceptTree.condition(lemma, at)

    /** The menu class a cap types [lemma] as in [at] without asking, or null. */
    private fun capped(lemma: String, at: Locality): String? = if (!SENSES_ENABLED) null else tree.production(lemma, at)

    /** The class [lemma] denotes in [at]; null when neither a rule nor a belief holds one, and the lexicon's sense stands. */
    private fun typed(lemma: String, at: Locality): ConceptTree.Typed? = if (!SENSES_ENABLED) null else tree.typed(lemma, at)

    /** The class the overlay types [lemma] as where [book] was crafted, by name; null when it types it nowhere there. */
    fun conceptClass(book: String, lemma: String): String? =
        if (!SENSES_ENABLED || mem == null) null else located(book).at.let { at -> (typed(lemma, at) ?: typed(lemma.removeSuffix("s"), at))?.cls }

    /** True when Jev holds, somewhere the word was read, that none of the senses offered for [lemma] is the one it is used in. */
    private fun refused(lemma: String): Boolean = mem?.let { m -> synchronized(m) { m.contexts(lemma) } }?.view?.any { (_, r) ->
        r.none >= 0 && r.holds(r.none)
    } == true

    /**
     * Classes posited for the nouns of [c] the lexicon cannot type, or whose offered senses Jev refused, by transport
     * ([PositTransport]): each such head's statements pass through the verbs it bears and land on the classes of those
     * verbs' typed bearers, in proportion, its own typed statements taken out first. The classes it lands on most, each
     * informative enough to say something ([POSIT_INFORMATION]), at most [POSITS] per head.
     */
    private fun posits(c: Constellation): Map<String, List<String>> {
        if (!SENSES_ENABLED) return emptyMap()
        val sumo = SumoCorpus.classifier
        val wanted = HashMap<String, Boolean>()
        val t = PositTransport()
        for (s in c.statements) {
            val head = s.bearer.substringAfterLast(' ')
            val placed = head.length >= 3 && head.all { it in 'a'..'z' } &&
                wanted.getOrPut(head) { senseOptions(head).isEmpty() || refused(head) }
            t.add(s.action, s.bearerClass, if (placed) head else null)
        }
        val out = HashMap<String, List<String>>()
        for (head in t.placed) t.posits(t.land(head), POSITS, POSIT_INFORMATION).takeIf { it.isNotEmpty() }
            ?.let { ids -> out[head] = ids.map { sumo.className(SumoClassId(it)) } }
        return out
    }

    /** The sense memory as a report: per [lemma] (or the rows nearest a cap when none), its rows where [book] was crafted. */
    fun senses(lemma: String?, book: String?): Map<String, Any?> {
        if (!SENSES_ENABLED) return mapOf("enabled" to false)
        val at = book?.takeIf { it.isNotBlank() }?.let { located(it) }
        val books = root.listFiles { x -> x.isFile && x.name.endsWith(".members") }.orEmpty().flatMap { it.readLines() }.filter { it.isNotBlank() }.distinct()
            .associateWith { located(it).let { l -> mapOf("at" to l.at.term, "year" to l.year, "by" to l.by, "unmapped" to l.unmapped, "nouns" to l.nouns) } }
        val memory = memory()
        return synchronized(memory) {
            // A row as read: its K classes, T judgments, confidence T/(T + K/2) and spot radius 1/(2√T) in radians, and per
            // class its share and its margin z, the cap's edge against the spot in spot radii (|z| < 2 straddles), most first.
            fun row(r: SenseRow) = mapOf("K" to r.width, "T" to r.mass.toDouble() / Nal.UNIT, "c" to r.confidence, "eternal" to r.eternal(), "radius" to r.radius,
                "classes" to (0 until r.width).sortedByDescending { r.share[it] }.map { i ->
                    mapOf("class" to memory.className(r.classes[i]), "share" to r.share[i], "z" to r.margin(i), "holds" to r.holds(i), "offered" to r.everywhere(i)) })
            if (lemma.isNullOrBlank()) {
                val near = memory.held().view.mapNotNull { (l, a) -> memory.sense(l, a)?.let { r -> Triple(condition(l, a), r, r.top) } }
                    .filter { it.third >= 0 && it.second.holds(it.third) }.sortedByDescending { it.second.confidence }
                val overlay = tree
                mapOf("rows" to memory.rows, "judgments" to memory.judgments, "cells" to memory.size, "contexts" to memory.contexts, "caps" to synchronized(caps) { caps.size },
                    "at" to listOf(0.98, 0.9, 0.7, 0.5).associate { t -> "c≥$t" to near.count { it.second.confidence >= t } },
                    "nearest" to near.take(SAMPLE).map { (term, r, t) -> mapOf("condition" to term, "class" to memory.className(r.classes[t]),
                        "share" to r.share[t], "K" to r.width, "T" to r.mass.toDouble() / Nal.UNIT, "c" to r.confidence) },
                    "capped" to synchronized(caps) { caps.entries.sortedBy { it.key }.take(SAMPLE).map { mapOf("condition" to it.key, "class" to it.value) } },
                    // Productions agreeing across localities whose rows cannot be told apart: one locality-free production could stand for them all.
                    "factors" to overlay.factors().sortedByDescending { it.localities.size }.take(SAMPLE).map { f ->
                        mapOf("lemma" to f.lemma, "class" to f.cls, "localities" to f.localities.map { it.term }, "share" to f.share, "c" to f.confidence) },
                    // Productions of one word disagreeing across localities whose rows differ: its sense moved with time or English.
                    "drift" to overlay.drift().take(SAMPLE).map { d ->
                        mapOf("lemma" to d.lemma, "classes" to d.classes.view.map { (a, cls) -> mapOf("at" to a.term, "class" to cls) }) },
                    "books" to books)
            } else mapOf("lemma" to lemma, "at" to at?.at?.term, "typed" to at?.let { typed(lemma, it.at) }?.let { mapOf("class" to it.cls, "e" to it.e, "by" to it.by) },
                // The super tree's closure the word carries where the book was crafted: the overlay's class and every class above it.
                "is" to at?.let { a -> tree.closure(lemma, a.at).toIntArray().sortedByDescending { SumoCorpus.informationOf(it) }.take(6).map { ConceptTree.name(it) } },
                "sense" to at?.let { memory.sense(lemma, it.at)?.let(::row) },
                "contexts" to memory.contexts(lemma).view.map { (a, r) ->
                    mapOf("at" to a.term, "judgments" to r.judgments, "cap" to capped(lemma, a)) + row(r)
                },
                "books" to books)
        }
    }

    /**
     * Typed atoms in the bank, replaced per constellation: `(norm Id Modality Class "predicate" "f" "c")`
     * with the bearer as a SUMO class symbol, and `(normSource Id "book" section)` per supporting section.
     */
    private fun tell(bank: KifKnowledgeBase, c: Constellation, ids: List<Int>) {
        val sumo = SumoCorpus.classifier
        fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val atom = "${c.name.replace(Regex("[^A-Za-z0-9]+"), "")}Norm"
        val prior = told.getOrPut(c.name) { ArrayList() }
        val next = ArrayList<String>()
        for (id in ids) {
            val s = c.statements[id]; val t = c.truth(id)
            val cls = if (s.bearerClass >= 0) sumo.className(SumoClassId(s.bearerClass)) else "Entity"
            val sym = atom + s.id
            next.add("(norm $sym ${s.modality.name} $cls ${q(s.predicate)} ${q("%.2f".format(t.frequency))} ${q("%.2f".format(t.confidence))})")
            c.support[id].toIntArray().take(SECTIONS_PER_NORM).forEach { g ->
                next.add("(normSource $sym ${q(c.books[g ushr 20].name)} ${g and 0xFFFFF})")
            }
        }
        // The books' own cross-references, section to section: what the prose points at.
        for (b in c.books) for ((from, to) in b.cites) next.add("(cites ${q(b.name)} $from $to)")
        bank.replace(prior.map { borg.trikeshed.kif.KifExpr.parse(it) }, next.map { borg.trikeshed.kif.KifExpr.parse(it) })
        prior.clear(); prior.addAll(next)
    }

    private val told = HashMap<String, MutableList<String>>()

    /**
     * RDF concept atoms as Turtle: each restated statement typed by its bearer's SUMO class, its force,
     * predicate and condition, one quad per supporting section with the section as the named graph.
     */
    private fun rdf(c: Constellation): String {
        val sumo = SumoCorpus.classifier
        val ns = "${RdfVocab.FORGE}constellation/${c.name}/"
        fun p(local: String) = RdfVocab.forge(local)
        val quads = ArrayList<RdfQuad>()
        for (id in c.restated().take(NORMS)) {
            val s = c.statements[id]; val t = c.truth(id)
            val n = RdfTerm.Iri(ns + "norm/" + s.id)
            fun add(pr: RdfTerm.Iri, o: RdfTerm, g: RdfTerm.Iri? = null) { quads.add(RdfQuad(n, pr, o, g)) }
            add(RdfVocab.rdf("type"), p("Norm"))
            if (s.bearerClass >= 0) add(p("bearerClass"), RdfVocab.sumo(sumo.className(SumoClassId(s.bearerClass))))
            add(p("bearer"), RdfTerm.literal(s.bearer))
            add(p("modality"), p(s.modality.name))
            add(p("predicate"), RdfTerm.literal(s.predicate))
            s.condition?.let { add(p("condition"), RdfTerm.literal(it)) }
            add(p("frequency"), RdfTerm.Literal(t.frequency.toString(), RdfVocab.XSD + "float"))
            add(p("confidence"), RdfTerm.Literal(t.confidence.toString(), RdfVocab.XSD + "float"))
            c.opponents(id).forEach { o -> add(p("opposedBy"), RdfTerm.Iri(ns + "norm/" + c.statements[o].id)) }
            c.support[id].toIntArray().take(SECTIONS_PER_NORM).forEach { g ->
                add(p("statedIn"), RdfTerm.literal(c.books[g ushr 20].name), RdfTerm.Iri(c.graph(g)
                    ?: (ns + "section/" + c.books[g ushr 20].name.replace(' ', '_') + "/" + (g and 0xFFFFF))))
            }
        }
        return TurtleRdf.emit(RdfGraph(emptyList(), quads))
    }

    /**
     * Where a constellation's RDF goes ([publishRdf]): the quads whose subjects start with `replacing` are dropped and
     * `turtle` is loaded in their place, so a member curated again leaves no earlier reading standing.
     */
    var rdfSink: (suspend (replacing: String, turtle: String) -> Unit)? = null

    /**
     * [turtle] (by default [c]'s concept atoms) into [rdfSink], in place of the atoms an earlier reading of [c] put
     * there. The projection is the daemon's, not the join's: a load that fails is reported and the join stands.
     */
    suspend fun publishRdf(c: Constellation, turtle: String = rdf(c)) {
        val sink = rdfSink ?: return
        try { sink("<${RdfVocab.FORGE}constellation/${c.name}/", turtle) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failed: Exception) { System.err.println("[OROBOROS] constellation ${c.name} rdf load failed: $failed") }
    }

    private fun sectionRef(c: Constellation, g: Int): Map<String, Any?> {
        val b = c.books[g ushr 20]
        return mapOf("book" to b.name, "section" to b.headings.getOrElse(g and 0xFFFFF) { "#${g and 0xFFFFF}" })
    }

    private fun normEntry(c: Constellation, id: Int): Map<String, Any?> {
        val t = c.truth(id)
        return c.statements[id].toMap() + mapOf(
            "books" to c.booksStating(id).map { c.books[it].name },
            "frequency" to t.frequency, "confidence" to t.confidence,
            "sections" to c.support[id].toIntArray().take(SECTIONS_PER_NORM).map { sectionRef(c, it) },
            "sectionCount" to c.support[id].cardinality,
            "opposedBy" to c.opponents(id).map { c.statements[it].id },
        )
    }

    /**
     * Summaries and addresses only; bounded per kind so a large constellation cannot flood the board.
     * Returns the frontier: statements new since the last publish, restated norms with no SUMO
     * typing, and conflicts, as blackboard addresses. An empty frontier is the fixed point.
     */
    private fun publish(c: Constellation): Map<String, Any?> {
        val prefix = "constellation/${c.name}"
        val before = (blackboard.get("$prefix/frontier") as? Map<*, *>)?.get("statements") as? Number
        blackboard.snapshot().values.keys.filter { it.startsWith("$prefix/") }.forEach { blackboard.remove(it) }
        val restated = c.restated().sortedByDescending { c.support[it].cardinality }
        val conflicts = c.conflicts()
        val bearers = c.statements.indices.groupBy { c.statements[it].bearer }.entries.sortedByDescending { it.value.size }
        blackboard.put(prefix, mapOf(
            "books" to c.books.map { mapOf("name" to it.name, "work" to it.work, "date" to it.date) },
            "statements" to c.statements.size, "restated" to restated.size, "conflicts" to conflicts.size,
            "admissible" to c.admissible().size,
            "topBearers" to bearers.take(20).map { mapOf("bearer" to it.key, "statements" to it.value.size) },
        ), LANGUAGE)
        for ((i, b) in c.books.withIndex()) {
            val mine = c.statementsOf[i].toIntArray()
            blackboard.put("$prefix/book/${b.name}", mapOf(
                "work" to b.work, "date" to b.date, "sections" to b.headings.size, "statements" to mine.size,
                "byModality" to Modality.entries.associate { m -> m.key to mine.count { c.statements[it].modality == m } },
                "topBearers" to mine.groupBy { c.statements[it].bearer }.entries.sortedByDescending { it.value.size }.take(15)
                    .map { mapOf("bearer" to it.key, "statements" to it.value.size) },
            ), LANGUAGE)
        }
        for (a in c.books.indices) for (b in a + 1 until c.books.size) {
            val l = c.link(a, b, conflicts)
            if (l.shared == 0 && l.conflicts == 0) continue
            val key = "${c.books[a].name}~${c.books[b].name}"
            val aligned = c.alignments[key]
            blackboard.put("$prefix/link/$key", mapOf(
                "shared" to l.shared, "jaccard" to l.jaccard, "conflicts" to l.conflicts,
                "edition" to aligned?.counts?.mapKeys { it.key.name.lowercase() },
                "sample" to (c.statementsOf[a] and c.statementsOf[b]).toIntArray()
                    .sortedByDescending { c.support[it].cardinality }.take(SAMPLE).map { c.statements[it].id },
                "changes" to aligned?.sections?.filter { it.change != Constellation.Change.KEPT }?.take(SAMPLE)?.map { s ->
                    mapOf("change" to s.change.name.lowercase(),
                        "from" to c.books[a].headings.getOrNull(s.from), "to" to c.books[b].headings.getOrNull(s.to), "shared" to s.shared)
                },
            ), LANGUAGE)
        }
        for (id in restated.take(NORMS)) blackboard.put("$prefix/norm/${c.statements[id].id}", normEntry(c, id), LANGUAGE)
        // The join's open questions: each premise and the norms waiting on it, asked as a sentence.
        for ((p, ids) in c.open().entries.sortedByDescending { it.value.cardinality }.take(NORMS))
            blackboard.put("$prefix/premise/${p.replace(' ', '_')}", mapOf(
                "premise" to p, "question" to question(p),
                "norms" to ids.toIntArray().map { "$prefix/norm/${c.statements[it].id}" },
            ), LANGUAGE)
        for ((x, y) in conflicts.take(NORMS)) blackboard.put("$prefix/conflict/${c.statements[x].id}~${c.statements[y].id}",
            mapOf("a" to normEntry(c, x), "b" to normEntry(c, y)), LANGUAGE)
        for ((bearer, ids) in bearers.take(BEARERS)) blackboard.put("$prefix/bearer/${bearer.replace(' ', '_')}",
            mapOf("norms" to ids.sortedByDescending { c.support[it].cardinality }.take(SAMPLE).map { id ->
                c.statements[id].toMap() + mapOf("books" to c.booksStating(id).size, "sections" to c.support[id].cardinality)
            }, "statements" to ids.size), LANGUAGE)
        val sumo = SumoCorpus.classifier
        for ((cls, ids) in c.bearing.entries.sortedByDescending { it.value.cardinality }.take(BEARERS)) {
            // Norms held down SUMO: stated of the class, or of an ancestor and deduced through is-a.
            val held = c.held(cls, SumoCorpus.closure(cls))
            blackboard.put("$prefix/class/${sumo.className(SumoClassId(cls))}", mapOf(
                "statements" to ids.cardinality, "held" to held.size,
                "norms" to held.sortedByDescending { Nal.truthOf(it.belief).confidence }.take(SAMPLE).map { h ->
                    val t = Nal.truthOf(h.belief)
                    mapOf("predication" to c.predicationNames[h.predication], "via" to sumo.className(SumoClassId(h.via)),
                        "frequency" to t.frequency, "confidence" to t.confidence,
                        "norms" to h.statements.map { "$prefix/norm/${c.statements[it].id}" })
                },
            ), LANGUAGE)
        }
        val untyped = restated.filter { c.statements[it].bearerClass < 0 }
        val frontier = mapOf(
            "statements" to c.statements.size,
            "new" to c.statements.size - (before?.toInt() ?: 0),
            "untyped" to untyped.take(SAMPLE).map { c.statements[it].bearer }.distinct(),
            "conflicts" to conflicts.take(SAMPLE).map { (x, y) -> "$prefix/conflict/${c.statements[x].id}~${c.statements[y].id}" },
            "restated" to restated.take(SAMPLE).map { "$prefix/norm/${c.statements[it].id}" },
            "open" to c.open().keys.take(SAMPLE).map { "$prefix/premise/${it.replace(' ', '_')}" },
            "answered" to c.premised.keys.filter { it in c.facts }.take(SAMPLE),
        )
        blackboard.put("$prefix/frontier", frontier, LANGUAGE)
        return frontier
    }

    companion object {
        /** FULL keeps existing book names; reduced outputs cannot overwrite FULL readings or receipts. */
        fun curationBookName(base: String, ontologyCid: ContentId,
            profile: CoreNlpRuntime.Profile = CoreNlpRuntime.Profile.FULL): String {
            val name = "$base@${ontologyCid.hex.take(16)}"
            if (profile == CoreNlpRuntime.Profile.FULL) return name
            val configCid = ContentId.of(CanonicalCbor.encodeMap(profile.configuration))
            return "$name@parser-${profile.id}-${configCid.hex.take(16)}"
        }

        private val tries = HashMap<String, borg.trikeshed.cas.LaneTrie>()

        /** One CursorTrie per forge home, shared by every provider's nodes over it. */
        fun laneTrie(stateDir: File): borg.trikeshed.cas.LaneTrie = synchronized(tries) {
            val dir = File(stateDir, ".oroboros/trie").canonicalPath
            tries.getOrPut(dir) { borg.trikeshed.cas.LaneTrie(borg.trikeshed.userspace.nio.file.spi.JvmFileOperations(), dir) }
        }

        /** The language lane's LCNC nodes, registered in one call so the daemon's boot method stays under the JVM method limit. */
        suspend fun registerLanguageNodes(ctx: borg.trikeshed.module.ModuleContext, bank: borg.trikeshed.kif.KifKnowledgeBase,
                                  liveRete: CausalityReteElement? = null): ConstellationNodes {
            val provider = DecisionProvider.of(System.getProperty(DecisionProvider.PROPERTY)
                ?: System.getenv(DecisionProvider.ENVIRONMENT))
            SkillCurateNode.register(ctx.lcncRunners, bank)
            NlRulesNode.register(ctx.lcncRunners, bank)
            SkillOverlapNode.register(ctx.lcncRunners, bank)
            NormClausesNode.register(ctx.lcncRunners, bank)
            val bertScope = kotlinx.coroutines.CoroutineScope(ctx.scope.coroutineContext +
                borg.trikeshed.userspace.nio.file.spi.fileIoContext)
            val bert = BertSenseElement(bertScope, BertPythonSleeve::local)
            val decisionContext = ctx.muxContext.minusKey(kotlinx.coroutines.Job).minusKey(Airgap).let {
                if (System.getProperty(Airgap.PROPERTY) == null && System.getenv(Airgap.ENVIRONMENT) == null ||
                    ctx.scope.coroutineContext[Airgap]?.enabled == true || ctx.muxContext[Airgap]?.enabled == true) it + Airgap() else it
            }
            val modelScope = kotlinx.coroutines.CoroutineScope(ctx.scope.coroutineContext + decisionContext)
            // java.lang.System by name: under the lib wildcard, System.getProperty is lib.System's, which reads the environment.
            val jevaConfig = JevaConfig.host(java.lang.System::getProperty, System::getenv,
                ctx.scope.coroutineContext[borg.trikeshed.userspace.nio.channels.spi.ProcessOperations]
                    ?: borg.trikeshed.userspace.nio.channels.spi.JvmProcessOperations())
            // Off unless the operator sets TRIKESHED_JEVA_KALI (the GGUF sha256). The GGUF is a port over a modelmux embedding card:
            // its url and bearer come from keymux (KALI_LLAMA_URL, KALI_LLAMA_KEY), and the card is the operator's own host under airgap.
            val kali = JevaConfig.kali(java.lang.System::getProperty, System::getenv)?.let { switch ->
                val mux = requireNotNull(ctx.muxContext[borg.trikeshed.userspace.reactor.MuxReactorElement]?.keyMux()) { "Jeva kali needs keymux" }
                val url = requireNotNull(mux.get(KaliSwitch.URL)?.takeIf { it.isNotBlank() }) { "${KaliSwitch.URL} is not set" }.trimEnd('/') + "/v1"
                val key = requireNotNull(mux.get(KaliSwitch.KEY)?.takeIf { it.isNotBlank() }) { "${KaliSwitch.KEY} is not set" }
                val keys = mux.withBinding("llm.${KaliSwitch.PROVIDER}.key", borg.trikeshed.agent.keymux.FixedKeySource(key, "keymux:${KaliSwitch.KEY}"))
                val gguf = borg.trikeshed.agent.modelmux.ModelMux(keys) {
                    model(KaliSwitch.PROVIDER, caps = setOf("embed"), baseUrl = url, provider = KaliSwitch.PROVIDER,
                        wireModel = "jeva", providerOnly = true, airgapHost = true)
                }
                val askMs = JevaConfig.kaliTimeoutMs(java.lang.System::getProperty, System::getenv, jevaConfig.timeoutMs)
                // One batch waits behind the asks that share the server's slots, not behind its whole ask: a reply lost to a dropped connection is noticed at that, not at the ask's limit.
                val batchMs = maxOf(jevaConfig.timeoutMs, askMs / JevaKali.ASKS)
                JevaKali.open(jevaConfig.copy(timeoutMs = askMs), gguf.jevaPort(KaliSwitch.PROVIDER, switch.sha256, url, batchMs))
            }
            // TRIKESHED_JEVA_TANDEM (or trikeshed.jeva.tandem) set: every ask the GGUF port answers is asked of the MLX port too, under one head.
            val tandem = (java.lang.System.getProperty("trikeshed.jeva.tandem") ?: System.getenv("TRIKESHED_JEVA_TANDEM"))
                ?.takeIf { kali != null && it.isNotBlank() && it != "0" && it != "off" }
                ?.let<String, suspend (JevaPort) -> JevaKali> { { port -> JevaKali.open(jevaConfig, port) } }
            val jeva = JevaElement(modelScope, jevaConfig, kali = kali, tandem = tandem)
            val jev = decisionContext + jeva
            val decisionScope = kotlinx.coroutines.CoroutineScope(ctx.scope.coroutineContext + jev)
            val nodes = ConstellationNodes(ctx.stateDir, ctx.blackboard, bank, liveRete, bert,
                ctx.scope.coroutineContext[borg.trikeshed.userspace.nio.file.spi.FileOperations]
                    ?: borg.trikeshed.userspace.nio.file.spi.JvmFileOperations(), provider, decisionScope, cas = ctx.casStore).also {
                it.register(ctx.lcncRunners)
                // The curated law stands in the daemon's quad store: /sparql reads what the constellations join.
                it.rdfSink = { replacing, turtle -> ctx.quadGate.withLock { ctx.quads.drop(replacing); ctx.quads.load(turtle) } }
            }
            ctx.routes.claim("language", "/api/curation/providers") { method, _, _, _ ->
                if (method != "GET") return@claim borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(405, """{"error":"method_not_allowed"}""")
                val catalog = kotlinx.coroutines.withContext(jev) {
                    DecisionProvider.entries.map { candidate ->
                        val status = if (candidate == DecisionProvider.JEVA)
                            jeva.metadata.takeIf { it["model_identity"] != null } ?: jeva.availability() else {
                            val error = when {
                                Airgap.active() -> "Remote curation is disabled in airgap mode"
                                kotlinx.coroutines.currentCoroutineContext()[borg.trikeshed.userspace.reactor.MuxReactorElement]
                                    ?.keyMux()?.get(candidate.keyName).isNullOrBlank() -> "${candidate.keyName} is not set"
                                else -> null
                            }
                            mapOf("available" to (error == null), "error" to error)
                        }
                        status + mapOf("id" to candidate.id, "label" to candidate.id,
                            "model" to (status["model"] ?: candidate.model))
                    }
                }
                borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(200,
                    jsonOf(mapOf("default" to provider.id, "providers" to catalog)))
            }
            // The ring is in memory: saved constellations stand in it again without waiting for a join.
            nodes.curation.offer(failed = { System.err.println("[OROBOROS] constellation restore failed: $it") }) { nodes.restore() }
            // The sense memory: `?lemma=<noun>&book=<name>` reads a word's rows per locality and how it is typed where
            // the book was crafted; bare, the memory's size, the rows nearest a cap and the caps standing.
            ctx.routes.claim("language", "/api/curation/senses") { method, path, _, _ ->
                if (method != "GET") return@claim borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(405, """{"error":"method_not_allowed"}""")
                val q = borg.trikeshed.relaxfactory.CouchHttpSurface.parseQuery(path.substringAfter('?', ""))
                val selected = nodes.forBook(q["book"].orEmpty(), q["decisionProvider"])
                borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(200, jsonOf(selected.senses(q["lemma"], q["book"]) +
                    mapOf("provider" to selected.decisionProvider.id, "model" to selected.decisionModel)))
            }
            // One curated section read whole: `?book=<name>&section=<ordinal or heading>`.
            ctx.routes.claim("language", "/api/curation/section") { method, path, _, _ ->
                if (method != "GET") return@claim borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(405, """{"error":"method_not_allowed"}""")
                val q = borg.trikeshed.relaxfactory.CouchHttpSurface.parseQuery(path.substringAfter('?', ""))
                val selected = nodes.forBook(q["book"].orEmpty(), q["decisionProvider"])
                val reading = selected.section(q["book"].orEmpty(), q["section"].orEmpty())
                // The wiki projects sections only for books in retained constellation membership.
                // Check the root used by that projection at request time rather than caching membership
                // with the section reading: books can be added to or removed from a constellation later.
                val wikiAvailable = !reading.containsKey("error") &&
                    nodes.constellationOf(reading["book"]?.toString().orEmpty()) != null
                val out = reading + mapOf("provider" to selected.decisionProvider.id,
                    "model" to selected.decisionModel, "wikiAvailable" to wikiAvailable)
                borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(if (out.containsKey("error")) 404 else 200, jsonOf(out))
            }
            // Jev rides the HTX reactor in the module's context; its key resolves through the operator KeyMux.
            // The curator is airgapped unless a switch is set off explicitly (TRIKESHED_AIRGAP=off): Jev is opt-in.
            val airgap = Airgap.configured() || jev[Airgap]?.enabled == true
            if (!airgap) for (candidate in DecisionProvider.entries.filter { it.remote })
                borg.trikeshed.userspace.nio.channels.spi.EgressAllowlist.allowUrl(candidate.base)
            suspend fun remoteDisabled(selected: DecisionProvider) = selected.remote && kotlinx.coroutines.withContext(jev) { Airgap.active() }
            suspend fun jevDisabled() = remoteDisabled(provider)
            fun disabled() = borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(503, jsonOf(CurationFind.AIRGAP))
            ctx.routes.claim("language", "/api/curation/airgap") { method, _, _, _ ->
                if (method != "POST") return@claim borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(405, """{"error":"method_not_allowed"}""")
                System.setProperty(Airgap.PROPERTY, "true")
                borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(200, jsonOf(CurationFind.AIRGAP))
            }
            suspend fun jevKey(): String? = kotlinx.coroutines.withContext(jev) {
                if (!provider.requiresKey) "" else kotlinx.coroutines.currentCoroutineContext()[borg.trikeshed.userspace.reactor.MuxReactorElement]?.keyMux()?.get(provider.keyName)
                    ?.takeIf { it.isNotBlank() }
            }
            // Jev over the corpus the open page's constellation reaches: `{book, section, question}` in, the oracle's reading out.
            ctx.routes.claim("language", "/api/curation/jev") { method, _, text, _ ->
                if (method != "POST") return@claim borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(405, """{"error":"method_not_allowed"}""")
                val q = borg.trikeshed.parse.reifyMap(text.substringAfter("\r\n\r\n", text))
                if (remoteDisabled(q["decisionProvider"]?.toString()?.let(DecisionProvider::of) ?: provider)) return@claim disabled()
                val out = kotlinx.coroutines.withContext(jev) {
                    runCatching {
                        val book = q["book"].toString()
                        val choice = q["decisionProvider"]?.toString()?.let(DecisionProvider::of)
                            ?: nodes.forBook(book).decisionProvider
                        val selected = nodes.ingestAccess(choice)
                        selected.oracle(selected.decisionKey(), book, (q["section"] as? Number)?.toInt() ?: 0, q["question"].toString()) +
                            mapOf("provider" to choice.id, "model" to selected.decisionModel)
                    }
                        .getOrElse {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                            if (it is Airgap.Rejection) CurationFind.AIRGAP else mapOf("error" to (it.message ?: it.toString()))
                        }
                }
                borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(if (out["disabled"] == true) 503 else if (out.containsKey("error")) 502 else 200, jsonOf(out))
            }
            // Jev's tables over every section of a constellation's books, or of `books`: POST `{constellation}` starts
            // the run in the background; GET reads each book's progress (sections tabled, of how many, tokens).
            ctx.routes.claim("language", "/api/curation/jev/score") { method, _, text, _ ->
                when (method) {
                    "GET" -> borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(200, jsonOf(nodes.scoring()))
                    "POST" -> {
                        val q = borg.trikeshed.parse.reifyMap(text.substringAfter("\r\n\r\n", text))
                        if (remoteDisabled(q["decisionProvider"]?.toString()?.let(DecisionProvider::of) ?: provider)) return@claim disabled()
                        val names = (q["books"] as? List<*>)?.map { it.toString() } ?: nodes.members(q["constellation"].toString())
                        if (names.isEmpty()) return@claim borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(404,
                            jsonOf(mapOf("error" to "no books to score")))
                        try {
                            kotlinx.coroutines.withContext(jev) {
                                val choice = q["decisionProvider"]?.toString()?.let(DecisionProvider::of)
                                val groups = names.groupBy { choice ?: nodes.forBook(it).decisionProvider }
                                val admitted = groups.map { (candidate, books) ->
                                    val selected = nodes.ingestAccess(candidate)
                                    Triple(selected, books, selected.decisionKey())
                                }
                                for ((selected, books, key) in admitted) selected.admitScore(key, books, jev)
                            }
                        } catch (failure: Exception) {
                            if (failure is kotlinx.coroutines.CancellationException) throw failure
                            return@claim if (failure is Airgap.Rejection) disabled()
                            else borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(503,
                                jsonOf(mapOf("error" to (failure.message ?: "curation admission closed"))))
                        }
                        borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(202, jsonOf(mapOf("books" to names)))
                    }
                    else -> borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(405, """{"error":"method_not_allowed"}""")
                }
            }
            // The curator's search: `{q, constellation?, book?, depth, limit}` over the curated leaves, n deep. Jev orders
            // what it found once the startup question came back as known: GET the verdict, POST `{q, rows}` to rank.
            val find = CurationFind(nodes)
            if (airgap && provider.remote) find.gate = CurationFind.AIRGAP
            else nodes.curation.offer(jev) { find.probeNow { jevKey() } }
            ctx.routes.claim("language", "/api/curation/find") { method, _, text, _ ->
                if (method != "POST") return@claim borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(405, """{"error":"method_not_allowed"}""")
                val q = borg.trikeshed.parse.reifyMap(text.substringAfter("\r\n\r\n", text))
                val out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    find.find(q["q"]?.toString().orEmpty(), q["constellation"]?.toString(), q["book"]?.toString(),
                        ((q["depth"] as? Number)?.toInt() ?: 3).coerceIn(1, 4), ((q["limit"] as? Number)?.toInt() ?: 60).coerceIn(1, 500))
                }
                borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(200, jsonOf(out))
            }
            ctx.routes.claim("language", "/api/curation/rank") { method, _, text, _ ->
                when (method) {
                    "GET" -> borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(200,
                        jsonOf(if (jevDisabled()) CurationFind.AIRGAP else find.gate))
                    "POST" -> {
                        if (jevDisabled()) return@claim disabled()
                        val gate = find.gate
                        if (gate["ready"] != true) return@claim borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(503, jsonOf(gate))
                        val q = borg.trikeshed.parse.reifyMap(text.substringAfter("\r\n\r\n", text))
                        val out = kotlinx.coroutines.withContext(jev) {
                            if (provider.remote && Airgap.active()) return@withContext CurationFind.AIRGAP
                            val key = jevKey() ?: return@withContext mapOf("error" to "${provider.keyName} is not set")
                            runCatching { find.rank(key, q["q"]?.toString().orEmpty(), (q["rows"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }) }
                                .getOrElse {
                                    if (it is kotlinx.coroutines.CancellationException) throw it
                                    if (it is Airgap.Rejection) CurationFind.AIRGAP else mapOf("error" to (it.message ?: it.toString()))
                                }
                        }
                        borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(if (out["disabled"] == true) 503 else if (out.containsKey("error")) 502 else 200, jsonOf(out))
                    }
                    else -> borg.trikeshed.litebike.JvmKanbanServer.HttpResponse(405, """{"error":"method_not_allowed"}""")
                }
            }
            return nodes
        }

        const val CURATE = "book.curate"
        const val SNAPSHOT = "book.snapshot"
        /** Conflict bridges drawn per join. */
        const val CONFLICT_LINKS = 600
        /** Sections read whole kept for the next reader. */
        const val PARSED = 256
        /** Questions a page offers; passages, norms and premises one oracle request carries. */
        const val QUESTIONS = 6
        const val PASSAGES = 12
        const val PASSAGE_CHARS = 2400
        /** Windows of the open page an oracle request always carries. */
        const val OPEN_PASSAGES = 2
        const val NORMS_ASKED = 24
        const val PREMISES_ASKED = 8
        const val RANKED = 8
        /** The noul at which a premise the question presupposes joins the facts. */
        const val HOLDS = 0.7
        /** A Jev table's window: whole sentences up to this many characters, at most this many tuples and dates asked. */
        const val WINDOW_CHARS = 6_000
        /** The most of one sentence a question quotes beside the page. */
        const val SENTENCE_CHARS = 400
        const val TUPLES_ASKED = 40
        /** Links out asked per section, each address once; and the words of a link's block that place it in a section. */
        const val LINKS_ASKED = 24
        const val LINK_CONTEXT = 60
        private val LINK_SPACES = Regex("\\s+")
        const val DATES_ASKED = 12
        /** Ambiguous nouns a Jev table window asks the sense of. */
        const val SENSES_ASKED = 96
        /** One capped sense in this many is put to Jev again, an audit of the cap. */
        const val AUDIT = 50
        /** The option a sense question offers for a use none of the listed senses names. */
        const val NONE = ConceptTree.NONE
        /** Provenance of the sense rules NARS minted before the rows replaced them; the first trace retracts them. */
        const val SENSES = "constellation-senses"
        /** The sense lane runs: Jev's tables are read into rows, and the rows are traced into caps (see [trace]). */
        const val SENSES_ENABLED = true
        /** Classes transport posits per untyped noun, and the least information content a posited class carries. */
        const val POSITS = 4
        const val POSIT_INFORMATION = ConceptTree.INFORMATION
        /** Readings a book's register is measured over, spread evenly across its sections. */
        const val REGISTER_SECTIONS = 64
        /** Open premises one table window carries. */
        const val PREMISES_TABLED = 24
        /** The close of a long section shown beside its opening, for the whole-section question. */
        const val END_CHARS = 600
        /** Jev requests in flight at once, across every section a run tables. */
        const val JEV_AT_ONCE = 48
        const val JOIN = "constellation.join"
        const val RENDER = "constellation.render"
        const val WIKI_READ = "wiki.read"
        const val ASK = "constellation.ask"
        const val SETTLE = "constellation.settle"
        const val SELECT = "rdf.select"
        const val BRIEF = "constellation.brief"
        const val LANGUAGE = "constellation"
        /** The activity ring's root for the concept pool every curated book reads into. */
        const val POOL = "concepts"
        /** The longest book file stem [safe] writes whole. */
        const val STEM = 160
        const val NORMS = 200
        const val BEARERS = 50
        const val SAMPLE = 25
        const val SECTIONS_PER_NORM = 12
        /** Books a norm must be stated in before it becomes a wiki task. */
        const val RESTATED_TASK = 3
        /** CoreNLP entity type → SUMO class, for bearers the noun lexicon misses (proper names). */
        val NER_CLASS = mapOf("PERSON" to "Human", "ORGANIZATION" to "Organization", "LOCATION" to "GeographicArea",
            "CITY" to "City", "COUNTRY" to "Nation", "STATE_OR_PROVINCE" to "StateOrProvince", "NATIONALITY" to "GroupOfPeople")
    }
}
