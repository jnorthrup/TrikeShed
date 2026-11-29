package borg.trikeshed.lib

import borg.trikeshed.userspace.nio.ByteOrder
import borg.trikeshed.userspace.nio.platform.spi.PlatformCodec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The network-order accessors against the platform codec in big-endian, and the same bytes read back. */
class NetworkOrderTest {
    private val big = PlatformCodec.codec(ByteOrder.BIG_ENDIAN)

    @Test
    fun integersAgreeWithTheBigEndianCodec() {
        for (v in _l[Int.MIN_VALUE, -1, 0, 1, 0x01020304, 0x7F, 0x80, 0xFF, 0x100, Int.MAX_VALUE]) {
            val bytes = ByteArray(6)
            bytes.networkOrderSetIntAt(1, v)
            assertContentEquals(big.writeInt(v), bytes.copyOfRange(1, 5), "set $v")
            assertEquals(v, bytes.networkOrderGetIntAt(1), "get $v")
        }
        for (v in _l[Long.MIN_VALUE, -1L, 0L, 1L, 0x0102030405060708L, 0x80L, 0xFFL, 0x8000000000000000uL.toLong(), Long.MAX_VALUE]) {
            val bytes = ByteArray(10)
            bytes.networkOrderSetLongAt(1, v)
            assertContentEquals(big.writeLong(v), bytes.copyOfRange(1, 9), "set $v")
            assertEquals(v, bytes.networkOrderGetLongAt(1), "get $v")
        }
        for (v in _l[Short.MIN_VALUE, (-1).toShort(), 0.toShort(), 0x0102.toShort(), 0x80.toShort(), 0xFF.toShort(), Short.MAX_VALUE]) {
            val bytes = ByteArray(4)
            bytes.networkOrderSetShortAt(1, v)
            assertContentEquals(big.writeShort(v), bytes.copyOfRange(1, 3), "set $v")
            assertEquals(v, bytes.networkOrderGetShortAt(1), "get $v")
        }
    }

    @Test
    fun unsignedFloatingAndArrayFormsRoundTrip() {
        val bytes = ByteArray(64)
        bytes.networkOrderSetUIntAt(0, 0xFFFFFFFFu); assertEquals(0xFFFFFFFFu, bytes.networkOrderGetUIntAt(0))
        bytes.networkOrderSetULongAt(0, ULong.MAX_VALUE); assertEquals(ULong.MAX_VALUE, bytes.networkOrderGetULongAt(0))
        bytes.networkOrderSetUShortAt(0, 0xFFFF.toUShort()); assertEquals(0xFFFF.toUShort(), bytes.networkOrderGetUShortAt(0))
        bytes.networkOrderSetFloatAt(0, -1.5f); assertEquals(-1.5f, bytes.networkOrderGetFloatAt(0))
        bytes.networkOrderSetDoubleAt(0, Double.MIN_VALUE); assertEquals(Double.MIN_VALUE, bytes.networkOrderGetDoubleAt(0))
        bytes.networkOrderSetCharAt(0, '日'); assertEquals('日', bytes.networkOrderGetCharAt(0))
        bytes.networkOrderSetIntArrayAt(0, intArrayOf(Int.MIN_VALUE, 7, -1)); assertContentEquals(intArrayOf(Int.MIN_VALUE, 7, -1), bytes.networkOrderGetIntArrayAt(0, 3))
        bytes.networkOrderSetLongArrayAt(0, longArrayOf(Long.MIN_VALUE, 7L)); assertContentEquals(longArrayOf(Long.MIN_VALUE, 7L), bytes.networkOrderGetLongArrayAt(0, 2))
        bytes.networkOrderSetShortArrayAt(0, shortArrayOf(Short.MIN_VALUE, 7)); assertContentEquals(shortArrayOf(Short.MIN_VALUE, 7), bytes.networkOrderGetShortArrayAt(0, 2))
    }
}
