package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals

/*
 * A nilfs2 image built by hand from the C's structs (include/uapi/linux/nilfs2_ondisk.h), every offset spelled as a number so
 * a wrong constant in the parser cannot hide in the fixture. No mkfs.nilfs2 exists here, so this is what stands in for one:
 *
 *   1 KiB blocks, 16-block segments, 7 segments, 128 blocks. s_first_data_block 2 (block 1 holds the primary superblock).
 *   block 1    primary superblock (byte 1024)         block 124  secondary superblock (byte 126976)
 *   block 16   the one log, in segment 1, seq 5, with a super root:
 *     16       summary                                    17..19 file ino 12, data blocks 0..2, vblocknr 1..3 (direct bmap)
 *     20..26   file ino 13, data blocks 0..6, vblocknr 4..10 (B-tree bmap: root level 2 -> leaf level 1)
 *     27       ino 13's leaf node, vblocknr 11            28 ifile block 3 (inodes 8..15), vblocknr 12
 *     29       cpfile block 0, vblocknr 13                30 DAT block 2 (virtual blocks 0..31), physical
 *     31       the super root
 */

const val FX_BLOCK = 1024
const val FX_BLOCKS = 128
const val FX_SEED = 0x1234abcd
const val FX_LOG = 16
const val FX_SUPER_ROOT = 31

/** A little-endian [width]-byte word [v] at [at]. */
fun ByteArray.putLe(at: Int, v: Long, width: Int) {
    for (k in 0 until width) this[at + k] = (v ushr (8 * k)).toByte()
}

fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

fun <T> assertSeriesEquals(expected: Series<T>, actual: Series<T>, what: String = "series") {
    assertEquals(expected.size, actual.size, "$what: size")
    for (i in 0 until expected.size) assertEquals(expected[i], actual[i], "$what[$i]")
}

/** The superblock record, summed: the checksum is one pass over s_bytes with the sum field zero, not the parser's three-part pass. */
fun superBlockRecord(
    lastCno: Long = 2, lastSeq: Long = 5, lastPseg: Long = FX_LOG.toLong(), wtime: Long = 1000, magic: Int = 0x3434, rev: Long = 2,
    logBlockSize: Long = 0, sumBytes: Int = 280, inodeSize: Int = 128, firstIno: Long = 11, blocksPerSegment: Long = 16,
    percentage: Long = 5, incompat: Long = 0, nsegments: Long = 7, datEntrySize: Int = 32, checkpointSize: Int = 192, segmentUsageSize: Int = 16,
): ByteArray {
    val r = ByteArray(1024)
    r.putLe(0, rev, 4)
    r.putLe(6, magic.toLong(), 2)
    r.putLe(8, sumBytes.toLong(), 2)
    r.putLe(12, FX_SEED.toLong(), 4)
    r.putLe(20, logBlockSize, 4)
    r.putLe(24, nsegments, 8)
    r.putLe(32, (FX_BLOCK * FX_BLOCKS).toLong(), 8)
    r.putLe(40, 2, 8)
    r.putLe(48, blocksPerSegment, 4)
    r.putLe(52, percentage, 4)
    r.putLe(56, lastCno, 8)
    r.putLe(64, lastPseg, 8)
    r.putLe(72, lastSeq, 8)
    r.putLe(80, 90, 8)
    r.putLe(104, wtime, 8)
    r.putLe(116, 1, 2)
    r.putLe(140, firstIno, 4)
    r.putLe(144, inodeSize.toLong(), 2)
    r.putLe(146, datEntrySize.toLong(), 2)
    r.putLe(148, checkpointSize.toLong(), 2)
    r.putLe(150, segmentUsageSize.toLong(), 2)
    for (k in 0 until 16) r[152 + k] = (0xa0 + k).toByte()
    "nilfs-fixture".forEachIndexed { k, c -> r[168 + k] = c.code.toByte() }
    r.putLe(272, incompat, 8)
    return r.sealed()
}

/** [this] with s_sum filled in over its s_bytes. */
fun ByteArray.sealed(): ByteArray {
    val bytes = (this[8].toInt() and 0xff) or ((this[9].toInt() and 0xff) shl 8)
    putLe(16, 0, 4)
    putLe(16, crc32le(FX_SEED, toSeries().field(0, minOf(bytes, size))).toLong(), 4)
    return this
}

