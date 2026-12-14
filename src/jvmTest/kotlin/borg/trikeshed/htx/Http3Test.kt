package borg.trikeshed.htx

import borg.trikeshed.lib.*
import borg.trikeshed.sctp.ChunkType
import borg.trikeshed.sctp.Ppid
import borg.trikeshed.sctp.SctpPath
import borg.trikeshed.sctp.SctpSink
import borg.trikeshed.sctp.SctpTcb
import borg.trikeshed.sctp.SctpTcbTable
import borg.trikeshed.sctp.SctpUpper
import borg.trikeshed.sctp.dataStream
import borg.trikeshed.sctp.forEachChunk
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.test.*
import kotlin.time.TimeSource

/**
 * HTTP/3 framing on SCTP streams, offline: a client table and a server table joined in memory, run by one owner loop
 * on one thread, the server answering in the test's own HTTP/3 framing.
 */
class Http3Test {
    class Wire(val drop: (ByteArray) -> Boolean = { false }) : SctpSink {
        val queue = ArrayDeque<ByteArray>()
        override fun send(path: SctpPath, packet: ByteArray, length: Int) {
            val copy = packet.copyOf(length)
            if (!drop(copy)) queue += copy
        }
    }

    /** Answers each request message by its path; [streamOf] records the stream each path came on. */
    class Server : SctpUpper {
        val streamOf = java.util.concurrent.ConcurrentHashMap<String, Int>()
        override fun associated(tcb: SctpTcb) {}
        override fun closed(tcb: SctpTcb) {}
        override fun message(tcb: SctpTcb, ppid: Ppid, bytes: ByteArray, offset: Int, length: Int) {
            val stream = tcb.inStream
            if (stream == 0) return
            val message = bytes.copyOfRange(offset, offset + length)
            var fields: List<HtxHeader> = emptyList()
            var body = ByteArray(0)
            Http3Frame.each(message) { type, at, n ->
                when (type) {
                    Http3Frame.HEADERS -> fields = Qpack.decode(message.copyOfRange(at, at + n))
                    Http3Frame.DATA -> body += message.copyOfRange(at, at + n)
                }
            }
            val path = fields.first { it.a == ":path" }.b
            streamOf[path] = stream
            fun head(vararg extra: HtxHeader) = Http3Frame.encode(Http3Frame.HEADERS, Qpack.encode(listOf(":status" j "200", *extra)))
            fun send(ppid: Ppid, bytes: ByteArray) = tcb.table.send(tcb, ppid, bytes, 0, bytes.size, stream)
            when (path) {
                "/a" -> send(PPID_HTX3_END, head() + Http3Frame.encode(Http3Frame.DATA, ByteArray(4000) { 'a'.code.toByte() }))
                "/b" -> send(PPID_HTX3_END, head() + Http3Frame.encode(Http3Frame.DATA, "b".encodeToByteArray()))
                "/stream" -> {
                    send(PPID_HTX3, Http3Frame.encode(Http3Frame.HEADERS, Qpack.encode(listOf(":status" j "103"))) +
                        head("content-type" j "text/plain") + Http3Frame.encode(Http3Frame.DATA, "one ".encodeToByteArray()))
                    send(PPID_HTX3_END, Http3Frame.encode(Http3Frame.DATA, "two".encodeToByteArray()))
                }
                "/echo" -> send(PPID_HTX3_END, head("x-method" j fields.first { it.a == ":method" }.b) +
                    Http3Frame.encode(Http3Frame.DATA, body))
                else -> send(PPID_HTX3_END, Http3Frame.encode(Http3Frame.HEADERS, Qpack.encode(listOf(":status" j "404"))))
            }
        }
    }

    /** Both tables on one thread: every wake flushes them and carries packets across until none are left. */
    class Loopback(drop: (ByteArray) -> Boolean = { false }) : Http3Carrier {
        val thread = Executors.newSingleThreadExecutor()
        override val owner: CoroutineContext = thread.asCoroutineDispatcher()
        val clientWire = Wire()
        val serverWire = Wire(drop)
        val server = Server()
        override val table = SctpTcbTable(6000, Http3Upper, clientWire, ByteArray(32) { 1 }, random = Random(1), streams = 64)
        val serverTable = SctpTcbTable(5000, server, serverWire, ByteArray(32) { 2 }, random = Random(2), streams = 64)
        val kick = Channel<Unit>(Channel.CONFLATED)
        val origin = TimeSource.Monotonic.markNow()
        val loop: Job = CoroutineScope(owner).launch {
            while (isActive) {
                val now = origin.elapsedNow().inWholeNanoseconds
                table.flush(now)
                serverTable.flush(now)
                while (clientWire.queue.isNotEmpty() || serverWire.queue.isNotEmpty()) {
                    while (clientWire.queue.isNotEmpty()) clientWire.queue.removeFirst().let { serverTable.receive(it, it.size, 0, now) }
                    while (serverWire.queue.isNotEmpty()) serverWire.queue.removeFirst().let { table.receive(it, it.size, 0, now) }
                    table.flush(now)
                    serverTable.flush(now)
                }
                val due = minOf(table.nextDeadline(), serverTable.nextDeadline())
                val waitMs = if (due == Long.MAX_VALUE) 1000L else maxOf(1L, (due - origin.elapsedNow().inWholeNanoseconds) / 1_000_000 + 1)
                withTimeoutOrNull(waitMs) { kick.receive() }
            }
        }

