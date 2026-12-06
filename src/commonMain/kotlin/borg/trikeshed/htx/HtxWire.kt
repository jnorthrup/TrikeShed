package borg.trikeshed.htx

import borg.trikeshed.lib.ByteSeries
import borg.trikeshed.lib.forEach
import borg.trikeshed.lib.toArray
import borg.trikeshed.reactor.TlsApplicationProtocol
import borg.trikeshed.reactor.TlsCodecBackend
import borg.trikeshed.reactor.TlsConfig
import borg.trikeshed.reactor.TlsConnectionState
import borg.trikeshed.reactor.TlsElement
import borg.trikeshed.reactor.TlsEndpoint
import borg.trikeshed.reactor.TlsFlowStage
import borg.trikeshed.reactor.TlsFrames
import borg.trikeshed.reactor.openTlsElement
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.channels.SocketProtocol
import borg.trikeshed.userspace.nio.channels.SocketType
import borg.trikeshed.userspace.nio.channels.sockaddrFamily
import borg.trikeshed.userspace.nio.channels.sockaddrIpv4
import borg.trikeshed.userspace.nio.channels.sockaddrIpv6
import borg.trikeshed.userspace.nio.channels.spi.ChannelOperations
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

/** The bytes one byte stream carries both ways: an [HtxWire] on the reactor, or a pipe in a test. */
interface HtxDuplex {
    /** The protocol ALPN agreed on this stream; null for cleartext or when the peer named none. */
    val applicationProtocol: TlsApplicationProtocol?

    /** Writes all of [bytes], waiting at most [timeoutMs] for the peer to take them. */
    suspend fun write(bytes: ByteArray, timeoutMs: Long)

    /** The next bytes the peer sent, waiting at most [timeoutMs] for them; null once the peer has closed its side. */
    suspend fun read(timeoutMs: Long): ByteArray?

    suspend fun close()
}

/**
 * One TCP connection on the uring channel SPI, with TLS over it when [tls] is set: what the HTX reactor reads
 * and writes, now able to outlive one exchange. Reads and writes may run at once (HTTP/2 needs both), so every
 * SQE carries its own user data and a completion is filed by it, whichever caller happens to reap the ring; a
 * caller waits for its own completion only. TLS records are sealed and opened under one codec lock, as the
 * codec's flow state is one value.
 */
