package borg.trikeshed.forge.server

import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.dag.PlaneFacts
import borg.trikeshed.dag.ReteNetwork
import borg.trikeshed.graal.subvm.StanzaRuntime
import borg.trikeshed.job.ContentId
import borg.trikeshed.lcnc.*
import borg.trikeshed.lib.*
import borg.trikeshed.litebike.WireHttpResponse
import borg.trikeshed.module.ModuleContext
import borg.trikeshed.narsese.*
import borg.trikeshed.nlp.NlpDocument
import borg.trikeshed.parse.*
import borg.trikeshed.parse.confix.ConfixIndexK
import borg.trikeshed.parse.confix.LogicChase
import borg.trikeshed.parse.confix.LogicSyntax
import borg.trikeshed.parse.confix.LogicTerms
import borg.trikeshed.parse.confix.facet
import borg.trikeshed.rdf.EnglishObservationGraph
import borg.trikeshed.userspace.nio.file.spi.fileIoContext
import kotlinx.coroutines.*
import java.io.File

/**
 * The seven-tier legal corpus as a surface: [open] puts its doctrines on the Rete plane, and a request asks the corpus a
 * question or applies the law it makes to one retained English inspection. An answer is what the corpus and the recorded
 * parse entail, with its proof; it is unreviewed, and nothing here enters the belief bag. Where Stanza is held it reads the
 * retained parse's tokens again, and a clause either parser states counts, each marked with the parsers that read it so.
 */
