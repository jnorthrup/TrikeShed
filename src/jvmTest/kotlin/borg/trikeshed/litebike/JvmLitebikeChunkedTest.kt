package borg.trikeshed.litebike

import borg.trikeshed.litebike.taxonomy.Protocol
import borg.trikeshed.userspace.nio.spi.NioSupervisor
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.*

/** What a route is handed when the client streamed its body in chunks: the same request with the body whole, or a 400 on the socket. */
class JvmLitebikeChunkedTest {
    private fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private suspend fun connect(port: Int): Socket = withTimeout(10_000) {
        var socket: Socket? = null
        while (socket == null) {
            socket = runCatching { Socket("127.0.0.1", port) }.getOrNull()
            if (socket == null) delay(10)
        }
        socket.tcpNoDelay = true
        socket
    }

    private fun serving(block: suspend (port: Int, slot: LitebikeListenerElement.ChannelWorkgroupSlot) -> Unit) = runBlocking {
        val port = freePort()
        val owner = SupervisorJob(coroutineContext[Job])
        val scope = CoroutineScope(owner + Dispatchers.IO + NioSupervisor(maxConcurrentIo = 1))
        val listener = LitebikeListenerElement(parentJob = owner).also { it.open() }
        val slot = listener.register(Protocol.Http)
        val binding = scope.launch { JvmLitebikeBindAdapter.bindAndServe(listener, port, host = "127.0.0.1") }
        try { block(port, slot) } finally {
            binding.cancelAndJoin()
            listener.close()
            owner.cancelAndJoin()
        }
    }

    private val head = "POST /api/mcp HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n"

    @Test fun aBodyStreamedInChunksReachesTheRouteWhole(): Unit = serving { port, slot ->
        val socket = connect(port)
        val out = socket.getOutputStream()
        for (piece in listOf(head + "5\r\nhel", "lo\r\n6\r\n wor", "ld\r\n0\r\n", "\r\n")) { out.write(piece.encodeToByteArray()); out.flush(); delay(40) }
        val message = withTimeout(5_000) { slot.consume() }
        assertEquals("POST /api/mcp HTTP/1.1\r\nHost: x\r\nContent-Length: 11\r\n\r\nhello world", message.payload.decodeToString())
        socket.close()
    }

    @Test fun aBodyThatIsNotChunkedIsHandedOverUntouched(): Unit = serving { port, slot ->
        val socket = connect(port)
        val request = "POST /api/mcp HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\n\r\nok"
        socket.getOutputStream().apply { write(request.encodeToByteArray()); flush() }
        assertEquals(request, withTimeout(5_000) { slot.consume() }.payload.decodeToString())
        socket.close()
    }

    @Test fun chunkingThatDoesNotParseIsRefusedWith400(): Unit = serving { port, _ ->
        val socket = connect(port)
        socket.getOutputStream().apply { write((head + "zz\r\nhello\r\n0\r\n\r\n").encodeToByteArray()); flush() }
        val reply = withContext(Dispatchers.IO) { socket.soTimeout = 5_000; socket.getInputStream().readAllBytes().decodeToString() }
        assertTrue(reply.startsWith("HTTP/1.1 400 Bad Request"), reply.take(80))
        socket.close()
    }
}
