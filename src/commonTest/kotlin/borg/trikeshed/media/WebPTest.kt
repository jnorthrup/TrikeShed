package borg.trikeshed.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** WebP's RIFF container and the canvas fields of each image chunk. */
class WebPTest {
    private fun le32(v: Int): ByteArray =
        byteArrayOf((v and 0xff).toByte(), ((v shr 8) and 0xff).toByte(), ((v shr 16) and 0xff).toByte(), ((v shr 24) and 0xff).toByte())

    private fun chunk(fourCC: String, payload: ByteArray): ByteArray =
        fourCC.encodeToByteArray() + le32(payload.size) + payload

    /** A RIFF/WEBP file: each chunk padded to even, the RIFF size the bytes after it. */
    private fun riff(vararg chunks: ByteArray): ByteArray {
        val body = chunks.fold(ByteArray(0)) { a, c ->
            a + c + (if (c.size % 2 == 1) byteArrayOf(0) else ByteArray(0))
        }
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
        val info = riff(chunk("VP8L", byteArrayOf(0x2f) + le32(bits))).webp()!!
        assertEquals(3, info.width)
        assertEquals(5, info.height)
        assertTrue(info.alpha)
        assertFalse(info.animated)
        assertEquals(listOf("VP8L"), info.chunks.map { it.fourCC })
    }

    @Test
    fun lossyCanvasFromVp8() {
        // frame tag, start code, then 14-bit width and height (little endian, 2 high bits scale)
        val payload = byteArrayOf(0, 0, 0, 0x9d.toByte(), 0x01, 0x2a, 64, 1, 240.toByte(), 0)
        val info = riff(chunk("VP8 ", payload)).webp()!!
        assertEquals(320, info.width)
        assertEquals(240, info.height)
        assertFalse(info.alpha)
    }

    @Test
    fun extendedCanvasFlagsAndChunks() {
        val flags = 0x10 or 0x02 // alpha, animation
        val canvas = byteArrayOf(flags.toByte(), 0, 0, 0) +
            byteArrayOf((640 - 1).toByte(), ((640 - 1) shr 8).toByte(), ((640 - 1) shr 16).toByte()) +
            byteArrayOf((480 - 1).toByte(), ((480 - 1) shr 8).toByte(), ((480 - 1) shr 16).toByte())
        val info = riff(chunk("VP8X", canvas), chunk("ANIM", ByteArray(6))).webp()!!
        assertEquals(640, info.width)
        assertEquals(480, info.height)
        assertTrue(info.alpha)
        assertTrue(info.animated)
        assertEquals(listOf("VP8X", "ANIM"), info.chunks.map { it.fourCC })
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
            "VP8L".encodeToByteArray() + le32(100) + byteArrayOf(0x2f, 0, 0, 0)
        val info = bytes.webp()!!
        assertTrue(info.chunks.isEmpty())
        assertEquals(0, info.width)
    }
}
