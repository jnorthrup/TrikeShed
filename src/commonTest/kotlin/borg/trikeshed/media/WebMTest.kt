package borg.trikeshed.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** EBML's elements and WebM's header, timing and tracks. */
class WebMTest {
    private fun vint(n: Int): ByteArray = when {
        n < 0x7f -> byteArrayOf((n or 0x80).toByte())
        n < 0x3fff -> byteArrayOf(((n shr 8) or 0x40).toByte(), n.toByte())
        else -> byteArrayOf(((n shr 16) or 0x20).toByte(), (n shr 8).toByte(), n.toByte())
    }

    private fun el(id: IntArray, payload: ByteArray): ByteArray =
        id.map { it.toByte() }.toByteArray() + vint(payload.size) + payload

    private fun uint(n: Int, length: Int = 1): ByteArray =
        ByteArray(length) { k -> (n shr (8 * (length - 1 - k))).toByte() }

    private fun double8(d: Double): ByteArray {
        val bits = d.toBits()
        return ByteArray(8) { k -> (bits shr (8 * (7 - k))).toByte() }
    }

    private val header = el(intArrayOf(0x1A, 0x45, 0xDF, 0xA3), el(intArrayOf(0x42, 0x82), "webm".encodeToByteArray()))
    private val info = el(
        intArrayOf(0x15, 0x49, 0xA9, 0x66),
        el(intArrayOf(0x2A, 0xD7, 0xB1), uint(1_000_000, 3)) +
            el(intArrayOf(0x44, 0x89), double8(1234.5)),
    )
    private val tracks = el(
        intArrayOf(0x16, 0x54, 0xAE, 0x6B),
        el(
            intArrayOf(0xAE),
            el(intArrayOf(0xD7), uint(1)) + el(intArrayOf(0x83), uint(2)) +
                el(intArrayOf(0x86), "V_VP9".encodeToByteArray()) +
                el(intArrayOf(0x25, 0x86, 0x88), "VP9".encodeToByteArray()),
        ),
    )
    private val segment = el(intArrayOf(0x18, 0x53, 0x80, 0x67), info + tracks)
    private val file = header + segment

    @Test
    fun notEbmlIsNull() {
        assertNull("GIF89a".encodeToByteArray().webm())
        assertTrue(byteArrayOf(0, 0, 0).ebml().isEmpty())
        assertNull(ByteArray(0).webm())
    }

    @Test
    fun headerTimingAndTracks() {
        val webm = file.webm()!!
        assertEquals("webm", webm.docType)
        assertEquals(listOf(0x1A45DFA3L, 0x18538067L), webm.top.map { it.id })
        assertEquals(1_000_000L, webm.timecodeScaleNs)
        assertEquals(1234.5, webm.duration)
        assertEquals(1234.5, webm.durationMs)
        assertEquals(1, webm.tracks.size)
        val track = webm.tracks.single()
        assertEquals(1L, track.number)
        assertEquals(2L, track.type)
        assertEquals("V_VP9", track.codecId)
        assertEquals("VP9", track.codecName)
    }

    @Test
    fun durationDefaultsToATimecodeOfOneMs() {
        val bare = header + el(intArrayOf(0x18, 0x53, 0x80, 0x67), el(intArrayOf(0x15, 0x49, 0xA9, 0x66), el(intArrayOf(0x44, 0x89), double8(2.0))))
        val webm = bare.webm()!!
        assertEquals(1_000_000L, webm.timecodeScaleNs)
        assertEquals(2.0, webm.durationMs)
    }

    @Test
    fun unknownSegmentSizeRunsToTheEnd() {
        val bytes = header + byteArrayOf(0x18.toByte(), 0x53.toByte(), 0x80.toByte(), 0x67.toByte(), 0xFF.toByte()) + info + tracks
        val webm = bytes.webm()!!
        assertEquals(1234.5, webm.duration)
        assertEquals(1, webm.tracks.size)
    }

    @Test
    fun aTruncatedFileKeepsWhatWasSeen() {
        // cut inside the Tracks element's id: the header and Info are read, no track is
        val webm = file.copyOf(file.size - tracks.size + 2).webm()!!
        assertEquals("webm", webm.docType)
        assertEquals(1234.5, webm.duration)
        assertTrue(webm.tracks.isEmpty())
    }
}
