package borg.trikeshed.media

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** EBML's elements and WebM's header, timing and tracks. */
class WebMTest {
    fun vint(n: Int): ByteArray = when {
        n < 0x7f -> _a[(n or 0x80).toByte()]
        n < 0x3fff -> _a[((n shr 8) or 0x40).toByte(), n.toByte()]
        else -> _a[((n shr 16) or 0x20).toByte(), (n shr 8).toByte(), n.toByte()]
    }

    fun el(id: IntArray, payload: ByteArray): ByteArray {
        val code: Series<Byte> = id.toSeries() α { it.toByte() }
        return code.toArray() + vint(payload.size) + payload
    }

    fun uint(n: Int, length: Int = 1): ByteArray =
        ((0 until length).toSeries() α { k -> (n shr (8 * (length - 1 - k))).toByte() }).toArray()

    fun double8(d: Double): ByteArray {
        val bits = d.toBits()
        return ((0 until 8).toSeries() α { k -> (bits shr (8 * (7 - k))).toByte() }).toArray()
    }

    val header = el(_a[0x1A, 0x45, 0xDF, 0xA3], el(_a[0x42, 0x82], "webm".encodeToByteArray()))
    val info = el(
        _a[0x15, 0x49, 0xA9, 0x66],
        el(_a[0x2A, 0xD7, 0xB1], uint(1_000_000, 3)) +
            el(_a[0x44, 0x89], double8(1234.5)),
    )
    val tracks = el(
        _a[0x16, 0x54, 0xAE, 0x6B],
        el(
            _a[0xAE],
            el(_a[0xD7], uint(1)) + el(_a[0x83], uint(2)) +
                el(_a[0x86], "V_VP9".encodeToByteArray()) +
                el(_a[0x25, 0x86, 0x88], "VP9".encodeToByteArray()),
        ),
    )
    val segment = el(_a[0x18, 0x53, 0x80, 0x67], info + tracks)
    val file = header + segment

    @Test
    fun notEbmlIsNull() {
        assertNull("GIF89a".encodeToByteArray().webm())
        assertTrue(_a[0.toByte(), 0.toByte(), 0.toByte()].ebml().isEmpty())
        assertNull(ByteArray(0).webm())
    }

    @Test
    fun headerTimingAndTracks() {
        val webm = file.webm()!!
        assertEquals("webm", webm.docType)
        assertEquals(_l[0x1A45DFA3L, 0x18538067L], (webm.top α { it.id }).view.toList())
        assertEquals(1_000_000L, webm.timecodeScaleNs)
        assertEquals(1234.5, webm.duration)
        assertEquals(1234.5, webm.durationMs)
        assertEquals(1, webm.tracks.size)
        val track = webm.tracks[0]
        assertEquals(1L, track.number)
        assertEquals(2L, track.type)
        assertEquals("V_VP9", track.codecId)
        assertEquals("VP9", track.codecName)
    }

    @Test
    fun durationDefaultsToATimecodeOfOneMs() {
        val bare = header + el(_a[0x18, 0x53, 0x80, 0x67], el(_a[0x15, 0x49, 0xA9, 0x66], el(_a[0x44, 0x89], double8(2.0))))
        val webm = bare.webm()!!
        assertEquals(1_000_000L, webm.timecodeScaleNs)
        assertEquals(2.0, webm.durationMs)
    }

    @Test
    fun unknownSegmentSizeRunsToTheEnd() {
        val bytes = header + _a[0x18.toByte(), 0x53.toByte(), 0x80.toByte(), 0x67.toByte(), 0xFF.toByte()] + info + tracks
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
