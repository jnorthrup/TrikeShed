package borg.trikeshed.htx

import borg.trikeshed.lib.*
import borg.trikeshed.reactor.TlsApplicationProtocol
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class Http2Test {
    fun hex(text: String): ByteArray = text.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** RFC 7541 Appendix C.4: three requests with Huffman strings on one connection, the dynamic table carried across them. */
    fun pairs(headers: List<HtxHeader>) = headers.map { it.a to it.b }

    @Test fun hpackAppendixC4() {
        val hpack = Hpack()
        assertEquals(_l[":method" to "GET", ":scheme" to "http", ":path" to "/", ":authority" to "www.example.com"],
            pairs(hpack.decode(hex("8286 8441 8cf1 e3c2 e5f2 3a6b a0ab 90f4 ff"))))
        assertEquals(57, hpack.size)
        assertEquals(_l[":method" to "GET", ":scheme" to "http", ":path" to "/", ":authority" to "www.example.com", "cache-control" to "no-cache"],
            pairs(hpack.decode(hex("8286 84be 5886 a8eb 1064 9cbf"))))
        assertEquals(110, hpack.size)
        assertEquals(_l[":method" to "GET", ":scheme" to "https", ":path" to "/index.html", ":authority" to "www.example.com", "custom-key" to "custom-value"],
            pairs(hpack.decode(hex("8287 85bf 4088 25a8 49e9 5ba9 7d7f 8925 a849 e95b b8e8 b4bf"))))
        assertEquals(164, hpack.size)
        assertEquals("custom-key" to "custom-value", hpack.entry(62).let { it.a to it.b })
    }

    /** Every symbol's code decodes back to it; padding that is not all ones is refused. */
    @Test fun huffmanRoundTrip() {
        val text = (0 until 256).map { it.toByte() }.toByteArray()
        var bits = 0L
        var count = 0
        val out = ArrayList<Byte>()
        for (b in text) {
            val symbol = b.toInt() and 0xFF
            for (bit in Hpack.HUFFMAN_LENGTHS[symbol] - 1 downTo 0) {
                bits = bits shl 1 or (Hpack.HUFFMAN_CODES[symbol] ushr bit and 1).toLong()
                if (++count == 8) { out += bits.toByte(); bits = 0; count = 0 }
            }
        }
        if (count > 0) out += (bits shl (8 - count) or ((1L shl (8 - count)) - 1)).toByte()
        val decoded = Hpack.huffman(out.toByteArray())
        assertContentEquals(text.decodeToString().encodeToByteArray(), decoded.encodeToByteArray())
        assertFailsWith<IllegalArgumentException> { Hpack.huffman(hex("f1e3 c2e5 f23a 6ba0 ab90 f400")) }
    }

    /** One end of an in-memory connection. */
    class Pipe(val inbound: Channel<ByteArray>, val outbound: Channel<ByteArray>) : HtxDuplex {
        override val applicationProtocol: TlsApplicationProtocol? get() = TlsApplicationProtocol.H2
        override suspend fun write(bytes: ByteArray, timeoutMs: Long) { outbound.send(bytes) }
        override suspend fun read(timeoutMs: Long): ByteArray? = withTimeout(timeoutMs) { inbound.receiveCatching().getOrNull() }
        override suspend fun close() { outbound.close() }
    }

    /** A server end that reads the client's frames and writes its own. */
    class Server(val pipe: Pipe) {
        val reader = Http2Reader(pipe, 10_000)
        val hpack = Hpack()

        suspend fun preface() {
            check(reader.need(24)); assertContentEquals(Http2Frame.PREFACE, reader.buffer.copyOfRange(reader.at, reader.at + 24)); reader.at += 24
        }

        /** The next frame of [type], passing over the others; null when the client closed. */
        suspend fun next(type: Http2Type): Http2Frame? {
            while (true) { val frame = reader.frame() ?: return null; if (frame.type == type.code) return frame }
        }

        suspend fun send(frame: Http2Frame) = pipe.write(frame.encode(), 1000)

        suspend fun head(stream: Int, vararg fields: HtxHeader, end: Boolean = false) =
            send(Http2Frame(Http2Type.HEADERS.code, Http2Frame.END_HEADERS or if (end) Http2Frame.END_STREAM else 0, stream, Hpack.encode(fields.toList())))
    }

    suspend fun connected(block: suspend CoroutineScope.(Http2Session, Server) -> Unit) = coroutineScope {
        val up = Channel<ByteArray>(Channel.UNLIMITED)
        val down = Channel<ByteArray>(Channel.UNLIMITED)
        val server = Server(Pipe(up, down))
        val parent = coroutineContext[Job]
        val opening = async { Http2Session.open(Pipe(down, up), 10_000, parent) }
        server.preface()
        assertNotNull(server.next(Http2Type.SETTINGS))
        server.send(Http2Frame.settings(Http2Frame.SETTINGS_MAX_CONCURRENT_STREAMS j 2))
        val session = opening.await()
        assertTrue(assertNotNull(server.next(Http2Type.SETTINGS)).has(Http2Frame.ACK))
        block(session, server)
        session.drain()
        assertEquals(Http2Type.GOAWAY.code, server.next(Http2Type.GOAWAY)?.type)
    }

    /** Two requests at once on one connection, answered out of order; one body streams through a sink, padded frames included. */
    @Test fun twoStreamsOutOfOrder() = runTest {
        connected { session, server ->
            val target = parseHtxRequest("https://mirror.invalid/f.bin")
            val chunks = ArrayList<String>()
            val sink = HtxBodySink({ it.status == 206 }, { bytes, offset, count -> chunks += bytes.decodeToString(offset, offset + count) })
            val first = async { withContext(sink) { session.exchange(target.copy(range = HtxRange(0, 4)), sink, 5000) } }
            val second = async { session.exchange(target, null, 5000) }
            val heads = (0 until 2).map {
                val frame = assertNotNull(server.next(Http2Type.HEADERS))
                frame.stream j pairs(server.hpack.decode(frame.payload))
            }.sortedBy { it.a }
            assertEquals(_l[1, 3], heads.map { it.a })
            assertEquals(":authority" to "mirror.invalid", heads[0].b[2])
            val ranged = heads.first { it.b.contains("range" to "bytes=0-4") }.a
            val whole = heads.first { it.a != ranged }.a
            server.head(whole, ":status" j "200")
            server.send(Http2Frame(Http2Type.DATA.code, Http2Frame.END_STREAM, whole, "whole file".encodeToByteArray()))
            server.head(ranged, ":status" j "206", "content-range" j "bytes 0-4/10")
            server.send(Http2Frame(Http2Type.DATA.code, Http2Frame.PADDED, ranged, _a[3.toByte()] + "who".encodeToByteArray() + ByteArray(3)))
            server.send(Http2Frame(Http2Type.DATA.code, Http2Frame.END_STREAM, ranged, "le".encodeToByteArray()))
            val streamed = first.await()
            assertEquals(206, streamed.status)
            assertEquals(0, streamed.body.rem)
            assertEquals(_l["who", "le"], chunks)
            val gathered = second.await()
            assertEquals(200, gathered.status)
            assertEquals("whole file", gathered.body.toArray().decodeToString())
            // The connection window is given back for what the client took.
            assertNotNull(server.next(Http2Type.WINDOW_UPDATE))
        }
    }

    /** A reset stream fails its exchange alone; the connection carries the next one. */
    @Test fun resetStream() = runTest {
        connected { session, server ->
            val target = parseHtxRequest("https://mirror.invalid/f.bin")
            val failing = async { runCatching { session.exchange(target, null, 5000) } }
            val stream = assertNotNull(server.next(Http2Type.HEADERS)).stream
            server.send(Http2Frame(Http2Type.RST_STREAM.code, 0, stream, Http2Frame.int32(2)))
            assertTrue(failing.await().exceptionOrNull()?.message?.contains("reset") == true)
            val next = async { session.exchange(target, null, 5000) }
            val again = assertNotNull(server.next(Http2Type.HEADERS)).stream
            assertEquals(stream + 2, again)
            server.head(again, ":status" j "204", end = true)
            assertEquals(204, next.await().status)
        }
    }
}
