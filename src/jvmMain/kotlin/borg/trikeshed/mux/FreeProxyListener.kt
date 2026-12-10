package borg.trikeshed.mux

import borg.trikeshed.agent.modelmux.FreeProxy
import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.parse.jsonOf
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import java.net.InetSocketAddress

import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import kotlin.coroutines.CoroutineContext

/** Loopback transport only. ModelMux resolves upstream credentials through KeyMux, not HTTP callers. */
internal object FreeProxyListener {
    suspend fun serve(proxy: FreeProxy, port: Int, runtime: CoroutineContext) {
        val listener = HttpServer.create(InetSocketAddress("127.0.0.1", port), 16)
        // Keep status requests serviceable while every completion slot is occupied.
        val pool = Executors.newFixedThreadPool(10)
        val completions = Semaphore(8)
        try {
            listener.executor = pool

            val local = listener.address.port
            listener.createContext("/") { exchange ->
                var admitted = false
                try {
                    val headers = exchange.requestHeaders
                    if (headers.containsKey("Origin") || headers.getFirst("Host") !in _s["127.0.0.1:$local", "localhost:$local"]) {
                        exchange.error(403, "loopback_required")
                    } else {
                        if (exchange.requestMethod == "POST" && exchange.requestURI.path.trimEnd('/') == "/v1/chat/completions") {
                            admitted = completions.tryAcquire()
                            if (!admitted) {
                                exchange.responseHeaders.set("Retry-After", "1")
                                exchange.error(503, "listener_saturated")
                                return@createContext
                            }
                        }
                        val method = HtxMethod.entries.firstOrNull { it.name == exchange.requestMethod }
                        if (method == null) exchange.error(405, "method_not_allowed") else {
                            val body = exchange.requestBody.readNBytes(MAX_REQUEST + 1)
                            if (body.size > MAX_REQUEST) exchange.error(413, "request_too_large") else {
                                val request = parseHtxRequest("http://127.0.0.1:$local${exchange.requestURI}",
                                    method = method, body = ByteSeries(body))
                                val response = runBlocking(runtime.minusKey(Job)) {
                                    proxy.handle(request) { id, note -> exchange.transition(id, note) }
                                }
                                if (response == null) exchange.error(404, "not_found") else {
                                    val bytes = response.body.toArray()
                                    if (exchange.responseCode < 0) {
                                        response.headers.view.forEach { exchange.responseHeaders.add(it.a, it.b) }
                                        exchange.sendResponseHeaders(response.status, bytes.size.toLong())
                                        exchange.responseBody.write(bytes)
                                    } else if (response.status == 200) exchange.responseBody.write(bytes)
                                    else {
                                        // Headers have already gone out; the OpenAI stream carries the error.
                                        exchange.responseBody.write("data: ${bytes.decodeToString()}\n\ndata: [DONE]\n\n".encodeToByteArray())
                                    }
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    if (exchange.responseCode < 0) runCatching { exchange.error(500, "proxy_error") }
                } finally {
                    if (admitted) completions.release()
                    exchange.close()
                }
            }
            listener.start()
            println("Free proxy listening at http://127.0.0.1:$local/v1 (model: ${FreeProxy.ID})")
            awaitCancellation()
        } finally {
            listener.stop(0)
            pool.shutdownNow()
        }
    }

    private fun HttpExchange.transition(id: String, note: String) {
        val first = responseCode < 0
        if (first) {
            responseHeaders.set("Content-Type", "text/event-stream")
            responseHeaders.set("Cache-Control", "no-store")
            responseHeaders.set("X-Free-Proxy-Request-Id", id)
            sendResponseHeaders(200, 0)
        }
        val delta = if (first) _m["role" j "assistant", "reasoning_content" j note] else _m["reasoning_content" j note]
        val chunk = jsonOf(_m["id" j id, "object" j "chat.completion.chunk", "created" j 0, "model" j FreeProxy.ID,
            "choices" j _l[_m["index" j 0, "delta" j delta, "finish_reason" j null]]])
        responseBody.write("data: $chunk\n\n".encodeToByteArray())
        responseBody.flush()
    }

    private fun HttpExchange.error(status: Int, code: String) {
        val body = """{"error":{"message":"$code","type":"proxy_error","code":"$code"}}""".encodeToByteArray()
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(status, body.size.toLong())
        responseBody.write(body)
    }

    private const val MAX_REQUEST = 2 * 1024 * 1024
}
