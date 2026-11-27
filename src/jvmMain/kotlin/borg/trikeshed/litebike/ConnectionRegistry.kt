@file:Suppress("UNCHECKED_CAST", "FunctionName")

package borg.trikeshed.litebike

import kotlinx.coroutines.CompletableDeferred
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousSocketChannel
import java.nio.channels.CompletionHandler
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * ConnectionRegistry — JVM-side per-connection state for the litebike
 * bind adapter. R05: the bind adapter hands each accepted
 * [AsynchronousSocketChannel] to [register]; the HTTP worker looks up
 * the originating channel by sequenceId and writes the response back via [write].
 *
 * Why a JVM-only registry? [LitebikeListenerElement.ChannelMessage]
 * lives in commonMain and adding a JVM-specific socket field there
 * would poison the KMP source set. The sequence id already exists in
 * the message; we map it to a socket in JVM space.
 *
 * Concurrency: backed by [ConcurrentHashMap]; safe under arbitrary
 * reader/writer concurrency. Writes are issued on the JVM NIO group
 * via [AsynchronousSocketChannel.write], so workers never block on I/O.
 */
class ConnectionRegistry {

    private val nextId = AtomicLong(0L)

    private data class Entry(
        val channel: AsynchronousSocketChannel,
        val onClose: () -> Unit,
        /** SequenceId of the in-flight request, if any. */
        @Volatile var pendingSequenceId: Long? = null,
        /** When a byte was last read, or the accept: [closeIdle] measures from here. */
        @Volatile var lastReadNanos: Long = System.nanoTime(),
        /** A complete request is with a worker, so no client byte is due: not idle, whatever the clock says. */
        @Volatile var busy: Boolean = false,
    )

    private val connections: ConcurrentHashMap<Long, Entry> = ConcurrentHashMap()

    /**
     * Register a freshly accepted channel. Returns a stable
     * connectionId that the caller can later use with [write] or
     * [unregister].
     */
    fun register(channel: AsynchronousSocketChannel, onClose: () -> Unit = {}): Long {
        val id = nextId.incrementAndGet()
        connections[id] = Entry(channel, onClose)
        return id
    }

    /**
     * Stamp a [sequenceId] onto an existing connection so the worker
     * can find the originating channel.
     */
    fun attachSequence(connectionId: Long, sequenceId: Long) {
        val entry = connections[connectionId] ?: return
        entry.pendingSequenceId = sequenceId
    }

    /**
     * Write [bytes] back through the channel registered as
     * [connectionId]. Returns true on success, false if the write
     * completes with a negative result (peer closed) or throws.
     *
     * Asynchronous — completes via the supplied [CompletionHandler]
     * or the channel group's default executor. Does not block the
     * calling worker.
     *
     * On completion the channel is closed and unregistered; this is
     * HTTP/1.1 per-connection semantics. If you want keep-alive,
     * replace the `unregister` call with a reset of `pendingSequenceId`.
     */
    /** Connections answering a `text/event-stream` response: writes keep them open until one fails. */
    private val streaming = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /** Mark [connectionId] as a server-sent-event stream: subsequent [write]s do not close it. */
    fun markStreaming(connectionId: Long) { if (connections.containsKey(connectionId)) streaming += connectionId }

    /** A byte arrived on [connectionId]: its idle clock restarts. */
    fun touch(connectionId: Long) { connections[connectionId]?.lastReadNanos = System.nanoTime() }

    /** A complete request on [connectionId] is with a worker: [closeIdle] leaves it alone until the reply closes it. */
    fun markBusy(connectionId: Long) { connections[connectionId]?.busy = true }

    /**
     * Close every connection that has read nothing for [idleNanos], has no request with a worker and is not a stream.
     * Those are the connections that sent nothing, or a head or body that never finished. Returns how many it closed.
     */
    fun closeIdle(idleNanos: Long, now: Long = System.nanoTime()): Int {
        var closed = 0
        for ((id, entry) in connections) {
            if (entry.busy || id in streaming || now - entry.lastReadNanos < idleNanos) continue
            unregister(id)
            closed++
        }
        return closed
    }

    suspend fun write(connectionId: Long, bytes: ByteArray): Boolean {
        val entry = connections[connectionId] ?: return false
        val channel = entry.channel
        val buf = ByteBuffer.wrap(bytes)
        val done = CompletableDeferred<Boolean>()
        try {
            // One async write is a PARTIAL write: it returns once the kernel socket buffer took
            // what it could (~300 KiB on loopback). Re-arm until the buffer is drained, otherwise a
            // 3 MB `_all_docs` or a jar attachment arrives truncated under a truthful Content-Length.
            channel.write(buf, null, object : CompletionHandler<Int, Any?> {
                override fun completed(written: Int, attached: Any?) {
                    if (written < 0) { done.complete(false); return }
                    if (buf.hasRemaining()) {
                        try { channel.write(buf, null, this) } catch (t: Throwable) { done.complete(false) }
                    } else {
                        done.complete(true)
                    }
                }
                override fun failed(t: Throwable, attached: Any?) {
                    done.complete(false)
                }
            })
        } catch (t: Throwable) {
            // Channel already closed or in invalid state.
            unregister(connectionId)
            return false
        }
        // Block briefly for the write to finish — the worker is on a
        // Default dispatcher so a short park here is fine, and we need
        // the boolean to decide whether to log failure. We don't want
        // to spin: the JDK NIO group completes writes in microseconds
        // for local sockets, and the daemon doesn't have latency SLOs.
        val ok = done.await()
        if (ok && connectionId in streaming) return true   // SSE: the stream ends when the peer goes away (write fails)
        streaming.remove(connectionId)
        unregister(connectionId)
        return ok
    }

    /**
     * Drop [connectionId] from the registry and close the underlying
     * channel. Idempotent.
     */
    fun unregister(connectionId: Long) {
        streaming.remove(connectionId)
        val entry = connections.remove(connectionId) ?: return
        try {
            runCatching { entry.channel.close() }
        } finally {
            entry.onClose()
        }
    }

    /**
     * Close every registered channel. Called from the JVM shutdown
     * hook so the daemon doesn't leak sockets on exit.
     */
    fun closeAll() {
        for (id in connections.keys.toList()) unregister(id)
    }

    /** Live connection count — useful for `/api/cap` and tests. */
    fun activeCount(): Int = connections.size
}
