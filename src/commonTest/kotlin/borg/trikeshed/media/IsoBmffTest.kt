package borg.trikeshed.media

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

class IsoBmffTest {
    private fun box(type: String, payload: ByteArray): ByteArray {
        val size = 8 + payload.size
        return byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) +
            type.encodeToByteArray() + payload
    }

    private fun container(type: String, vararg kids: ByteArray): ByteArray =
        box(type, kids.fold(ByteArray(0)) { a, b -> a + b })

    private fun file(): ByteArray =
        box("ftyp", "isom".encodeToByteArray() + byteArrayOf(0, 0, 0, 0)) +
            container("moov", container("trak", box("abcd", ByteArray(0)))) +
            byteArrayOf(0, 0, 0) // a truncated tail

    @Test
    fun aTreeOfBoxesIsWalkedPreOrder() {
        val boxes = file().boxes()
        assertEquals(
            listOf("ftyp", "moov", "moov.trak", "moov.trak.abcd"),
            boxes.view.map { it.a.view.toList().joinToString(".") },
        )
        // a leaf is valued at its whole size, a container at its header only
        assertEquals(listOf(16.0, 8.0, 8.0, 8.0), boxes.view.map { it.b.sum })
    }

    @Test
    fun theBoxKeyIsTheShapeSignature() {
        assertEquals(listOf("ftyp", "moov", "trak", "abcd"), file().boxKey().view.toList())
    }

    @Test
    fun theTrieSumsUnderAPrefix() {
        val trie = file().boxTrie()
        assertEquals(16.0, trie[listOf("moov", "trak").toSeries()].sum) // the trak header and its child
        assertEquals(8.0, trie.leaf(listOf("moov", "trak").toSeries())?.sum) // only the trak box
        assertEquals(16.0, trie[listOf("ftyp").toSeries()].sum)
    }
}
