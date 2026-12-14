package borg.trikeshed.media

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** WebP's RIFF container and the canvas fields of each image chunk. */
class WebPTest {
    fun le32(v: Int): ByteArray =
        _a[(v and 0xff).toByte(), ((v shr 8) and 0xff).toByte(), ((v shr 16) and 0xff).toByte(), ((v shr 24) and 0xff).toByte()]

    fun chunk(fourCC: String, payload: ByteArray): ByteArray =
        fourCC.encodeToByteArray() + le32(payload.size) + payload

    /** A RIFF/WEBP file: each chunk padded to even, the RIFF size the bytes after it. */
    fun riff(vararg chunks: ByteArray): ByteArray {
        val body = chunks.fold(ByteArray(0)) { a, c -> a + c + (if (c.size % 2 == 1) _a[0.toByte()] else ByteArray(0)) }
        return "RIFF".encodeToByteArray() + le32(4 + body.size) + "WEBP".encodeToByteArray() + body
    }

    @Test
    fun notAWebPIsNull() {
        assertNull("GIF89a".encodeToByteArray().webp())
        assertNull(ByteArray(0).webp())
        assertNull(("RIFF" + le32(10) + "AVI ").encodeToByteArray().webp())
    }

    @Test
    fun losslessCanvasFromVp8l() {
        // 14 bits width-1, 14 bits height-1, 1 bit alpha
        val bits = 2 or (4 shl 14) or (1 shl 28)
        val info = riff(chunk("VP8L", _a[0x2f.toByte()] + le32(bits))).webp()!!
        assertEquals(3, info.width)
        assertEquals(5, info.height)
        assertTrue(info.alpha)
        assertFalse(info.animated)
        assertEquals(_l["VP8L"], (info.chunks α { it.fourCC }).view.toList())
    }

    @Test
    fun lossyCanvasFromVp8() {
        // frame tag, start code, then 14-bit width and height (little endian, 2 high bits scale)
        val payload = _a[0.toByte(), 0.toByte(), 0.toByte(), 0x9d.toByte(), 0x01.toByte(), 0x2a.toByte(), 64.toByte(), 1.toByte(), 0xf0.toByte(), 0.toByte()]
        val info = riff(chunk("VP8 ", payload)).webp()!!
        assertEquals(320, info.width)
        assertEquals(240, info.height)
        assertFalse(info.alpha)
    }

    @Test
    fun extendedCanvasFlagsAndChunks() {
        val flags = WEBP_ALPHA_FLAG or WEBP_ANIMATION_FLAG // alpha, animation
        val canvas = _a[flags.toByte(), 0.toByte(), 0.toByte(), 0.toByte()] +
            _a[(640 - 1).toByte(), ((640 - 1) shr 8).toByte(), ((640 - 1) shr 16).toByte()] +
            _a[(480 - 1).toByte(), ((480 - 1) shr 8).toByte(), ((480 - 1) shr 16).toByte()]
        val info = riff(chunk("VP8X", canvas), chunk("ANIM", ByteArray(6))).webp()!!
        assertEquals(640, info.width)
        assertEquals(480, info.height)
        assertTrue(info.alpha)
        assertTrue(info.animated)
        assertEquals(_l["VP8X", "ANIM"], (info.chunks α { it.fourCC }).view.toList())
    }

    @Test
    fun animChunkAloneIsAnimated() {
        val info = riff(chunk("ANIM", ByteArray(6))).webp()!!
        assertTrue(info.animated)
        assertEquals(0, info.width)
    }

    @Test
    fun aTruncatedChunkEndsTheWalk() {
        // the chunk says 100 bytes; the file holds 4
        val bytes = "RIFF".encodeToByteArray() + le32(4 + 8 + 4) + "WEBP".encodeToByteArray() +
            "VP8L".encodeToByteArray() + le32(100) + _a[0x2f.toByte(), 0.toByte(), 0.toByte(), 0.toByte()]
        val info = bytes.webp()!!
        assertTrue(info.chunks.isEmpty())
        assertEquals(0, info.width)
    }
}
