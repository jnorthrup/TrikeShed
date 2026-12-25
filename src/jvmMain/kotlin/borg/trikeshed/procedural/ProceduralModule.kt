package borg.trikeshed.procedural

import borg.trikeshed.agent.keymux.KeyMux
import borg.trikeshed.agent.keymux.LlmAuth
import borg.trikeshed.agent.modelmux.ModelMux
import borg.trikeshed.forge.server.requestBody
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.litebike.JvmKanbanServer.HttpResponse
import borg.trikeshed.module.ForgeModule
import borg.trikeshed.module.ModuleContext
import borg.trikeshed.module.ModuleHandle
import borg.trikeshed.parse.confix.*
import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.util.oroboros.OroborosAttachmentRef
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneOffset

/**
 * The procedural module: the table of who owes what to whom, read for a matter through the causal, the deontic and the equitable,
 * and served to whatever model is local. Attach it by name, `--module borg.trikeshed.procedural.ProceduralModule` or
 * `POST /api/modules`.
 *
 *  - `GET  /api/procedural/terms`      the table: every row, its number, and whether it stands with every enactment struck, and why
 *  - `POST /api/procedural/terms`      `{"admit":[row],"strike":[number]}`: the next generation of it
 *  - `POST /api/procedural/brief`      a matter: its page, adhesion first; with `for`, a party, the steps of a draft for it and against it, a row to a step,
 *                                      with a prompt where the `model`, if one is named, is fit to be asked; with an `answer`, the sentences of it that rest on no row
 *  - `GET  /api/procedural/criterion`  the measurements, one document for each model, kept beside `/v1/models` and not in it
 *  - `POST /api/procedural/criterion`  `{"base":url,"model":id}`: measure a model that an OpenAI-compatible server on this side serves
 *
 * What was admitted, struck and measured is kept in the attachments and read back on open.
 */
class ProceduralModule : ForgeModule {
    override val id: String = "procedural"

    /** A model to measure, at the server that serves it, on every [step]th strict row. */
    class Ask(val base: String, val model: String, val step: Int)

    override suspend fun open(ctx: ModuleContext): ModuleHandle {
        fun kept(path: String): Map<String, Any?> = ctx.attachments.getAttachment(path)?.let { reifyMap(it.second) } ?: emptyMap()
        fun keep(path: String, document: Map<String, Any?>) {
            val bytes = jsonOf(document).encodeToByteArray()
            val cid = ContentId.of(bytes)
            ctx.attachments.putAttachment(OroborosAttachmentRef(path, "application/json", bytes.size.toLong(), cid, id, cid.value, ctx.clock()), bytes)
        }

        val table = MutableStateFlow(restore(Terms.all, kept(TERMS)))
        val changes = Mutex()
        val measured = MutableStateFlow(kept(CRITERION))
        val measuring = MutableStateFlow<Map<String, Any?>>(emptyMap())

        val supervisor = SupervisorJob(ctx.scope.coroutineContext[Job])
        val input = Channel<Ask>(QUEUE)
        val worker = CoroutineScope(ctx.scope.coroutineContext + supervisor).launch {
            for (ask in input) {
                measuring.value = _m["model" j ask.model, "base" j ask.base, "since" j Instant.ofEpochMilli(ctx.clock()).toString()]
                measuring.value = try {
                    val result = withContext(ctx.muxContext.minusKey(Job)) {
                        val mux = ModelMux(KeyMux { }) { model(id = ask.model, caps = _s["chat"], baseUrl = ask.base, auth = LlmAuth.NONE) }
                        Criterion(table.value).measure(ask.model, Answerer.writer { prompt ->
                            check(!input.isClosedForSend) { "the module is closing" }
                            mux.reply(ask.model, prompt)
                        }, ask.step)
                    }
                    val day = Instant.ofEpochMilli(ctx.clock()).atOffset(ZoneOffset.UTC).toLocalDate().toString()
                    measured.value += _m[ask.model j result.document(day, _m["source" j ask.base, "basis" j "measured"])]
                    keep(CRITERION, measured.value)
                    emptyMap()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    _m["model" j ask.model, "base" j ask.base, "failed" j (failure.message ?: failure.toString())]
                }
            }
        }

        fun claim(name: String, route: suspend (method: String, body: Map<String, Any?>) -> HttpResponse?) = ctx.routes.claim(id, "/api/procedural/$name") { method, _, text, _ ->
            try {
                val body = requestBody(text)
                route(method, if (body.isBlank()) emptyMap() else reifyMap(body))
            } catch (refused: IllegalArgumentException) {
                json(_m["error" j (refused.message ?: "refused")], 400)
            }
        }
        claim("terms") { method, body ->
            when (method) {
                "GET" -> json(rows(table.value))
                "POST" -> changes.withLock {
                    val next = change(table.value, body)
                    keep(TERMS, document(Terms.all, next))
                    table.value = next
                    json(rows(next))
                }
                else -> null
            }
        }
        claim("brief") { method, body ->
            if (method != "POST") null else {
                val reading = Reading(matterOf(body), table.value)
                // A model nobody has measured has the benefit of the doubt.
                val fit = (measured.value[body["model"]?.toString()] as? Map<*, *>)?.get("x-fit") as? List<*> ?: Framework.entries.map { it.label }
                fun steps(rows: Series<Bound>, party: String) = rows.view.map { _m["number" j it.number, "row" j reading.line(it), "prompt" j if (it.term.framework.label in fit) reading.step(it, party) else null] }
                json(_m["page" j reading.page(), "rules" j Reading.RULES,
                    "adhesion" j reading.adhesions.view.map { (relation, shown) -> _m["instrument" j relation.instrument, "shown" j shown.view.map { it.label }] },
                    "rows" j reading.bound.view.map { _m["number" j it.number, "framework" j it.term.framework.label, "from" j it.from.toList(), "to" j it.to.toList(), "acts_on" j if (it.term.framework == Framework.EQUITY) reading.actsOn(it).view.map { strict -> strict.number } else null] }] +
                    (body["for"]?.toString()?.let { _m["argues_from" j steps(reading.owedTo(it), it), "must_meet" j steps(reading.against(it), it)] } ?: emptyMap()) +
                    (body["answer"]?.let { _m["unsupported" j reading.unsupported(it.toString()).toList()] } ?: emptyMap()))
            }
        }
        claim("criterion") { method, body ->
            when (method) {
                "GET" -> json(_m["measuring" j measuring.value, "models" j measured.value])
                "POST" -> {
                    val ask = Ask(requireNotNull(body["base"]?.toString()) { "base is missing" }.trimEnd('/'), requireNotNull(body["model"]?.toString()) { "model is missing" }, (body["step"] as? Number)?.toInt()?.coerceAtLeast(1) ?: 3)
                    if (input.trySend(ask).isSuccess) json(_m["accepted" j ask.model], 202) else json(_m["error" j "too many models are waiting to be measured"], 503)
                }
                else -> null
            }
        }

        return object : ModuleHandle {
            override val id: String = this@ProceduralModule.id
            override fun describe(): Map<String, Any?> = _m["rows" j table.value.rows.size, "struck" j table.value.struck.cardinality, "measured" j measured.value.keys.toList()]
            override suspend fun drain() {
                input.close()
                worker.join()
                supervisor.complete()
                supervisor.join()
            }
            override suspend fun close() = Unit
        }
    }

