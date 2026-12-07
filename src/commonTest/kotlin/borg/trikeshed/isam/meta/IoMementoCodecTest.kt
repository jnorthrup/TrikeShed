package borg.trikeshed.isam.meta

import borg.trikeshed.isam.meta.IOMemento.*
import borg.trikeshed.lib.*
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Each IOMemento writes a value to bytes and reads the same value back, in the width it declares. */
class IoMementoCodecTest {
    private val samples: Map<IOMemento, List<Any?>> = mapOf(
        IoBoolean to _l[true, false],
        IoByte to _l[Byte.MIN_VALUE, (-1).toByte(), 0.toByte(), 1.toByte(), Byte.MAX_VALUE],
        IoUByte to _l[0.toUByte(), 1.toUByte(), 127.toUByte(), 128.toUByte(), 255.toUByte()],
        IoShort to _l[Short.MIN_VALUE, (-1).toShort(), 0.toShort(), 0x0102.toShort(), Short.MAX_VALUE],
        IoUShort to _l[0.toUShort(), 1.toUShort(), 0x7FFF.toUShort(), 0x8000.toUShort(), 0xFFFF.toUShort()],
        IoInt to _l[Int.MIN_VALUE, -1, 0, 0x01020304, Int.MAX_VALUE],
        IoUInt to _l[0u, 1u, 0x7FFFFFFFu, 0x80000000u, 0xFFFFFFFFu],
        IoLong to _l[Long.MIN_VALUE, -1L, 0L, 0x0102030405060708L, Long.MAX_VALUE],
        IoULong to _l[0uL, 1uL, 0x7FFFFFFFFFFFFFFFuL, 0x8000000000000000uL, ULong.MAX_VALUE],
        IoFloat to _l[0f, -0f, 1.5f, Float.MIN_VALUE, Float.MAX_VALUE, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY],
        IoDouble to _l[0.0, -0.0, 1.5, Double.MIN_VALUE, Double.MAX_VALUE, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY],
        IoLocalDate to _l[LocalDate(1970, 1, 1), LocalDate(2026, 11, 27), LocalDate(1900, 1, 1), LocalDate(9999, 12, 31), LocalDate(-1, 1, 1)],
        IoInstant to _l[Instant.fromEpochSeconds(0, 0), Instant.fromEpochSeconds(-1, 999_999_999), Instant.fromEpochSeconds(1795798257, 123456789)],
    )

    @Test
    fun fixedWidthValuesRoundTripInTheirDeclaredWidth() {
        for ((memento, values) in samples) for (value in values) {
            val bytes = memento.createEncoder(1)(value)
            assertEquals(memento.networkSize, bytes.size, "$memento width of $value")
            val decoded = memento.createDecoder(bytes.size)(bytes)
            // Kotlin/JS keeps a Float as a Double and does not round a Float constant: Float.MIN_VALUE is 1.4e-45 there, not the float of bits 1, so floats meet by their bits.
            if (value is Float && decoded is Float) assertEquals(value.toRawBits(), decoded.toRawBits(), "$memento $value")
            else assertEquals(value, decoded, "$memento $value")
        }
    }

    @Test
    fun everyFixedWidthMementoHasSamples() {
        val fixed = IOMemento.entries.filter { it.networkSize != null }.toSet()
        assertEquals(fixed, samples.keys)
    }

    @Test
    fun variableWidthValuesRoundTrip() {
        for (text in _l["", "abc", "é😀 text"]) {
            assertEquals(text, IoString.createDecoder(0)(IoString.createEncoder(0)(text)))
            assertEquals(text, (IoCharSeries.createDecoder(0)(IoCharSeries.createEncoder(0)(text.toSeries())) as Series<Char>).asString())
        }
        for (bytes in _l[byteArrayOf(), byteArrayOf(1, 2, 3), byteArrayOf(-1, 0, 127)]) {
            for (memento in _l[IoByteArray, IoArray, IoObject]) {
                assertContentEquals(bytes, memento.createDecoder(0)(memento.createEncoder(0)(bytes)) as ByteArray, "$memento")
            }
        }
        assertEquals(0, IoNothing.createEncoder(0)(null).size)
    }

    @Test
    fun integersAreWrittenNetworkEndian() {
        assertContentEquals(byteArrayOf(1, 2, 3, 4), IoInt.createEncoder(0)(0x01020304))
        assertContentEquals(byteArrayOf(1, 2), IoShort.createEncoder(0)(0x0102.toShort()))
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), IoLong.createEncoder(0)(0x0102030405060708L))
        assertContentEquals(byteArrayOf(0x3F, -0x80, 0, 0), IoFloat.createEncoder(0)(1.0f))
    }

    @Test
    fun textParsesToTheTypeTheMementoReads() {
        assertEquals(true, IoBoolean.fromChars("true".toSeries()))
        assertEquals(-7L, IoLong.fromChars("-7".toSeries()))
        assertEquals(200.toUByte(), IoUByte.fromChars("200".toSeries()))
        assertEquals(2.5, IoDouble.fromChars("2.5".toSeries()))
        assertTrue(IoInt.fromChars("42".toSeries()) is Int)
    }
}
