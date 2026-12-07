@file:Suppress("UNCHECKED_CAST", "FunctionName")

package borg.trikeshed.litebike

import borg.trikeshed.litebike.taxonomy.Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Semaphore
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.net.InetSocketAddress
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousChannelGroup
import java.nio.channels.AsynchronousServerSocketChannel
import java.nio.channels.AsynchronousSocketChannel
import java.nio.channels.CompletionHandler
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What a route's `respond` throws once its connection is gone (the peer left, or the connection was closed). A stream route ends on it, as its
 * `catch` for "client went away" says it does; the stream branch of [JvmKanbanServer] reads it as the normal end of a stream.
 */
internal class ConnectionClosed(connectionId: Long) : java.io.IOException("connection $connectionId is closed")

/** An acquired document slot is retained by both its sending job and its receiver. */
internal class DocumentPermit(admission: Semaphore, sender: Job, done: CompletableDeferred<Unit>) {
    private val owner = Job()
    private val sent = CompletableDeferred<Unit>(owner)
    val completion = CompletableDeferred<Unit>(owner)
    @Volatile private var endsConnection = true

    init {
        owner.invokeOnCompletion { admission.release() }
        completion.invokeOnCompletion { if (endsConnection) done.complete(Unit) }
        sender.invokeOnCompletion { sent.complete(Unit) }
        owner.complete()
    }

    /**
     * Returns the slot now and leaves the connection to the caller, which completes `done` itself. For a refusal: it holds no body, and it waits for
     * its client to stop sending (see [ConnectionRegistry.refuse]) without a slot, so refusals cannot fill the slots that uploads wait for (S35).
     */
    fun release() {
        endsConnection = false
        sent.complete(Unit)
        completion.complete(Unit)
    }
}

/**
 * JvmLitebikeBindAdapter — the only place native bind lives for the
 * LitebikeListenerElement. Reuses the `nio` SPI by binding an
 * `AsynchronousServerSocketChannel` and forwarding accepted bytes
 * into `LitebikeListenerElement.accept(protocol, payload)`.
 *
 * Why this exists:
 *   - `KanbanHttpServerJvm` previously leaned on `com.sun.net.httpserver`,
 *     which violated the "zero NIO in the server core" instruction.
 *     This adapter is the only seam that touches Java NIO; downstream
 *     code is bytes-in / CCEK-out.
 *   - `HtxReactorElement` is exchange-only and does not bind. Right
 *     for client-side dispatch, wrong for listening. Use the listener.
 *
 * Usage:
 *   val element = LitebikeListenerElement().also { it.open() }
 *   val adapter = JvmLitebikeBindAdapter(element, port = 8888)
 *   adapter.start()
 *   // ...
 *   adapter.close()
 *
 * The adapter is deliberately thin: bytes → CCEK accept. The HTTP
 * parsing, the JSON inspection, the wire-protocol fanout — all of it
 * lives in protocol-typed workers registered on the listener. The daemon
 * starts [LitebikeListenerElement.fanoutChannels]; this adapter must not
 * start a competing consumer set.
 *
 * R05 — accepted channels are registered into the [ConnectionRegistry]
 * passed via [bindAndServe]. The bind adapter stamps the resulting
 * sequence id onto the registry so the HTTP worker can write the
 * response back to the originating socket.
 */
object JvmLitebikeBindAdapter {

    /** A connection that reads nothing for this long, and has no request with a worker, is closed (see [ConnectionRegistry.closeIdle]). */
    const val IDLE_READ_MS = 30_000L

    /** The head of a request, up to its blank line, is at most this long; a longer one is answered 431. */
    const val MAX_HEAD_BYTES = 64 * 1024

    /**
     * The body of a request on the general path, which holds a request whole in memory (the documents route has its own
     * bound), is at most this long; a longer one is answered 413. The heap holds a few copies of it: the reassembly array
     * doubles, the route gets a copy, and a drop on `/api/graal/ingest` is copied again into the store.
     */
    const val MAX_BODY_BYTES = 256 * 1024 * 1024

    /** A 413 reply: the registry closes the connection after it. */
    private fun bodyTooLarge(): ByteArray {
        val body = "{\"error\":\"Payload Too Large\"}"
        return "HTTP/1.1 413 Payload Too Large\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".encodeToByteArray()
    }

    /** A 431 reply: the registry closes the connection after it. */
    private fun headTooLarge(): ByteArray {
        val body = "{\"error\":\"Request Header Fields Too Large\"}"
        return "HTTP/1.1 431 Request Header Fields Too Large\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".encodeToByteArray()
    }

