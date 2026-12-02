package borg.trikeshed.litebike

import borg.trikeshed.lib.*
import kotlinx.coroutines.*
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.test.*

/**
 * What the documents lane (`/_project/<p>/putDocumentBatch`) does with a request it will not read to its end (ledger row S35, its remainder). The
 * client may still be sending, and a socket closed with input unread is reset: the reset can discard the refusal before the client has read it, so
 * the client saw `Connection reset` where the 413 should be. The refusal is sent, the sending side shut, and the rest of the upload read and dropped
 * for a moment; and it holds no document slot while it waits for the client to stop.
 */
class JvmDocumentRefusalTest {
    @TempDir lateinit var directory: Path

    private val path = "/_project/test/putDocumentBatch"

    private fun serving(block: suspend (port: Int) -> Unit): Unit = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val route: RawRoute = { _, requested, _, _ -> if (requested.substringBefore('?') == path) WireHttpResponse(200, "ok", "text/plain") else null }
        val server = JvmKanbanServer(rawRoutes = _l[route], stateDir = directory.toFile())
        val job = launch(Dispatchers.Default) { server.run(port, null) }
        try {
            withContext(Dispatchers.IO) {
                val deadline = java.lang.System.nanoTime() + 20_000_000_000L
                while (!runCatching { Socket("127.0.0.1", port).use {} }.isSuccess) {
                    check(java.lang.System.nanoTime() < deadline) { "listener did not bind" }
                    Thread.sleep(20)
                }
                block(port)
            }
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun head(headers: String) = "POST $path HTTP/1.1\r\nHost: localhost\r\n$headers\r\n"

    /** The reply to [head], read by a client that goes on sending [megabytes] of upload behind it while it reads. */
    private fun replyToAnUpload(port: Int, head: String, megabytes: Int): String = Socket("127.0.0.1", port).use { socket ->
        socket.soTimeout = 5_000
        val chunk = ByteArray(64 * 1024)
        val sender = thread {
            runCatching {
                val out = socket.getOutputStream()
                out.write(head.encodeToByteArray())
                repeat(megabytes * 16) { out.write(chunk) }
                out.flush()
            }
        }
        val reply = runCatching { socket.getInputStream().readAllBytes().decodeToString() }.getOrElse { "no reply: ${it.message}" }
        sender.join(10_000)
        reply
    }

    @Test fun aRefusalReachesAClientThatIsStillSending(): Unit = serving { port ->
        val tooLarge = head("Content-Length: ${DocumentBatch.BODY_BYTES + 1}\r\n")
        val chunkedAndSized = head("Transfer-Encoding: chunked\r\nContent-Length: 1\r\n")
        repeat(5) { round ->
            val large = replyToAnUpload(port, tooLarge, megabytes = 8)
            assertTrue(large.startsWith("HTTP/1.1 413 "), "round $round, a body past the bound: ${large.take(80)}")
            val chunked = replyToAnUpload(port, chunkedAndSized, megabytes = 8)
            assertTrue(chunked.startsWith("HTTP/1.1 400 "), "round $round, chunked and sized: ${chunked.take(80)}")
        }
    }

    @Test fun aPreflightToTheDocumentsLaneIsAnsweredAsAnyPreflightIs(): Unit = serving { port ->
        val reply = Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            val request = "OPTIONS $path HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost:8891\r\nAccess-Control-Request-Method: POST\r\nAccess-Control-Request-Headers: content-type\r\n\r\n"
            socket.getOutputStream().apply { write(request.encodeToByteArray()); flush() }
            socket.getInputStream().readAllBytes().decodeToString()
        }
        assertTrue(reply.startsWith("HTTP/1.1 204 "), "a request that is not an upload is not read as one: ${reply.take(80)}")
        assertTrue("Access-Control-Allow-Origin: http://localhost:8891" in reply, reply)
    }

    @Test fun aRefusalThatLingersHoldsNoDocumentSlot(): Unit = serving { port ->
        val tooLarge = head("Content-Length: ${DocumentBatch.BODY_BYTES + 1}\r\n")
        val lingering = List(DocumentBatch.IN_FLIGHT) {
            Socket("127.0.0.1", port).also { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().apply { write(tooLarge.encodeToByteArray()); flush() }
                val status = socket.getInputStream().bufferedReader().readLine()
                assertTrue(status.startsWith("HTTP/1.1 413 "), status)
                // the client stays: the server reads and drops what it sends until it stops or the linger ends
            }
        }
        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().apply { write((head("Content-Length: 1\r\n") + "x").encodeToByteArray()); flush() }
                val status = socket.getInputStream().bufferedReader().readLine()
                assertTrue(status.startsWith("HTTP/1.1 200 "), "every slot is held by a refusal that is waiting for its client: $status")
            }
        } finally {
            lingering.forEach { runCatching { it.close() } }
        }
    }
}
