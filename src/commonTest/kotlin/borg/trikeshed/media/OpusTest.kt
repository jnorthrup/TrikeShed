package borg.trikeshed.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Ogg's pages and Opus's headers. */
class OpusTest {
    private fun le32(v: Long): ByteArray = ByteArray(4) { k -> (v shr (8 * k)).toByte() }
    private fun le64(v: Long): ByteArray = ByteArray(8) { k -> (v shr (8 * k)).toByte() }

    private fun page(headerType: Int, granule: Long, serial: Long, sequence: Long, payload: ByteArray): ByteArray =
        "OggS".encodeToByteArray() + byteArrayOf(0, headerType.toByte()) + le64(granule) + le32(serial) +
            le32(sequence) + le32(0) + byteArrayOf(1, payload.size.toByte()) + payload

    private fun headPayload(channels: Int = 2, preSkip: Int = 312, rate: Long = 48000, gain: Int = 0, family: Int = 0): ByteArray =
        "OpusHead".encodeToByteArray() + byteArrayOf(1, channels.toByte()) +
            byteArrayOf((preSkip and 0xff).toByte(), ((preSkip shr 8) and 0xff).toByte()) +
            le32(rate) + byteArrayOf((gain and 0xff).toByte(), ((gain shr 8) and 0xff).toByte()) +
            byteArrayOf(family.toByte())

    private val serial = 0x1234L
    private val head = page(2, 0, serial, 0, headPayload())
    private val tags = page(0, 0, serial, 1, "OpusTags".encodeToByteArray() + le32(4) + "test".encodeToByteArray())
    private val audio = page(0, 48312, serial, 2, ByteArray(10))
    private val file = head + tags + audio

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
