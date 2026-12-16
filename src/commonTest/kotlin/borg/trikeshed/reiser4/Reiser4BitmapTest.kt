package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The block allocation map (bitmap.c, alloc40). The real image's bitmap block is cut from test.reiser4 (see Reiser4Fixture): 25 used
 * blocks, 8167 free, format40's free_blocks 8167. The rest is built from the C's layout by an independent adler32: a filesystem of
 * 512-byte blocks, where one bitmap block stands for 4064 blocks, so that 4100 blocks need two - the second at block 4064.
 */
class Reiser4BitmapTest {
    val image = runBlocking { Reiser4Image.open(realVolume()) }

    fun refused(vararg parts: String, block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { block() }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
    }

    /** 512-byte blocks, 4100 of them: master at block 128, format40 at 129, bitmap block 0 at 130 and bitmap block 1 at 4064 (when the volume reaches it). */
    fun smallVolume(first: ByteArray, second: ByteArray, blocks: Long = 4100): InMemoryVolume = InMemoryVolume(512, blocks).also { v ->
        runBlocking {
            for ((lba, bytes) in _l[128L j masterRecord(512), 129L j format40Record(nodePluginId = 0, rootBlock = 5, height = 1, blockCount = blocks).copyOf(512), 130L j first, 4064L j second])
                if (lba < blocks) v.write(lba, ByteBuffer.wrap(bytes))
        }
    }

    val firstOfTwo = bitmapRecord(512, (0..131).toList() + 4000)

    val secondOfTwo = bitmapRecord(512, _l[0, 5, 34], padFrom = 36)

    @Test
    fun theRealImagesAllocationMapDecodes() = runBlocking {
        val map = image.bitmap()
        println("bitmap: ${map.blocks.size} block(s) of ${map.bitsPerBlock} bits at block ${image.bitmapBlockNumber(0)}; used ${map.usedBlocks}, free ${map.freeBlocks}, of ${map.blockCount}; format40: blocks ${image.format.blockCount}, free ${image.format.freeBlocks}")
        assertEquals(18L, image.bitmapBlockNumber(0))
        assertEquals(1, map.blocks.size)
        assertEquals(25L, map.usedBlocks)
        assertEquals(8167L, map.freeBlocks)
        assertEquals(image.format.blockCount, map.usedBlocks + map.freeBlocks)
        assertEquals(image.format.freeBlocks, map.freeBlocks)
    }

    @Test
    fun theRealImagesBlocksAreFreeOrUsedWhereTheTreeSaysSo() = runBlocking {
        val map = image.bitmap()
        // the blocks the superblocks and the tree name: master, format40, the bitmap block itself, the root and the leaf
        for (nr in _l[16L, 17L, 18L, image.format.rootBlock, 24L]) assertTrue(!map.isFree(nr), "block $nr")
        // the bit order: byte 3 of the bits is 0x01, block 24; a most-significant-bit-first reading would free 24 and use 31
        assertTrue(!map.isFree(24) && map.isFree(25) && map.isFree(31))
        assertTrue(map.isFree(100) && map.isFree(8191))
        refused("block 8192 is outside the filesystem's 8192 blocks") { map.isFree(8192) }
        refused("block -1 is outside") { map.isFree(-1) }
    }

    @Test
    fun theBitsPastTheBlockCountAreNotBlocks() = runBlocking {
        val map = image.bitmap()
        // the real block's bits from 8192 on are all set (the progs' 0xff padding): 24544 of them, none counted
        assertEquals(25L, map.usedBlocks)
        assertTrue(map.blocks[0].used(8192) && map.blocks[0].used(32735))
    }

    @Test
    fun aFilesystemOfTwoBitmapBlocksIsReadFromBothAndCounted() = runBlocking {
        val two = Reiser4Image.open(smallVolume(firstOfTwo, secondOfTwo))
        val map = two.bitmap()
        println("two bitmap blocks: at ${two.bitmapBlockNumber(0)} and ${two.bitmapBlockNumber(1)}; ${map.bitsPerBlock} bits each; used ${map.usedBlocks}, free ${map.freeBlocks}, of ${map.blockCount}")
        assertEquals(130L, two.bitmapBlockNumber(0))
        assertEquals(4064L, two.bitmapBlockNumber(1))
        assertEquals(4064, map.bitsPerBlock)
        assertEquals(2, map.blocks.size)
        assertEquals(136L, map.usedBlocks) // 0..131, 4000; then 4064, 4069 and 4098 (in the last, partial byte of the bits); the padding from bit 36 on is not counted
        assertEquals(3964L, map.freeBlocks)
        for (nr in _l[0L, 131L, 4000L, 4064L, 4069L, 4098L]) assertTrue(!map.isFree(nr), "block $nr")
        for (nr in _l[132L, 4001L, 4063L, 4065L, 4097L, 4099L]) assertTrue(map.isFree(nr), "block $nr")
        refused("block 4100 is outside") { map.isFree(4100) }
    }

    @Test
    fun aFilesystemOfExactlyOneBitmapBlocksBlocksNeedsOneBitmapBlock() = runBlocking {
        // (4064 - 1) / 4064 + 1 = 1: the block at 4064 would be outside the filesystem
        val one = Reiser4Image.open(smallVolume(bitmapRecord(512, (0..131).toList()), ByteArray(0), blocks = 4064))
        val map = one.bitmap()
        assertEquals(1, map.blocks.size)
        assertEquals(132L, map.usedBlocks)
        assertEquals(4064L - 132, map.freeBlocks)
        assertTrue(map.isFree(4063))
    }

    @Test
    fun aTruncatedBitmapBlockIsRefusedNotShortRead() {
        refused("bitmap block is the filesystem's block", "4096 bytes, not 100") { Reiser4BitmapBlock.parse(ByteArray(100).toSeries(), 4096) }
        refused("4096 bytes, not 4095") { Reiser4BitmapBlock.parse(realBitmap().copyOf(4095).toSeries(), 4096) }
        refused("4096 bytes, not 4097") { Reiser4BitmapBlock.parse(realBitmap().copyOf(4097).toSeries(), 4096) }
        Reiser4BitmapBlock.parse(realBitmap().toSeries(), 4096) // the whole block is read
    }

    @Test
    fun aWrongChecksumOrAClearFirstBitIsRefused() {
        val flipped = realBitmap().also { it[100] = 0x10 }
        refused("the bitmap block's checksum 0x455cf3a8 is not the adler32", "of its 4092 bytes of bits") { Reiser4BitmapBlock.parse(flipped.toSeries(), 4096) }
        val clear = bitmapRecord(512, _l[1, 2, 3])
        refused("first bit is clear") { Reiser4BitmapBlock.parse(clear.toSeries(), 512) }
        refused("checksum") { runBlocking { Reiser4Image.open(smallVolume(firstOfTwo.copyOf().also { it[200] = 0x55 }, secondOfTwo)).bitmap() } }
    }
}
