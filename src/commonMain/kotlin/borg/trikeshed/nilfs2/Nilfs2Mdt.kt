package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * The metadata files. The DAT, the checkpoint file and the segment-usage file are "root metadata files": their inodes are
 * written in the super root block (nilfs2_ondisk.h struct nilfs_super_root) and not in the ifile. The ifile is reached
 * through a checkpoint: struct nilfs_checkpoint carries the ifile's inode. A user file's inode is an entry of the ifile.
 */

/** NILFS_MIN_DAT_ENTRY_SIZE, NILFS_MIN_CHECKPOINT_SIZE (64 + a 128-byte inode) and NILFS_MIN_SEGMENT_USAGE_SIZE. */
const val NILFS_MIN_DAT_ENTRY_SIZE = 32
const val NILFS_MIN_CHECKPOINT_SIZE = 64 + NILFS_MIN_INODE_SIZE
const val NILFS_MIN_SEGMENT_USAGE_SIZE = 16

/** sizeof(struct nilfs_cpfile_header): ch_ncheckpoints, ch_nsnapshots, ch_snapshot_list. */
const val NILFS_CPFILE_HEADER_BYTES = 32

/** The checkpoint flag bits (enum in nilfs2_ondisk.h, set as 1 << flag). */
const val NILFS_CHECKPOINT_SNAPSHOT = 0
const val NILFS_CHECKPOINT_INVALID = 1
const val NILFS_CHECKPOINT_SKETCH = 2
const val NILFS_CHECKPOINT_MINOR = 3

/** struct nilfs_super_root: the last block of a log that has NILFS_SS_SR. */
class NilfsSuperRoot(val bytes: Series<Byte>, val inodeSize: Int) {
    val sum: Int get() = bytes.u32le(0).toInt()

    /** sr_bytes: the bytes the checksum covers from offset 4. */
    val sumBytes: Int get() = bytes.u16le(4)
    val flags: Int get() = bytes.u16le(6)
    val nongcCtime: Long get() = bytes.u64le(8)
    val dat: NilfsInode get() = NilfsInode.parse(bytes.field(NILFS_SR_HEADER_BYTES, inodeSize))
    val cpfile: NilfsInode get() = NilfsInode.parse(bytes.field(NILFS_SR_HEADER_BYTES + inodeSize, inodeSize))
    val sufile: NilfsInode get() = NilfsInode.parse(bytes.field(NILFS_SR_HEADER_BYTES + 2 * inodeSize, inodeSize))

    companion object {
        /** The block [bytes], refused as nilfs_read_super_root_block refuses it: sr_bytes in 1 until a block, sr_sum crc32_le over [4, sr_bytes). */
        fun parse(bytes: Series<Byte>, inodeSize: Int, crcSeed: Int): NilfsSuperRoot {
            require(bytes.size >= nilfsSuperRootBytes(inodeSize)) { "a nilfs2 super root is ${nilfsSuperRootBytes(inodeSize)} bytes, not ${bytes.size}" }
            val root = NilfsSuperRoot(bytes, inodeSize)
            require(root.sumBytes > 4 && root.sumBytes <= bytes.size) { "sr_bytes is ${root.sumBytes}: not within 5..${bytes.size}" }
            val sum = crc32le(crcSeed, bytes.field(4, root.sumBytes - 4))
            require(sum == root.sum) { "nilfs2 super root checksum 0x${root.sum.toUInt().toString(16)} does not match the block's 0x${sum.toUInt().toString(16)}" }
            return root
        }
    }
}

/** struct nilfs_checkpoint: one entry of the checkpoint file. */
class NilfsCheckpoint(val bytes: Series<Byte>) {
    val flags: Long get() = bytes.u32le(0)

    /** cp_checkpoints_count: how many checkpoints of this entry's block are valid (kept in the block's first entry). */
    val checkpointsCount: Long get() = bytes.u32le(4)
    val snapshotNext: Cno get() = bytes.u64le(8)
    val snapshotPrev: Cno get() = bytes.u64le(16)
    val cno: Cno get() = bytes.u64le(24)
    val create: Long get() = bytes.u64le(32)
    val nblkInc: Long get() = bytes.u64le(40)
    val inodesCount: Long get() = bytes.u64le(48)
    val blocksCount: Long get() = bytes.u64le(56)

