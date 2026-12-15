package borg.trikeshed.media

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

class GaussianSplatTest {
    private val one = Splat(
        x = 1f, y = 2f, z = 3f,
        scaleX = 0.5f, scaleY = 0.25f, scaleZ = 0.125f,
        red = 10, green = 20, blue = 30, alpha = 40,
        rotationX = 128, rotationY = 64, rotationZ = 32, rotationW = 255,
    )

    @Test
    fun aRecordRoundTrips() {
        val bytes = listOf(one).toSeries().splatBytes()
        assertEquals(32, bytes.size)
        assertEquals(listOf(one), bytes.splat().view.toList())
    }

    @Test
    fun aRecordIsLittleEndianFields() {
        val bytes = listOf(one).toSeries().splatBytes()
        // 1.0f is 0x3f800000, little endian
        assertEquals(listOf<Byte>(0, 0, -128, 63), (0 until 4).toSeries().α { bytes[it] }.view.toList())
        assertEquals(1f, bytes.f32le(0))
        assertEquals(10, bytes.splat()[0].red)
        assertEquals(255, bytes.splat()[0].rotationW)
    }

    @Test
    fun aPartialRecordIsIgnored() {
        val padded = listOf(one).toSeries().splatBytes().view.toList().toByteArray().copyOf(33)
        assertEquals(1, padded.splat().size)
        assertEquals(one, padded.splat()[0])
        assertEquals(0, ByteArray(31).splat().size)
    }
}
