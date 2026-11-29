package borg.trikeshed.litebike

import kotlin.test.*

/** When a request read off a socket is whole: by its Content-Length, or, for a chunked body, through the chunk that ends it. */
class WireHttpFrameTest {
    private fun bytes(text: String) = text.encodeToByteArray()
    private val head = "POST /api/mcp HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n"

    @Test fun aContentLengthBodyIsWholeWhenAllItsBytesArrived() {
        val head = "POST /x HTTP/1.1\r\nContent-Length: 5\r\n\r\n"
        assertFalse(httpFrameComplete(bytes(head + "hel")))
        assertTrue(httpFrameComplete(bytes(head + "hello")))
        assertFalse(httpFrameComplete(bytes("POST /x HTTP/1.1\r\nContent-Length: 5\r\n")))
    }

    @Test fun aChunkedBodyIsWholeOnlyThroughItsTerminatingChunk() {
        assertFalse(httpFrameComplete(bytes(head)), "the head alone")
        assertFalse(httpFrameComplete(bytes(head + "5\r\nhel")), "mid chunk")
        assertFalse(httpFrameComplete(bytes(head + "5\r\nhello\r\n")), "a whole chunk, no last chunk")
        assertTrue(httpFrameComplete(bytes(head + "5\r\nhello\r\n0\r\n\r\n")))
        assertTrue(httpFrameComplete(bytes(head + "5;name=value\r\nhello\r\n0\r\nX-Trailer: 1\r\n\r\n")), "an extension and a trailer")
    }

    @Test fun aChunkWhoseDataEndsInABlankLineIsNotTheEndOfTheBody() {
        assertFalse(httpFrameComplete(bytes(head + "4\r\n\r\n\r\n\r\n")), "the data is CRLF CRLF; the last chunk has not come")
        assertTrue(httpFrameComplete(bytes(head + "4\r\n\r\n\r\n\r\n0\r\n\r\n")))
    }

    @Test fun aChunkedRequestBecomesAContentLengthRequestWithItsBodyWhole() {
        val request = bytes(head + "5;name=value\r\nhello\r\n6\r\n world\r\n0\r\nX-Trailer: 1\r\n\r\n")
        assertEquals("POST /api/mcp HTTP/1.1\r\nHost: x\r\nContent-Length: 11\r\n\r\nhello world", httpUnchunk(request)!!.decodeToString())
    }

    @Test fun theBodyKeepsEveryByteIncludingTheOnesThatLookLikeFraming() {
        val data = byteArrayOf(0xff.toByte(), 0, '\r'.code.toByte(), '\n'.code.toByte(), '0'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        val request = bytes(head + "9\r\n") + data + bytes("\r\n0\r\n\r\n")
        val whole = httpUnchunk(request)!!
        assertContentEquals(data, whole.copyOfRange(whole.size - data.size, whole.size))
        assertTrue(whole.decodeToString(0, whole.size - data.size).endsWith("Content-Length: 9\r\n\r\n"))
    }

    @Test fun aContentLengthSentWithTheChunkingIsReplacedByTheLengthOfWhatWasDecoded() {
        val request = bytes("POST /x HTTP/1.1\r\nContent-Length: 999\r\nTransfer-Encoding: Chunked\r\n\r\n2\r\nok\r\n0\r\n\r\n")
        assertEquals("POST /x HTTP/1.1\r\nContent-Length: 2\r\n\r\nok", httpUnchunk(request)!!.decodeToString())
    }

    @Test fun aRequestThatIsNotChunkedIsReturnedAsItIs() {
        val plain = bytes("POST /x HTTP/1.1\r\nContent-Length: 2\r\n\r\nok")
        assertSame(plain, httpUnchunk(plain))
        val other = bytes("POST /x HTTP/1.1\r\nTransfer-Encoding: gzip\r\nContent-Length: 2\r\n\r\nok")
        assertSame(other, httpUnchunk(other), "a coding this server does not decode is not touched")
    }

    @Test fun chunkingThatDoesNotParseIsWholeForDispatchAndRefusedByUnchunk() {
        val broken = bytes(head + "zz\r\nhello\r\n0\r\n\r\n")
        assertTrue(httpFrameComplete(broken), "dispatched, not waited for")
        assertNull(httpUnchunk(broken))
    }

    @Test fun aHeadSaysHowLongItsBodyIs() {
        assertEquals(-1L, httpDeclaredLength(bytes("POST /x HTTP/1.1\r\nContent-Length: 5\r\n")), "no whole head yet")
        assertEquals(0L, httpDeclaredLength(bytes("GET /x HTTP/1.1\r\nHost: x\r\n\r\n")))
        assertEquals(300_000_000L, httpDeclaredLength(bytes("POST /x HTTP/1.1\r\ncontent-length: 300000000\r\n\r\n")))
    }

    @Test fun aHeadThatAsksToBeToldToGoOnSaysSoInAnyCase() {
        assertTrue(httpExpectsContinue(bytes("POST /x HTTP/1.1\r\nContent-Length: 5\r\nexpect: 100-Continue\r\n\r\n")))
        assertFalse(httpExpectsContinue(bytes("POST /x HTTP/1.1\r\nContent-Length: 5\r\n\r\n")))
        assertFalse(httpExpectsContinue(bytes("POST /x HTTP/1.1\r\nExpect: 100-continue\r\n")), "no whole head yet")
        assertFalse(httpExpectsContinue(bytes("POST /x HTTP/1.1\r\nExpect: something-else\r\n\r\n")))
        assertFalse(httpExpectsContinue(bytes("POST /x HTTP/1.0\r\nContent-Length: 5\r\nExpect: 100-continue\r\n\r\n")), "HTTP/1.0 ignores it")
    }
}
