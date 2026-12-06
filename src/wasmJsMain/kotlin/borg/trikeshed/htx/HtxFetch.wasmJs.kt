package borg.trikeshed.htx

import borg.trikeshed.lib.*
import kotlinx.coroutines.await
import kotlin.js.Promise

private fun newBytes(size: Int): JsAny = js("new Uint8Array(size)")
private fun setByte(bytes: JsAny, index: Int, value: Int): Unit = js("bytes[index] = value")
private fun byteAt(bytes: JsAny, index: Int): Int = js("bytes[index]")
private fun byteCount(bytes: JsAny): Int = js("bytes.length")
private fun fetchStatus(reply: JsAny): Int = js("reply.status")
private fun fetchHeaderText(reply: JsAny): String = js("reply.headers")
private fun fetchBody(reply: JsAny): JsAny = js("reply.body")
private fun hostFetch(url: String, method: String, headers: String, body: JsAny?): Promise<JsAny?> = js(
    "fetch(url, { method: method, headers: JSON.parse(headers), body: body, redirect: 'manual' })" +
        ".then(r => r.arrayBuffer().then(b => ({ status: r.status, headers: [...r.headers].map(h => h[0] + '\\n' + h[1]).join('\\n\\n'), body: new Uint8Array(b) })))"
)

/** One exchange through the wasmJs host's global fetch() (node 18+, browsers). */
suspend fun wasmFetch(request: HtxRequest): HtxResponse {
    val headers = borg.trikeshed.parse.jsonOf(request.fetchHeaders().associate { it })
    val body = if (request.body.rem > 0) {
        val bytes = request.body.toArray()
        newBytes(bytes.size).also { js -> for (i in bytes.indices) setByte(js, i, bytes[i].toInt() and 0xff) }
    } else null
    val reply = hostFetch(request.fetchUrl(), request.method.name, headers, body).await<JsAny?>()!!
    val raw = fetchBody(reply)
    val bytes = ByteArray(byteCount(raw)) { byteAt(raw, it).toByte() }
    val pairs = fetchHeaderText(reply).split("\n\n").filter { '\n' in it }.map { it.substringBefore('\n') j it.substringAfter('\n') }
    return HtxResponse(fetchStatus(reply), ByteSeries(bytes), pairs.toSeries())
}