    /** cp_ifile_inode: the inode of this checkpoint's ifile, and so the root of every file's inode. */
    val ifileInode: NilfsInode get() = NilfsInode.parse(bytes.field(64, NILFS_MIN_INODE_SIZE))
    val snapshot: Boolean get() = flags shr NILFS_CHECKPOINT_SNAPSHOT and 1L != 0L
    val invalid: Boolean get() = flags shr NILFS_CHECKPOINT_INVALID and 1L != 0L
    val minor: Boolean get() = flags shr NILFS_CHECKPOINT_MINOR and 1L != 0L

    companion object {
        /** The entry [bytes], an invalid one refused (nilfs_cpfile_read_checkpoint: -EINVAL). */
        fun parse(bytes: Series<Byte>, cno: Cno): NilfsCheckpoint {
            require(bytes.size >= NILFS_MIN_CHECKPOINT_SIZE) { "a nilfs2 checkpoint is at least $NILFS_MIN_CHECKPOINT_SIZE bytes, not ${bytes.size}" }
            val checkpoint = NilfsCheckpoint(bytes)
            require(!checkpoint.invalid) { "checkpoint $cno is marked invalid" }
            return checkpoint
        }
    }
}

/**
 * Where checkpoint [cno] sits in the checkpoint file (cpfile.c): entries are [entrySize] bytes, [blockSize] / [entrySize] to a block,
 * and the first block's first entries hold the file header, so checkpoint 1 is the first entry after it.
 */
class NilfsCpfile(val blockSize: Int, val entrySize: Int) {
    val entriesPerBlock: Int get() = blockSize / entrySize

    /** mi_first_entry_offset: the entries the header occupies. */
    val firstEntryOffset: Int get() = ceilDiv(NILFS_CPFILE_HEADER_BYTES.toLong(), entrySize.toLong()).toInt()

    /** nilfs_cpfile_get_blkoff: the file block that holds checkpoint [cno]. */
    fun blkoff(cno: Cno): Long = (cno + firstEntryOffset - 1) / entriesPerBlock

    /** nilfs_cpfile_checkpoint_offset: the byte offset of checkpoint [cno] in its block. */
    fun offset(cno: Cno): Int = ((cno + firstEntryOffset - 1) % entriesPerBlock).toInt() * entrySize
}

/**
 * Where entry [nr] sits in a file kept by the persistent object allocator (alloc.c), the DAT and the ifile: entries are [entrySize] bytes,
 * a group is one bitmap's worth of entries (8 * [blockSize]), and a group is laid out as [bitmap block][entry blocks], with a
 * group descriptor block ahead of every blockSize / 4 groups.
 */
class NilfsPalloc(val blockSize: Int, val entrySize: Int) {
    val entriesPerBlock: Int get() = blockSize / entrySize
    val entriesPerGroup: Long get() = blockSize.toLong() * 8
    val groupsPerDescBlock: Int get() = blockSize / 4

    /** mi_blocks_per_group: the entry blocks and the bitmap block. */
    val blocksPerGroup: Long get() = ceilDiv(entriesPerGroup, entriesPerBlock.toLong()) + 1

    /** mi_blocks_per_desc_block: the descriptor block and every group it describes. */
    val blocksPerDescBlock: Long get() = groupsPerDescBlock * blocksPerGroup + 1

    /** nilfs_palloc_entry_blkoff: the file block that holds entry [nr]. */
    fun entryBlkoff(nr: Long): Long {
        val group = nr / entriesPerGroup
        val descBlkoff = group / groupsPerDescBlock * blocksPerDescBlock
        val bitmapBlkoff = descBlkoff + 1 + group % groupsPerDescBlock * blocksPerGroup
        return bitmapBlkoff + 1 + nr % entriesPerGroup / entriesPerBlock
    }

    /** nilfs_palloc_entry_offset: the byte offset of entry [nr] in its block. */
    fun entryOffset(nr: Long): Int = (nr % entriesPerGroup % entriesPerBlock).toInt() * entrySize
}
