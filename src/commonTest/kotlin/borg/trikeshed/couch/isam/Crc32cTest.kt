package borg.trikeshed.couch.isam

import kotlin.test.*

/**
 * CRC32C (Castagnoli) on every form [crc32c] documents: the target's own, [Crc32C.compute], [Crc32C.software] (slicing-by-8) and
 * [Crc32C.bytewise], against the check value of the CRC catalogue and the four vectors RFC 3720 §B.4 prints.
 */
class Crc32cTest {
    private fun forms(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): List<Pair<String, Int>> = listOf(
        "crc32c" to crc32c(bytes, offset, length),
        "compute" to Crc32C.compute(bytes, offset, length),
        "software" to Crc32C.software(bytes, offset, length),
        "bytewise" to Crc32C.bytewise(bytes, offset, length),
    )

    private fun assertEveryForm(expected: Int, bytes: ByteArray, what: String) {
        for ((form, value) in forms(bytes)) assertEquals(expected, value, "$what by $form: want ${expected.toUInt().toString(16)}, got ${value.toUInt().toString(16)}")
    }

    @Test fun theCatalogueCheckValue() = assertEveryForm(0xE3069283.toInt(), "123456789".encodeToByteArray(), "123456789")

    @Test fun rfc3720ThirtyTwoZeroBytes() = assertEveryForm(0x8A9136AA.toInt(), ByteArray(32), "32 bytes of 00")

    @Test fun rfc3720ThirtyTwoOneBytes() = assertEveryForm(0x62A8AB43, ByteArray(32) { 0xFF.toByte() }, "32 bytes of ff")

    @Test fun rfc3720Ascending() = assertEveryForm(0x46DD794E, ByteArray(32) { it.toByte() }, "00 to 1f")

    @Test fun rfc3720Descending() = assertEveryForm(0x113FDB5C, ByteArray(32) { (31 - it).toByte() }, "1f to 00")

    @Test fun theEmptyRangeIsZero() = assertEveryForm(0, ByteArray(0), "no bytes")

    /** Lengths straddle the eight-byte step of [Crc32C.software]; offsets are not zero, so a form that ignores `offset` is caught. */
    @Test fun everyFormAgreesWithTheByteAtATimeReferenceOnEveryLengthAndOffset() {
        var state = 0x2545F491
        val data = ByteArray(4096 + 16) { state = state * 1103515245 + 12345; (state ushr 16).toByte() }
        for (offset in 0..9) for (length in (0..80) + listOf(255, 256, 257, 1023, 4096)) {
            val reference = Crc32C.bytewise(data, offset, length)
            for ((form, value) in forms(data, offset, length)) assertEquals(reference, value, "$form at offset $offset length $length")
        }
    }

    @Test fun aRangeInsideALargerArrayIsTheSameAsTheCopiedBytes() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        assertEquals(crc32c(data.copyOfRange(13, 211), 0, 198), crc32c(data, 13, 198))
    }
}
