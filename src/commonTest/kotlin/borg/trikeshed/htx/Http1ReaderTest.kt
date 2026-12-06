package borg.trikeshed.htx

import borg.trikeshed.lib.*
import borg.trikeshed.reactor.TlsApplicationProtocol
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class Http1ReaderTest {
    /** A wire that hands out [chunks] in order, then reports the peer's close. */
    class Replay(vararg chunks: String) : HtxDuplex {
        val queue = ArrayDeque(chunks.map { it.encodeToByteArray() })
        override val applicationProtocol: TlsApplicationProtocol? get() = null
        override suspend fun write(bytes: ByteArray, timeoutMs: Long) = Unit
        override suspend fun read(timeoutMs: Long): ByteArray? = queue.removeFirstOrNull()
        override suspend fun close() = Unit
    }

    suspend fun read(reader: Http1Reader, method: HtxMethod = HtxMethod.GET): Join<HtxResponseHead, String> {
        val head = requireNotNull(reader.head())
        val body = HtxBodyBuffer(1 shl 20)
        reader.body(head, method, body.chunk)
        return head j body.series().toArray().decodeToString()
    }

    /** A 100 Continue passed over, then a chunked body cut at odd places, extensions and trailers included. */
    @Test fun chunkedAcrossReads() = runTest {
        val reader = Http1Reader(Replay("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nTransfer-", "Encoding: chunked\r\n\r\n5\r\nhel",
            "lo\r\n6;x=y\r\n world\r", "\n0\r\nTrailer: t\r\n\r\n"), 1000)
        val (head, body) = read(reader)
        assertEquals(200, head.status)
        assertEquals("hello world", body)
        assertTrue(reader.reusable)
    }

    /** Two responses on one connection by Content-Length; the second asks to close, so the connection is not kept. */
    @Test fun lengthThenClose() = runTest {
        val reader = Http1Reader(Replay("HTTP/1.1 206 Partial Content\r\nContent-Length: 3\r\n\r\nabcHTTP/1.1 200 OK\r\n",
            "Content-Length: 2\r\nConnection: close\r\n\r\nde"), 1000)
        assertEquals("abc", read(reader).b)
        assertFalse(reader.reusable, "bytes of the next response were still buffered")
        val (head, body) = read(reader)
        assertEquals(200, head.status)
        assertEquals("de", body)
        assertFalse(reader.reusable)
    }

    /** An HTTP/1.0 body without a length ends at the close and leaves nothing to reuse; a HEAD has no body. */
    @Test fun closeDelimitedAndHead() = runTest {
        val closed = Http1Reader(Replay("HTTP/1.0 200 OK\r\n\r\npart one, ", "part two"), 1000)
        assertEquals("part one, part two", read(closed).b)
        assertFalse(closed.reusable)
        val head = Http1Reader(Replay("HTTP/1.1 200 OK\r\nContent-Length: 99\r\n\r\n"), 1000)
        assertEquals("", read(head, HtxMethod.HEAD).b)
        assertTrue(head.reusable)
    }

    /** A connection closed before a status line reads as no response; one closed inside a body is an error. */
    @Test fun closedEarly() = runTest {
        assertNull(Http1Reader(Replay(), 1000).head())
        val short = Http1Reader(Replay("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabc"), 1000)
        assertFailsWith<IllegalStateException> { read(short) }
        assertEquals(3L + "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\n".length, short.taken)
    }
}
