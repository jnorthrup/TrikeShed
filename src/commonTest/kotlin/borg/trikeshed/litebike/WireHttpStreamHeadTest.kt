package borg.trikeshed.litebike

import kotlin.test.*

/** Which writes open a stream: a head that names no length. A complete reply, a piece of a body and an event are not one. */
class WireHttpStreamHeadTest {
    private fun bytes(text: String) = text.encodeToByteArray()

    @Test fun anEventStreamHeadOpensAStream() =
        assertTrue(httpOpensStream(bytes("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\n\r\n")))

    @Test fun aChangesFeedHeadOpensAStream() =
        assertTrue(httpOpensStream(bytes("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nCache-Control: no-cache\r\nConnection: close\r\nAccess-Control-Allow-Origin: *\r\n\r\n")))

    @Test fun aHeadWithItsFirstEventInTheSameWriteOpensAStream() =
        assertTrue(httpOpensStream(bytes("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\ndata: 1\n\n")))

    @Test fun aReplyThatNamesItsLengthIsNotAStream() {
        assertFalse(httpOpensStream(bytes("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nContent-Type: application/json\r\n\r\n{}")))
        assertFalse(httpOpensStream(bytes("HTTP/1.1 200 OK\r\ncontent-length: 0\r\n\r\n")))
        assertFalse(httpOpensStream(bytes("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\n{}\r\n0\r\n\r\n")))
    }

    @Test fun anAnswerThatNeverHasABodyIsNotAStream() {
        assertFalse(httpOpensStream(bytes("HTTP/1.1 304 Not Modified\r\nCache-Control: no-cache\r\nConnection: close\r\nETag: \"a\"\r\n\r\n")))
        assertFalse(httpOpensStream(bytes("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")))
        assertFalse(httpOpensStream(bytes("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n")))
        assertTrue(httpOpensStream(bytes("HTTP/1.1 206 Partial Content\r\nContent-Type: video/mp4\r\n\r\n")))
    }

    @Test fun apieceOfABodyOrAnEventIsNotAStream() {
        assertFalse(httpOpensStream(bytes("data: {\"a\":1}\n\n")))
        assertFalse(httpOpensStream(bytes("{\"a\":1}\n")))
        assertFalse(httpOpensStream(bytes("HTTP is a protocol, and this is a line of a body that has no blank line")))
        assertFalse(httpOpensStream(ByteArray(0)))
    }
}
