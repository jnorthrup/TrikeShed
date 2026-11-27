package borg.trikeshed.lib

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** UTF-8 between Series<Char> and bytes: what encodeToByteArray writes, decodeUtf8 and decodeToChars read back. */
class Utf8SeriesTest {
    private fun scalar(codePoint: Int) = buildString {
        if (codePoint < 0x10000) append(codePoint.toChar())
        else { val v = codePoint - 0x10000; append((0xD800 + (v shr 10)).toChar()); append((0xDC00 + (v and 0x3FF)).toChar()) }
    }

    private val samples = _l[0x00, 0x41, 0x7F, 0x80, 0xE9, 0x7FF, 0x800, 0x20AC, 0x65E5, 0xD7FF, 0xE000, 0xFFFD, 0xFFFF, 0x10000, 0x1F600, 0x10FFFF]

    @Test
    fun theEncoderWritesWhatTheStdlibWrites() {
        for (cp in samples) {
            val text = scalar(cp)
            assertContentEquals(text.encodeToByteArray(), text.toSeries().encodeToByteArray(), "U+${cp.toString(16)}")
        }
    }

    @Test
    fun decodeToCharsReadsEveryScalarBack() {
        for (cp in samples) {
            val text = scalar(cp)
            assertEquals(text, text.encodeToByteArray().decodeToChars().asString(), "U+${cp.toString(16)}")
        }
    }

    @Test
    fun decodeUtf8ReadsMixedTextBack() {
        val text = "a é € 日本 😀 z"
        assertEquals(text, text.encodeToByteArray().toSeries().decodeUtf8().asString())
        assertEquals(text, text.encodeToByteArray().toSeries().decodeDirtyUtf8().asString())
    }

    @Test
    fun asciiStaysALazyViewOfTheBytes() {
        val bytes = "plain ascii".encodeToByteArray()
        assertEquals("plain ascii", bytes.decodeToChars().asString())
        assertEquals(bytes.size, bytes.decodeToChars().size)
    }

    @Test
    fun aTruncatedSequenceAtTheEndDoesNotThrow() {
        val euro = "€".encodeToByteArray()
        for (cut in 1 until euro.size) {
            val bytes = byteArrayOf('a'.code.toByte()) + euro.copyOf(cut)
            val decoded = bytes.toSeries().decodeDirtyUtf8()
            assertEquals('a', decoded[0])
            assertTrue(decoded.size in 2..bytes.size, "cut $cut gave ${decoded.size} chars")
        }
    }

    @Test
    fun malformedBytesNeverThrowAndNeverGrow() {
        val random = Random(20261127)
        repeat(2000) {
            val bytes = ByteArray(random.nextInt(0, 17)) { random.nextInt(256).toByte() }
            val decoded = bytes.toSeries().decodeDirtyUtf8()
            assertTrue(decoded.size <= bytes.size, "${bytes.joinToString { (it.toInt() and 0xFF).toString(16) }} gave ${decoded.size} chars")
        }
    }
}