    /** The interim reply a client asks for with `Expect: 100-continue`. */
    private val CONTINUE = "HTTP/1.1 100 Continue\r\n\r\n".encodeToByteArray()

    /** A write whose outcome nobody waits for: a peer that is gone is found by the next read. */
    private val IGNORED = object : CompletionHandler<Int, Any?> {
        override fun completed(result: Int, attachment: Any?) {}
        override fun failed(failure: Throwable, attachment: Any?) {}
    }

    /** A 400 reply for a request whose chunked body does not parse: the registry closes the connection after it. */
    private fun badRequest(): ByteArray {
        val body = "{\"error\":\"Bad Request\"}"
        return "HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".encodeToByteArray()
    }

    /**
     * Bind + accept-loop on [port] and pipe every accepted byte stream
     * into [element]'s fanout. The bind + accept loop suspends the
     * current coroutine; cancel to stop. [host] is the address to bind:
     * the loopback unless the caller names another ([ListenAddress]).
     *
     * @param connections JVM-side connection registry; every accepted
     * channel is registered and stamped with its sequence id before
     * bytes are offered to [element]. Pass the same instance the HTTP
     * worker reads from so response writes hit the originating socket.
     * The default is suitable only for callers that do not need to share
     * the registry with a separate response worker.
     */
    suspend fun bindAndServe(
        element: LitebikeListenerElement,
        port: Int,
        host: String = ListenAddress.LOOPBACK,
        connections: ConnectionRegistry = ConnectionRegistry(),
        idleMs: Long = IDLE_READ_MS,
        maxBodyBytes: Int = MAX_BODY_BYTES,
    ) {
        // JVM NIO executor — one thread per CPU, owned by this bind scope.
        val group: AsynchronousChannelGroup =
            AsynchronousChannelGroup.withFixedThreadPool(
                Runtime.getRuntime().availableProcessors(),
                Executors.defaultThreadFactory(),
            )
        val server: AsynchronousServerSocketChannel =
            AsynchronousServerSocketChannel.open(group).apply {
                setOption(StandardSocketOptions.SO_REUSEADDR, true)
                bind(InetSocketAddress(host, port))
            }
        (server.localAddress as? InetSocketAddress)?.let { System.err.println("[BIND] listening on ${ListenAddress.socket(host, it.port)}") }

        // The accepted-channel reads use the listener as the worker:
        // each accepted connection is its own AsynchronousSocketChannel
        // and each accepted runOnDispatch puts bytes on the listener.
        // No Htx/HTTP framework, no reactor-without-bind.
        // The daemon owns the protocol-slot consumers. This adapter only
        // owns the bind and accepted-channel read loop; starting a second
        // fanout here would race the daemon's consumers and consume messages
        // before the HTTP worker can dispatch them through NUID.
        try {
            coroutineScope {
                // One sweep for every connection: a read with its own timeout would put a timer on each request.
                val sweeper = launch {
                    while (true) {
                        delay(maxOf(idleMs / 4, 25L))
                        connections.closeIdle(idleMs * 1_000_000L)
                    }
                }
                try { acceptLoop(server, element, connections, Semaphore(DocumentBatch.IN_FLIGHT), maxBodyBytes) } finally { sweeper.cancel() }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { connections.closeAll() }
                runCatching { server.close() }
                group.shutdown()
                val terminated = runCatching { group.awaitTermination(2, TimeUnit.SECONDS) }
                    .getOrDefault(false)
                if (!terminated) {
                    runCatching { group.shutdownNow() }
                    runCatching { group.awaitTermination(2, TimeUnit.SECONDS) }
                }
            }
        }
    }

