package borg.trikeshed.pgwire

import borg.trikeshed.cursor.query.Catalog
import borg.trikeshed.cursor.query.PostgrestSurface
import kotlin.test.*

/** One backend session as bytes in, bytes out: what psql and every driver see, without a socket. */
class PgSessionTest {
    private class Frame(val type: Char, val body: ByteArray) {
        val text: String get() = body.decodeToString()
    }

    private fun frames(bytes: ByteArray): List<Frame> {
        val out = ArrayList<Frame>()
        var at = 0
        while (at < bytes.size) {
            val length = ((bytes[at + 1].toInt() and 255) shl 24) or ((bytes[at + 2].toInt() and 255) shl 16) or
                ((bytes[at + 3].toInt() and 255) shl 8) or (bytes[at + 4].toInt() and 255)
            out += Frame(bytes[at].toInt().toChar(), bytes.copyOfRange(at + 5, at + 1 + length))
            at += 1 + length
        }
        return out
    }

    private fun session(): PgSession = PgSession(PostgrestSurface(Catalog()), 1234, 5678)

    private fun PgSession.started(): PgSession = apply { receive(PgFrontend.Startup(mapOf("user" to "trikeshed", "database" to "trikeshed"))) }

    private fun types(bytes: ByteArray): String = frames(bytes).joinToString("") { it.type.toString() }

    @Test fun startupAnswersAuthenticationOkEveryReportedParameterTheKeyAndReady() {
        val reply = frames(session().receive(PgFrontend.Startup(mapOf("user" to "trikeshed", "database" to "trikeshed"))))
        assertEquals("R" + "S".repeat(PgSession.REPORTED.size) + "KZ", reply.joinToString("") { it.type.toString() })
        assertEquals('I', reply.last().body[0].toInt().toChar(), "idle, not in a transaction")
    }

    @Test fun aStartupForAnotherDatabaseIsFatalAndClosesTheSession() {
        val session = session()
        val reply = frames(session.receive(PgFrontend.Startup(mapOf("user" to "trikeshed", "database" to "elsewhere"))))
        assertEquals(listOf('E'), reply.map { it.type })
        assertTrue("3D000" in reply[0].text && "FATAL" in reply[0].text, reply[0].text)
        assertTrue(session.closed)
    }

    @Test fun anSslRequestIsRefusedWithN() {
        assertContentEquals("N".encodeToByteArray(), session().receive(PgFrontend.SslRequest))
    }

    @Test fun aSimpleQueryAnswersRowDescriptionDataRowCommandCompleteAndReady() {
        val reply = frames(session().started().receive(PgFrontend.Query("select 1 as one")))
        assertEquals("TDCZ", reply.joinToString("") { it.type.toString() })
        assertTrue("one" in reply[0].text)
        assertTrue(reply[1].text.endsWith("1"), reply[1].text)
        assertEquals("SELECT 1", reply[2].text.trimEnd('\u0000'))
    }

    @Test fun aSyntaxErrorIsAnErrorThenReadyAndTheSessionGoesOn() {
        val session = session().started()
        val failed = frames(session.receive(PgFrontend.Query("selct 1")))
        assertEquals("EZ", failed.joinToString("") { it.type.toString() })
        assertTrue("42601" in failed[0].text, failed[0].text)
        assertEquals("TDCZ", types(session.receive(PgFrontend.Query("select 2"))))
    }

    @Test fun anUnknownRelationIs42P01() {
        val reply = frames(session().started().receive(PgFrontend.Query("select * from nonexistent_table")))
        assertEquals("EZ", reply.joinToString("") { it.type.toString() })
        assertTrue("42P01" in reply[0].text, reply[0].text)
    }

    @Test fun anEmptyQueryAnswersEmptyQueryResponseThenReady() {
        assertEquals("IZ", types(session().started().receive(PgFrontend.Query("  "))))
    }

    @Test fun theExtendedProtocolBindsAParameterAsALiteral() {
        val session = session().started()
        val out = ArrayList<Frame>()
        out += frames(session.receive(PgFrontend.Parse("", "select \$1::int + 1 as r", IntArray(0))))
        out += frames(session.receive(PgFrontend.Bind("", "", IntArray(1) { 0 }, arrayOf<ByteArray?>("41".encodeToByteArray()), IntArray(0))))
        out += frames(session.receive(PgFrontend.Describe('P', "")))
        out += frames(session.receive(PgFrontend.Execute("", 0)))
        out += frames(session.receive(PgFrontend.Sync))
        assertEquals("12TDCZ", out.joinToString("") { it.type.toString() })
        assertTrue(out.first { it.type == 'D' }.text.endsWith("42"), "41 + 1")
    }

    @Test fun afterAnErrorTheExtendedMessagesAreSkippedUntilSync() {
        val session = session().started()
        assertEquals("1", types(session.receive(PgFrontend.Parse("", "select * from nonexistent_table", IntArray(0)))))
        assertEquals("E", types(session.receive(PgFrontend.Bind("", "nope", IntArray(0), emptyArray<ByteArray?>(), IntArray(0)))))
        assertEquals("", types(session.receive(PgFrontend.Execute("", 0))), "skipped, as pg skips")
        assertEquals("Z", types(session.receive(PgFrontend.Sync)))
        assertEquals("TDCZ", types(session.receive(PgFrontend.Query("select 3"))), "usable again")
    }

    @Test fun terminateClosesTheSession() {
        val session = session().started()
        assertFalse(session.closed)
        session.receive(PgFrontend.Terminate)
        assertTrue(session.closed)
    }
}
