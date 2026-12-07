package borg.trikeshed.litebike

import kotlinx.coroutines.*
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLClassLoader
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.GZIPInputStream
import kotlin.test.*

/**
 * The pages, styles and scripts the daemon serves from its classpath. A request used to read its resource out of the jar and copy it twice more
 * (8.4 to 9.0 ms of the daemon's CPU for the 1.0 MB page bundle, 14.1 to 16.2 ms for the 2.1 MB graph bundle), carried no validator, so a browser
 * that held the file fetched it again, and was never compressed; the answer to a HEAD carried the whole body.
 */
class JvmStaticAssetsTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private fun text(kb: Int, seed: String = "x") = (seed.repeat(48) + "\n").repeat(kb * 20).encodeToByteArray()
    private fun noise(bytes: Int) = ByteArray(bytes).also { java.util.Random(7).nextBytes(it) }
    private fun gunzip(bytes: ByteArray) = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }

    private fun loaderOver(vararg roots: File) = URLClassLoader(roots.map { it.toURI().toURL() }.toTypedArray(), null)

    // ── the cache ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun aResourceIsReadOnceAndAgainWhenItsFileChanges() {
        val root = directory.resolve("dir").toFile().also { File(it, "web").mkdirs() }
        val file = File(root, "web/a.txt").also { it.writeBytes(text(2, "one")) }
        val assets = StaticAssets(loaderOver(root))
        val first = assets.get("web/a.txt", true)!!
        assertSame(first, assets.get("web/a.txt", true), "the second request is served from memory")
        file.writeBytes(text(3, "two")); file.setLastModified(file.lastModified() + 5_000)
        val second = assets.get("web/a.txt", true)!!
        assertNotSame(first, second)
        assertNotEquals(first.etag, second.etag)
        assertContentEquals(text(3, "two"), second.bytes)
    }

    @Test fun aResourceInsideAJarIsReadOnce() {
        val jar = File(directory.toFile(), "assets.jar").also { f ->
            JarOutputStream(f.outputStream()).use { it.putNextEntry(JarEntry("web/b.js")); it.write(text(2, "one")); it.closeEntry() }
        }
        val assets = StaticAssets(loaderOver(jar))
        val first = assets.get("web/b.js", true)!!
        assertSame(first, assets.get("web/b.js", true), "a jar's resource is stamped by its jar and served from memory")
        assertContentEquals(text(2, "one"), first.bytes)
        assertNotNull(first.gzip)
    }

    @Test fun aResourceTheClasspathDoesNotHaveIsNull() = assertNull(StaticAssets(loaderOver(directory.toFile())).get("web/none.txt", true))

    @Test fun theCompressedFormIsKeptOnlyWhenItPays() {
        val root = directory.resolve("dir").toFile().also { File(it, "web").mkdirs() }
        File(root, "web/text.txt").writeBytes(text(8))
        File(root, "web/noise.bin").writeBytes(noise(8192))
        File(root, "web/tiny.txt").writeBytes("tiny".repeat(50).encodeToByteArray())
        val assets = StaticAssets(loaderOver(root))
        val t = assets.get("web/text.txt", true)!!
        assertNotNull(t.gzip); assertTrue(t.gzip!!.size < t.bytes.size / 4); assertContentEquals(t.bytes, gunzip(t.gzip!!))
        assertEquals(t.etag.dropLast(1) + "-gzip\"", t.gzipEtag)
        assertNull(assets.get("web/noise.bin", true)!!.gzip, "noise does not compress")
        assertNull(assets.get("web/tiny.txt", true)!!.gzip, "a few hundred bytes are not worth a second form")
        assertNull(assets.get("web/text.txt", false)!!.let { StaticAssets(loaderOver(root)).get("web/text.txt", false)!!.gzip }, "a type that is not text is not compressed")
    }

    @Test fun theBudgetIsKept() {
        val root = directory.resolve("dir").toFile().also { File(it, "web").mkdirs() }
        File(root, "web/a.bin").writeBytes(noise(8_000)); File(root, "web/b.bin").writeBytes(noise(8_000))
        val assets = StaticAssets(loaderOver(root), budgetBytes = 10_000)
        val a = assets.get("web/a.bin", false)!!
        assertSame(a, assets.get("web/a.bin", false))
        val b = assets.get("web/b.bin", false)!!
        assertContentEquals(File(root, "web/b.bin").readBytes(), b.bytes)
        assertNotSame(b, assets.get("web/b.bin", false), "an asset that does not fit is served without being kept")
        assertTrue(assets.heldBytes <= 10_000, "held ${assets.heldBytes}")
    }

    @Test fun theRequestHeadersAreRead() {
        fun req(vararg h: String) = "GET /x HTTP/1.1\r\nHost: localhost\r\n" + h.joinToString("") { "$it\r\n" } + "\r\n"
        assertTrue(StaticAssets.acceptsGzip(req("Accept-Encoding: gzip")))
        assertTrue(StaticAssets.acceptsGzip(req("accept-encoding: deflate, GZIP;q=0.5, br")))
        assertTrue(StaticAssets.acceptsGzip(req("Accept-Encoding: *")))
        assertFalse(StaticAssets.acceptsGzip(req("Accept-Encoding: gzip;q=0")))
        assertFalse(StaticAssets.acceptsGzip(req("Accept-Encoding: identity")))
        assertFalse(StaticAssets.acceptsGzip(req("Accept-Encoding: *;q=0")))
        assertFalse(StaticAssets.acceptsGzip(req("Accept-Encoding: *, gzip;q=0")))
        assertFalse(StaticAssets.acceptsGzip(req()))
        assertFalse(StaticAssets.acceptsGzip(req("X-Accept-Encoding: gzip")))
        assertTrue(StaticAssets.matches(req("If-None-Match: \"abc\""), "\"abc\""))
        assertTrue(StaticAssets.matches(req("If-None-Match: W/\"abc\""), "\"abc\""))
        assertTrue(StaticAssets.matches(req("If-None-Match: \"zzz\", \"abc\""), "\"abc\""))
        assertTrue(StaticAssets.matches(req("If-None-Match: *"), "\"abc\""))
        assertFalse(StaticAssets.matches(req("If-None-Match: \"abd\""), "\"abc\""))
        assertFalse(StaticAssets.matches(req(), "\"abc\""))
        assertFalse(StaticAssets.matches(req("If-None-Match: \"abc\""), null))
    }

    // ── through the server ───────────────────────────────────────────────────────────────────────────────────────────

    private fun ask(request: String) = runBlocking { JvmKanbanServer(stateDir = directory.toFile()).routeHttp(request.encodeToByteArray()) }
    private fun get(path: String, vararg headers: String) = ask("GET $path HTTP/1.1\r\nHost: localhost\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n")
    private val page = "/application-nav.css"
    private fun resource(name: String) = checkNotNull(JvmKanbanServer::class.java.classLoader.getResourceAsStream(name)).use { it.readBytes() }

    @Test fun anAssetIsAnsweredWithItsEntityTag() {
        val reply = get(page)
        assertEquals(200, reply.status)
        assertTrue(Regex("\"[0-9a-f]{32}\"").matches(reply.headers.getValue("ETag")), reply.headers.toString())
        assertEquals(String(resource("web/application-nav.css")), reply.body)
        assertContentEquals(resource("web/application-nav.css"), reply.payloadBytes)
        assertEquals("Accept-Encoding", reply.headers["Vary"])
        assertNull(reply.headers["Content-Encoding"])
    }

    @Test fun aClientThatHoldsTheCurrentCopyIsToldSo() {
        val tag = get(page).headers.getValue("ETag")
        for (held in listOf(tag, "W/$tag", "\"other\", $tag", "*")) {
            val reply = get(page, "If-None-Match: $held")
            assertEquals(304, reply.status, held)
            assertEquals(0, reply.payloadBytes.size)
            assertEquals(tag, reply.headers["ETag"])
        }
        val other = get(page, "If-None-Match: \"other\"")
        assertEquals(200, other.status)
        assertContentEquals(resource("web/application-nav.css"), other.payloadBytes)
    }

    @Test fun aClientThatTakesGzipIsSentTheCompressedForm() {
        val plain = get(page)
        val zipped = get(page, "Accept-Encoding: gzip, deflate, br")
        assertEquals(200, zipped.status)
        assertEquals("gzip", zipped.headers["Content-Encoding"])
        assertEquals("Accept-Encoding", zipped.headers["Vary"])
        assertContentEquals(resource("web/application-nav.css"), gunzip(zipped.payloadBytes))
        assertTrue(zipped.payloadBytes.size < plain.payloadBytes.size / 2, "${zipped.payloadBytes.size} of ${plain.payloadBytes.size}")
        assertEquals(plain.headers.getValue("ETag").dropLast(1) + "-gzip\"", zipped.headers["ETag"])
        for (refused in listOf("Accept-Encoding: identity", "Accept-Encoding: gzip;q=0")) assertNull(get(page, refused).headers["Content-Encoding"], refused)
    }

    @Test fun eachFormIsCurrentUnderItsOwnTag() {
        val identity = get(page).headers.getValue("ETag")
        val gzipTag = get(page, "Accept-Encoding: gzip").headers.getValue("ETag")
        assertNotEquals(identity, gzipTag)
        assertEquals(304, get(page, "Accept-Encoding: gzip", "If-None-Match: $gzipTag").status)
        assertEquals(200, get(page, "Accept-Encoding: gzip", "If-None-Match: $identity").status, "the tag of the other form")
        assertEquals(200, get(page, "If-None-Match: $gzipTag").status, "a client that no longer takes gzip is sent the plain form")
        assertEquals(304, get(page, "If-None-Match: $identity").status)
    }

    @Test fun aSmallAssetIsNotCompressed() {
        val reply = get("/manifest.webmanifest", "Accept-Encoding: gzip")
        assertEquals(200, reply.status)
        assertNull(reply.headers["Content-Encoding"]); assertNull(reply.headers["Vary"])
        assertNotNull(reply.headers["ETag"])
    }

    @Test fun anAssetThatIsNotThereIsStillNotFound() {
        val reply = get("/kotlin/nothing/here.js", "Accept-Encoding: gzip")
        assertEquals(404, reply.status)
        assertEquals("""{"error":"asset_missing"}""", reply.body)
    }

    // ── over the socket ──────────────────────────────────────────────────────────────────────────────────────────────

    private fun serving(block: suspend (port: Int) -> Unit) = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val server = JvmKanbanServer(stateDir = directory.toFile())
        val job = launch(Dispatchers.Default) { server.run(port, null) }
        try {
            withContext(Dispatchers.IO) {
                val deadline = System.nanoTime() + 20_000_000_000L
                while (!runCatching { Socket("127.0.0.1", port).use {} }.isSuccess) { check(System.nanoTime() < deadline) { "listener did not bind" }; Thread.sleep(20) }
            }
            block(port)
        } finally { job.cancelAndJoin() }
    }

    private class Wire(val head: String, val body: ByteArray) { fun header(name: String) = Regex("(?im)^$name: (.*)$").find(head)?.groupValues?.get(1)?.trim() }

    private suspend fun wire(port: Int, request: String): Wire = withContext(Dispatchers.IO) {
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().apply { write(request.encodeToByteArray()); flush() }
            val all = s.getInputStream().readAllBytes()
            val split = all.indices.first { it + 3 < all.size && all[it] == 13.toByte() && all[it + 1] == 10.toByte() && all[it + 2] == 13.toByte() && all[it + 3] == 10.toByte() }
            Wire(all.copyOfRange(0, split).decodeToString(), all.copyOfRange(split + 4, all.size))
        }
    }

    @Test fun theAnswerToHeadHasTheHeadersOfGetAndNoBody(): Unit = serving { port ->
        val head = wire(port, "HEAD $page HTTP/1.1\r\nHost: localhost\r\n\r\n")
        val full = wire(port, "GET $page HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(head.head.startsWith("HTTP/1.1 200 OK"), head.head)
        assertEquals(full.body.size.toString(), head.header("Content-Length"))
        assertEquals(0, head.body.size, "a HEAD answer has no body")
        assertEquals(head.header("ETag"), full.header("ETag"))
        assertContentEquals(resource("web/application-nav.css"), full.body)
        val api = wire(port, "HEAD /api/health HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertEquals(0, api.body.size); assertTrue(api.header("Content-Length")!!.toInt() > 0)
    }

    @Test fun aNotModifiedAnswerHasNoLengthAndNoBody(): Unit = serving { port ->
        val tag = wire(port, "GET $page HTTP/1.1\r\nHost: localhost\r\n\r\n").header("ETag")!!
        val reply = wire(port, "GET $page HTTP/1.1\r\nHost: localhost\r\nIf-None-Match: $tag\r\n\r\n")
        assertTrue(reply.head.startsWith("HTTP/1.1 304 Not Modified"), reply.head)
        assertNull(reply.header("Content-Length")); assertNull(reply.header("Content-Type"))
        assertEquals(tag, reply.header("ETag"))
        assertEquals(0, reply.body.size)
    }

    @Test fun theCompressedBytesCrossTheWholeAndInflate(): Unit = serving { port ->
        val reply = wire(port, "GET $page HTTP/1.1\r\nHost: localhost\r\nAccept-Encoding: gzip\r\n\r\n")
        assertEquals("gzip", reply.header("Content-Encoding"))
        assertEquals(reply.body.size.toString(), reply.header("Content-Length"))
        assertContentEquals(resource("web/application-nav.css"), gunzip(reply.body))
    }
}
