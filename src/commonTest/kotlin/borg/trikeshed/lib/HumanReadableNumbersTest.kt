package borg.trikeshed.lib

import kotlin.test.Test
import kotlin.test.assertEquals

/** Byte counts written and read in IEC (1024) and SI (1000) units. */
class HumanReadableNumbersTest {
    private val kib = 1024L

    @Test
    fun unitsReadAsTheirPowerOf1024() {
        assertEquals(512.0, "512".readableUnitsToNumber())
        assertEquals(512.0, "512b".readableUnitsToNumber())
        assertEquals(1536.0, "1.5k".readableUnitsToNumber())
        assertEquals(2048.0, " 2 K ".readableUnitsToNumber())
        assertEquals(10485760.0, "10m".readableUnitsToNumber())
        assertEquals(1073741824.0, "1g".readableUnitsToNumber())
        assertEquals(1099511627776.0, "1t".readableUnitsToNumber())
        assertEquals(1125899906842624.0, "1p".readableUnitsToNumber())
        assertEquals(1152921504606846976.0, "1e".readableUnitsToNumber())
    }

    @Test
    fun unitsWithTheirByteLetterReadTheSame() {
        assertEquals(2048.0, "2kb".readableUnitsToNumber())
        assertEquals(10485760.0, "10MB".readableUnitsToNumber())
        assertEquals(1073741824.0, "1GB".readableUnitsToNumber())
        assertEquals(1099511627776.0, "1tb".readableUnitsToNumber())
    }

    @Test
    fun unitsReadAsTheirPowerOf1000WhenDecimal() {
        assertEquals(1500.0, "1.5k".readableUnitsToNumber(decimal = true))
        assertEquals(1e9, "1gb".readableUnitsToNumber(decimal = true))
        assertEquals(1e12, "1t".readableUnitsToNumber(decimal = true))
        assertEquals(1e15, "1p".readableUnitsToNumber(decimal = true))
        assertEquals(1e18, "1e".readableUnitsToNumber(decimal = true))
    }

    @Test
    fun iecCountsWriteTheirLargestUnit() {
        assertEquals("0 B", 0L.humanReadableByteCountIEC)
        assertEquals("1023 B", 1023L.humanReadableByteCountIEC)
        assertEquals("1.0 KiB", kib.humanReadableByteCountIEC)
        assertEquals("1.5 KiB", 1536L.humanReadableByteCountIEC)
        assertEquals("1.2 KiB", 1234L.humanReadableByteCountIEC)
        assertEquals("100.5 KiB", (100 * kib + 512).humanReadableByteCountIEC)
        assertEquals("1.0 MiB", (kib * kib).humanReadableByteCountIEC)
        assertEquals("1.0 GiB", (kib * kib * kib).humanReadableByteCountIEC)
        assertEquals("1.0 TiB", (kib * kib * kib * kib).humanReadableByteCountIEC)
        assertEquals("1.0 PiB", (kib * kib * kib * kib * kib).humanReadableByteCountIEC)
        assertEquals("1.0 EiB", (kib * kib * kib * kib * kib * kib).humanReadableByteCountIEC)
        assertEquals("1023.9 TiB", (kib * kib * kib * kib * kib - 1).humanReadableByteCountIEC)
        assertEquals("-1.5 KiB", (-1536L).humanReadableByteCountIEC)
        assertEquals("-8.0 EiB", Long.MIN_VALUE.humanReadableByteCountIEC)
    }

    @Test
    fun siCountsWriteSiUnits() {
        assertEquals("999 B", 999L.humanReadableByteCountSI)
        assertEquals("1.0 kB", 1000L.humanReadableByteCountSI)
        assertEquals("1.5 kB", 1500L.humanReadableByteCountSI)
        assertEquals("999.9 kB", 999_999L.humanReadableByteCountSI)
        assertEquals("1.0 MB", 1_000_000L.humanReadableByteCountSI)
        assertEquals("1.0 GB", 1_000_000_000L.humanReadableByteCountSI)
        assertEquals("-1.5 kB", (-1500L).humanReadableByteCountSI)
    }
}
