package borg.trikeshed.litebike

import borg.trikeshed.litebike.taxonomy.Protocol
import borg.trikeshed.userspace.nio.spi.NioSupervisor
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.*

/**
 * A reply is written to a client that may stop reading. The write waited for the kernel with no bound, so a client that asked for a reply larger than
 * the socket buffers and read none of it held its connection, one I/O permit and the route's coroutine for as long as it liked (8 MB asked and not read:
 * 5 of 5 connections still held at 45 s). The bound is on a write that takes no byte; a client that reads, however slowly, is left alone.
 *
 * "However slowly" has a floor, and it is the kernel's. A full socket is not writable again until the reader has consumed another 256 to 640 KiB
 * (measured on macOS with a raw non-blocking socket and kqueue, no JVM: ledger row S74), so the wait between two accepted writes of a reader at
 * 437 KB/s ran from 0.6 s to 2.1 s, and a reader at 64 KiB/s waited 5 s. A bound under those closes a client that reads steadily: 1,500 ms did, in
 * 6 of 94 runs of the reader test. That test therefore uses [SLOW_READER_BOUND_MS]; the stalled reader's test keeps 1,500 ms.
 */
class JvmLitebikeWriteStallTest {
    private fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun serving(writeIdleMs: Long = 1_500, block: suspend (port: Int, slot: LitebikeListenerElement.ChannelWorkgroupSlot, registry: ConnectionRegistry) -> Unit) = runBlocking {
        val port = freePort()
        val registry = ConnectionRegistry(writeIdleMs = writeIdleMs)
        val owner = SupervisorJob(coroutineContext[Job])
        val scope = CoroutineScope(owner + Dispatchers.IO + NioSupervisor(maxConcurrentIo = 1))
        val listener = LitebikeListenerElement(parentJob = owner).also { it.open() }
        val slot = listener.register(Protocol.Http)
        val binding = scope.launch { JvmLitebikeBindAdapter.bindAndServe(listener, port, host = "127.0.0.1", connections = registry) }
        try { block(port, slot, registry) } finally {
            binding.cancelAndJoin()
            listener.close()
            owner.cancelAndJoin()
        }
    }

    private suspend fun connect(port: Int): Socket = withContext(Dispatchers.IO) {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (true) {
            val socket = Socket()
            try { socket.connect(InetSocketAddress("127.0.0.1", port), 2_000); return@withContext socket } catch (_: java.io.IOException) { socket.close() }
            check(System.nanoTime() < deadline) { "listener did not bind" }
            delay(20)
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    private fun reply(bytes: Int) = ("HTTP/1.1 200 OK\r\nContent-Length: $bytes\r\nConnection: close\r\n\r\n").encodeToByteArray() + ByteArray(bytes) { 'x'.code.toByte() }

    @Test fun aClientThatStopsReadingLosesItsConnection(): Unit = serving { port, slot, registry -> coroutineScope {
        val socket = connect(port)
        socket.getOutputStream().apply { write("GET /big HTTP/1.1\r\nHost: x\r\n\r\n".encodeToByteArray()); flush() }
        val message = withTimeout(5_000) { slot.consume() }
        val written = async { runCatching { message.respond!!.invoke(reply(8 shl 20)) } }
        withTimeout(10_000) { while (registry.activeCount() > 0) delay(50) }
        assertTrue(written.await().isFailure, "the write that nobody read ended with a failure the route can see")
        socket.close()
        }
    }

    @Test fun aSlowClientThatKeepsReadingKeepsItsConnection(): Unit = serving(writeIdleMs = SLOW_READER_BOUND_MS) { port, slot, registry -> coroutineScope {
        val socket = connect(port)
        socket.getOutputStream().apply { write("GET /big HTTP/1.1\r\nHost: x\r\n\r\n".encodeToByteArray()); flush() }
        val message = withTimeout(5_000) { slot.consume() }
        val size = 8 shl 20
        val written = async { runCatching { message.respond!!.invoke(reply(size)) } }
        // 128 KiB every 150 ms (the sleep takes about twice that on a loaded Mac): the whole reply takes about 19 s, three times the bound, and no gap in it does
        val got = withContext(Dispatchers.IO) {
            var total = 0L
            val buf = ByteArray(128 * 1024)
            socket.soTimeout = 5_000
            while (true) { val n = socket.getInputStream().read(buf); if (n < 0) break; total += n; Thread.sleep(150) }
            total
        }
        assertTrue(written.await().isSuccess)
        assertEquals(reply(size).size.toLong(), got)
        socket.close()
        }
    }

    private companion object {
        /** Over the longest wait the kernel gave a reader at 437 KB/s (2.1 s, S74) with room for a slower machine, and under the reply's duration. */
        const val SLOW_READER_BOUND_MS = 6_000L
    }
}
