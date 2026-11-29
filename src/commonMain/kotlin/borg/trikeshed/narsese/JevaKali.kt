package borg.trikeshed.narsese

import borg.trikeshed.agent.modelmux.Airgap
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.parse.jsonOf
import borg.trikeshed.userspace.nio.channels.spi.EgressAllowlist
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException

/** Kali cannot answer this ask now; the lane that holds the ask asks the local inference under its own identity. */
class KaliUnavailable(message: String) : IllegalStateException(message)

/** Marks the asks of the Kali node: [JevaElement.ask] answers them through [JevaKali], and never from the MLX worker. */
object KaliLane : kotlin.coroutines.CoroutineContext.Element, kotlin.coroutines.CoroutineContext.Key<KaliLane> {
    override val key: kotlin.coroutines.CoroutineContext.Key<*> get() = this
}

/** One call to `llama-embedding` on the Kali GPU: one last-token embedding per text, in order. Any failure throws. */
fun interface KaliTransport {
    fun embed(texts: List<String>): List<FloatArray>
}

/**
 * Jeva scoring on the Kali GPU, never exclusive. The decision head stays here: Kali produces only the
 * last-token embedding of each prompt, the head `model` projects and decides. A failed ask goes whole to
 * [local] (the MLX inference) and Kali stays unused until a backoff expires; the next ask after that tries it again.
 *
 * Granularity of fallback is the ask, not the batch: one decision's context and its options must come from one
 * encoder, and an ask answered from two encoders would have no identity. Embeddings of batches that finished
 * stay in the text cache (they are Kali embeddings whatever happens later); no answer is built from them
 * unless every batch of the ask succeeded, so a half-finished ask yields nothing and is answered once, by [local].
 */
