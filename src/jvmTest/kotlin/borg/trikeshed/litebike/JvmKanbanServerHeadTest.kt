package borg.trikeshed.litebike

import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.test.*

/** What a reply says about the connection it leaves on: [ConnectionRegistry.write] closes the socket after every non-stream reply. */
class JvmKanbanServerHeadTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private fun headOf(resp: WireHttpResponse): List<String> = runBlocking {
        var wire = ByteArray(0)
        val message = LitebikeListenerElement.ChannelMessage(0u, 1L, ByteArray(0), { wire = it })
        JvmKanbanServer(stateDir = directory.toFile()).answer(message, resp)
        wire.decodeToString().substringBefore("\r\n\r\n").split("\r\n")
    }

    @Test fun everyReplyAnnouncesTheCloseTheRegistryMakes() {
        val head = headOf(WireHttpResponse(200, "{}"))
        assertEquals("HTTP/1.1 200 OK", head.first())
        assertEquals(1, head.count { it.equals("Connection: close", ignoreCase = true) }, head.toString())
    }

    @Test fun aRouteThatNamesItsOwnConnectionIsNotContradicted() {
        val head = headOf(WireHttpResponse(200, "{}", headers = mapOf("connection" to "keep-alive")))
        assertEquals(listOf("connection: keep-alive"), head.filter { it.startsWith("connection", ignoreCase = true) })
    }
}