class HtxWire internal constructor(
    val host: String,
    val port: Int,
    val fd: Int,
    val handle: ChannelOperations.ChannelHandle,
    val tlsElement: TlsElement?,
    val tls: TlsEndpoint?,
) : HtxDuplex {
    /** Guards the ring's SQ and the filed completions, never across a wait. */
    val ring = Mutex()
    /** Guards the TLS codec's flow state. */
    val codec = Mutex()
    val settled = HashMap<Long, Int>()
    var nextToken = 1L
    /** Completes at the first [close]; no SQE is admitted after it. */
    val open: kotlinx.coroutines.CompletableJob = Job()
    /** Plaintext put back by [unread]. */
    var held: ByteArray? = null

    override val applicationProtocol: TlsApplicationProtocol?
        get() = tls?.session?.applicationProtocol

    val secure: Boolean get() = tls != null

    /** Prepares one SQE with a fresh token, submits it and waits for its CQE; -11 is EAGAIN, as the kernel gives it. */
    suspend fun settle(timeoutMs: Long, prep: (Long) -> Int): Int {
        val token = ring.withLock {
            check(open.isActive) { "HTX wire to $host:$port is closed" }
            val token = nextToken++
            check(prep(token) >= 0) { "HTX SQE for $host:$port was rejected" }
            check(handle.submit() == 1) { "HTX SQE for $host:$port was not submitted" }
            token
        }
        return withTimeout(timeoutMs) {
            var idle = 0
            while (true) {
                ring.withLock {
                    settled.remove(token)?.let { return@withTimeout it }
                    for (cqe in handle.wait(minComplete = 0)) settled[cqe.userData] = cqe.res
                    settled.remove(token)?.let { return@withTimeout it }
                }
                when {
                    idle < 3 -> yield()
                    idle < 20 -> delay(1)
                    else -> delay(5)
                }
                idle++
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
    }

    /** Ciphertext or cleartext as the socket gives it; null at end of stream. */
    suspend fun readSocket(timeoutMs: Long, capacity: Int = 256 * 1024): ByteArray? = withTimeout(timeoutMs) {
        val buffer = ByteBuffer(capacity)
        var idle = 0
        while (true) {
            val result = settle(timeoutMs) { token -> handle.readv(fd, buffer, token) }
            when {
                result == 0 -> return@withTimeout null
                result > 0 -> return@withTimeout buffer.array().copyOf(result)
                result == -11 -> {
                    when {
                        idle < 3 -> yield()
                        idle < 20 -> delay(1)
                        else -> delay(10)
                    }
                    idle++
                }
                else -> error("HTX read from $host:$port failed: $result")
            }
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    suspend fun writeSocket(bytes: ByteArray, timeoutMs: Long) {
        if (bytes.isEmpty()) return
        val buffer = ByteBuffer(bytes)
        withTimeout(timeoutMs) {
            while (buffer.hasRemaining()) {
                val result = settle(timeoutMs) { token -> handle.writev(fd, buffer, token) }
                check(result > 0 || result == -11) { "HTX write to $host:$port failed: $result" }
                if (result == -11) delay(1)
            }
        }
    }

    suspend fun flush(frames: TlsFrames, timeoutMs: Long) {
        val out = ArrayList<ByteArray>()
        frames.forEach { frame ->
            if (frame.stage == TlsFlowStage.UPSTREAM_CIPHERTEXT || frame.stage == TlsFlowStage.CLOSE_NOTIFY) {
                frame.payload.toArray().takeIf { it.isNotEmpty() }?.let(out::add)
            }
        }
        for (bytes in out) writeSocket(bytes, timeoutMs)
    }

    internal suspend fun handshake(timeoutMs: Long) {
        val endpoint = tls ?: return
        flush(codec.withLock { endpoint.handshake() }, timeoutMs)
        while (!endpoint.isHandshakeComplete) {
            val chunk = requireNotNull(readSocket(timeoutMs)) {
                "TLS handshake with $host:$port failed: the peer closed the connection"
            }
            flush(codec.withLock { endpoint.downstream(ByteSeries(chunk)) }, timeoutMs)
        }
    }

    override suspend fun write(bytes: ByteArray, timeoutMs: Long) {
        val endpoint = tls ?: return writeSocket(bytes, timeoutMs)
        flush(codec.withLock { endpoint.upstream(ByteSeries(bytes)) }, timeoutMs)
    }

    override suspend fun read(timeoutMs: Long): ByteArray? {
        held?.let { held = null; return it }
        val endpoint = tls ?: return readSocket(timeoutMs)
        while (true) {
            if (endpoint.flowState.lifecycle == TlsConnectionState.CLOSED) return null
            val chunk = readSocket(timeoutMs) ?: return null
            val frames = codec.withLock { endpoint.downstream(ByteSeries(chunk)) }
            flush(frames, timeoutMs)
            val plain = ArrayList<ByteArray>()
            frames.forEach { if (it.stage == TlsFlowStage.DOWNSTREAM_PLAINTEXT) plain += it.payload.toArray() }
            if (plain.isNotEmpty()) return if (plain.size == 1) plain[0] else plain.reduce(ByteArray::plus)
        }
    }

    /** Puts [bytes] back in front of the next [read], for a reader that took more than its message. */
    fun unread(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        held = held?.let { bytes + it } ?: bytes
    }

    /** Sends close_notify when TLS is up, then CLOSE on the ring; idempotent. */
    override suspend fun close() = withContext(NonCancellable) {
        if (!open.isActive) return@withContext
        val endpoint = tls
        if (endpoint != null) {
            runCatching { flush(codec.withLock { endpoint.close() }, CLOSE_MS) }
            runCatching { tlsElement?.drain() }
        }
        if (!open.complete()) return@withContext
        val token = ring.withLock { nextToken++ }
        try {
            if (handle.prepClose(fd, token) >= 0 && handle.submit() == 1) {
                withTimeout(CLOSE_MS) {
                    // Other callers' completions reaped here are filed for them, as settle does.
                    while (ring.withLock {
                        for (cqe in handle.wait(minComplete = 0)) settled[cqe.userData] = cqe.res
                        settled.remove(token) == null
                    }) delay(1)
                }
            }
        } catch (_: Throwable) {
        } finally {
            handle.close()
        }
    }

    companion object {
        const val CLOSE_MS = 5_000L
    }
}

/** Encoded sockaddr for a CONNECT SQE, IPv4 when [host] resolves to one, else IPv6; null when DNS fails. */
internal fun htxConnectAddress(ops: ChannelOperations, host: String, port: Int): ByteBuffer? =
    ops.resolve(host.removeSurrounding("[", "]"))?.let { octets ->
        ByteBuffer(if (octets.size == 16) sockaddrIpv6(octets, port) else sockaddrIpv4(octets, port))
    }

/**
 * A connected [HtxWire] to [host]:[port]: SOCKET and CONNECT SQEs on a ring of its own, then the TLS handshake
 * when [secure], offering [tlsConfig]'s ALPN protocols. The TLS element is a child of [parentJob].
 */
suspend fun openHtxWire(
    ops: ChannelOperations,
    host: String,
    port: Int,
    secure: Boolean,
    timeoutMs: Long,
    tlsBackend: TlsCodecBackend? = null,
    tlsConfig: TlsConfig = TlsConfig(),
    parentJob: Job? = null,
): HtxWire {
    val address = requireNotNull(htxConnectAddress(ops, host, port)) { "HTX could not resolve $host for CONNECT" }
    val handle = ops.openChannel()
    var fd = -1
    try {
        check(handle.prepSocket(sockaddrFamily(address.array()), SocketType.withFlags(SocketType.SOCK_STREAM, SocketType.SOCK_NONBLOCK,
            SocketType.SOCK_CLOEXEC), SocketProtocol.IPPROTO_TCP.posix) >= 0)
        check(handle.submit() == 1) { "HTX SOCKET SQE was not submitted" }
        fd = handle.wait(1).single().res
        check(fd >= 0) { "HTX socket failed: $fd" }
        check(handle.prepConnect(fd, address) >= 0)
        check(handle.submit() == 1) { "HTX CONNECT SQE was not submitted" }
        val connect = handle.wait(1).single().res
        check(connect == 0) { "HTX connect to $host:$port failed: $connect" }
    } catch (failure: Throwable) {
        runCatching {
            if (fd >= 0 && handle.prepClose(fd) >= 0 && handle.submit() == 1) handle.wait(1)
        }
        handle.close()
        throw failure
    }
    if (!secure) return HtxWire(host, port, fd, handle, null, null)
    val backend = requireNotNull(tlsBackend) { "HTX HTTPS exchange requires TlsCodecBackend in NioSupervisor." }
    val element = openTlsElement(config = tlsConfig, backend = backend, parentJob = parentJob)
    // An IPv6 literal names the TLS peer by its address, without the URL's brackets.
    val wire = HtxWire(host, port, fd, handle, element, element.clientEndpoint(host.removeSurrounding("[", "]"), port))
    try {
        wire.handshake(timeoutMs)
    } catch (failure: Throwable) {
        wire.close()
        throw failure
    }
    return wire
}
