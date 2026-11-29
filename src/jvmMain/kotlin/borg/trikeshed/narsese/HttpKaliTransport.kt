package borg.trikeshed.narsese

import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reify
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * `POST /embedding` of the llama-server on Kali: one last-token embedding per text, in order. The call may wait behind the other asks in flight on the
 * server's 8 slots (four calls of eight 870-token prompts took 67 to 132 s each), so its limit is the Jeva deadline, not two minutes; a refusal, a timeout or a
 * reply that is not one numeric row per text throws; the caller owns the fallback. The key is the bearer and is never named in a message.
 */
class HttpKaliTransport(
    baseUrl: String,
    private val key: String,
    connectTimeoutMs: Long = 5_000,
    private val callTimeoutMs: Long = 600_000,
) : KaliTransport {
    private val endpoint = URI.create(baseUrl.trimEnd('/') + "/embedding").also {
        require(it.scheme in setOf("http", "https") && !it.host.isNullOrEmpty()) { "Invalid Kali url" }
    }
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(connectTimeoutMs)).build()

    override fun embed(texts: List<String>): List<FloatArray> = texts.chunked(JevaKali.BATCH).flatMap(::call)

    private fun call(texts: List<String>): List<FloatArray> {
        val request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofMillis(callTimeoutMs))
            .header("Authorization", "Bearer $key").header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonOf(mapOf("content" to texts, "embd_normalize" to -1)))).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "Kali ${endpoint.host} answered ${response.statusCode()}" }
        val rows = ((reify(response.body()) as? List<*>) ?: error("Kali reply is not a list")).map { it as? Map<*, *> ?: error("Kali reply row is not an object") }
            .sortedBy { (it["index"] as? Number)?.toInt() ?: 0 }
        check(rows.size == texts.size) { "Kali returned ${rows.size} rows for ${texts.size} prompts" }
        return rows.map { row ->
            // One vector, flat or held in a list of one.
            val held = row["embedding"] as? List<*> ?: error("Kali row has no embedding")
            val values = (held.singleOrNull() as? List<*>) ?: held
            FloatArray(values.size) { (values[it] as? Number ?: error("Kali embedding is not numeric")).toFloat() }
        }
    }
}
