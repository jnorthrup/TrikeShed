package borg.trikeshed.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Blender's header, block walk and SDNA struct catalog. */
class BlenderTest {
    private fun le32(v: Int): ByteArray = ByteArray(4) { k -> (v shr (8 * k)).toByte() }
    private fun le16(v: Int): ByteArray = ByteArray(2) { k -> (v shr (8 * k)).toByte() }
    private fun be32(v: Int): ByteArray = ByteArray(4) { k -> (v shr (8 * (3 - k))).toByte() }
    private fun be16(v: Int): ByteArray = ByteArray(2) { k -> (v shr (8 * (1 - k))).toByte() }
    private fun cstr(s: String): ByteArray = s.encodeToByteArray() + byteArrayOf(0)

    private fun block(code: String, data: ByteArray, pointerSize: Int = 8, sdnaIndex: Int = 0, count: Int = 1): ByteArray =
        code.padEnd(4, '\u0000').encodeToByteArray() + le32(data.size) + ByteArray(pointerSize) + le32(sdnaIndex) + le32(count) + data

    // SDNA: names x, y; types int, float; two structs: S {int x; float y} and T {int y}
    private val sdna: ByteArray =
        "SDNA".encodeToByteArray() +
            "NAME".encodeToByteArray() + le32(2) + cstr("x") + cstr("y") +
            "TYPE".encodeToByteArray() + le32(2) + cstr("int") + cstr("float") +
            "TLEN".encodeToByteArray() + le16(4) + le16(4) +
            "STRC".encodeToByteArray() + le32(2) +
            le16(0) + le16(2) + le16(0) + le16(0) + le16(1) + le16(1) +
            le16(1) + le16(1) + le16(0) + le16(1)

    private val file: ByteArray =
        "BLENDER-v305".encodeToByteArray() + block("OB", byteArrayOf(1, 2, 3, 4)) + block("DNA1", sdna)

    @Test
    fun notABlendIsNull() {
        assertNull(ByteArray(0).blend())
        assertNull("GIF89a".encodeToByteArray().blend())
        // a header with an unknown pointer size or endianness
        assertNull("BLENDER?x305".encodeToByteArray().blend())
    }

    @Test
    fun headerBlocksAndStructs() {
        val blend = file.blend()!!
        assertEquals(8, blend.header.pointerSize)
        assertEquals(false, blend.header.bigEndian)
        assertEquals("3.05", blend.header.version)
        assertEquals(listOf("OB", "DNA1"), blend.blocks.map { it.code })
        assertEquals(listOf(4, sdna.size), blend.blocks.map { it.size })
        assertEquals(listOf("x", "y"), blend.names)
        assertEquals(listOf("int", "float"), blend.types)
        // a struct is named by its SDNA type entry: the fixture's type list is int, float
        assertEquals(
            listOf(BlendStruct("int", listOf("int" to "x", "float" to "y")), BlendStruct("float", listOf("int" to "y"))),
            blend.structs,
        )
    }

    @Test
    fun bigEndianWithFourBytePointers() {
        val header = "BLENDER_V305".encodeToByteArray()
        fun block(code: String, data: ByteArray): ByteArray =
            code.padEnd(4, '\u0000').encodeToByteArray() + be32(data.size) + ByteArray(4) + be32(0) + be32(1) + data
        val body = "SDNA".encodeToByteArray() +
            "NAME".encodeToByteArray() + be32(1) + cstr("z") +
            "TYPE".encodeToByteArray() + be32(1) + cstr("long") +
            "TLEN".encodeToByteArray() + be16(8) +
            "STRC".encodeToByteArray() + be32(1) + be16(0) + be16(1) + be16(0) + be16(0)
        val blend = (header + block("DNA1", body)).blend()!!
        assertEquals(4, blend.header.pointerSize)
        assertTrue(blend.header.bigEndian)
        assertEquals(listOf("z"), blend.names)
        assertEquals(listOf(BlendStruct("long", listOf("long" to "z"))), blend.structs)
    }

    @Test
    fun aTruncatedBlockEndsTheWalk() {
        val cut = file.copyOf(file.size - 5)
        val blend = cut.blend()!!
        assertEquals(listOf("OB"), blend.blocks.map { it.code })
        assertTrue(blend.structs.isEmpty())
    }
}