/** struct nilfs_inode at [at]: i_blocks 0, i_size 8, i_mode 48, i_links_count 50; i_bmap at 56. */
fun ByteArray.inodeAt(at: Int, size: Long, blocks: Long, mode: Int = 0x81a4, links: Int = 1) {
    putLe(at, blocks, 8)
    putLe(at + 8, size, 8)
    putLe(at + 48, mode.toLong(), 2)
    putLe(at + 50, links.toLong(), 2)
}

/** A direct bmap at [at]: nilfs_direct_node's 8 header bytes, then pointer [k] at 8 + 8k. */
fun ByteArray.directBmapAt(at: Int, ptrs: Series<Long>) {
    for (k in 0 until ptrs.size) putLe(at + 8 + 8 * k, ptrs[k], 8)
}

/** A B-tree node header at [at]: flags, level, nchildren; keys and pointers follow where the caller puts them. */
fun ByteArray.btreeHeaderAt(at: Int, flags: Int, level: Int, nchildren: Int) {
    this[at] = flags.toByte()
    this[at + 1] = level.toByte()
    putLe(at + 2, nchildren.toLong(), 2)
}

fun ByteArray.fillBlock(block: Int, v: Int) {
    for (k in 0 until FX_BLOCK) this[block * FX_BLOCK + k] = v.toByte()
}

/** finfo at [at]: fi_ino, fi_cno, fi_nblocks, fi_ndatablk. */
fun ByteArray.finfoAt(at: Int, ino: Long, cno: Long, nblocks: Long, ndatablk: Long) {
    putLe(at, ino, 8)
    putLe(at + 8, cno, 8)
    putLe(at + 16, nblocks, 4)
    putLe(at + 20, ndatablk, 4)
}

/** A segment summary header at [at] (block [FX_LOG] by default), unsummed: ss_datasum is set by [sealedLog]. */
fun ByteArray.summaryAt(at: Int, flags: Int, seq: Long, nblocks: Long, nfinfo: Long, sumbytes: Long, cno: Long, next: Long) {
    putLe(at + 8, 0x1eaffa11L, 4)
    putLe(at + 12, 64, 2)
    putLe(at + 14, flags.toLong(), 2)
    putLe(at + 16, seq, 8)
    putLe(at + 24, 777, 8)
    putLe(at + 32, next, 8)
    putLe(at + 40, nblocks, 4)
    putLe(at + 44, nfinfo, 4)
    putLe(at + 48, sumbytes, 4)
    putLe(at + 56, cno, 8)
}

/** ss_datasum of the [nblocks]-block log at block [block]: crc32_le over everything from byte 4. */
fun ByteArray.sealedLog(block: Int, nblocks: Int): ByteArray {
    putLe(block * FX_BLOCK, crc32le(FX_SEED, toSeries().field(block * FX_BLOCK + 4, nblocks * FX_BLOCK - 4)).toLong(), 4)
    return this
}