class LegalTiersWire(
    private val ctx: ModuleContext, private val documents: ProjectCorpus, private val corpus: File,
    /** The second reading of a parse, or null for none; the host's to supply, as a reader of documents is. */
    private val second: (suspend (NlpDocument) -> NlpDocument?)? = null,
) {
    private val stanza = lazy { StanzaRuntime() }
    private val requests = HeadhunterRequests(CoroutineScope(ctx.scope.coroutineContext + ctx.muxContext.minusKey(Job) + fileIoContext))
    private val runner = LcncNodeRunner { node, inputs ->
        fun parameter(key: String): Any? = inputs[key] ?: inputs["$key?"] ?: node.params[key] ?: ""
        val reply = submit(jsonOf(FIELDS.associateWith(::parameter)))
        val result = reifyStrict(reply.body) as? Map<*, *> ?: error("Invalid legal tier response")
        require(reply.status == 200) { result["error"]?.toString() ?: "Legal tier request refused" }
        @Suppress("UNCHECKED_CAST")
        result as Map<String, Any?>
    }

    fun attach() { ctx.routes.claim(OWNER, PATH, route = ::route); ctx.lcncRunners[TYPE] = runner }
    suspend fun drain() {
        ctx.routes.release(OWNER)
        if (ctx.lcncRunners[TYPE] === runner) ctx.lcncRunners.remove(TYPE)
        requests.drain()
        if (stanza.isInitialized()) stanza.value.close()
    }

    /** The boot read of the corpus: one the reader refuses is reported, never thrown into the daemon. */
    suspend fun open() {
        try {
            println("[OROBOROS] legal-tiers: ${publish(ctx.rete, read(corpus))} facts applied to the rete plane")
        } catch (refusal: IllegalArgumentException) {
            println("[OROBOROS] legal-tiers refused: ${refusal.message}")
        }
    }

    private fun json(value: Any?, status: Int = 200) = WireHttpResponse(status, jsonOf(value), "application/json; charset=utf-8")
    internal suspend fun route(method: String, path: String, text: String, respond: (suspend (ByteArray) -> Unit)?): WireHttpResponse {
        if (path.substringBefore('?') != PATH) return json(_m["error" j "not_found"], 404)
        if (method != "POST") return json(_m["error" j "method_not_allowed"], 405)
        return submit(text.substringAfter("\r\n\r\n", text))
    }
    private suspend fun submit(body: String): WireHttpResponse = try { requests.call {
        val request = DocumentReviewWire.taxonomyRequest(body)
        require(request.keys == FIELDS) { "A legal tier request holds exactly ${FIELDS.joinToString()}" }
        fun field(key: String): String = (request[key] as? String ?: error("$key must be text")).trim()
        val response = jsonOf(respond(field("inspectionCid"), field("mode"), field("cause"), field("question")))
        require(response.encodeToByteArray().size <= MAX_RESPONSE) { "Legal tier response exceeds 4MiB; ask a narrower question or inspect a smaller range" }
        WireHttpResponse(200, response, "application/json; charset=utf-8")
    } } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: UnsupportedOperationException) { json(_m["error" j failure.message], 503) }
    catch (failure: Exception) { json(_m["error" j (failure.message ?: "Legal tier request refused")], 409) }

    /** The corpus is read anew for each request: what a record says is interned beside it and goes with it. */
    private suspend fun respond(inspection: String, mode: String, cause: String, question: String): Map<String, Any?> {
        val head = _m["schema" j "trikeshed.legal-tiers.v1", "reviewStatus" j "unreviewed", "beliefAdmission" j "not-performed"]
        if (inspection.isEmpty()) {
            require(question.isNotEmpty()) { "Name a retained English inspection, or ask the corpus a question" }
            return head + _m["clauses" j emptyList<Any?>(), "beliefs" j emptyList<Any?>(), "answers" j answers(read(corpus).chase, question, closed = true),
                "source" j _m["selected" j "legal-corpus"], "readers" j emptyList<Any?>(), "unresolved" j _l["doctrines-drafted-from-recall-unless-a-printed-atom-settles-them"]]
        }
        require(cause.isNotEmpty()) { "Name the cause the record is of" }
        val snapshot = EnglishObservationGraph.read(ctx.casStore, ContentId(inspection))
        EnglishObservationCurrent.check(documents, s_[snapshot], mode)
        val tiers = read(corpus)
        val again = if (second != null) second.invoke(snapshot.parsed) else if (StanzaRuntime.installed()) stanza.value.read(snapshot.parsed) else null
        val readings = listOfNotNull(FIRST j snapshot.parsed, again?.let { SECOND j it }).toSeries()
        val found = LegalFindings(tiers, StatedClauses.read(readings, snapshot.graph, cause, tiers.chase.terms), cause)
        val begin = EnglishObservationGraph.integer(EnglishObservationGraph.map(snapshot.inventory["range"])["begin"])
        val out = head + found.report(begin) + _m["answers" j if (question.isEmpty()) emptyList<Any?>() else answers(found.law, question, closed = false),
            "source" j snapshot.descriptor(mode), "readers" j readings.view.map { (reader, parsed) -> _m["reader" j reader, "processor" j parsed.metadata?.processor, "runtime" j parsed.metadata?.runtime] },
            "unresolved" j _l["parser-execution-not-reverified", "producer-authority-not-established",
                "doctrines-drafted-from-recall-unless-a-printed-atom-settles-them", "a-record-is-read-as-stating-what-it-states-not-as-true"]]
        EnglishObservationCurrent.check(documents, s_[snapshot], mode)
        return out
    }

    /** Every binding of [question] in [chase]. A record is open: what it does not settle is no answer to a `not`. */
    private fun answers(chase: LogicChase, question: String, closed: Boolean): List<Map<String, Any?>> {
        val syntax = if (question.startsWith('[')) LogicSyntax.CGIF else LogicSyntax.CLIF
        val sentences = syntax.index(ByteArraySeries(question.encodeToByteArray()), chase.terms.store).facet(ConfixIndexK.Sentences)
        require(sentences.size == 1) { "Ask one sentence, not ${sentences.size}" }
        val term = chase.terms.read(sentences[0])
        return chase.ask(term, closed, WALK).view.map { answer ->
            _m["question" j chase.terms.text(term), "bindings" j answer.bound.map { if (it == LogicTerms.UNBOUND) null else chase.terms.lexical(it) },
                "premises" j answer.premises.map { chase.terms.cid(it).value },
                "proof" j answer.premises.distinct().flatMap { chase.proof(it).view }.distinctBy { it["cid"] }]
        }
    }

    companion object {
        const val TYPE = LegalTiersContract.TYPE
        const val OWNER = "document-english-legal-tiers"
        const val PATH = "/api/documents/english/legal-tiers"
        const val CORPUS = "docs/cgifclif"
        const val FIRST = "corenlp"
        const val SECOND = "stanza"
        const val MAX_RESPONSE = 4 * 1024 * 1024
        /** The facts one question may walk. */
        const val WALK = 1 shl 22
        val FIELDS = _s["inspectionCid", "mode", "cause", "question"]

        /**
         * The modules under [corpus], filed by their path in it, in the order they import each other: the manifest, the tiers, then
         * the printed scans and what they settle; the lexicon apart.
         */
        suspend fun read(corpus: File): LegalTiers = withContext(Dispatchers.IO) {
            fun modules(files: List<File>): Series<LegalModule> {
                val read = files.filter { it.isFile }.map { it.relativeTo(corpus).invariantSeparatorsPath j (ByteArraySeries(it.readBytes()) as Series<Byte>) }
                return read.size j { i: Int -> read[i] }
            }
            val tiers = File(corpus, "tiers/seven-tiers.clif")
            val lexicon = File(corpus, "tiers/lexicon.clif")
            val scans = tiers.parentFile.listFiles().orEmpty().filter { it.extension == "clif" && it != tiers && it != lexicon }.sortedBy { it.name }
            LegalTiers(modules(_l[File(corpus, "seed-manifest/manifest.clif"), tiers] + scans), modules(_l[lexicon]))
        }

        /** The facts applied; a corpus with no doctrine applies none and retracts what an earlier read published. */
        suspend fun publish(rete: ReteNetwork, tiers: LegalTiers): Int {
            val facts = LegalTierFacts.facts(tiers)
            return rete.replace(BlackboardContext(LegalTierFacts.PARTITION), PlaneFacts.KIND j LegalTierFacts.DOCTRINE) { facts }
        }
    }
}