        override fun wake() { kick.trySend(Unit) }

        override suspend fun stop() {
            loop.cancelAndJoin()
            thread.shutdown()
        }

        suspend fun session(): Http3Session {
            val session = withContext(owner) {
                val tcb = table.connect(0, 5000, origin.elapsedNow().inWholeNanoseconds)
                Http3Session(this@Loopback, tcb, 5_000).also { tcb.upperData = it }
            }
            wake()
            session.start()
            return session
        }
    }

    fun request(path: String, method: HtxMethod = HtxMethod.GET, body: String = "") =
        parseHtxRequest("htx3://example.test$path", method = method, body = ByteSeries(body.encodeToByteArray()))

    @Test fun varintsReadAsRfc9000Writes() {
        for ((value, hex) in listOf(151288809941952652L to "c2197c5eff14e88c", 494878333L to "9d7f3e7d", 15293L to "7bbd", 37L to "25")) {
            val bytes = Http3Frame.varint(value)
            assertEquals(hex, bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') })
            assertEquals(value to bytes.size, Http3Frame.varint(bytes, 0, bytes.size).let { it.a to it.b })
        }
    }

    @Test fun qpackReadsRfc9204AndItsOwnSections() {
        val b1 = "0000510b2f696e6465782e68746d6c".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertEquals(listOf(":path" to "/index.html"), Qpack.decode(b1).map { it.a to it.b })
        val fields = listOf(":method" j "GET", ":path" j "/x", "content-type" j "text/plain", "x-mine" j "yes", "user-agent" j "trike")
        assertEquals(fields.map { it.a to it.b }, Qpack.decode(Qpack.encode(fields)).map { it.a to it.b })
        assertFailsWith<IllegalArgumentException> { Qpack.decode(byteArrayOf(1, 0)) }
    }

    @Test fun requestsShareTheAssociationOnStreamsOfTheirOwn() = runBlocking {
        val link = Loopback()
        val session = link.session()
        try {
            assertEquals(64, session.tcb.streams)
            val b = session.exchange(request("/b"), null, 5_000)
            assertEquals(200, b.status)
            assertEquals("b", b.body.toArray().decodeToString())
            val echo = session.exchange(request("/echo", HtxMethod.POST, "posted"), null, 5_000)
            assertEquals("POST", echo.headers.headerValue("x-method"))
            assertEquals("posted", echo.body.toArray().decodeToString())
            assertEquals(404, session.exchange(request("/none"), null, 5_000).status)
        } finally {
            session.drain()
        }
        assertTrue(session.gone.isCompleted)
    }

    @Test fun aBodyStreamsToTheSinkAcrossMessages() = runBlocking {
        val link = Loopback()
        val session = link.session()
        try {
            val heads = ArrayList<Int>()
            val chunks = ArrayList<String>()
            val sink = HtxBodySink({ heads += it.status; true }, { bytes, offset, count -> chunks += bytes.decodeToString(offset, offset + count) })
            val response = session.exchange(request("/stream"), sink, 5_000)
            assertEquals(listOf(200), heads)
            assertEquals(listOf("one ", "two"), chunks)
            assertEquals(0, response.body.rem)
            assertEquals(0, session.tcb.taken)
        } finally {
            session.drain()
        }
    }

    @Test fun aLostPacketHoldsOnlyItsOwnRequest() = runBlocking {
        lateinit var link: Loopback
        val released = AtomicBoolean()
        link = Loopback { packet ->
            // Every server packet whose DATA is all of /a's stream is lost until the test lets them through.
            val held = link.server.streamOf["/a"] ?: return@Loopback false
            var data = 0
            var mine = 0
            packet.forEachChunk(packet.size) { type, _, at, _ ->
                if (type == ChunkType.DATA) { data++; if (packet.dataStream(at) == held) mine++ }
            }
            !released.get() && data > 0 && data == mine
        }
        val session = link.session()
        try {
            val a = async { session.exchange(request("/a"), null, 10_000) }
            while (link.server.streamOf["/a"] == null) delay(1)
            val b = session.exchange(request("/b"), null, 5_000)
            assertEquals("b", b.body.toArray().decodeToString())
            assertFalse(a.isCompleted, "/a should still wait on its lost packet")
            released.set(true)
            val whole = a.await()
            assertEquals(4000, whole.body.rem)
            assertNotEquals(link.server.streamOf["/a"], link.server.streamOf["/b"])
        } finally {
            session.drain()
        }
    }
}