/** The whole fixture image; [logFlags] and [logSeq] vary the log's summary, [primary] the superblock the primary slot holds. */
fun fixtureImage(logFlags: Int = 7, logSeq: Long = 5, primary: ByteArray = superBlockRecord()): ByteArray {
    val img = ByteArray(FX_BLOCK * FX_BLOCKS)
    primary.copyInto(img, 1024)
    superBlockRecord(wtime = 2000).copyInto(img, 126976)

    // the summary: 5 finfos, 392 bytes, in block 16
    val s = FX_LOG * FX_BLOCK
    img.summaryAt(s, logFlags, logSeq, 16, 5, 392, 2, 32)
    var at = s + 64
    img.finfoAt(at, 12, 2, 3, 3)
    at += 24
    for (k in 0 until 3) {
        img.putLe(at, (1 + k).toLong(), 8)
        img.putLe(at + 8, k.toLong(), 8)
        at += 16
    }
    img.finfoAt(at, 13, 2, 8, 7)
    at += 24
    for (k in 0 until 7) {
        img.putLe(at, (4 + k).toLong(), 8)
        img.putLe(at + 8, k.toLong(), 8)
        at += 16
    }
    img.putLe(at, 11, 8)
    at += 8
    img.finfoAt(at, 6, 2, 1, 1)
    at += 24
    img.putLe(at, 12, 8)
    img.putLe(at + 8, 3, 8)
    at += 16
    img.finfoAt(at, 4, 0, 1, 1)
    at += 24
    img.putLe(at, 13, 8)
    img.putLe(at + 8, 0, 8)
    at += 16
    img.finfoAt(at, 3, 0, 1, 1)
    at += 24
    img.putLe(at, 2, 8)
    at += 8
    check(at - s == 392) { "the summary is ${at - s} bytes" }

    // payload: markers 0xa0.. for ino 12, 0xb0.. for ino 13
    for (k in 0 until 3) img.fillBlock(17 + k, 0xa0 + k)
    for (k in 0 until 7) img.fillBlock(20 + k, 0xb0 + k)

    // ino 13's leaf (block 27): level 1, 7 children; keys from 16, pointers from 16 + 63 * 8
    val leaf = 27 * FX_BLOCK
    img.btreeHeaderAt(leaf, 0, 1, 7)
    for (k in 0 until 7) {
        img.putLe(leaf + 16 + 8 * k, k.toLong(), 8)
        img.putLe(leaf + 16 + 63 * 8 + 8 * k, (4 + k).toLong(), 8)
    }

    // the ifile block (28): inode 12 at slot 4, inode 13 at slot 5, 128 bytes each
    val ifile = 28 * FX_BLOCK
    img.inodeAt(ifile + 4 * 128, 3072, 3)
    img.directBmapAt(ifile + 4 * 128 + 56, s_[1L, 2L, 3L])
    img.inodeAt(ifile + 5 * 128, 7168, 8)
    img.btreeHeaderAt(ifile + 5 * 128 + 56, 1, 2, 1)
    img.putLe(ifile + 5 * 128 + 56 + 8, 0, 8)
    img.putLe(ifile + 5 * 128 + 56 + 32, 11, 8)

    // the cpfile block (29): header, checkpoint 1 (invalid) at 192, checkpoint 2 at 384 with the ifile inode at +64
    val cp = 29 * FX_BLOCK
    img.putLe(cp, 2, 8)
    img.putLe(cp + 192, 2, 4)
    img.putLe(cp + 192 + 24, 1, 8)
    img.putLe(cp + 384 + 24, 2, 8)
    img.putLe(cp + 384 + 48, 13, 8)
    img.inodeAt(cp + 384 + 64, 0, 1)
    img.directBmapAt(cp + 384 + 64 + 56, s_[0L, 0L, 0L, 12L])

    // the DAT block (30): entry v at (v % 32) * 32 holds de_blocknr
    val dat = 30 * FX_BLOCK
    val physical = s_[17L, 18L, 19L, 20L, 21L, 22L, 23L, 24L, 25L, 26L, 27L, 28L, 29L]
    for (k in 0 until physical.size) {
        img.putLe(dat + (1 + k) * 32, physical[k], 8)
        img.putLe(dat + (1 + k) * 32 + 8, 2, 8)
        img.putLe(dat + (1 + k) * 32 + 16, -1, 8)
    }

    // the super root (block 31): sr_bytes 400, dat inode at 16, cpfile at 144, sufile at 272
    val sr = FX_SUPER_ROOT * FX_BLOCK
    img.putLe(sr + 4, 400, 2)
    img.inodeAt(sr + 16, 0, 1)
    img.directBmapAt(sr + 16 + 56, s_[0L, 0L, 30L])
    img.inodeAt(sr + 144, 0, 1)
    img.directBmapAt(sr + 144 + 56, s_[13L])
    img.inodeAt(sr + 272, 0, 0)
    img.putLe(sr, crc32le(FX_SEED, img.toSeries().field(sr + 4, 400 - 4)).toLong(), 4)
    return img.sealedLog(FX_LOG, 16)
}

fun volumeOf(img: ByteArray): InMemoryVolume = InMemoryVolume(4096, (img.size / 4096).toLong()).also { runBlocking { it.write(0, ByteBuffer.wrap(img)) } }

fun fixtureVolume(): InMemoryVolume = volumeOf(fixtureImage())
