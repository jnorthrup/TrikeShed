package borg.trikeshed.litebike

import borg.trikeshed.litebike.taxonomy.Protocol
import borg.trikeshed.userspace.nio.spi.NioSupervisor
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.test.*

/** A connection that has not yet sent a whole request is held only so long; one with a worker, or a head past its bound, is not held at all. */
class JvmLitebikeIdleTest {
    private val idleMs = 300L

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

    private fun serving(block: suspend (port: Int, slot: LitebikeListenerElement.ChannelWorkgroupSlot, nio: NioSupervisor) -> Unit) = runBlocking {
        val port = freePort()
        val owner = SupervisorJob(coroutineContext[Job])
        val nio = NioSupervisor(maxConcurrentIo = 1)
        val scope = CoroutineScope(owner + Dispatchers.IO + nio)
        val listener = LitebikeListenerElement(parentJob = owner).also { it.open() }
        val slot = listener.register(Protocol.Http)
        val binding = scope.launch { JvmLitebikeBindAdapter.bindAndServe(listener, port, host = "127.0.0.1", idleMs = idleMs) }
        try { block(port, slot, nio) } finally {
            binding.cancelAndJoin()
            listener.close()
            owner.cancelAndJoin()
        }
    }

    /** The server's close, seen from the client: `-1` once it has closed, a timeout while it holds the connection open. */
    private suspend fun Socket.readOrClosed(waitMs: Int): Int = withContext(Dispatchers.IO) {
        soTimeout = waitMs
        try { getInputStream().read() } catch (_: SocketTimeoutException) { Int.MIN_VALUE }
    }

    @Test fun aConnectionThatSendsNothingIsClosedAndReleasesItsPermit(): Unit = serving { port, _, nio ->
        val socket = connect(port)
        assertEquals(-1, socket.readOrClosed(5_000), "the server closed it")
        withTimeout(5_000) { while (!nio.tryAcquireIo()) delay(10) }
        nio.releaseIo()
        socket.close()
    }

    @Test fun aHeadThatNeverEndsIsClosedToo(): Unit = serving { port, _, _ ->
        val socket = connect(port)
        socket.getOutputStream().apply { write("GET / HTTP/1.1\r\nHost: x".encodeToByteArray()); flush() }
        assertEquals(-1, socket.readOrClosed(5_000))
        socket.close()
    }

    @Test fun aSlowSenderIsKeptWhileEachGapIsShorterThanTheBound(): Unit = serving { port, slot, _ ->
        val socket = connect(port)
        val out = socket.getOutputStream()
        for (byte in "GET / HTTP/1.1\r\nHost: x\r\n\r\n".encodeToByteArray()) { out.write(byte.toInt()); out.flush(); delay(40) }
        val message = withTimeout(5_000) { slot.consume() }
        assertTrue(message.payload.decodeToString().startsWith("GET / HTTP/1.1"), "the whole request arrived over about one second, three times the bound")
        socket.close()
    }

    @Test fun aRequestWithAWorkerIsNotClosedWhileItWaits(): Unit = serving { port, slot, _ ->
        val socket = connect(port)
        socket.getOutputStream().apply { write("GET / HTTP/1.1\r\nHost: x\r\n\r\n".encodeToByteArray()); flush() }
        val message = withTimeout(5_000) { slot.consume() }
        assertEquals(Int.MIN_VALUE, socket.readOrClosed((idleMs * 4).toInt()), "four idle bounds with the worker still busy: open")
        message.respond!!.invoke("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".encodeToByteArray())
        val reply = withContext(Dispatchers.IO) { socket.soTimeout = 5_000; socket.getInputStream().readAllBytes().decodeToString() }
        assertTrue(reply.startsWith("HTTP/1.1 200 OK") && reply.endsWith("ok"), reply)
        socket.close()
    }

    @Test fun aHeadPastTheBoundIsRefusedWith431(): Unit = serving { port, _, _ ->
        val socket = connect(port)
        val out = socket.getOutputStream()
        out.write("GET / HTTP/1.1\r\n".encodeToByteArray())
        val line = ("X-Pad: " + "a".repeat(1000) + "\r\n").encodeToByteArray()
        repeat(JvmLitebikeBindAdapter.MAX_HEAD_BYTES / line.size + 2) { out.write(line) }
        out.flush()
        val reply = withContext(Dispatchers.IO) { socket.soTimeout = 5_000; socket.getInputStream().readAllBytes().decodeToString() }
        assertTrue(reply.startsWith("HTTP/1.1 431 Request Header Fields Too Large"), reply.take(80))
        socket.close()
    }

    @Test fun aHeadThatEndsPastTheBoundIsRefusedWith431Too(): Unit = serving { port, slot, _ ->
        val socket = connect(port)
        val head = "GET / HTTP/1.1\r\nHost: x\r\nX-Pad: " + "a".repeat(JvmLitebikeBindAdapter.MAX_HEAD_BYTES + 100) + "\r\n\r\n"
        socket.getOutputStream().apply { write(head.encodeToByteArray()); flush() }
        val reply = withContext(Dispatchers.IO) { socket.soTimeout = 5_000; socket.getInputStream().readAllBytes().decodeToString() }
        assertTrue(reply.startsWith("HTTP/1.1 431 Request Header Fields Too Large"), "a whole head, blank line and all: " + reply.take(80))
        socket.close()
    }

    @Test fun aBodyPastTheBoundBehindAShortHeadIsNotARefusal(): Unit = serving { port, slot, _ ->
        val socket = connect(port)
        val body = "b".repeat(JvmLitebikeBindAdapter.MAX_HEAD_BYTES + 100)
        socket.getOutputStream().apply { write("POST /x HTTP/1.1\r\nHost: x\r\nContent-Length: ${body.length}\r\n\r\n$body".encodeToByteArray()); flush() }
        val message = withTimeout(5_000) { slot.consume() }
        assertTrue(message.payload.decodeToString().endsWith(body), "the request reached its route whole")
        socket.close()
    }
}
