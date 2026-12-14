package borg.trikeshed.media

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Ogg's pages and Opus's headers. */
class OpusTest {
    fun le32(v: Long): ByteArray = ((0 until 4).toSeries() α { k -> (v shr (8 * k)).toByte() }).toArray()
    fun le64(v: Long): ByteArray = ((0 until 8).toSeries() α { k -> (v shr (8 * k)).toByte() }).toArray()

    fun page(headerType: Int, granule: Long, serial: Long, sequence: Long, payload: ByteArray): ByteArray =
        "OggS".encodeToByteArray() + _a[0.toByte(), headerType.toByte()] + le64(granule) + le32(serial) +
            le32(sequence) + le32(0) + _a[1.toByte(), payload.size.toByte()] + payload

    fun headPayload(channels: Int = 2, preSkip: Int = 312, rate: Long = 48000, gain: Int = 0, family: Int = 0): ByteArray =
        "OpusHead".encodeToByteArray() + _a[1.toByte(), channels.toByte()] +
            _a[(preSkip and 0xff).toByte(), ((preSkip shr 8) and 0xff).toByte()] +
            le32(rate) + _a[(gain and 0xff).toByte(), ((gain shr 8) and 0xff).toByte()] +
            _a[family.toByte()]

    val serial = 0x1234L
    val head = page(2, 0, serial, 0, headPayload())
    val tags = page(0, 0, serial, 1, "OpusTags".encodeToByteArray() + le32(4) + "test".encodeToByteArray())
    val audio = page(0, 48312, serial, 2, ByteArray(10))
    val file = head + tags + audio

    @Test
    fun notOggOpusIsNull() {
        assertNull(ByteArray(0).opus())
        assertNull("GIF89a".encodeToByteArray().opus())
        // an Ogg stream that is not Opus
        assertNull(page(2, 0, 1, 0, "vorbis".encodeToByteArray()).opus())
    }

    @Test
    fun headTagsAndLength() {
        val opus = file.opus()!!
        assertEquals(2, opus.channels)
        assertEquals(312, opus.preSkip)
        assertEquals(48000L, opus.inputSampleRate)
        assertEquals(0, opus.outputGain)
        assertEquals(0, opus.mappingFamily)
        assertEquals(serial, opus.serial)
        assertEquals(3, opus.pages)
        assertEquals(48312L, opus.lastGranule)
        assertEquals(48000L, opus.samples)
    }

    @Test
    fun gainIsSigned() {
        val negative = page(2, 0, serial, 0, headPayload(gain = -256)).opus()!!
        assertEquals(-256, negative.outputGain)
    }

    @Test
    fun aTruncatedPageEndsTheWalk() {
        val cut = file.copyOf(file.size - 3)
        val opus = cut.opus()!!
        assertEquals(2, opus.pages)
        assertEquals(0L, opus.lastGranule)
    }
}
