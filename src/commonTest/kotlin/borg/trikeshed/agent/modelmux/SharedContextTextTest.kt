package borg.trikeshed.agent.modelmux

import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Shared context pins documents by their exact bytes, so a document that is not exact UTF-8 text can neither be pinned nor acquired. */
class SharedContextTextTest {
    private val notText = listOf(
        byteArrayOf(0xC3.toByte()),                                  // a truncated two-byte sequence
        byteArrayOf(0xC0.toByte(), 0xAF.toByte()),                   // an overlong encoding
        byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),    // a surrogate encoded in UTF-8
        byteArrayOf(0xFF.toByte(), 0x41),
    )

    @Test fun aDocumentThatIsNotExactUtf8TextCannotBePinned() {
        for (bytes in notText) assertFailsWith<ManifestFormatException>(bytes.joinToString()) { ManifestDocument.of("x.bin", bytes) }
        for (text in listOf("", "plain\n", "caf\u00e9 \u2603 \ud83d\ude00\n", "\ufeffbyte order mark\n", "crlf\r\nnul\u0000inside\n"))
            assertEquals("ok.txt", ManifestDocument.of("ok.txt", text.encodeToByteArray()).name, "valid text of any shape is pinned: $text")
    }

    @Test fun aPeerCannotSmuggleNonTextIntoASnapshot() = runTest {
        // A peer need not build its manifest with this builder, so the reader checks again.
        val bad = notText[3]
        val manifest = BreadcrumbContextManifest.of("team/a", "policy-1", "mallory", emptyList(),
            listOf(ManifestDocument("blob.txt", ContentId.of(bad), ManifestDocument.spineOf(bad))))
        val cas = CasStore.inMemory()
        cas.put(manifest.encode()); cas.put(bad)
        val refused = assertFailsWith<ContextBlockException> {
            SharedContext(cas, null, ContextReadPolicy(allowedScopes = setOf("team/a"))).acquire(manifest.cid, "team/a")
        }
        assertEquals(ContextRejection.NOT_TEXT, refused.reason)
    }
}
