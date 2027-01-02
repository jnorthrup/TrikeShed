package borg.trikeshed.reactor

import borg.trikeshed.context.Drain
import borg.trikeshed.lib.*
import borg.trikeshed.torrent.PeerAddress
import borg.trikeshed.torrent.PeerStream
import borg.trikeshed.torrent.TorrentTcpListener
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext

/** What a [TlsServerElement] does with a connection whose handshake is done; the connection is closed when it returns. */
fun interface TlsConnectionHandler {
    suspend fun serve(connection: TlsConnection)
}

/**
 * TLS server element: every accepted wire is a child of [supervisor] that shakes hands under a [session] of its own and is then
 * [handler]'s; what the handler throws ends its connection. [drain] closes the listeners, ends what the connections read, and
 * joins every child: what a handler is writing it finishes.
 *
 * A wire costs a descriptor and a coroutine from the moment it is accepted, and nothing it sends has been checked until its
 * handshake is done. So two bounds hold before that, as in `SshServerElement`: a wire that is not done in
 * [handshakeGraceMillis] is closed, and at most [maxHandshakes] are under way at once; the next wire is closed unread.
 */
class TlsServerElement(
    val session: () -> TlsRecordSession,
    val handler: TlsConnectionHandler,
    context: CoroutineContext,
    val handshakeGraceMillis: Long = HANDSHAKE_GRACE_MILLIS,
    val maxHandshakes: Int = MAX_HANDSHAKES,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<TlsServerElement> {
        const val HANDSHAKE_GRACE_MILLIS = 10_000L
        const val MAX_HANDSHAKES = 64

        /**
         * A TLS 1.3 server for [names] under an identity that the [KeyAuthority] of [context] issues, and issues again before it
         * ends. Only [handler] knows what it speaks, so a client is told an application protocol when [config] names one.
         */
        fun of(
            names: Series<String>, handler: TlsConnectionHandler, context: CoroutineContext,
            config: TlsConfig = TlsConfig(alpnProtocols = emptySeriesOf()),
        ): TlsServerElement {
            val authority = requireNotNull(context[KeyAuthority]) { "a TLS server needs a KeyAuthority in its context" }
            val identity = authority.identity(names)
            return TlsServerElement({ Tls13RecordSession(Tls13CodecBackend().server(config, identity())) }, handler, context)
        }
    }

    override val key: CoroutineContext.Key<TlsServerElement> get() = Key

    val supervisor: CompletableJob = SupervisorJob(context[Job])
    val scope = CoroutineScope(context.minusKey(Job) + supervisor)
    val stop = CompletableDeferred<Unit>()
    val handshakes = Semaphore(maxHandshakes)

    fun serve(wire: PeerStream): Job = scope.launch { converse(wire) }

    /** One [wire]: the handshake, then [handler]. A handshake that fails ends it, and the peer has its alert. */
    suspend fun converse(wire: PeerStream): Unit = coroutineScope {
        val connection = TlsConnection(wire, session(), this, stop)
        try {
            if (!handshakes.tryAcquire()) return@coroutineScope
            try {
                withTimeout(handshakeGraceMillis) { connection.handshake() }
            } finally {
                handshakes.release()
            }
            handler.serve(connection)
        } catch (_: TimeoutCancellationException) {
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Throwable) {
            // the connection's own end, not the server's
        } finally {
            withContext(NonCancellable) { connection.close() }
        }
    }

    /** Binds [address] (a concrete IPv4 address and port) and serves each accepted connection; the job ends after the last of them, once [drain] has stopped the listener. */
    suspend fun listen(address: PeerAddress): Job {
        val listener = TorrentTcpListener.bind(scope, address)
        return scope.launch { listener.serve(stop) { converse(it) } }
    }

    override suspend fun drain() {
        stop.complete(Unit)
        supervisor.complete()
        supervisor.join()
    }
}

/**
 * The plaintext of one TLS connection as a [PeerStream], for whatever speaks over one. A child of [scope] moves what [wire]
 * receives onto [arrivals] until the wire ends; [read] takes it from there. It gives nothing at the peer's close_notify, and when
 * [stop] completes; a transport that ends without a close_notify may have been cut, and that is a failure. One reader and one
 * writer may run at once: [codec] is held over the session and the order of its records on the wire, not while waiting for the
 * peer.
 */
class TlsConnection(val wire: PeerStream, val session: TlsRecordSession, scope: CoroutineScope, val stop: Deferred<Unit>) : PeerStream {
    val codec = Mutex()
    val arrivals = Channel<ByteArray>()
    var unread = ByteArray(0)
    val ciphertext = ArrayList<ByteArray>()
    val sink = object : TlsRecordSink {
        override fun plaintext(bytes: ByteArray, from: Int, to: Int) { unread += bytes.copyOfRange(from, to) }
        override fun ciphertext(bytes: ByteArray, from: Int, to: Int) { ciphertext += bytes.copyOfRange(from, to) }
    }

    val reader: Job = scope.launch {
        try {
            while (true) arrivals.send(wire.read(65536).also { check(it.isNotEmpty()) { "the transport ended without a TLS close_notify" } })
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Throwable) {
            arrivals.close(failure)
        }
    }

    override val address: PeerAddress? get() = wire.address

    /** [step] of the session, then what it has to send, sent. */
    suspend fun <T> drive(step: () -> T): T = codec.withLock {
        step().also {
            for (record in ciphertext) wire.write(record)
            ciphertext.clear()
        }
    }

    /** What the peer sends next, or null once [stop] has completed. */
    suspend fun arrival(): ByteArray? = select {
        stop.onAwait { null }
        arrivals.onReceive { it }
    }

    suspend fun handshake() {
        drive { session.begin(sink) }
        while (!session.established) {
            val bytes = checkNotNull(arrival()) { "the server stopped during the TLS handshake" }
            if (!drive { session.receive(bytes, 0, bytes.size, sink) }) throw session.failure ?: IllegalStateException("the peer left during the TLS handshake")
        }
    }

    override suspend fun read(maxBytes: Int): ByteArray {
        require(maxBytes > 0)
        while (true) {
            val ready = codec.withLock {
                val taken = unread.copyOf(minOf(maxBytes, unread.size))
                unread = unread.copyOfRange(taken.size, unread.size)
                if (taken.isEmpty()) session.failure?.let { throw it }
                taken.takeIf { it.isNotEmpty() || session.closed }
            }
            if (ready != null) return ready
            val bytes = arrival() ?: return ByteArray(0)
            drive { session.receive(bytes, 0, bytes.size, sink) }
        }
    }

    override suspend fun write(bytes: ByteArray) {
        var at = 0
        while (at < bytes.size) {
            val end = minOf(bytes.size, at + minOf(65536, session.pendingLimit))
            val outcome = drive { session.send(bytes, at, end, sink) }
            check(outcome == TlsSendOutcome.ACCEPTED) { "TLS write: $outcome" }
            at = end
        }
    }

    /** close_notify, as far as the peer still takes it, then the wire closed, which ends [reader]. */
    override suspend fun close() {
        try {
            withTimeoutOrNull(1000) { runCatching { drive { session.close(sink) } } }
        } finally {
            arrivals.cancel()
            wire.close()
            reader.cancelAndJoin()
        }
    }
}
