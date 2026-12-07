package borg.trikeshed.btrfs

import borg.trikeshed.lib.*
import kotlin.random.Random
import kotlin.test.*

class BtrfsInodeExtentsTest {
    val text: ByteArray = (0 until 30_000).toSeries().view.joinToString(" ") { "(burden x$it y p)" }.encodeToByteArray()

    /** Writes [data] into a disk image held in memory and reads it back through the items. */
    fun roundTrip(data: ByteArray, compression: BtrfsCompression): Series<BtrfsExtentItem> {
        val disk = mutableListOf<ByteArray>()
        val items = BtrfsInodeExtents.write(data, compression, 7) { d ->
            assertEquals(0, d.size % BtrfsInodeExtents.SECTOR); disk.add(d); (disk.size * 1L) shl 20
        }
        val reread = items α { (at, e) -> at j BtrfsFileExtent.read(e.bytes()) }
        assertContentEquals(data, BtrfsInodeExtents.read(reread, data.size.toLong()) { bytenr, n ->
            disk[(bytenr shr 20).toInt() - 1].also { assertEquals(n, it.size) }
        })
        return reread
    }

    @Test fun smallCompressibleFilesAreOneCompressedInlineExtent() {
        for (c in s_[BtrfsCompression.LZO, BtrfsCompression.ZSTD].view) {
            val items = roundTrip(text.copyOf(1000), c)
            assertEquals(1, items.size)
            val e = items[0].b
            assertEquals(BtrfsExtentType.INLINE, e.type)
            assertEquals(c, e.compression)
            assertEquals(1000L, e.ramBytes)
            assertTrue(e.inline!!.size < 1000)
        }
    }

    @Test fun inlineIsRawWhenCompressionDoesNotShrinkAndAbsentForAFullSector() {
        val noise = Random(24707).nextBytes(1500)
        assertEquals(BtrfsCompression.NONE, roundTrip(noise, BtrfsCompression.ZSTD)[0].b.compression)
        assertEquals(BtrfsExtentType.INLINE, roundTrip(noise, BtrfsCompression.ZSTD)[0].b.type)
        val sector = Random(1).nextBytes(BtrfsInodeExtents.SECTOR)
        assertEquals(BtrfsExtentType.REG, roundTrip(sector, BtrfsCompression.NONE)[0].b.type)
    }

    @Test fun largeFilesAreCompressedExtentsOf128KiBPaddedToSectors() {
        for (c in s_[BtrfsCompression.LZO, BtrfsCompression.ZSTD].view) {
            val items = roundTrip(text, c)
            assertEquals((text.size + 131071) / 131072, items.size)
            for ((at, e) in items.view) {
                assertEquals(BtrfsExtentType.REG, e.type)
                assertEquals(c, e.compression)
                assertEquals(0L, at % BtrfsInodeExtents.MAX_UNCOMPRESSED)
                assertEquals(0L, e.ramBytes % BtrfsInodeExtents.SECTOR)
                assertEquals(e.ramBytes, e.numBytes)
                assertTrue(e.diskNumBytes < e.ramBytes)
            }
        }
    }

    @Test fun incompressibleExtentsAreStoredRaw() {
        val items = roundTrip(Random(9).nextBytes(200_000), BtrfsCompression.ZSTD)
        for ((_, e) in items.view) {
            assertEquals(BtrfsCompression.NONE, e.compression)
            assertEquals(e.ramBytes, e.diskNumBytes)
        }
    }

    @Test fun itemLayoutIsTheKernelsPackedStruct() {
        val e = BtrfsFileExtent(5, 8192, BtrfsCompression.ZSTD, BtrfsExtentType.REG, null, 0x10000, 4096, 0, 8192)
        val b = e.bytes()
        assertEquals(53, b.size)
        assertEquals(3, b[16].toInt())
        assertEquals(1, b[20].toInt())
        assertEquals(0x10000uL, BtrfsDisk.u64(b, 21))
        assertEquals(4096uL, BtrfsDisk.u64(b, 29))
        assertEquals(8192uL, BtrfsDisk.u64(b, 45))
        assertFailsWith<IllegalArgumentException> { BtrfsFileExtent.read(b.copyOf().also { it[17] = 1 }) }
        assertFailsWith<NotImplementedError> { BtrfsCompression.ZLIB.compress(text.copyOf(10)) }
    }

    @Test fun holesReadAsZeros() {
        val hole = s_[0L j BtrfsFileExtent(1, 8192, BtrfsCompression.NONE, BtrfsExtentType.REG, null, 0, 0, 0, 8192)]
        assertContentEquals(ByteArray(5000), BtrfsInodeExtents.read(hole, 5000) { _, _ -> error("a hole reads no disk") })
    }
}
