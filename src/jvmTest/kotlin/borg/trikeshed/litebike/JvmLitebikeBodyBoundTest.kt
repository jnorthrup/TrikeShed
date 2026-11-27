package borg.trikeshed.litebike

import borg.trikeshed.litebike.taxonomy.Protocol
import borg.trikeshed.userspace.nio.spi.NioSupervisor
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.*

/**
 * The general path holds a request whole in memory (the documents route has its own bound). A body past the bound is
 * refused with 413 as soon as the head says so, or as soon as the bytes pass it; before, a client could stream a body
 * until the heap ran out and the daemon answered an OutOfMemoryError on an NIO thread and nothing to the client.
 */
class JvmLitebikeBodyBoundTest {
    private val bound = 1 shl 20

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
        val binding = scope.launch { JvmLitebikeBindAdapter.bindAndServe(listener, port, host = "127.0.0.1", maxBodyBytes = bound) }
        try { block(port, slot) } finally {
            binding.cancelAndJoin()
            listener.close()
            owner.cancelAndJoin()
        }
    }

    private suspend fun Socket.readAll(): String = withContext(Dispatchers.IO) { soTimeout = 5_000; getInputStream().readAllBytes().decodeToString() }

    @Test fun aBodyDeclaredPastTheBoundIsRefusedBeforeItIsSent(): Unit = serving { port, _ ->
        val socket = connect(port)
        socket.getOutputStream().apply { write("POST /x HTTP/1.1\r\nHost: x\r\nContent-Length: ${bound + 1}\r\n\r\n".encodeToByteArray()); flush() }
        val reply = socket.readAll()
        assertTrue(reply.startsWith("HTTP/1.1 413 Payload Too Large"), reply.take(80))
        socket.close()
    }

    @Test fun aClientThatAsksToBeToldToGoOnIsRefusedInstead(): Unit = serving { port, _ ->
        val socket = connect(port)
        socket.getOutputStream().apply { write("POST /x HTTP/1.1\r\nHost: x\r\nContent-Length: ${bound + 1}\r\nExpect: 100-continue\r\n\r\n".encodeToByteArray()); flush() }
        val reply = socket.readAll()
        assertTrue(reply.startsWith("HTTP/1.1 413"), "refused, not told to send: ${reply.take(80)}")
        socket.close()
    }

    @Test fun aChunkedBodyPastTheBoundIsRefusedWhileItIsSent(): Unit = serving { port, _ ->
        val socket = connect(port)
        val out = socket.getOutputStream()
        out.write("POST /x HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n".encodeToByteArray())
        val chunk = "10000\r\n".encodeToByteArray() + ByteArray(0x10000) + "\r\n".encodeToByteArray()
        // 40 chunks of 64 KiB, 2.5 MiB against a bound of 1 MiB; the answer does not wait for the last one.
        val sender = CoroutineScope(Dispatchers.IO).launch { runCatching { repeat(40) { out.write(chunk); out.flush() } } }
        val reply = socket.readAll()
        assertTrue(reply.startsWith("HTTP/1.1 413"), reply.take(80))
        sender.cancelAndJoin()
        socket.close()
    }

    @Test fun aBodyWithinTheBoundReachesItsRoute(): Unit = serving { port, slot ->
        val socket = connect(port)
        val body = ByteArray(bound / 2) { 'a'.code.toByte() }
        socket.getOutputStream().apply { write("POST /x HTTP/1.1\r\nHost: x\r\nContent-Length: ${body.size}\r\n\r\n".encodeToByteArray()); write(body); flush() }
        val message = withTimeout(5_000) { slot.consume() }
        assertTrue(message.payload.size > body.size)
        message.respond!!.invoke("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".encodeToByteArray())
        assertTrue(socket.readAll().startsWith("HTTP/1.1 200 OK"))
        socket.close()
    }
}
