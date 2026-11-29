package borg.trikeshed.forge.server

import borg.trikeshed.btrfs.BtrfsReflinkStore
import borg.trikeshed.btrfs.FilesystemTypeProbe
import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reifyStrict
import borg.trikeshed.reflink.InMemoryReferenceCounter
import borg.trikeshed.userspace.nio.channels.spi.JvmProcessOperations
import borg.trikeshed.userspace.nio.file.spi.InMemoryFileOperations
import kotlinx.coroutines.runBlocking
import kotlin.test.*

/** The CAS wire reads a JSON request body as a JSON decoder would, and answers JSON (RFC 8259) whatever a cid or a path holds. */
class CasReflinkWireJsonTest {
    private val wire = CasReflinkWire(
        BtrfsReflinkStore("/mem/cas", InMemoryFileOperations(), JvmProcessOperations(), InMemoryReferenceCounter(), FilesystemTypeProbe { BtrfsReflinkStore.BTRFS }),
        "/mem/cas",
    )
    private val absentCid = "sha256:" + "ab".repeat(32)
    private val path = "caf\u00e9/\"quoted\" \\ slash\ttab\nnext/\u2603"

    private fun post(route: String, body: String): Map<*, *> = runBlocking {
        val frame = "POST $route HTTP/1.1\r\nContent-Length: ${body.encodeToByteArray().size}\r\n\r\n$body"
        val response = assertNotNull(wire.route("POST", route, frame.encodeToByteArray()))
        assertTrue(response.body.none { it.code < 0x20 }, "a raw control character in a JSON string is not JSON: ${response.body}")
        reifyStrict(response.body) as Map<*, *>
    }

    @Test fun aMaterializePathIsReadWhateverEncoderWroteIt() {
        // the cid is absent from the store, so the answer is a refusal that still names the target it resolved from the path
        val standard = post("/api/cas/materialize", jsonOf(mapOf("cid" to absentCid, "topic" to "wiki", "path" to path)))
        assertEquals("/mem/wiki/$path", standard["target"])
        // an encoder that escapes everything outside ASCII (Python's json.dumps by default) writes \u00e9 and \u2603
        val ascii = post("/api/cas/materialize",
            """{"cid": "$absentCid", "topic": "wiki", "path": "caf\u00e9/\"quoted\" \\ slash\ttab\nnext/\u2603"}""")
        assertEquals("/mem/wiki/$path", ascii["target"])
    }

    @Test fun aRefusalNamingAnAwkwardCidIsJson() {
        val awkward = "bad\tcid \u001b[0m \"q\" \\"
        val answer = post("/api/cas/materialize", jsonOf(mapOf("cid" to awkward, "path" to "x")))
        assertEquals("bad_cid", answer["error"])
        assertEquals(awkward, answer["cid"])
    }
}
