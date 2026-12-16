package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Reiser4DiskTest {
    @Test
    fun wordsAreLittleEndianAndUnsigned() {
        val b = byteArrayOf(0x01, 0x80.toByte(), 0xff.toByte()).toSeries()
        assertEquals(0x8001, b.u16le(0))
        assertEquals(0xff80, b.u16le(1))
        assertEquals(255, b.u8(2))
    }

    @Test
    fun aFieldIsABoundedSlice() {
        val raw = byteArrayOf(1, 2, 3, 4)
        val f = raw.toSeries().field(1, 2)
        assertEquals(2, f.size)
        assertEquals(2.toByte(), f[0])
        assertFailsWith<IllegalArgumentException> { raw.toSeries().field(3, 2) }
        assertFailsWith<IllegalArgumentException> { raw.toSeries().field(-1, 2) }
    }

    @Test
    fun aMagicIncludesItsTerminator() {
        val b = "ReIsEr4".encodeToByteArray().toSeries()
        assertFalse(b.hasMagic(0, byteArrayOf(0x52, 0x65, 0x49, 0x73, 0x45, 0x72, 0x34, 0)))
        assertTrue(b.hasMagic(0, byteArrayOf(0x52, 0x65)))
    }

    @Test
    fun theItemHeaderTableSitsAtTheNodeEnd() {
        assertEquals(30, ih40Bytes(24))
        assertEquals(38, ih40Bytes(32))
        assertEquals(512 - 30, ih40At(512, 0, 24))
        assertEquals(512 - 90, ih40At(512, 2, 24))
        assertEquals(512 - 76, ih40At(512, 1, 32))
        for (keyBytes in listOf(24, 32)) {
            val raw = nodeRecord(Reiser4NodeKind.NODE40, listOf("xy", "z"), keyBytes = keyBytes).toSeries()
            val at = ih40At(512, 1, keyBytes)
            assertEquals(30, raw.ih40Offset(at, keyBytes))
            assertEquals(0, raw.ih40Flags(at, keyBytes))
            assertEquals(8, raw.ih40PluginId(at, keyBytes))
            assertEquals(1L, raw.ih40Key(at, keyBytes).locality)
            assertEquals(keyBytes, raw.ih40Key(at, keyBytes).bytes.size)
        }
    }
}
