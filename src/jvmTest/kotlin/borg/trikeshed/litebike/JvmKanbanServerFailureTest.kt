package borg.trikeshed.litebike

import borg.trikeshed.parse.reifyMap
import borg.trikeshed.parse.reifyStrict
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Path
import kotlin.test.*

/**
 * A route that throws still answers. The exception ended the handler's coroutine and no reply was written: the client waited, and the
 * connection stayed marked busy, which the idle sweep leaves alone, holding one of the supervisor's I/O permits until the client gave up.
 * `GET /trikeshed/_all_docs?limit=-1` was such a request.
 */
class JvmKanbanServerFailureTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private val secret = "secret detail at /Users/someone/.ssh/id_ed25519"
    private val route: RawRoute = { _, path, _, _ ->
        if (path.substringBefore('?') == "/boom" || path.substringBefore('?') == "/_project/test/putDocumentBatch") error(secret) else null
    }

    private fun get(path: String) = runBlocking {
        JvmKanbanServer(rawRoutes = listOf(route), stateDir = directory.toFile()).routeHttp("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".encodeToByteArray())
    }

    @Test fun aRouteThatThrowsIsAnsweredAsAFailureWithoutItsMessage() {
        val response = get("/boom")
        assertEquals(500, response.status, response.body)
        reifyStrict(response.body)
        assertEquals("internal_error", reifyMap(response.body)["error"], response.body)
        assertFalse(response.body.contains("secret") || response.body.contains("/Users/"), "the reply does not tell the client what the server saw: ${response.body}")
    }

    private fun serving(block: suspend (port: Int) -> Unit) = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val server = JvmKanbanServer(rawRoutes = listOf(route), stateDir = directory.toFile())
        val job = launch(Dispatchers.Default) { server.run(port, null) }
        try {
            withContext(Dispatchers.IO) {
                val deadline = java.lang.System.nanoTime() + 20_000_000_000L
                while (!runCatching { Socket("127.0.0.1", port).use {} }.isSuccess) {
                    check(java.lang.System.nanoTime() < deadline) { "listener did not bind" }
                    Thread.sleep(20)
                }
            }
            block(port)
        } finally { job.cancelAndJoin() }
    }

    private suspend fun exchange(port: Int, request: String): String = withContext(Dispatchers.IO) {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().apply { write(request.encodeToByteArray()); flush() }
            socket.getInputStream().readAllBytes().decodeToString()
        }
    }

    @Test fun aClientWhoseRouteThrewIsAnsweredAndItsConnectionEnds(): Unit = serving { port ->
        val reply = exchange(port, "GET /boom HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(reply.startsWith("HTTP/1.1 500 "), reply.take(80))
        assertTrue(reply.contains("internal_error") && !reply.contains("secret"), reply.take(300))
    }

    @Test fun theDocumentsRouteAnswersAThrowingHandlerToo(): Unit = serving { port ->
        val reply = exchange(port, "POST /_project/test/putDocumentBatch?intake=manual HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1\r\n\r\nx")
        assertTrue(reply.startsWith("HTTP/1.1 500 "), reply.take(80))
    }
}
