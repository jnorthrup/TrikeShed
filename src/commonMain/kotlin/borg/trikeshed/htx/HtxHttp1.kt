package borg.trikeshed.htx

import borg.trikeshed.lib.*
import kotlin.coroutines.CoroutineContext

/** A response's status and headers, before its body. */
data class HtxResponseHead(
    val status: Int,
    val headers: HtxHeaders = emptyHtxHeaders(),
)

/** Receives body bytes: [bytes] from [offset], [count] of them. Valid only for the call. */
typealias HtxBodyChunk = suspend (bytes: ByteArray, offset: Int, count: Int) -> Unit

/**
 * Takes a response body as it arrives instead of in the [HtxResponse]: the reactor offers it [open] with the
 * head, and when that answers true sends every body byte to [accept] and returns the response with an empty
 * body. A head [open] declines (a redirect, an error page) is read into the response as before. A throw from
 * [accept] ends the exchange and its connection. Found by its Key in the caller's context, as
 * [HtxResponseObserver] is.
 */
class HtxBodySink(
    val open: suspend (HtxResponseHead) -> Boolean,
    val accept: HtxBodyChunk,
) : CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<HtxBodySink>

    override val key: CoroutineContext.Key<*> get() = Key
}

/** How an HTTP/1.1 body ends (RFC 9112 §6.3). */
enum class Http1Framing { NONE, LENGTH, CHUNKED, CLOSE }

/**
 * HTTP/1.1 responses read from one [HtxDuplex] as they arrive: the head line by line, then the body handed on in
 * the pieces the wire gives it, framed by Content-Length, chunked coding or the close of the connection. After a
 * body ends [reusable] says whether the connection can carry the next exchange.
 */
class Http1Reader(val wire: HtxDuplex, val idleTimeoutMs: Long) {
    var buffer = ByteArray(0)
    var at = 0
    var reusable = false
    /** Bytes taken from the wire by this reader; zero means the peer sent nothing yet. */
    var taken = 0L

    suspend fun fill(): Boolean {
        val chunk = wire.read(idleTimeoutMs) ?: return false
        taken += chunk.size
        buffer = if (at >= buffer.size) chunk else buffer.copyOfRange(at, buffer.size) + chunk
        at = 0
        return true
    }

    /** One CRLF-ended line without its CRLF; null at end of stream. */
    suspend fun line(limit: Int = 64 * 1024): String? {
        while (true) {
            var i = at
            while (i + 1 < buffer.size) {
                if (buffer[i] == CR && buffer[i + 1] == LF) {
                    val text = buffer.decodeToString(at, i)
                    at = i + 2
                    return text
                }
                i++
            }
            require(buffer.size - at <= limit) { "HTTP/1.1 line longer than $limit bytes" }
            if (!fill()) return null
        }
    }

    /** The next final response head; 1xx interim responses are passed over. Null when the peer closed before a status line. */
    suspend fun head(): HtxResponseHead? {
        while (true) {
            val status = line() ?: return null
            require(status.startsWith("HTTP/")) { "not an HTTP response: ${status.take(64)}" }
            val code = requireNotNull(status.substringAfter(' ', "").take(3).toIntOrNull()) { "no status in ${status.take(64)}" }
            val headers = ArrayList<HtxHeader>()
            while (true) {
                val field = requireNotNull(line()) { "the peer closed inside a response head" }
                if (field.isEmpty()) break
                parseHeaderLine(field)?.let(headers::add)
            }
            if (code in 100..199 && code != 101) continue
            version = status.substringBefore(' ')
            return HtxResponseHead(code, headers.toSeries())
        }
    }

    var version = "HTTP/1.1"

    fun framing(head: HtxResponseHead, method: HtxMethod): Http1Framing = when {
        method == HtxMethod.HEAD || head.status in 100..199 || head.status == 204 || head.status == 304 -> Http1Framing.NONE
        head.headers.headerValue("Transfer-Encoding")?.contains("chunked", ignoreCase = true) == true -> Http1Framing.CHUNKED
        head.headers.headerValue("Content-Length") != null -> Http1Framing.LENGTH
        else -> Http1Framing.CLOSE
    }

    /** The body of [head] to [chunk]; sets [reusable]. */
    suspend fun body(head: HtxResponseHead, method: HtxMethod, chunk: HtxBodyChunk) {
        reusable = false
        val framing = framing(head, method)
        when (framing) {
            Http1Framing.NONE -> Unit
            Http1Framing.LENGTH -> {
                val length = requireNotNull(head.headers.headerValue("Content-Length")?.trim()?.toLongOrNull()) { "invalid Content-Length" }
                exactly(length, chunk)
            }
            Http1Framing.CHUNKED -> while (true) {
                val size = requireNotNull(line()) { "the peer closed inside a chunked body" }.substringBefore(';').trim()
                require(size.isNotEmpty() && size.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) { "invalid chunk size" }
                val count = size.toLong(16)
                if (count == 0L) {
                    while (requireNotNull(line()) { "the peer closed inside chunk trailers" }.isNotEmpty()) Unit
                    break
                }
                exactly(count, chunk)
                require(line()?.isEmpty() == true) { "invalid chunk data terminator" }
            }
            Http1Framing.CLOSE -> while (true) {
                if (at < buffer.size) { chunk(buffer, at, buffer.size - at); at = buffer.size }
                if (!fill()) break
            }
        }
        val connection = head.headers.headerValue("Connection")?.lowercase().orEmpty()
        reusable = framing != Http1Framing.CLOSE && "close" !in connection &&
            (version == "HTTP/1.1" || "keep-alive" in connection) && at == buffer.size
    }

    suspend fun exactly(length: Long, chunk: HtxBodyChunk) {
        var left = length
        while (left > 0) {
            if (at >= buffer.size && !fill()) error("the peer closed with $left body bytes outstanding")
            val n = minOf(left, (buffer.size - at).toLong()).toInt()
            chunk(buffer, at, n)
            at += n
            left -= n
        }
    }

    companion object {
        const val CR = '\r'.code.toByte()
        const val LF = '\n'.code.toByte()
    }
}

/** Bytes gathered up to [limit], as a response body that is not streamed. */
class HtxBodyBuffer(val limit: Int) {
    var bytes = ByteArray(0)
    var size = 0

    val chunk: HtxBodyChunk = { source, offset, count ->
        require(count <= limit - size) { "HTX response byte limit exceeded" }
        if (size + count > bytes.size) bytes = bytes.copyOf(maxOf(size + count, minOf(limit, maxOf(32 * 1024, bytes.size * 2))))
        source.copyInto(bytes, size, offset, offset + count)
        size += count
    }

    fun series(): HtxBody = ByteSeries(bytes.copyOf(size))
}
