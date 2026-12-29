package borg.trikeshed.host

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class SessionWireTest {
    @Test
    fun roundTrip() = runTest {
        val request = SessionMessage.Request("7", "echo \"hi\"\n")
        assertEquals(request, SessionWire.decode(SessionWire.encode(request)))
        val reply = SessionMessage.Reply("7", 0, "hi\n", "", "shell.run { argv = [ \"x\" ]; }")
        assertEquals(reply, SessionWire.decode(SessionWire.encode(reply)))
        assertEquals(SessionMessage.Reply(null, 2, "", "bad"), SessionWire.decode(SessionWire.encode(SessionMessage.Reply(null, 2, "", "bad"))))
    }

    @Test
    fun theServerRunsRequestsAndKeepsState() = runTest {
        val server = SessionServer()
        val first = SessionWire.decode(server.serve("""{"kind":"request","id":"1","text":"echo hi"}""")) as SessionMessage.Reply
        assertEquals(SessionMessage.Reply("1", 0, "hi\n", ""), first)
        server.serve("""{"kind":"request","id":"2","text":"cd /a"}""")
        val third = SessionWire.decode(server.serve("""{"kind":"request","id":"3","text":"pwd"}""")) as SessionMessage.Reply
        assertEquals("/a\n", third.out)
    }

    @Test
    fun thePendingExpressionTravels() = runTest {
        val server = SessionServer()
        val reply = SessionWire.decode(server.serve("""{"kind":"request","id":"1","text":"ls f"}""")) as SessionMessage.Reply
        assertNotNull(reply.pending)
        assertEquals("shell.run { argv = [ \"ls\" \"f\" ]; }", reply.pending)
    }

    @Test
    fun aReplyIsNotARequest() = runTest {
        val server = SessionServer()
        assertFailsWith<IllegalArgumentException> { server.serve("""{"kind":"reply","code":0}""") }
        assertFailsWith<IllegalArgumentException> { SessionWire.decode("nonsense") }
    }
}
