package borg.trikeshed.litebike

import borg.trikeshed.couch.Couch
import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.couch.CouchWireRouter
import borg.trikeshed.forge.server.CouchWire
import borg.trikeshed.job.CasStore
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/**
 * A reply that names no length is a stream (an event stream, a `_changes` feed). Its head was written and the connection closed behind it, so a
 * JSON feed delivered nothing, and no route was ever told that its client had left: the write that failed returned false and the route went on
 * writing to nobody. A stream also never ended with its route: the connection stayed open until the client closed it.
 */
class JvmLitebikeStreamTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private val ticks = AtomicInteger()
    private val ended = AtomicInteger()
    private val sse = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\n\r\n"
    private val json = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n"

    private val forever: RawRoute = { _, path, _, respond ->
        if (path.substringBefore('?') != "/forever" || respond == null) null else {
            respond(sse.encodeToByteArray())
            try { while (true) { respond("data: tick\n\n".encodeToByteArray()); ticks.incrementAndGet(); delay(50) } } finally { ended.incrementAndGet() }
            null
        }
    }
    private val finiteJson: RawRoute = { _, path, _, respond ->
        if (path.substringBefore('?') != "/finite" || respond == null) null else {
            respond(json.encodeToByteArray()); respond("{\"a\":1}\n".encodeToByteArray()); delay(100); respond("{\"b\":2}\n".encodeToByteArray())
            null
        }
    }
    private val finiteEvents: RawRoute = { _, path, _, respond ->
        if (path.substringBefore('?') != "/events" || respond == null) null else {
            respond(sse.encodeToByteArray()); respond("data: one\n\n".encodeToByteArray()); delay(100); respond("data: two\n\n".encodeToByteArray())
            null
        }
    }
    private val answering: RawRoute = { _, path, _, respond ->
        if (path.substringBefore('?') != "/answers" || respond == null) null else WireHttpResponse(200, "plain", "text/plain")
    }
    private val failing: RawRoute = { _, path, _, respond ->
        if (path.substringBefore('?') != "/fails" || respond == null) null else error("no head was written")
    }

    private fun serving(db: Couch? = null, block: suspend (port: Int) -> Unit) = runBlocking {
        val wire = db?.let { CouchWire(CouchWireRouter(it, ""), null, CoroutineScope(SupervisorJob()), defaultHeartbeatMs = 300) }
        val routes = listOfNotNull(forever, finiteJson, finiteEvents, answering, failing, wire?.let { it::route })
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val server = JvmKanbanServer(rawRoutes = routes, stateDir = directory.toFile(),
            streamingPaths = setOf("/forever", "/finite", "/events", "/answers", "/fails", "/nobody") + CouchWire.streamingPaths("db"))
        val job = launch(Dispatchers.Default) { server.run(port, null) }
        try {
            withContext(Dispatchers.IO) {
                val deadline = System.nanoTime() + 20_000_000_000L
                while (!runCatching { Socket("127.0.0.1", port).use {} }.isSuccess) { check(System.nanoTime() < deadline) { "listener did not bind" }; Thread.sleep(20) }
            }
            block(port)
        } finally { job.cancelAndJoin() }
    }

    /** Everything the server sends until it closes the connection; `<<open>>` ends the text when [totalMs] pass and it has not. */
    private suspend fun read(port: Int, request: String, totalMs: Int = 4_000): String = withContext(Dispatchers.IO) {
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 100
            s.getOutputStream().apply { write(request.encodeToByteArray()); flush() }
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
            val deadline = System.nanoTime() + totalMs * 1_000_000L
            while (true) {
                if (System.nanoTime() > deadline) { out.write("<<open>>".encodeToByteArray()); break }
                try { val n = s.getInputStream().read(buf); if (n < 0) break; out.write(buf, 0, n) } catch (_: java.net.SocketTimeoutException) { }
            }
            out.toString(Charsets.UTF_8)
        }
    }

    private fun get(path: String) = "GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n"

    @Test fun aStreamRouteLearnsThatItsClientLeft(): Unit = serving { port ->
        withContext(Dispatchers.IO) {
            Socket("127.0.0.1", port).use { s ->
                s.getOutputStream().apply { write(get("/forever").encodeToByteArray()); flush() }
                Thread.sleep(600)
            }
        }
        withTimeout(5_000) { while (ended.get() == 0) delay(50) }
        val after = ticks.get()
        delay(500)
        assertEquals(after, ticks.get(), "the route stopped writing when its client left")
    }

    @Test fun aStreamWithNoLengthDeliversEveryWriteAndThenEnds(): Unit = serving { port ->
        val reply = read(port, get("/finite"))
        assertTrue(reply.startsWith("HTTP/1.1 200 OK") && reply.contains("{\"a\":1}\n") && reply.endsWith("{\"b\":2}\n"), reply)
    }

    @Test fun anEventStreamEndsWithItsRoute(): Unit = serving { port ->
        val reply = read(port, get("/events"))
        assertTrue(reply.contains("data: one") && reply.endsWith("data: two\n\n"), reply)
    }

    @Test fun aStreamingPathWhoseRouteAnswersWithoutWritingIsAnswered(): Unit = serving { port ->
        val reply = read(port, get("/answers"))
        assertTrue(reply.startsWith("HTTP/1.1 200 OK") && reply.endsWith("plain"), reply)
    }

    @Test fun aStreamingPathNobodyAnswersIsNotFound(): Unit = serving { port ->
        assertTrue(read(port, get("/nobody")).startsWith("HTTP/1.1 404 "))
    }

    @Test fun aStreamRouteThatFailsBeforeItSpeaksIsAnsweredAFailure(): Unit = serving { port ->
        val reply = read(port, get("/fails"))
        assertTrue(reply.startsWith("HTTP/1.1 500 ") && reply.contains("internal_error"), reply)
    }

    private fun couch(): Couch = Couch("db", CouchStoreFactory.inMemory(), CasStore.inMemory()).also { it.put("a", mapOf("n" to 1), null) }

    @Test fun aLongpollFeedDeliversTheChangesAndEnds() {
        val db = couch()
        serving(db) { port ->
            val reply = read(port, get("/db/_changes?feed=longpoll&since=0"))
            assertTrue(reply.contains("\"results\"") && reply.contains("\"id\":\"a\"") && !reply.contains("<<open>>"), reply)
        }
    }

    @Test fun aLongpollFeedWaitsForTheNextChange() {
        val db = couch()
        serving(db) { port -> coroutineScope {
            launch { delay(500); db.put("b", mapOf("n" to 2), null) }
            val reply = read(port, get("/db/_changes?feed=longpoll&since=1"))
            assertTrue(reply.contains("\"id\":\"b\"") && !reply.contains("\"id\":\"a\"") && !reply.contains("<<open>>"), reply)
        } }
    }

    @Test fun aContinuousFeedDeliversWhatWasThereAndWhatComesAfter() {
        val db = couch()
        serving(db) { port -> coroutineScope {
            launch { delay(500); db.put("b", mapOf("n" to 2), null) }
            val reply = read(port, get("/db/_changes?feed=continuous&since=0&heartbeat=300"), totalMs = 1_800)
            assertTrue(reply.contains("\"id\":\"a\"") && reply.contains("\"id\":\"b\""), reply)
        } }
    }
}
