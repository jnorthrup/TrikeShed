package borg.trikeshed.litebike

import borg.trikeshed.htx.HtxChunkFraming


/**
 * The HTTP contract the daemon's wire surfaces program against — extracted from
 * the JVM kanban server so wires name the CONTRACT, not the JVM transport.
 * The AIO listener stays JVM; these shapes are what every wire shares.
 */
data class WireHttpResponse(
    val status: Int,
    val body: String,
    val contentType: String = "application/json; charset=utf-8",
    /** Binary payload; when set it is written instead of [body]. */
    val bytes: ByteArray? = null,
    /** Extra response headers (e.g. X-Content-Id on a curation read). */
    val headers: Map<String, String> = emptyMap(),
) {
    val payloadBytes: ByteArray get() = bytes ?: body.encodeToByteArray()
}

/**
 * Extension seam: tried after built-in routes and static assets, first
 * non-null wins (BlackboardWire, VmWire, …).
 */
typealias WireExtraRoute = suspend (method: String, path: String, text: String, respond: (suspend (ByteArray) -> Unit)?) -> WireHttpResponse?

/** Binary-safe routes: tried after /api built-ins, before static assets. */
typealias WireRawRoute = suspend (method: String, path: String, payload: ByteArray, respond: (suspend (ByteArray) -> Unit)?) -> WireHttpResponse?

/**
 * True once [bytes] hold a complete HTTP/1.1 request: the header
 * boundary is present and the body is whole: a declared Content-Length
 * of bytes after it, or, under `Transfer-Encoding: chunked`, every chunk
 * through the last one and its trailers ([httpUnchunk] makes it a
 * Content-Length request). A chunked body that is malformed counts as
 * whole, so that it is dispatched and refused instead of waited for.
 */
fun httpFrameComplete(bytes: ByteArray, size: Int = bytes.size): Boolean {
    val boundary = indexOfHeaderBoundary(bytes, size)
    if (boundary < 0) return false
    val lines = bytes.decodeToString(0, boundary).split("\r\n")
    if (lines.any(::isChunkedLine)) {
        // The last chunk and its trailers end in a blank line, so a read that ends elsewhere is not worth walking the body for.
        if (size < 4 || bytes[size - 4] != CR || bytes[size - 3] != LF || bytes[size - 2] != CR || bytes[size - 1] != LF) return false
        return try { HtxChunkFraming(boundary + 4).advance(bytes, size) } catch (_: IllegalArgumentException) { true }
    }
    val contentLength = declaredLength(lines)
    return size - (boundary + 4) >= contentLength
}

/** The Content-Length the whole head in [bytes] declares: 0 when it declares none, -1 while the head is not whole. */
fun httpDeclaredLength(bytes: ByteArray, size: Int = bytes.size): Long {
    val boundary = indexOfHeaderBoundary(bytes, size)
    if (boundary < 0) return -1L
    return declaredLength(bytes.decodeToString(0, boundary).split("\r\n"))
}

private fun declaredLength(lines: List<String>): Long =
    lines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L

/**
 * [bytes], a whole request, with a chunked body made into the body it carries: no Transfer-Encoding line and the
 * Content-Length of the decoded bytes. The same array when the request is not chunked; null when its chunking is malformed.
 */
fun httpUnchunk(bytes: ByteArray): ByteArray? {
    val boundary = indexOfHeaderBoundary(bytes, bytes.size)
    if (boundary < 0) return bytes
    val lines = bytes.decodeToString(0, boundary).split("\r\n")
    if (lines.none(::isChunkedLine)) return bytes
    var total = 0
    val whole = try { HtxChunkFraming(boundary + 4).advance(bytes, bytes.size) { start, end -> total += end - start } } catch (_: IllegalArgumentException) { false }
    if (!whole) return null
    val body = ByteArray(total)
    var at = 0
    HtxChunkFraming(boundary + 4).advance(bytes, bytes.size) { start, end -> bytes.copyInto(body, at, start, end); at += end - start }
    val head = lines.filterNot { isChunkedLine(it) || it.startsWith("Content-Length:", ignoreCase = true) } + "Content-Length: $total"
    return (head.joinToString("\r\n") + "\r\n\r\n").encodeToByteArray() + body
}

private const val CR = '\r'.code.toByte()
private const val LF = '\n'.code.toByte()

/**
 * True when the head in [bytes] asks to be told to go on before it sends its body: `Expect: 100-continue`. An HTTP/1.0
 * request's expectation is ignored (RFC 9110 §10.1.1).
 */
fun httpExpectsContinue(bytes: ByteArray, size: Int = bytes.size): Boolean {
    val boundary = indexOfHeaderBoundary(bytes, size)
    if (boundary < 0) return false
    val lines = bytes.decodeToString(0, boundary).split("\r\n")
    return lines[0].endsWith(" HTTP/1.1") && lines.any {
        it.startsWith("Expect:", ignoreCase = true) && it.substringAfter(':').trim().equals("100-continue", ignoreCase = true)
    }
}

