package borg.trikeshed.htx

import borg.trikeshed.lib.*
import kotlinx.coroutines.await
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import kotlin.js.Promise

/** One exchange through the JS host's global fetch() (node 18+, browsers). */
suspend fun jsFetch(request: HtxRequest): HtxResponse {
    val headers: dynamic = js("({})")
    for ((name, value) in request.fetchHeaders()) headers[name] = value
    val init: dynamic = js("({})")
    init.method = request.method.name
    init.headers = headers
    init.redirect = "manual"
    if (request.body.rem > 0) init.body = request.body.toArray().unsafeCast<Int8Array>()
    val fetch: dynamic = js("fetch")
    val response: dynamic = fetch(request.fetchUrl(), init).unsafeCast<Promise<dynamic>>().await()
    val buffer = response.arrayBuffer().unsafeCast<Promise<ArrayBuffer>>().await()
    val pairs = ArrayList<HtxHeader>()
    response.headers.forEach { value: String, name: String -> pairs += name j value }
    return HtxResponse(response.status as Int, ByteSeries(Int8Array(buffer).unsafeCast<ByteArray>()), pairs.toSeries())
}
