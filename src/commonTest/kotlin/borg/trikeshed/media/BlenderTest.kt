package borg.trikeshed.media

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Blender's header, block walk and SDNA struct catalog. */
class BlenderTest {
    fun le32(v: Int): ByteArray = ((0 until 4).toSeries() α { k -> (v shr (8 * k)).toByte() }).toArray()
    fun le16(v: Int): ByteArray = ((0 until 2).toSeries() α { k -> (v shr (8 * k)).toByte() }).toArray()
    fun be32(v: Int): ByteArray = ((0 until 4).toSeries() α { k -> (v shr (8 * (3 - k))).toByte() }).toArray()
    fun be16(v: Int): ByteArray = ((0 until 2).toSeries() α { k -> (v shr (8 * (1 - k))).toByte() }).toArray()
    fun cstr(s: String): ByteArray = s.encodeToByteArray() + _a[0.toByte()]

    fun block(code: String, data: ByteArray, pointerSize: Int = 8, sdnaIndex: Int = 0, count: Int = 1): ByteArray =
        code.padEnd(4, '\u0000').encodeToByteArray() + le32(data.size) + ByteArray(pointerSize) + le32(sdnaIndex) + le32(count) + data

    // SDNA: names x, y; types int, float; two structs: S {int x; float y} and T {int y}
    val sdna: ByteArray =
        "SDNA".encodeToByteArray() +
            "NAME".encodeToByteArray() + le32(2) + cstr("x") + cstr("y") +
            "TYPE".encodeToByteArray() + le32(2) + cstr("int") + cstr("float") +
            "TLEN".encodeToByteArray() + le16(4) + le16(4) +
            "STRC".encodeToByteArray() + le32(2) +
            le16(0) + le16(2) + le16(0) + le16(0) + le16(1) + le16(1) +
            le16(1) + le16(1) + le16(0) + le16(1)

    val file: ByteArray =
        "BLENDER-v305".encodeToByteArray() + block("OB", _a[1.toByte(), 2.toByte(), 3.toByte(), 4.toByte()]) + block("DNA1", sdna)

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
        assertEquals(BlendPointer.EIGHT, blend.header.pointer)
        assertEquals(BlendEndian.LITTLE, blend.header.endian)
        assertEquals("3.05", blend.header.version)
        assertEquals(_l["OB", "DNA1"], (blend.blocks α { it.code }).view.toList())
        assertEquals(_l[4, sdna.size], (blend.blocks α { it.size }).view.toList())
        assertEquals(_l["x", "y"], blend.names.view.toList())
        assertEquals(_l["int", "float"], blend.types.view.toList())
        // a struct is named by its SDNA type entry: the fixture's type list is int, float
        assertEquals(2, blend.structs.size)
        assertEquals("int", blend.structs[0].type)
        assertEquals(_l["int x", "float y"], blend.structs[0].fields.view.map { it.a + " " + it.b })
        assertEquals("float", blend.structs[1].type)
        assertEquals(_l["int y"], blend.structs[1].fields.view.map { it.a + " " + it.b })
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
        assertEquals(BlendPointer.FOUR, blend.header.pointer)
        assertEquals(BlendEndian.BIG, blend.header.endian)
        assertEquals(_l["z"], blend.names.view.toList())
        assertEquals(_l["long"], blend.structs.view.map { it.type })
    }

    @Test
    fun aTruncatedBlockEndsTheWalk() {
        val cut = file.copyOf(file.size - 5)
        val blend = cut.blend()!!
        assertEquals(_l["OB"], (blend.blocks α { it.code }).view.toList())
        assertTrue(blend.structs.isEmpty())
    }
}
