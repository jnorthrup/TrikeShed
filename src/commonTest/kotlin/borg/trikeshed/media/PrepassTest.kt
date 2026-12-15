package borg.trikeshed.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PrepassTest {
    private fun rgba(vararg b: Int): ByteArray = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun aPixelBecomesItsLuma() {
        val red = rgba(255, 0, 0, 255)
        red.ocrPrepassRgba()
        // luma 76.245, then contrast 1.5 and brightness +0.1
        assertEquals(listOf<Byte>(75, 75, 75, 255.toByte()), red.toList())
        val gray = rgba(128, 128, 128, 7)
        gray.ocrPrepassRgba()
        assertEquals(listOf<Byte>(153.toByte(), 153.toByte(), 153.toByte(), 7), gray.toList())
    }

    @Test
    fun theEndsAreCoercedAndAlphaKept() {
        val white = rgba(255, 255, 255, 1)
        white.ocrPrepassRgba()
        assertEquals(listOf<Byte>(-1, -1, -1, 1), white.toList())
        val black = rgba(0, 0, 0, 2)
        black.ocrPrepassRgba()
        assertEquals(listOf<Byte>(0, 0, 0, 2), black.toList())
    }

    @Test
    fun itEditsInPlace() {
        val bytes = rgba(10, 20, 30, 200)
        assertTrue(bytes.ocrPrepassRgba() === bytes)
        assertEquals(200.toByte(), bytes[3])
    }

    @Test
    fun aPartialPixelIsLeftAlone() {
        val tail = rgba(1, 2, 3)
        tail.ocrPrepassRgba()
        assertEquals(listOf<Byte>(1, 2, 3), tail.toList())
    }
}
