package borg.trikeshed.reiser4

import borg.trikeshed.lib.get
import borg.trikeshed.lib.size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class Reiser4KeyTest {
    private val k = Reiser4Key.of(locality = 1234, type = Reiser4ItemType.STAT_DATA, objectId = 5678, offset = 9)

    @Test
    fun theFieldsUnpack() {
        assertEquals(1234, k.locality)
        assertEquals(Reiser4ItemType.STAT_DATA, k.type)
        assertEquals(5678, k.objectId)
        assertEquals(9, k.offset)
        assertEquals("(1234:1:5678:9)", k.toString())
    }

    @Test
    fun theOrderIsLocalityThenTypeThenObjectidThenOffset() {
        val base = Reiser4Key.of(1, Reiser4ItemType.BODY, 2, 3)
        assertTrue(base < Reiser4Key.of(2, Reiser4ItemType.FILE_NAME, 0, 0))
        // the type sorts by its bits: STAT_DATA (1) before BODY (4)
        assertTrue(Reiser4Key.of(1, Reiser4ItemType.STAT_DATA, 0, 0) < base)
        assertTrue(base < Reiser4Key.of(1, Reiser4ItemType.BODY, 3, 0))
        assertTrue(base < Reiser4Key.of(1, Reiser4ItemType.BODY, 2, 4))
        assertEquals(0, base.compareTo(Reiser4Key.of(1, Reiser4ItemType.BODY, 2, 3)))
    }

    @Test
    fun theOrderIsUnsigned() {
        // 0xFFFF_FFFF_FFFF_FFFF is the largest offset, though as a signed long it is -1
        val big = Reiser4Key.of(0, Reiser4ItemType.BODY, 0, -1L)
        val one = Reiser4Key.of(0, Reiser4ItemType.BODY, 0, 1)
        assertTrue(big > one)
        assertEquals(-1L, big.offset) // the field itself is the signed read
    }

    @Test
    fun aKeyIsTwentyFourBytes() {
        assertEquals(Reiser4Key.KEY_BYTES, k.bytes.size)
        assertFailsWith<IllegalArgumentException> { Reiser4Key(k.bytes[0 until 16]) }
    }

    @Test
    fun aLargeKeyIsThirtyTwoBytesWithAnOrderingElement() {
        val big = Reiser4Key.of(41, Reiser4ItemType.STAT_DATA, 42, 7, large = true, ordering = 5)
        assertEquals(Reiser4Key.LARGE_KEY_BYTES, big.bytes.size)
        assertTrue(big.large)
        assertEquals(41, big.locality)
        assertEquals(Reiser4ItemType.STAT_DATA, big.type)
        assertEquals(5, big.ordering)
        assertEquals(42, big.objectId)
        assertEquals(7, big.offset)
        assertFalse(k.large)
        assertEquals(0, k.ordering)
    }

    @Test
    fun aLargeKeyOrdersByOrderingBetweenTypeAndObjectid() {
        val a = Reiser4Key.of(1, Reiser4ItemType.BODY, 999, 999, large = true, ordering = 1)
        val b = Reiser4Key.of(1, Reiser4ItemType.BODY, 0, 0, large = true, ordering = 2)
        assertTrue(a < b)
        assertTrue(Reiser4Key.of(1, Reiser4ItemType.BODY, 5, 1, large = true) < Reiser4Key.of(1, Reiser4ItemType.BODY, 5, 2, large = true))
        assertTrue(Reiser4Key.of(1, Reiser4ItemType.BODY, 5, -1L, large = true) > Reiser4Key.of(1, Reiser4ItemType.BODY, 5, 1, large = true))
    }

    @Test
    fun keysOfDifferentWidthsAreNotComparable() {
        assertFailsWith<IllegalArgumentException> { k.compareTo(Reiser4Key.of(1, Reiser4ItemType.BODY, 2, 3, large = true)) }
    }
}