class JevaKali(
    val model: JevaModel,
    val tokenizer: JevaTokenizer,
    val config: JevaConfig,
    /** The local inference's identity: names the head, the tokenizer and the limits this lane shares with it. */
    val localIdentity: String,
    val local: (String, JevaQuestions) -> Map<String, Any?>,
    val transport: KaliTransport,
    /** The ssh destination as the operator names it; the airgap allowlist is asked about this host. */
    val host: String,
    /** The GGUF the transport runs; declared by the operator and named in [identity]. */
    val ggufSha256: String,
    private val now: () -> Long = ::monotonicNowMillis,
    private val backoffMs: Long = 30_000,
    private val backoffMaxMs: Long = 600_000,
) {
    /** Distinct from the MLX identity, so decisions of the two encoders never share a cache key. */
    val identity: String = config.model + "@" + VERSION + ":" + ContentId.of(jsonOf(mapOf(
        "encoder" to "llama-embedding gguf last-token", "gguf_sha256" to ggufSha256,
        "head" to localIdentity, "state_limit" to config.maxStateLength, "option_limit" to config.maxOptionLength,
    )).encodeToByteArray()).hex

    private val gate = SynchronizedObject()
    private var failures = 0
    private var retryAt = 0L
    /** Kali going down is counted once per outage: asks in flight when it fell are the same outage, and a late success of one does not lift it. */
    private var outages = 0
    private val embeddings = LinkedHashMap<String, FloatArray>()

    /** True when a Kali attempt is admitted now: no backoff pending, and under airgap only an allowlisted host. */
    suspend fun admitted(): Boolean =
        (!Airgap.active() || EgressAllowlist.permits(host)) && synchronized(gate) { now() >= retryAt }

    suspend fun infer(state: String, questions: JevaQuestions): Map<String, Any?> {
        if (admitted()) {
            val outage = synchronized(gate) { outages }
            try {
                return viaKali(state, questions).also { synchronized(gate) { if (outage == outages) { failures = 0; retryAt = 0 } } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unfit: Unfit) {
                // A prompt too long for one Kali sequence is no fault of the host.
                println("[KALI] ask goes to MLX, ${unfit.message}")
            } catch (failure: Exception) {
                println("[KALI] ask goes to MLX and Kali backs off: ${failure::class.simpleName}: ${failure.message}")
                synchronized(gate) {
                    if (outage == outages) {
                        outages++
                        failures++
                        retryAt = now() + minOf(backoffMs shl minOf(failures - 1, 20), backoffMaxMs)
                    }
                }
            }
        }
        return local(state, questions) + ("encoder" to "mlx")
    }

    private class Unfit(message: String) : IllegalStateException(message)

    private fun viaKali(state: String, questions: JevaQuestions): Map<String, Any?> {
        val deadline = JevaDeadline(config.timeoutMs, "kali ask")
        val check = deadline::check
        val counts = LinkedHashMap<String, Int>()
        val states = HashSet<String>()
        val prompts = questions.mapValues { (_, question) ->
            val stateText = "Decision type: ${question.type}\nQuestion: ${question.instructions}\nState:\n$state"
            val optionTexts = question.options.toList().map { "Option for ${question.type}: $it" }
            states.add(stateText)
            counts[stateText] = tokenizer.encode(stateText, config.maxStateLength, check).size
            for (text in optionTexts) counts[text] = tokenizer.encode(text, config.maxOptionLength, check).size
            stateText to optionTexts
        }
        for ((text, size) in counts) {
            if (size > SEQUENCE_TOKENS) throw Unfit("prompt of $size tokens exceeds $SEQUENCE_TOKENS")
            if (SEPARATOR in text) throw Unfit("prompt contains the batch separator")
        }
        val held = synchronized(gate) { counts.keys.filter { it in embeddings }.associateWith { embeddings.getValue(it) } }
        val rows = HashMap(held)
        val missing = counts.keys.filter { it !in held }
        val encoded = missing.sumOf { counts.getValue(it).toLong() }
        for (batch in missing.chunked(BATCH)) {
            check()
            val reply = transport.embed(batch)
            require(reply.size == batch.size) { "Kali returned ${reply.size} embeddings for ${batch.size} prompts" }
            for (row in reply) require(row.size == model.hiddenSize && row.all { it.isFinite() }) { "Kali embedding is malformed" }
            // The cache only spares later asks; this ask answers from its own rows, which another ask's eviction cannot take.
            synchronized(gate) {
                if (embeddings.size + batch.size > CACHE) embeddings.clear()
                for (i in batch.indices) embeddings[batch[i]] = reply[i]
            }
            for (i in batch.indices) rows[batch[i]] = reply[i]
        }
        fun row(text: String) = tensorOf(shapeOf(1, model.hiddenSize), rows.getValue(text))
        val answers = LinkedHashMap<String, Any?>()
        for ((id, question) in questions) {
            val (stateText, optionTexts) = prompts.getValue(id)
            val context = model.context(row(stateText), check = check)
            val memories = optionTexts.map { model.decision.compile(model.options(row(it), check = check), check)[0] }
            val output = model.decision.forward(context, model.decision.assemble(memories.toSeries(), check), check = check)
            val q = JevaMath.array(output.q).map(Float::toDouble)
            val pNull = if (question.nullLabel == null) 0.0 else output.pNull.b(shapeOf(0)).toDouble()
            answers[id] = mapOf("kind" to question.type, "candidate_probabilities" to q,
                "null_probability" to pNull, "noul" to if (question.type == "noul") q[1] else null)
        }
        val requested = counts.values.sumOf { it.toLong() }
        val encodedStates = missing.filter { it in states }.sumOf { counts.getValue(it).toLong() }
        // The same normalization the MLX worker's reply gets: a choice answer needs its `choice` and `probabilities`, not the raw distribution.
        return Jeva.answers(mapOf("model" to identity, "answers" to answers, "usage" to mapOf(
            "input_tokens" to encoded, "requested_input_tokens" to requested,
            "encoded_state_tokens" to encodedStates, "encoded_option_tokens" to encoded - encodedStates,
            "cached_option_tokens" to requested - encoded, "truncated_tokens" to 0L, "output_tokens" to 0L)), questions) + ("encoder" to "kali")
    }

    companion object {
        const val VERSION = "kali-gguf-1"
        const val SEPARATOR = "<#sep#>"
        /** llama-embedding sequences per call: `-np 8`. */
        const val BATCH = 8
        /** `-c 32768` over `-np 8` (jeva-gguf/serve.sh on Kali): the longest prompt one sequence holds. */
        const val SEQUENCE_TOKENS = 4096
        const val CACHE = 2048
        /** Asks in flight on Kali together: the server's slots (`-np 8`). */
        const val ASKS = 8
    }
}