/**
 * True when the request whose head is [head] may change state. A browser puts `Origin` on a request that crosses sites, so a page of
 * another site that makes the visitor's browser post here is told apart from a command-line or SDK client, which sends none and is
 * not asked. An origin passes when its host is a loopback name on any port (a panel served from another local port), or it is one of
 * the comma-separated origins in [allowed]. `Origin: null` and every other site are refused, a DNS-rebinding page too: it names its
 * own host, which is not a loopback name.
 */
fun httpOriginAllowed(head: String, allowed: String?): Boolean {
    val origin = head.lineSequence().takeWhile { it.isNotBlank() }
        .firstOrNull { it.startsWith("origin:", ignoreCase = true) }?.substringAfter(':')?.trim() ?: return true
    if (allowed != null && allowed.split(',').any { it.isNotBlank() && it.trim().equals(origin, ignoreCase = true) }) return true
    val authority = origin.substringAfter("://", "").substringBefore('/')
    val host = if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBefore(':')
    return host.equals("localhost", ignoreCase = true) || host == "127.0.0.1" || host == "[::1]"
}

private val ORIGIN_NAME = "origin".encodeToByteArray()
private val HOST_NAME = "host".encodeToByteArray()
private val FETCH_SITE_NAME = "sec-fetch-site".encodeToByteArray()
private val REQUEST_METHOD_NAME = "access-control-request-method".encodeToByteArray()
private val REQUEST_HEADERS_NAME = "access-control-request-headers".encodeToByteArray()
private const val SP = ' '.code.toByte()
private const val TAB = '\t'.code.toByte()

/**
 * The `Origin` the request in [request] names (a head, or a whole request: a line in its body is not read), or null when it names none.
 * The head is scanned in place, so the usual request, from no other site, costs no allocation.
 */
fun httpRequestOrigin(request: ByteArray): String? = httpHeader(request, ORIGIN_NAME)

/** The value of the header [name] (lower case) in the head of [request], or null. */
private fun httpHeader(request: ByteArray, name: ByteArray): String? {
    val boundary = indexOfHeaderBoundary(request, request.size)
    val end = if (boundary < 0) request.size else boundary
    var line = 0
    while (line < end) {
        var next = line
        while (next < end && request[next] != LF) next++
        if (next - line > name.size && request[line + name.size] == ':'.code.toByte() &&
            name.indices.all { (request[line + it].toInt() or 0x20).toByte() == name[it] }
        ) {
            var from = line + name.size + 1
            var to = if (request[next - 1] == CR) next - 1 else next
            while (from < to && (request[from] == SP || request[from] == TAB)) from++
            while (to > from && (request[to - 1] == SP || request[to - 1] == TAB)) to--
            return request.decodeToString(from, to)
        }
        line = next + 1
    }
    return null
}

/** The host of an authority (`host`, `host:port`, `[v6]:port`): the part a name server is asked about. */
private fun authorityHost(authority: String): String =
    if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBefore(':')

/**
 * True when the request in [request] may be answered by a daemon that listens on the loopback only: its `Host` is `localhost`, an IP literal,
 * or the host of one of the comma-separated origins in [allowed]; a request with no `Host` (HTTP/1.0) passes. A DNS-rebinding page is served from a
 * name its author owns and then has that name answer with `127.0.0.1`; the browser takes the page for the daemon's own and sends no `Origin` with
 * a read, so the name in `Host` is all that tells it from the board's own page. An address cannot be such a name: no DNS answers for it.
 */
fun httpHostAllowed(request: ByteArray, allowed: String?): Boolean {
    val host = authorityHost(httpHeader(request, HOST_NAME) ?: return true).lowercase()
    if (host == "localhost" || host.startsWith("[") && host.endsWith("]")) return true
    val octets = host.split('.')
    if (octets.size == 4 && octets.all { it.length in 1..3 && it.all { c -> c in '0'..'9' } }) return true
    return allowed != null && allowed.split(',').any { authorityHost(it.trim().substringAfter("://", "").substringBefore('/')).equals(host, ignoreCase = true) }
}

/**
 * False when [request] comes from a page of another origin and names no `Origin` (ledger row S77). A page names its `Origin` on a POST and on a GET in
 * CORS mode only: `fetch(url, {mode: 'no-cors'})`, an `<img>` and a navigation carry none, so [httpOriginAllowed] passes them, and what the browser says
 * of them is `Sec-Fetch-Site`: `cross-site`, or `same-site` for a page of another port of the same host name. A page cannot set that header.
 * `same-origin` (the daemon's own page), `none` (an address typed, a bookmark) and no header (a client that is not a browser, or a browser that sends
 * none) are not another page's; a request that names its `Origin` is [httpOriginAllowed]'s to answer.
 */
fun httpSiteAllowed(request: ByteArray): Boolean {
    if (httpHeader(request, ORIGIN_NAME) != null) return true
    val site = httpHeader(request, FETCH_SITE_NAME) ?: return true
    return !site.equals("cross-site", ignoreCase = true) && !site.equals("same-site", ignoreCase = true)
}

