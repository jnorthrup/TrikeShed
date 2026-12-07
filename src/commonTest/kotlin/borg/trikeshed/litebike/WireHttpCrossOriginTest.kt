package borg.trikeshed.litebike

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** The pieces behind which page may read a reply (ledger row S51): see [JvmKanbanServerCrossOriginTest] for the replies themselves. */
class WireHttpCrossOriginTest {
    private fun request(vararg lines: String, body: String = "") = (lines.joinToString("\r\n") + "\r\n\r\n" + body).encodeToByteArray()

    @Test fun theOriginOfARequestIsReadFromItsHeadOnly() {
        assertNull(httpRequestOrigin(request("GET / HTTP/1.1", "Host: localhost")))
        assertEquals("http://localhost:8891", httpRequestOrigin(request("GET / HTTP/1.1", "Host: localhost", "Origin: http://localhost:8891")))
        assertEquals("https://evil.example", httpRequestOrigin(request("GET / HTTP/1.1", "ORIGIN:\t https://evil.example \t")))
        assertEquals("null", httpRequestOrigin(request("GET / HTTP/1.1", "origin:null")))
        assertNull(httpRequestOrigin(request("POST / HTTP/1.1", "Host: localhost", body = "Origin: http://localhost:1\r\n")), "a line of the body is not a header")
        assertNull(httpRequestOrigin(request("GET / HTTP/1.1", "X-Origin: http://localhost:1", "Originator: http://localhost:2")))
        assertEquals("http://localhost:3", httpRequestOrigin("GET / HTTP/1.1\r\nOrigin: http://localhost:3\r\n".encodeToByteArray()), "a head that is not whole yet")
    }

    @Test fun anOriginTheTransportPassesIsNamedAndEveryReplyVariesWithIt() {
        assertEquals("Access-Control-Allow-Origin: http://localhost:8891\r\nVary: Origin\r\n", httpCrossOriginLines("http://localhost:8891", null))
        assertEquals("Access-Control-Allow-Origin: http://tool.lan:5173\r\nVary: Origin\r\n", httpCrossOriginLines("http://tool.lan:5173", "http://other.lan, http://tool.lan:5173"))
        for (origin in listOf("https://evil.example", "null", "http://localhost.evil.example", "http://localhost:1\r\nSet-Cookie: x=y", null))
            assertEquals("Vary: Origin\r\n", httpCrossOriginLines(origin, null), origin.toString())
    }

    @Test fun aStreamHeadGetsTheDecisionOfTheTransportAndNotTheRoutes() {
        val body = "data: {\"seq\":1}\n\n"
        val head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\naccess-control-allow-origin: *\r\n\r\n"
        val chunk = (head + body).encodeToByteArray()
        fun rewritten(vararg lines: String) = httpCrossOriginHead(chunk, request("GET /api/vm/events HTTP/1.1", *lines), null).decodeToString()

        val loopback = rewritten("Origin: http://localhost:8891")
        assertEquals("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\n" +
            "Access-Control-Allow-Origin: http://localhost:8891\r\nVary: Origin\r\n\r\n$body", loopback)
        assertEquals("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nVary: Origin\r\n\r\n$body", rewritten("Origin: https://evil.example"))
        assertEquals("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nVary: Origin\r\n\r\n$body", rewritten("Host: localhost"))
    }

    @Test fun bytesThatDoNotOpenAHeadAreLeftAlone() {
        val piece = "data: {\"seq\":2}\n\n".encodeToByteArray()
        assertSame(piece, httpCrossOriginHead(piece, request("GET / HTTP/1.1", "Origin: https://evil.example"), null))
        val halfHead = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n".encodeToByteArray()
        assertContentEquals(halfHead, httpCrossOriginHead(halfHead, request("GET / HTTP/1.1"), null))
    }
}
