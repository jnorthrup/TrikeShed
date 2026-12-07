package borg.trikeshed.ipns

import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.channels.*
import borg.trikeshed.userspace.nio.channels.spi.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*

/**
 * A libp2p TCP connection on the HTX reactor's [ChannelOperations]: the same ring shape [borg.trikeshed.htx.HtxReactorElement]
 * runs its exchanges on (SOCKET, CONNECT, READV, WRITEV, CLOSE SQEs on one non-blocking socket, -EAGAIN polled with the
 * same backoff), so an IPFS peer connection and an HTTP gateway exchange share one I/O model and one DNS resolver.
 *
 * Unlike an HTX exchange the connection is long-lived and full duplex: a yamux session reads frames while other
 * coroutines write. The ring takes one submission at a time under [ring]; the lock is never held across a backoff, so a
 * read waiting on a quiet peer does not hold up a write. Reads wait as long as the connection lives (the session's frame
 * reader idles between frames); writes are bounded by [timeoutMillis].
 */
class Libp2pReactorTcpStream(
    val handle: ChannelOperations.ChannelHandle,
    val fd: Int,
    val timeoutMillis: Long,
) : Libp2pStream {
    val ring = Mutex()
    /** Completes at [close]; no SQE is staged after it. */
    val admission: CompletableJob = Job()
    var token = 1L

    /** Stages one SQE, submits it and waits for its CQE, all under [ring], so completions can never be confused. */
    suspend fun settle(prep: (Long) -> Int): Int = ring.withLock {
        check(admission.isActive) { "libp2p TCP connection is closed" }
        val id = token++
        check(prep(id) >= 0) { "libp2p SQE was rejected" }
        check(handle.submit() == 1) { "libp2p SQE was not submitted" }
        var spins = 0
        while (true) {
            val match = handle.wait(minComplete = 0).firstOrNull { it.fd == fd }
            if (match != null) return@withLock match.res
            if (spins++ < 3) yield() else delay(1)
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    override suspend fun read(maxBytes: Int): ByteArray {
        require(maxBytes in 1..1_048_576)
        val buffer = ByteBuffer(minOf(maxBytes, CHUNK))
        var idle = 0
        while (true) {
            val result = settle { handle.readv(fd, buffer, it) }
            when {
                result == 0 -> return byteArrayOf()
                result == EAGAIN -> {
                    // The HTX reactor's backoff: the next bytes of a live stream land within microseconds.
                    when {
                        idle < 3 -> yield()
                        idle < 20 -> delay(1)
                        else -> delay(5)
                    }
                    idle++
                }
                result < 0 -> error("libp2p TCP read failed for fd=$fd: $result")
                else -> return buffer.array().copyOf(result)
            }
        }
    }

    override suspend fun write(bytes: ByteArray) = withTimeout(timeoutMillis) {
        require(bytes.size <= 1_048_576)
        val buffer = ByteBuffer(bytes)
        while (buffer.hasRemaining()) {
            val result = settle { handle.writev(fd, buffer, it) }
            check(result > 0 || result == EAGAIN) { "libp2p TCP write failed for fd=$fd: $result" }
            if (result == EAGAIN) delay(1)
        }
    }

    override suspend fun close() {
        ring.withLock {
            if (!admission.complete()) return
            try {
                if (handle.prepClose(fd) >= 0 && handle.submit() == 1) handle.wait(1)
            } finally {
                handle.close()
            }
        }
    }

    companion object {
        const val EAGAIN = -11
        const val CHUNK = 256 * 1024

        /** Connects to a numeric [address] (a resolved multiaddr), as [borg.trikeshed.htx.HtxReactorElement] opens its connections. */
        suspend fun connect(operations: ChannelOperations, address: Libp2pTcpAddress, timeoutMillis: Long): Libp2pReactorTcpStream {
            val octets = address.sockaddr.let { if (address.domain == 2) it.copyOfRange(4, 8) else it.copyOfRange(8, 24) }
            return connect(operations, octets, address.port, timeoutMillis)
        }

        /** Connects to [host] (an address literal or a DNS name the reactor's resolver answers) on [port]. */
        suspend fun connect(operations: ChannelOperations, host: String, port: Int, timeoutMillis: Long): Libp2pReactorTcpStream {
            val octets = requireNotNull(operations.resolve(host.removeSurrounding("[", "]"))) { "could not resolve $host" }
            return connect(operations, octets, port, timeoutMillis)
        }

        suspend fun connect(operations: ChannelOperations, octets: ByteArray, port: Int, timeoutMillis: Long): Libp2pReactorTcpStream {
            val address = ByteBuffer(if (octets.size == 16) sockaddrIpv6(octets, port) else sockaddrIpv4(octets, port))
            val handle = operations.openChannel()
            var fd = -1
            try {
                return withTimeout(timeoutMillis) {
                    check(handle.prepSocket(sockaddrFamily(address.array()), SocketType.withFlags(SocketType.SOCK_STREAM,
                        SocketType.SOCK_NONBLOCK, SocketType.SOCK_CLOEXEC), SocketProtocol.IPPROTO_TCP.posix) >= 0)
                    check(handle.submit() == 1) { "libp2p SOCKET SQE was not submitted" }
                    fd = handle.wait(1).single().res
                    check(fd >= 0) { "libp2p socket failed: $fd" }
                    check(handle.prepConnect(fd, address) >= 0)
                    check(handle.submit() == 1) { "libp2p CONNECT SQE was not submitted" }
                    val connected = handle.wait(1).single().res
                    check(connected == 0) { "libp2p connect failed: $connected" }
                    Libp2pReactorTcpStream(handle, fd, timeoutMillis)
                }
            } catch (failure: Throwable) {
                runCatching {
                    if (fd >= 0 && handle.prepClose(fd) >= 0 && handle.submit() == 1) handle.wait(1)
                    handle.close()
                }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
        }
    }
}