/**
 * True when [request] is a browser's CORS preflight (ledger row S58): an `OPTIONS` that names the `Origin` of the page and the method it will use
 * (`Access-Control-Request-Method`). A page sends one before a request that is not a plain form post (`application/json`, a method past
 * `POST`, an `Authorization` header) and sends the request itself only when the answer allows it. The caller has read the method.
 */
fun httpIsPreflight(request: ByteArray): Boolean =
    httpHeader(request, ORIGIN_NAME) != null && httpHeader(request, REQUEST_METHOD_NAME) != null

/**
 * The `Access-Control-Allow-*` headers of the answer to a preflight whose origin the daemon has accepted ([httpOriginAllowed]); the origin itself is
 * named by [httpCrossOriginLines] as in any reply. Every method of the daemon is allowed, since the route that gets the request answers it as it would
 * any other. The request headers the page asked for are allowed as asked when they are a list of header names, and none otherwise (the browser then
 * refuses the request). The answer is cached by the browser for ten minutes, so a change of the operator's list of origins shows within them.
 */
fun httpPreflightHeaders(request: ByteArray): Map<String, String> {
    val headers = linkedMapOf("Access-Control-Allow-Methods" to "GET, HEAD, POST, PUT, PATCH, DELETE, OPTIONS", "Access-Control-Max-Age" to "600")
    val asked = httpHeader(request, REQUEST_HEADERS_NAME)
    if (asked != null && asked.length <= 1024 && asked.any { it != ',' && it != ' ' } &&
        asked.all { it == '-' || it == ',' || it == ' ' || (it.code < 128 && it.isLetterOrDigit()) }
    ) headers["Access-Control-Allow-Headers"] = asked
    return headers
}

/**
 * The cross-origin lines of a reply to a request from [origin] (see [httpRequestOrigin]), each ending CRLF: the origin is named in
 * `Access-Control-Allow-Origin` when [httpOriginAllowed] passes it, and no origin is named otherwise; either way the reply varies with it.
 * A page of another site that is told nothing cannot read the reply, which is what a browser does with one that does not name it.
 */
fun httpCrossOriginLines(origin: String?, allowed: String?): String =
    if (origin != null && origin.none { it < ' ' || it == '\u007f' } && httpOriginAllowed("Origin: $origin", allowed))
        "Access-Control-Allow-Origin: $origin\r\nVary: Origin\r\n"
    else "Vary: Origin\r\n"

/**
 * [chunk], the first bytes a streaming route wrote for [request]: when they open a response head, the route's own
 * `Access-Control-Allow-Origin` (a route does not know the policy) is replaced by [httpCrossOriginLines]. Any other bytes are returned as they are.
 */
fun httpCrossOriginHead(chunk: ByteArray, request: ByteArray, allowed: String?): ByteArray {
    if (chunk.size < 12 || chunk[0] != 'H'.code.toByte() || chunk[1] != 'T'.code.toByte() || chunk[2] != 'T'.code.toByte() || chunk[3] != 'P'.code.toByte()) return chunk
    val end = indexOfHeaderBoundary(chunk, chunk.size)
    if (end < 0) return chunk
    val kept = chunk.decodeToString(0, end).split("\r\n").filterNot { it.startsWith("Access-Control-Allow-Origin:", ignoreCase = true) }
    val head = kept.joinToString("\r\n") + "\r\n" + httpCrossOriginLines(httpRequestOrigin(request), allowed) + "\r\n"
    return head.encodeToByteArray() + chunk.copyOfRange(end + 4, chunk.size)
}

/**
 * True when [bytes] open a response whose body ends only when its sender ends it: a status line and a head that name neither
 * Content-Length nor Transfer-Encoding (an event stream, a changes feed). A complete reply, or a piece of a body, is not, and neither is
 * an answer that never has a body: 1xx, 204 and 304 name no length.
 */
fun httpOpensStream(bytes: ByteArray): Boolean {
    if (bytes.size < 12 || bytes[0] != 'H'.code.toByte() || bytes[1] != 'T'.code.toByte() || bytes[2] != 'T'.code.toByte() || bytes[3] != 'P'.code.toByte()) return false
    val status = bytes.decodeToString(9, 12).toIntOrNull() ?: return false
    if (status < 200 || status == 204 || status == 304) return false
    val end = indexOfHeaderBoundary(bytes, bytes.size)
    if (end < 0) return false
    val head = bytes.decodeToString(0, end)
    return !head.contains("\r\nContent-Length:", ignoreCase = true) && !head.contains("\r\nTransfer-Encoding:", ignoreCase = true)
}

private fun isChunkedLine(line: String): Boolean =
    line.startsWith("Transfer-Encoding:", ignoreCase = true) && line.substringAfter(':').trim().equals("chunked", ignoreCase = true)


fun indexOfHeaderBoundary(bytes: ByteArray, size: Int): Int {
    for (i in 0..size - 4) {
        if (bytes[i] == '\r'.code.toByte() && bytes[i + 1] == '\n'.code.toByte() &&
            bytes[i + 2] == '\r'.code.toByte() && bytes[i + 3] == '\n'.code.toByte()
        ) return i
    }
    return -1
}
