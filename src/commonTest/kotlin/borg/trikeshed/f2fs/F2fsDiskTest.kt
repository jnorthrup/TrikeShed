package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import borg.trikeshed.userspace.nio.Volume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class F2fsDiskTest {
    private fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    @Test
    fun aFieldIsASliceOfItsBufferAndTheBoundsAreChecked() {
        val buffer = ByteArray(10) { it.toByte() }.toSeries()
        assertEquals(4, buffer.field(2, 3).u8(2)); assertEquals(3, buffer.field(2, 3).size)
        assertEquals(0, buffer.field(10, 0).size); assertEquals(10, buffer.field(0, 10).size)
        assertTrue("outside a buffer of 10 bytes" in refusal { buffer.field(8, 3) })
        assertTrue("outside a buffer" in refusal { buffer.field(-1, 3) })
        assertTrue("outside a buffer" in refusal { buffer.field(2, -1) })
    }

    @Test
    fun aBitmapIsReadMostSignificantBitFirst() {
        val bitmap = bitmapWith(2, 0, 7, 8, 15).toSeries()
        assertEquals(0x81, bitmap.u8(0)); assertEquals(0x81, bitmap.u8(1))
        assertTrue(bitmap.testBit(0) && bitmap.testBit(7) && bitmap.testBit(8) && bitmap.testBit(15))
        assertTrue(!bitmap.testBit(1) && !bitmap.testBit(6) && !bitmap.testBit(9) && !bitmap.testBit(14))
    }

    @Test
    fun aVolumeReadCutsTheWantedRunOutOfWholeBlocks() {
        val v = InMemoryVolume(512, 4).also { v -> runBlocking { v.write(0, ByteBuffer.wrap(ByteArray(2048) { (it / 256).toByte() })) } }
        val run = runBlocking { v.readBytes(300, 400) }
        assertEquals(400, run.size); assertEquals(1, run[0].toInt()); assertEquals(1, run[211].toInt()); assertEquals(2, run[212].toInt()); assertEquals(2, run[399].toInt())
        assertEquals(2048, runBlocking { v.readBytes(0, 2048) }.size)
        assertEquals(0, runBlocking { v.readBytes(2048, 0) }.size)
    }

    @Test
    fun aReadOutsideTheVolumeIsRefusedByTheReaderNotTheVolume() {
        val v = InMemoryVolume(512, 4)
        assertTrue("outside the volume" in refusal { runBlocking { v.readBytes(1, 2048) } })
        assertTrue("outside the volume" in refusal { runBlocking { v.readBytes(2048, 1) } })
        assertTrue("outside the volume" in refusal { runBlocking { v.readBytes(-1, 1) } })
        assertTrue("outside the volume" in refusal { runBlocking { v.readBytes(0, -1) } })
    }

    @Test
    fun aVolumeThatReturnsLessThanItWasAskedForIsRefused() {
        val short = object : Volume {
            override val blockSize = 512
            override val capacity = 4L
            override suspend fun read(lba: Long, count: Int): ByteBuffer = ByteBuffer.wrap(ByteArray(count * blockSize - 1))
            override suspend fun write(lba: Long, data: ByteBuffer) = throw UnsupportedOperationException("read only")
            override suspend fun sync() = throw UnsupportedOperationException("read only")
        }
        assertTrue("short volume read: 511 of 512 bytes" in refusal { runBlocking { short.readBytes(0, 512) } })
    }
}