    companion object {
        const val TERMS = "procedural/terms.json"
        const val CRITERION = "procedural/criterion.json"
        const val QUEUE = 4

        fun json(value: Any?, status: Int = 200): HttpResponse = HttpResponse(status, jsonOf(value))

        fun terms(document: Map<String, Any?>, key: String): List<Term> = (document[key] as? List<*>).orEmpty().map { termOf(requireNotNull(it as? Map<*, *>) { "a row is an object" }) }

        /** What [table] adds to [base] and strikes from it, each row by its columns: the next build may number the rows of its base anew. */
        fun document(base: Terms, table: Terms): Map<String, Any?> = _m[
            "admit" j (base.rows.size until table.rows.size).map { table.rows[it].columns() }, "strike" j table.struck.toIntArray().map { table.rows[it].columns() }]

        /** [base] with what a [document] adds and strikes. */
        fun restore(base: Terms, document: Map<String, Any?>): Terms {
            val struck = terms(document, "strike").map { it.columns() }.toSet()
            return (base + terms(document, "admit").toSeries()).strike { it.columns() in struck }
        }

        /** [table] with the rows of `admit` added and the numbers of `strike` struck. */
        fun change(table: Terms, change: Map<String, Any?>): Terms {
            val admitted = terms(change, "admit")
            val grown = if (admitted.isEmpty()) table else table + admitted.toSeries()
            val struck = (change["strike"] as? List<*>).orEmpty().map { number -> requireNotNull((number as? Number)?.toInt()?.takeIf { it in 1..grown.rows.size }) { "there is no row $number" } }.toSet()
            return if (struck.isEmpty()) grown else { val out = struck.map { grown[it] }; grown.strike { row -> out.any { it === row } } }
        }

        fun rows(table: Terms): Map<String, Any?> = _m["table" j Criterion(table).table.value, "rows" j (1..table.rows.size).map { n ->
            table[n].columns() + _m["number" j n, "sentence" j table[n].sentence, "struck" j table.struck.contains(n - 1), "infallible" j table.infallible(n), "grounds" j table.grounds(n).toList()]
        }]

        /** One number from [model], held to it by the grammar where the server takes one. */
        suspend fun ModelMux.reply(model: String, prompt: String): String {
            val request = jsonOf(_m["model" j model, "messages" j _l[_m["role" j "system", "content" j "You answer with one number and nothing else."], _m["role" j "user", "content" j prompt]],
                "temperature" j 0, "max_tokens" j 8, "grammar" j Answerer.GRAMMAR, "chat_template_kwargs" j _m["enable_thinking" j false]])
            val reply = reifyMap(completion(model, confixDoc(request)).getOrThrow().src.toArray())
            return (((reply["choices"] as List<*>)[0] as Map<*, *>)["message"] as Map<*, *>)["content"]?.toString() ?: ""
        }
    }
}
