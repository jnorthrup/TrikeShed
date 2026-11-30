package borg.trikeshed.narsese

import borg.trikeshed.agent.modelmux.ModelMux
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.spi.EgressAllowlist

/**
 * A 4-bit Jeva quant as a port: text in, the backbone's pooled last-token row out, one per text and in order. The decision
 * head and the tokenizer stay with the lane that holds the port; the port runs only the backbone. Any failure throws.
 */
class JevaPort(
    /** The version segment of the lane identity: decisions of two encoders never share a cache key. */
    val version: String,
    /** Names the encoder and its weights; the lane joins it with the head and the limits into its identity. */
    val identity: Map<String, String>,
    /** The host the rows come from, asked of the airgap allowlist; null for a port on this machine. */
    val host: String?,
    /** Texts one call carries at most. */
    val batch: Int,
    val rows: suspend (List<String>) -> List<FloatArray>,
) {
    companion object {
        /** The Q4_K_M GGUF under llama.cpp: the version and identity fields decisions scored on Kali are already keyed by. */
        fun gguf(sha256: String, host: String?, rows: suspend (List<String>) -> List<FloatArray>): JevaPort =
            JevaPort(JevaKali.VERSION, linkedMapOf("encoder" to "llama-embedding gguf last-token", "gguf_sha256" to sha256),
                host, JevaKali.BATCH, rows)

        /** The q4g32 MLX backbone of the local worker, named by the identity the worker reports for its loaded weights. */
        fun mlx(weights: String, rows: suspend (List<String>) -> List<FloatArray>): JevaPort =
            JevaPort("mlx-q4-1", linkedMapOf("encoder" to "mlx last-token", "weights" to weights), null, JevaKali.BATCH, rows)
    }
}

/**
 * The GGUF port over a [ModelMux] embedding card: its destination and bearer come from the card and keymux, and
 * `embd_normalize: -1` asks llama-server for the raw pooled row the head was trained on. [timeoutMs] bounds one batch:
 * eight long prompts wait behind the other asks on the server's slots (67 to 132 s measured), far over the HTX default.
 */
fun ModelMux.jevaPort(modelId: String, ggufSha256: String, baseUrl: String, timeoutMs: Long): JevaPort =
    JevaPort.gguf(ggufSha256, EgressAllowlist.hostOf(baseUrl)) { texts ->
        embed(modelId, texts.toSeries(), mapOf("embd_normalize" to -1), timeoutMs).view.map { row ->
            FloatArray(row.b.size) { row.b[it].toFloat() }
        }.toList()
    }

/** The MLX port of a [JevaElement]: rows from its worker's backbone, behind the worker's own queue; loading names the weights. */
suspend fun JevaElement.jevaPort(): JevaPort {
    val weights = rows(emptyList()).first
    return JevaPort.mlx(weights) { texts ->
        rows(texts).also { check(it.first == weights) { "Jeva model identity changed while encoding" } }.second
    }
}

/**
 * Agreement of two normalized answers to one ask (two ports under one head): per question the largest difference of any
 * probability the answers state, and whether they pick alike (a noul picks yes at 0.5 or more).
 */
fun jevaFidelity(a: Map<String, Any?>, b: Map<String, Any?>): Map<String, Any?> {
    val left = a["answers"] as Map<*, *>
    val right = b["answers"] as Map<*, *>
    val questions = left.keys.associate { id ->
        val x = left[id] as Map<*, *>
        val y = right[id] as Map<*, *>
        val row = if ("noul" in x) {
            val p = (x["noul"] as Number).toDouble(); val q = (y["noul"] as Number).toDouble()
            mapOf("difference" to kotlin.math.abs(p - q), "agree" to ((p >= 0.5) == (q >= 0.5)))
        } else {
            val p = x["probabilities"] as Map<*, *>; val q = y["probabilities"] as Map<*, *>
            mapOf("difference" to p.keys.maxOf { kotlin.math.abs((p[it] as Number).toDouble() - (q[it] as Number).toDouble()) },
                "agree" to (x["choice"] == y["choice"]))
        }
        id.toString() to row
    }
    return mapOf("model" to b["model"], "questions" to questions,
        "difference" to questions.values.maxOf { it["difference"] as Double },
        "agree" to questions.values.count { it["agree"] == true }, "asked" to questions.size)
}
