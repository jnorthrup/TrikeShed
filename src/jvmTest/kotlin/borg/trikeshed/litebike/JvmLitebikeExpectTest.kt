package borg.trikeshed.litebike

import borg.trikeshed.litebike.taxonomy.Protocol
import borg.trikeshed.userspace.nio.spi.NioSupervisor
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.*

/** A client that holds its body until the server says to go on (curl does for a body over 1 MiB) is told to, and one that did not ask is not. */
class JvmLitebikeExpectTest {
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

    private val ok = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".encodeToByteArray()

    private suspend fun Socket.readAll(): String = withContext(Dispatchers.IO) { soTimeout = 5_000; getInputStream().readAllBytes().decodeToString() }

    @Test fun aClientHoldingItsBodyIsToldToGoOnAndThenGetsItsAnswer(): Unit = serving { port, slot ->
        val socket = connect(port)
        socket.getOutputStream().apply { write("POST /x HTTP/1.1\r\nHost: x\r\nContent-Length: 5\r\nExpect: 100-continue\r\n\r\n".encodeToByteArray()); flush() }
        val interim = withContext(Dispatchers.IO) {
            socket.soTimeout = 5_000
            val bytes = ByteArray(25)
            var got = 0
            while (got < bytes.size) { val n = socket.getInputStream().read(bytes, got, bytes.size - got); if (n < 0) break; got += n }
            bytes.decodeToString(0, got)
        }
        assertEquals("HTTP/1.1 100 Continue\r\n\r\n", interim)
        socket.getOutputStream().apply { write("hello".encodeToByteArray()); flush() }
        val message = withTimeout(5_000) { slot.consume() }
        assertTrue(message.payload.decodeToString().endsWith("hello"))
        message.respond!!.invoke(ok)
        assertTrue(socket.readAll().startsWith("HTTP/1.1 200 OK"), "the answer follows the interim reply")
        socket.close()
    }

    @Test fun aRequestThatDidNotAskGetsNoInterimReply(): Unit = serving { port, slot ->
        val socket = connect(port)
        val out = socket.getOutputStream()
        out.write("POST /x HTTP/1.1\r\nHost: x\r\nContent-Length: 5\r\n\r\n".encodeToByteArray()); out.flush()
        delay(100)
        out.write("hello".encodeToByteArray()); out.flush()
        withTimeout(5_000) { slot.consume() }.respond!!.invoke(ok)
        assertTrue(socket.readAll().startsWith("HTTP/1.1 200 OK"))
        socket.close()
    }

    @Test fun aRequestThatAskedButSentItsBodyAtOnceGetsNoInterimReply(): Unit = serving { port, slot ->
        val socket = connect(port)
        socket.getOutputStream().apply { write("POST /x HTTP/1.1\r\nHost: x\r\nContent-Length: 5\r\nExpect: 100-continue\r\n\r\nhello".encodeToByteArray()); flush() }
        withTimeout(5_000) { slot.consume() }.respond!!.invoke(ok)
        assertTrue(socket.readAll().startsWith("HTTP/1.1 200 OK"))
        socket.close()
    }
}