    private suspend fun acceptLoop(
        server: AsynchronousServerSocketChannel,
        element: LitebikeListenerElement,
        connections: ConnectionRegistry,
        documents: Semaphore,
        maxBodyBytes: Int,
    ) {
        val supervisor = kotlinx.coroutines.currentCoroutineContext()[borg.trikeshed.userspace.nio.spi.NioSupervisor.Key]
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val ch = kotlinx.coroutines.suspendCancellableCoroutine<AsynchronousSocketChannel> { cont ->
                val handler = object : CompletionHandler<AsynchronousSocketChannel, Any?> {
                    override fun completed(result: AsynchronousSocketChannel, attached: Any?) {
                        cont.resume(result) { _, socket, _ -> runCatching { socket.close() } }
                    }

                    override fun failed(t: Throwable, attached: Any?) {
                        if (cont.isActive) cont.resumeWithException(t)
                    }
                }
                server.accept(null, handler)
                cont.invokeOnCancellation {
                    runCatching { server.close() }
                }
            }
            // The permit belongs to an accepted socket, not to an idle accept.
            if (supervisor?.tryAcquireIo() == false) {
                runCatching { ch.close() }
                continue
            }

            // R05 — register the channel up front. The drain loop
            // attaches the sequence id once the listener assigns
            // one, so the HTTP worker can route responses back
            // through the originating socket.
            val connId = connections.register(ch) { supervisor?.releaseIo() }
            // Who sent it, once per connection: a route that must not serve another machine asks the message.
            val peer = runCatching { (ch.remoteAddress as? InetSocketAddress)?.address?.hostAddress }.getOrNull()
            // Read all bytes from the channel asynchronously, then
            // forward to the listener with the detected protocol.
            CoroutineScope(element.supervisor).launch(start = CoroutineStart.UNDISPATCHED) {
                drainOne(ch, element, connections, connId, documents, maxBodyBytes, peer)
            }
        }
    }

    private suspend fun drainOne(
            ch: AsynchronousSocketChannel,
            element: LitebikeListenerElement,
            connections: ConnectionRegistry,
            connId: Long,
            documents: Semaphore,
            maxBodyBytes: Int,
            peer: String?,
        ) {
            val buf = ByteBuffer.allocate(8 * 1024)
            // Reassembly buffer: grows by doubling, so a large body costs O(n), not O(n²).
            var pending = ByteArray(64 * 1024)
            var pendingSize = 0
            var headSeen = false
            var bodyTooLong = false
            
            // Use a CompletableDeferred to wait for channel closure
            val done = kotlinx.coroutines.CompletableDeferred<Unit>()
            
            fun readLoop() {
                ch.read(
                    buf, null,
                    object : CompletionHandler<Int, Any?> {
                        override fun completed(read: Int, attached: Any?) {
                            if (read <= 0) {
                                // Peer closed — drop the registry entry.
                                connections.unregister(connId)
                                runCatching { ch.close() }
                                done.complete(Unit)
                                return
                            }
                            buf.flip()
                            connections.touch(connId)
                            if (pendingSize + read > pending.size) pending = pending.copyOf(maxOf(pending.size * 2, pendingSize + read))
                            buf.get(pending, pendingSize, read)
                            pendingSize += read
                            // Reassemble: one TCP read is not one request. An HTX
                            // client writes the head and the body as two writes, so
                            // frame HTTP/1.1 on Content-Length before dispatching —
                            // otherwise the body fragment is sniffed as its own
                            // protocol (Json) and the connection is dropped.
                            val head = pending.copyOf(minOf(pendingSize, 8))
                            val proto: Protocol = ProtocolDetector.detect(head, pendingSize)
                            if (proto == Protocol.Http && isDocumentRequest(pending, pendingSize)) {
                                val initial = pending.copyOf(pendingSize)
                                connections.markBusy(connId) // the documents route has its own idle and lifetime deadlines
                                CoroutineScope(element.supervisor).launch(start = CoroutineStart.UNDISPATCHED) {
                                    try { documentOne(ch, element, connections, connId, documents, initial, done, peer) }
                                    catch (failure: Throwable) { done.complete(Unit); throw failure }
                                }
                                return
                            }
                            if (proto == Protocol.Http && pendingSize > MAX_HEAD_BYTES) {
                                val boundary = indexOfHeaderBoundary(pending, pendingSize)
                                if (boundary < 0 || boundary > MAX_HEAD_BYTES) {
                                    // A head that has not ended in MAX_HEAD_BYTES never will for any client of ours, and one that ended
                                    // past it is as long. Refuse it on a coroutine: this handler runs on an NIO thread, which the
                                    // write's own completion needs.
                                    connections.markBusy(connId)
                                    CoroutineScope(element.supervisor).launch {
                                        try { connections.refuse(connId, headTooLarge()) } finally { done.complete(Unit) }
                                    }
                                    return
                                }
                            }
                            if (proto == Protocol.Http && !httpFrameComplete(pending, pendingSize)) {
                                // A client that holds its body for the interim reply (curl does, over 1 MiB) waits a second on its own
                                // timer without it. The write is the channel's, not the registry's: the registry's closes the connection.
                                if (!headSeen && indexOfHeaderBoundary(pending, pendingSize) >= 0) {
                                    headSeen = true
                                    bodyTooLong = httpDeclaredLength(pending, pendingSize) > maxBodyBytes
                                    if (!bodyTooLong && httpExpectsContinue(pending, pendingSize)) ch.write(ByteBuffer.wrap(CONTINUE), null, IGNORED)
                                }
                                // The general path holds a request whole: a body the head says will not fit, or that passes the bound
                                // while it is sent (chunked, or longer than it said), is refused and not read to its end.
                                if (bodyTooLong || pendingSize.toLong() > MAX_HEAD_BYTES.toLong() + maxBodyBytes) {
                                    connections.markBusy(connId)
                                    CoroutineScope(element.supervisor).launch {
                                        try { connections.refuse(connId, bodyTooLarge()) } finally { done.complete(Unit) }
                                    }
                                    return
                                }
                                // Incomplete frame: keep the accumulated bytes and read
                                // the next chunk into a cleared buffer; re-check on append.
                                buf.clear()
                                readLoop()
                                return
                            }
                            val raw = pending.copyOf(pendingSize)
                            // A chunked body is made into a Content-Length body here, so no route reads chunk framing.
                            val bytes = (if (proto == Protocol.Http) httpUnchunk(raw) else raw) ?: run {
                                connections.markBusy(connId)
                                CoroutineScope(element.supervisor).launch {
                                    try { connections.refuse(connId, badRequest()) } finally { done.complete(Unit) }
                                }
                                return
                            }
                            pending = ByteArray(64 * 1024)
                            pendingSize = 0
                            // R05 — the worker answers through the originating
                            // socket; the registry write closes the connection
                            // (HTTP/1.1 Connection: close semantics).
                            val respond: suspend (ByteArray) -> Unit = { out ->
                                // A head that names no length (an event stream, a changes feed) turns this connection into a stream: it stays open
                                // across writes (VmWire /api/vm/events, BlackboardWire /blackboard/facts, CouchWire _changes?feed=) until its route ends
                                // it with an empty write or the peer goes away; a write that fails then throws, so the route learns its client left.
                                if (out.isEmpty()) connections.unregister(connId)
                                else {
                                    if (httpOpensStream(out)) connections.markStreaming(connId)
                                    if (!connections.write(connId, out)) throw ConnectionClosed(connId)
                                }
                            }
                            // runBlocking is OK from a JDK CompletionHandler because
                            // those callbacks are pure Java threads, not coroutines.
                            connections.markBusy(connId)
                            val ok = runBlocking { element.accept(proto, bytes, respond, peer) }
                            if (!ok) {
                                connections.unregister(connId)
                                runCatching { ch.close() }
                                done.complete(Unit)
                                return
                            }
                            // Continue reading
                            buf.clear()
                            readLoop()
                        }

                        override fun failed(t: Throwable, attached: Any?) {
                            connections.unregister(connId)
                            runCatching { ch.close() }
                            // The registry closes the socket after the worker's
                            // reply (Connection: close); the pending read then
                            // fails with AsynchronousCloseException. A peer reset
                            // (a browser dropping an SSE stream or aborting a fetch)
                            // ends the exchange the same way. Neither is an error.
                            if (t is java.io.IOException) {
                                if (t !is java.nio.channels.ClosedChannelException) System.err.println("[BIND] conn=$connId peer reset: ${t.message}")
                                done.complete(Unit)
                            } else done.completeExceptionally(t)
                        }
                    }
                )
            }
        
            // Start the read loop
            try {
                buf.clear()
                readLoop()
                done.await()
            } finally {
                connections.unregister(connId)
            }
        }

    /** Only the dedicated Documents route uses the bounded body contract, and only an upload (a POST) is read as one: a preflight is not (S58). */
    private fun isDocumentRequest(bytes: ByteArray, size: Int): Boolean {
        var start = 0
        while (start < size && bytes[start] != ' '.code.toByte()) start++
        if (start == size) return false
        if (start != 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'O'.code.toByte() || bytes[2] != 'S'.code.toByte() || bytes[3] != 'T'.code.toByte()) return false
        start++
        var end = start
        while (end < size && bytes[end] != ' '.code.toByte() && bytes[end] != '?'.code.toByte() &&
            bytes[end] != '\r'.code.toByte() && bytes[end] != '\n'.code.toByte()) end++
        if (end == size) return false
        val path = String(bytes, start, end - start, Charsets.ISO_8859_1).trim('/')
        val segments = path.split('/')
        return segments.size >= 3 && segments[0] == "_project" && segments[2] == "putDocumentBatch"
    }

    private class FrameFailure(val status: Int) : Exception()

    internal suspend fun readDocument(ch: AsynchronousSocketChannel, initial: ByteArray,
                                      idleMs: Long = DocumentBatch.READ_IDLE_MS): ByteArray {
        if (initial.size > DocumentBatch.HEAD_BYTES) throw FrameFailure(431)
        val head = ByteArray(DocumentBatch.HEAD_BYTES)
        initial.copyInto(head)
        var size = initial.size
        var boundary = indexOfHeaderBoundary(head, size)
        while (boundary < 0) {
            if (size == head.size) throw FrameFailure(431)
            val read = ch.readAwait(ByteBuffer.wrap(head, size, minOf(8192, head.size - size)), idleMs)
            if (read <= 0) throw java.io.EOFException()
            size += read
            boundary = indexOfHeaderBoundary(head, size)
        }
        val lines = String(head, 0, boundary, Charsets.ISO_8859_1).split("\r\n")
        var length: Long? = null
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0 || line.substring(0, colon).any { it <= ' ' || it >= '\u007f' }) throw FrameFailure(400)
            val name = line.substring(0, colon)
            val value = line.substring(colon + 1).trim()
            if (name.equals("Transfer-Encoding", ignoreCase = true)) throw FrameFailure(400)
            if (name.equals("Content-Length", ignoreCase = true)) {
                if (length != null || value.isEmpty() || value.any { it !in '0'..'9' }) throw FrameFailure(400)
                length = value.toLongOrNull() ?: throw FrameFailure(400)
            }
        }
        val contentLength = length ?: throw FrameFailure(400)
        if (contentLength > DocumentBatch.BODY_BYTES) throw FrameFailure(413)
        val headSize = boundary + 4
        val frameSize = headSize + contentLength.toInt()
        if (size > frameSize) throw FrameFailure(400)
        val frame = ByteArray(frameSize)
        head.copyInto(frame, endIndex = size)
        while (size < frame.size) {
            val read = ch.readAwait(ByteBuffer.wrap(frame, size, frame.size - size), idleMs)
            if (read <= 0) throw java.io.EOFException()
            size += read
        }
        return frame
    }

    private suspend fun AsynchronousSocketChannel.readAwait(buffer: ByteBuffer, idleMs: Long): Int =
        withTimeout(idleMs) { suspendCancellableCoroutine { continuation ->
            read(buffer, null, object : CompletionHandler<Int, Any?> {
                override fun completed(result: Int, attachment: Any?) {
                    if (continuation.isActive) continuation.resume(result)
                }
                override fun failed(failure: Throwable, attachment: Any?) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            })
            continuation.invokeOnCancellation { runCatching { close() } }
        } }

    private suspend fun documentOne(
        ch: AsynchronousSocketChannel,
        element: LitebikeListenerElement,
        connections: ConnectionRegistry,
        connId: Long,
        documents: Semaphore,
        initial: ByteArray,
        done: CompletableDeferred<Unit>,
        peer: String?,
    ) {
        // A request this lane will not read to its end is refused through `refuse`: its client may still be sending, and a socket closed with input
        // unread is reset, which can discard the refusal before the client has read it.
        suspend fun reject(status: Int) {
            val reason = when (status) { 400 -> "Bad Request"; 413 -> "Payload Too Large"; 431 -> "Request Header Fields Too Large"; else -> "Service Unavailable" }
            val body = "{\"error\":\"$reason\"}"
            connections.refuse(connId, "HTTP/1.1 $status $reason\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".encodeToByteArray())
        }
        if (!documents.tryAcquire()) { try { reject(503) } finally { done.complete(Unit) }; return }
        // Both the sending coroutine and the receiver may retain the same frame.
        // The permit outlives each independently and returns only after both end.
        val permit = DocumentPermit(documents, kotlinx.coroutines.currentCoroutineContext()[Job]!!, done)
        val completion = permit.completion
        val payload = try { withTimeout(DocumentBatch.READ_LIFETIME_MS) { readDocument(ch, initial) } }
        catch (failure: FrameFailure) { permit.release(); try { reject(failure.status) } finally { done.complete(Unit) }; return }
        catch (failure: Throwable) { completion.complete(Unit); throw failure }
        val respond: suspend (ByteArray) -> Unit = { bytes -> connections.write(connId, bytes) }
        // Admission transfers completion to the channel; it may outlive this socket.
        withContext(NonCancellable) {
            try { element.accept(Protocol.Http, payload, respond, completion, peer) } catch (_: Throwable) { }
        }
    }

/** Companion helper for users who want a fire-and-forget lifecycle. */
suspend fun LitebikeListenerElement.serveOnPort(
    port: Int,
    connections: ConnectionRegistry = ConnectionRegistry(),
) {
    JvmLitebikeBindAdapter.bindAndServe(this, port = port, connections = connections)
}
}
