package borg.trikeshed.cli.htx

import borg.trikeshed.cas.IpfsBridge
import borg.trikeshed.htx.*
import borg.trikeshed.job.CasStore
import borg.trikeshed.lib.*
import borg.trikeshed.transfer.*
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import kotlinx.coroutines.*
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.*

class HtxAria2EngineTest {
    /** A mirror in memory behind the HTX client reactor: each range is answered 206; a range from [held] on waits for [gate]. */
    class Mirror(val file: ByteArray, val held: Long, val gate: CompletableDeferred<Unit>) : HtxRouteService {
        override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
            val range = requireNotNull(request.range) { "the mirror answers ranges only" }
            if (range.startInclusive >= held) gate.await()
            val body = file.copyOfRange(range.startInclusive.toInt(), range.endInclusive.toInt() + 1)
            return state.copy(response = HtxResponse(206, ByteSeries(body),
                htxHeaders("Content-Range" j "bytes ${range.startInclusive}-${range.endInclusive}/${file.size}"))) j emptySeriesOf()
        }
    }

    /**
     * Mirrors in memory, one per host, streaming bodies into the caller's [HtxBodySink]: hosts in [down] answer 503,
     * and [cut] sends half of its first range and then fails. [asked] lists every range as host and first byte.
     */
    class Streaming(val file: ByteArray, val down: Set<String> = emptySet(), val cut: String? = null) : HtxRouteService {
        val asked = ArrayList<String>()
        val cuts = AtomicInteger()
        /** The byte the cut range reached before its connection failed; -1 before. */
        @Volatile var cutAt = -1L

        override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
            val host = request.target.host
            val range = request.range
            synchronized(asked) { asked += "$host ${range?.startInclusive}" }
            if (host in down) return state.copy(response = HtxResponse(503, ByteSeries(ByteArray(0)))) j emptySeriesOf()
            val from = range?.startInclusive ?: 0
            val to = range?.endInclusive ?: (file.size - 1L)
            val body = file.copyOfRange(from.toInt(), to.toInt() + 1)
            val head = if (range == null) HtxResponseHead(200, htxHeaders("Content-Length" j "${file.size}"))
                else HtxResponseHead(206, htxHeaders("Content-Range" j "bytes $from-$to/${file.size}"))
            val sink = currentCoroutineContext()[HtxBodySink]
            if (sink != null && sink.open(head)) {
                if (host == cut && body.size > 1 && cuts.getAndIncrement() == 0) {
                    sink.accept(body, 0, body.size / 2)
                    cutAt = from + body.size / 2
                    throw IllegalStateException("connection reset")
                }
                sink.accept(body, 0, body.size)
                return state.copy(response = HtxResponse(head.status, ByteSeries(ByteArray(0)), head.headers)) j emptySeriesOf()
            }
            return state.copy(response = HtxResponse(head.status, ByteSeries(body), head.headers)) j emptySeriesOf()
        }
    }

    /** An HTTP/1.1 server on loopback that answers Range requests and keeps connections open; [connections] counts those it accepted. */
    class Loopback(val file: ByteArray) : AutoCloseable {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val connections = AtomicInteger()
        val url = "http://127.0.0.1:${server.localPort}/file.bin"

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val socket = try { server.accept() } catch (closed: Exception) { break }
                    connections.incrementAndGet()
                    thread(isDaemon = true) { serve(socket) }
                }
            }
        }

        fun line(input: InputStream): String? {
            val out = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) return null
                if (c == '\n'.code) return out.toString().trimEnd('\r')
                out.append(c.toChar())
            }
        }

        fun serve(socket: Socket) = socket.use {
            val input = socket.getInputStream().buffered()
            val output = socket.getOutputStream()
            while (true) {
                val request = generateSequence { line(input) }.takeWhile { it.isNotEmpty() }.toList()
                if (request.isEmpty()) return@use
                val range = request.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")?.trim()
                val from = range?.substringBefore('-')?.toInt() ?: 0
                val to = range?.substringAfter('-')?.toIntOrNull() ?: (file.size - 1)
                val head = if (range == null) "HTTP/1.1 200 OK\r\nContent-Length: ${file.size}\r\n\r\n"
                    else "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-$to/${file.size}\r\nContent-Length: ${to - from + 1}\r\n\r\n"
                output.write(head.encodeToByteArray())
                if (!request[0].startsWith("HEAD")) {
                    var at = from
                    while (at <= to) { val n = minOf(32 * 1024, to - at + 1); output.write(file, at, n); output.flush(); at += n }
                }
                output.flush()
                if (request.any { it.equals("Connection: close", true) }) return@use
            }
        }

        override fun close() = server.close()
    }

    fun sha1(bytes: ByteArray) = "sha-1=" + MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

    fun bytes(size: Int) = ByteArray(size) { (it % 253).toByte() }

    /** A file in four pieces from a mirror whose last range waits: the row mid-flight, then complete, then the file in the IPFS store. */
    @Test fun rowWhileItRuns(): Unit = runBlocking {
        val file = bytes(4 * 65536)
        val gate = CompletableDeferred<Unit>()
        val client = HtxClientReactorElement(Mirror(file, 3L * 65536, gate))
        val url = "http://mirror.invalid/file.bin"
        try {
            // Four connections, so the three ranges before the held one never wait behind it for a slot.
            val engine = HtxAria2Engine(Aria2Options(uris = _l[url], split = 4, maxConnectionPerServer = 4, minSplitSize = 65536,
                checksum = sha1(file), pieceLength = 65536), client, JvmFileOperations())
            assertEquals(TransferState.WAITING, engine.row().state)
            val fetching = async(Dispatchers.Default) { engine.fetch() }
            withTimeout(30_000) { while (engine.row().pieces?.have != 3) delay(10) }
            val mid = engine.row()
            assertEquals(TransferState.ACTIVE, mid.state)
            assertEquals(262144L, mid.total); assertEquals(196608L, mid.completed)
            assertEquals(TransferPieces(4, 3, 65536), mid.pieces)
            assertEquals(_l["$url HTTP TCP 196608"], mid.sources.view.map { "${it.address} ${it.protocol} ${it.transport} ${it.completed}" })
            gate.complete(Unit)
            assertContentEquals(file, withTimeout(30_000) { fetching.await() })
            val end = engine.row()
            assertEquals(TransferState.COMPLETE, end.state)
            assertEquals(262144L, end.completed); assertEquals(TransferPieces(4, 4, 65536), end.pieces)
            // The same file again, into the IPFS store: one 256 KiB chunk, so its root is its raw leaf, as Kubo 0.43.1 named these bytes.
            val store = IpfsBridge(CasStore.inMemory())
            val again = HtxAria2Engine(Aria2Options(uris = _l[url], split = 4, minSplitSize = 65536, checksum = sha1(file)), client, JvmFileOperations())
            val root = withTimeout(30_000) { again.fetch(store) }
            assertEquals("bafkreifct3jcic6l7wijfcjleo5yc5hfdlavnsyay543ju3gle7laehwiu", root.toString())
            assertContentEquals(file, store.getFile(root))
            assertEquals(root.toString(), again.row().content)
        } finally { gate.complete(Unit); client.close() }
    }

    /** One mirror down and one that drops its first range halfway: the file still lands whole, the dropped range resumed where it stopped. */
    @Test fun failoverAndResumeMidRange(): Unit = runBlocking {
        val file = bytes(8 * 65536)
        val mirrors = Streaming(file, down = _s["down.invalid"], cut = "cut.invalid")
        val client = HtxClientReactorElement(mirrors)
        val dir = Files.createTempDirectory("aria2").toString()
        try {
            val engine = HtxAria2Engine(Aria2Options(uris = _l["http://down.invalid/f.bin", "http://cut.invalid/f.bin", "http://good.invalid/f.bin"],
                dir = dir, split = 2, maxConnectionPerServer = 1, minSplitSize = 65536, pieceLength = 65536, retryWait = 0,
                checksum = sha1(file)), client, JvmFileOperations())
            val path = withTimeout(60_000) { engine.execute() }
            assertContentEquals(file, Files.readAllBytes(java.nio.file.Path.of(path)))
            assertFalse(Files.exists(java.nio.file.Path.of("$path.aria2")), "the control file stays after completion")
            val asked = synchronized(mirrors.asked) { mirrors.asked.toList() }
            // The cut range came back from the byte it reached, not from its start.
            val cutAt = mirrors.cutAt
            assertTrue(cutAt > 0 && cutAt % (file.size / 2) != 0L, "the cut fell at $cutAt")
            assertTrue(asked.any { it.endsWith(" $cutAt") }, "no range resumed at $cutAt in $asked")
            val row = engine.row()
            assertEquals(TransferState.COMPLETE, row.state)
            assertEquals(TransferState.ERROR, row.sources[0].state, "the dead mirror shows its failure")
        } finally { client.close(); java.io.File(dir).deleteRecursively() }
    }

    /** A control file with the first half held: only the second half is asked for, and the file verifies whole. */
    @Test fun resumesFromControlFile(): Unit = runBlocking {
        val file = bytes(4 * 65536)
        val mirrors = Streaming(file)
        val client = HtxClientReactorElement(mirrors)
        val dir = Files.createTempDirectory("aria2").toString()
        try {
            val path = "$dir/f.bin"
            Files.write(java.nio.file.Path.of(path), file.copyOf(2 * 65536) + ByteArray(2 * 65536) { 7 })
            Files.write(java.nio.file.Path.of("$path.aria2"), Aria2Control.of(65536, file.size.toLong()).also { it.wrote(0, 2 * 65536) }.encode())
            val engine = HtxAria2Engine(Aria2Options(uris = _l["http://m.invalid/f.bin"], dir = dir, split = 4, maxConnectionPerServer = 4,
                minSplitSize = 65536, pieceLength = 65536, checksum = sha1(file)), client, JvmFileOperations())
            withTimeout(30_000) { engine.execute() }
            assertContentEquals(file, Files.readAllBytes(java.nio.file.Path.of(path)))
            val ranges = synchronized(mirrors.asked) { mirrors.asked.drop(1).sorted() }
            assertEquals(_l["m.invalid 131072", "m.invalid 196608"], ranges)
            assertFalse(Files.exists(java.nio.file.Path.of("$path.aria2")))
        } finally { client.close(); java.io.File(dir).deleteRecursively() }
    }

    /** Every allocation mode gives the file its length before the ranges land, and the file ends whole. */
    @Test fun fileAllocation(): Unit = runBlocking {
        val file = bytes(3 * 65536 + 17)
        val client = HtxClientReactorElement(Streaming(file))
        val dir = Files.createTempDirectory("aria2").toString()
        try {
            for (mode in Aria2FileAllocation.entries) {
                val engine = HtxAria2Engine(Aria2Options(uris = _l["http://m.invalid/f.bin"], dir = dir, out = "${mode.switch}.bin", split = 2,
                    minSplitSize = 65536, pieceLength = 65536, fileAllocation = mode, checksum = sha1(file)), client, JvmFileOperations())
                val path = withTimeout(30_000) { engine.execute() }
                assertContentEquals(file, Files.readAllBytes(java.nio.file.Path.of(path)), mode.switch)
                val sized = borg.trikeshed.userspace.nio.channels.FileChannel.open("$dir/${mode.switch}.alloc",
                    _s[borg.trikeshed.userspace.nio.file.StandardOpenOption.WRITE, borg.trikeshed.userspace.nio.file.StandardOpenOption.CREATE])
                try { engine.allocate(sized, 1L shl 20) } finally { sized.close() }
                assertEquals(if (mode == Aria2FileAllocation.NONE) 0L else 1L shl 20, Files.size(java.nio.file.Path.of("$dir/${mode.switch}.alloc")), mode.switch)
            }
        } finally { client.close(); java.io.File(dir).deleteRecursively() }
    }

    /** The real reactor over loopback sockets: ranges stream into the file on kept-alive connections, no more of them than the per-server slots. */
    @Test fun loopbackKeepAlive(): Unit = runBlocking {
        val file = bytes(3 * 1024 * 1024 + 5)
        val dir = Files.createTempDirectory("aria2").toString()
        Loopback(file).use { server ->
            val reactor = openHtxReactorElement(keepAlive = true)
            val client = openHtxClientReactorElement(routeService = reactor)
            try {
                val engine = HtxAria2Engine(Aria2Options(uris = _l[server.url], dir = dir, split = 4, maxConnectionPerServer = 2,
                    minSplitSize = 1024 * 1024, checksum = sha1(file)), client, JvmFileOperations())
                val path = withTimeout(60_000) { engine.execute() }
                assertContentEquals(file, Files.readAllBytes(java.nio.file.Path.of(path)))
                assertTrue(server.connections.get() in 1..2, "${server.connections.get()} connections for 4 ranges and a probe")
                assertEquals(TransferPieces(4, 4, 1024 * 1024), engine.row().pieces)
            } finally {
                client.drain(); reactor.drain(); java.io.File(dir).deleteRecursively()
            }
        }
    }

    /** A bare `--continue` takes no value, so the URI after it stays a URI. */
    @Test fun flagsTakeNoValue() {
        val options = HtxAria2CliArgs.parse(arrayOf("--continue", "http://m.invalid/f.bin", "--file-allocation=trunc", "--max-tries", "3"))
        assertTrue(options.continueDownload)
        assertEquals(_l["http://m.invalid/f.bin"], options.uris)
        assertEquals(Aria2FileAllocation.TRUNC, options.fileAllocation)
        assertEquals(3, options.maxTries)
        assertFalse(HtxAria2CliArgs.parse(arrayOf("--continue=false", "u")).continueDownload)
    }
}
