package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * The block allocation map. There are no allocation items in the tree (item_id has none; the key types are files', directories' and
 * attributes'): the map is the bitmap blocks of plugin/space/bitmap.c (kernel) and plugin/alloc/alloc40 (reiser4progs), one bit a
 * block, a set bit a used block.
 *
 *   A bitmap block is a d32 little-endian adler32 of the rest, then blocksize - 4 bytes of bits (CHECKSUM_SIZE, bmap_size). Bit n
 *   of it is byte n / 8, mask 1 << (n % 8) (test_bit_le), and stands for block index * bits_per_block + n, bits_per_block being
 *   (blocksize - 4) * 8 (bmap_bit_count). A filesystem has (block_count - 1) / bits_per_block + 1 of them (get_nr_bmap).
 *   Bitmap block 0 is the block after format40's superblock, master + 2 (REISER4_FIRST_BITMAP_BLOCK, ALLOC40_BLOCKNR); bitmap block
 *   k is block k * bits_per_block (get_bitmap_blocknr, alloc40_layout) - the block its own first bit stands for, so that bit is set
 *   (check_struct_bnode refuses a block whose first bit is clear). Past block_count the last block's bits are set (cb_sync_bitmap
 *   fills 0xff), and the checksum covers them.
 */

/** bitmap.c CHECKSUM_SIZE: the d32 that opens a bitmap block. */
const val BITMAP_CHECKSUM_BYTES = 4

/** The first bitmap block is this many blocks after the master's. */
const val BITMAP_AFTER_MASTER = 2

/** bmap_bit_count: the blocks one bitmap block stands for. */
fun bitmapBits(blockSize: Int): Int = (blockSize - BITMAP_CHECKSUM_BYTES) * 8

/** One bitmap block, a slice of the block it was read from. */
class Reiser4BitmapBlock(val record: Series<Byte>) {
    val checksum: Long get() = record.u32le(0)

    /** The bits, a slice of [record]. */
    val map: Series<Byte> get() = record[BITMAP_CHECKSUM_BYTES until record.size]

    /** True when bit [offset] is set: the block it stands for is used. */
    fun used(offset: Int): Boolean = record.u8(BITMAP_CHECKSUM_BYTES + (offset shr 3)) shr (offset and 7) and 1 != 0

    /** The set bits among the first [bits] bits. */
    fun usedIn(bits: Int): Int {
        var n = 0
        for (k in 0 until (bits shr 3)) n += record.u8(BITMAP_CHECKSUM_BYTES + k).countOneBits()
        if (bits and 7 != 0) n += (record.u8(BITMAP_CHECKSUM_BYTES + (bits shr 3)) and ((1 shl (bits and 7)) - 1)).countOneBits()
        return n
    }

    companion object {
        /** [record] must be one whole block of [blockSize], its checksum the adler32 of its bits, and its first bit set. */
        fun parse(record: Series<Byte>, blockSize: Int): Reiser4BitmapBlock {
            require(record.size == blockSize) {
                "a bitmap block is the filesystem's block: a d32 checksum at 0 and ${blockSize - BITMAP_CHECKSUM_BYTES} bytes of bits from $BITMAP_CHECKSUM_BYTES, $blockSize bytes, not ${record.size}"
            }
            val block = Reiser4BitmapBlock(record)
            val actual = block.map.adler32()
            require(block.checksum == actual) { "the bitmap block's checksum 0x${block.checksum.toString(16)} is not the adler32 0x${actual.toString(16)} of its ${block.map.size} bytes of bits" }
            require(block.used(0)) { "the bitmap block's first bit is clear: it stands for the bitmap block itself" }
            return block
        }
    }
}

/** The allocation map of a filesystem of [blockCount] blocks of [blockSize] bytes: every bitmap block, in order. */
class Reiser4Bitmap(val blockCount: Long, val blockSize: Int, val blocks: Series<Reiser4BitmapBlock>) {
    val bitsPerBlock: Int get() = bitmapBits(blockSize)

    /** True when [block] is not used. */
    fun isFree(block: Long): Boolean {
        require(block in 0 until blockCount) { "block $block is outside the filesystem's $blockCount blocks" }
        return !blocks[(block / bitsPerBlock).toInt()].used((block % bitsPerBlock).toInt())
    }

    /** The used blocks: the set bits among the first [blockCount] - the last bitmap block's bits past them are padding. */
    val usedBlocks: Long get() = (0 until blocks.size).sumOf { k ->
        blocks[k].usedIn(minOf(bitsPerBlock.toLong(), blockCount - k.toLong() * bitsPerBlock).toInt()).toLong()
    }

    val freeBlocks: Long get() = blockCount - usedBlocks
}

/** Where bitmap block [k] sits: the first follows format40's superblock, the others are the blocks their own first bits stand for. */
fun Reiser4Image.bitmapBlockNumber(k: Int): Long = if (k == 0) masterBlock + BITMAP_AFTER_MASTER else k.toLong() * bitmapBits(blockSize)

/**
 * Block [nr]'s bit set or cleared in its bitmap block, the block's checksum made again, and format40's free_blocks moved with it (bitmap.c
 * reiser4_set_bits, reiser4_clear_bits; the counter is the superblock's, super.c reiser4_set_free_blocks). Written through the volume: on an image
 * [within] a transaction that dirties the bitmap block and the superblock, and nothing else.
 */
suspend fun Reiser4Image.setUsed(nr: Long, used: Boolean) {
    require(nr in 0 until format.blockCount) { "block $nr is outside the filesystem's ${format.blockCount} blocks" }
    val at = bitmapBlockNumber((nr / bitmapBits(blockSize)).toInt())
    val bit = (nr % bitmapBits(blockSize)).toInt()
    val byte = BITMAP_CHECKSUM_BYTES + (bit shr 3)
    val mask = 1 shl (bit and 7)
    val record = block(at).toArray()
    require((record[byte].toInt() and mask != 0) != used) { "block $nr is already ${if (used) "used" else "free"}" }
    record[byte] = (if (used) record[byte].toInt() or mask else record[byte].toInt() and mask.inv()).toByte()
    record.putU32le(0, record.toSeries()[BITMAP_CHECKSUM_BYTES until blockSize].adler32())
    writeBlock(at, record.toSeries())
    editFormat { putU64le(8, toSeries().u64le(8) + if (used) -1 else 1) }
}

/** The lowest free block, first fit, now used (bitmap.c bitmap_alloc_forward from block 0); refused when every block is used. */
suspend fun Reiser4Image.allocate(): Long {
    val map = bitmap()
    val nr = requireNotNull((0L until map.blockCount).firstOrNull { map.isFree(it) }) { "no free block: all ${map.blockCount} blocks are used" }
    setUsed(nr, true)
    return nr
}

/** Block [nr] free again (bitmap.c bitmap_dealloc_blocks); refused when it already was. */
suspend fun Reiser4Image.deallocate(nr: Long) = setUsed(nr, false)

/** Every bitmap block of the image, read and checked. */
suspend fun Reiser4Image.bitmap(): Reiser4Bitmap {
    val count = ((format.blockCount - 1) / bitmapBits(blockSize) + 1).toInt()
    val blocks = mutableListOf<Reiser4BitmapBlock>()
    for (k in 0 until count) blocks.add(Reiser4BitmapBlock.parse(block(bitmapBlockNumber(k)), blockSize))
    return Reiser4Bitmap(format.blockCount, blockSize, blocks.toSeries())
}
