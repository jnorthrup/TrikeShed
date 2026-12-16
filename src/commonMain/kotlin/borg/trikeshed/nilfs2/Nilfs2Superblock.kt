package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * struct nilfs_super_block (include/uapi/linux/nilfs2_ondisk.h), 1024 bytes, two copies: the primary at byte
 * NILFS_SB_OFFSET_BYTES, the secondary in the last whole 4 KiB of the device (NILFS_SB2_OFFSET_BYTES). The kernel
 * takes the one whose magic and checksum hold (nilfs_valid_sb) and, when both do, the one with the greater s_last_cno
 * (nilfs_load_super_block); the layout checks of nilfs_store_disk_layout and the feature check then refuse the volume.
 *
 * The brief's "checkpoint and bmap inode numbers" are not superblock fields: the special inodes are the constants
 * below (NILFS_DAT_INO .. NILFS_IFILE_INO), the DAT, checkpoint and segment-usage inodes sit in the super root, and
 * the ifile's inode sits in a checkpoint.
 */

/** NILFS_SB_OFFSET_BYTES: where the primary superblock starts. */
const val NILFS_SB_OFFSET_BYTES = 1024L

/** NILFS_SUPER_MAGIC (include/uapi/linux/magic.h). */
const val NILFS_SUPER_MAGIC = 0x3434

/** sizeof(struct nilfs_super_block): the record, s_reserved included. */
const val NILFS_SUPER_BLOCK_BYTES = 1024

/** The offset of s_sum: the checksum covers the record with these four bytes taken as zero. */
const val NILFS_SB_SUM_OFFSET = 16

const val NILFS_MIN_SUPP_REV = 2L
const val NILFS_MIN_BLOCK_SIZE = 1024
const val NILFS_MAX_BLOCK_SIZE = 65536
const val NILFS_SEG_MIN_BLOCKS = 16L
const val NILFS_MIN_INODE_SIZE = 128

/** Special inode numbers. */
const val NILFS_ROOT_INO: Ino = 2
const val NILFS_DAT_INO: Ino = 3
const val NILFS_CPFILE_INO: Ino = 4
const val NILFS_SUFILE_INO: Ino = 5
const val NILFS_IFILE_INO: Ino = 6

/** The first inode number a user file can have; s_first_ino may not be less. */
const val NILFS_USER_INO: Ino = 11

/** NILFS_SB2_OFFSET_BYTES(devsize): the secondary superblock's byte offset on a device of [deviceBytes]. */
fun nilfsSecondaryOffset(deviceBytes: Long): Long = ((deviceBytes shr 12) - 1) shl 12

/** The checksum a superblock record must carry: crc32_le over the record's s_bytes with s_sum read as four zero bytes. */
fun nilfsSuperBlockSum(record: Series<Byte>, crcSeed: Int, sumBytes: Int): Int {
    val zeroSum: Series<Byte> = 4 j { _: Int -> 0.toByte() }
    val head = crc32le(crcSeed, record.field(0, NILFS_SB_SUM_OFFSET))
    return crc32le(crc32le(head, zeroSum), record.field(NILFS_SB_SUM_OFFSET + 4, sumBytes - NILFS_SB_SUM_OFFSET - 4))
}

class NilfsSuperBlock(val bytes: Series<Byte>) {
    val revLevel: Long get() = bytes.u32le(0)
    val minorRevLevel: Int get() = bytes.u16le(4)
    val magic: Int get() = bytes.u16le(6)

    /** s_bytes: how many bytes of the record the checksum covers. */
    val sumBytes: Int get() = bytes.u16le(8)
    val flags: Int get() = bytes.u16le(10)
    val crcSeed: Int get() = bytes.u32le(12).toInt()
    val sum: Int get() = bytes.u32le(16).toInt()

    /** s_log_block_size: the block size is 1 << (this + 10). */
    val logBlockSize: Long get() = bytes.u32le(20)
    val blockSize: Int get() = NILFS_MIN_BLOCK_SIZE shl logBlockSize.toInt()
    val nsegments: Long get() = bytes.u64le(24)
    val devSize: Long get() = bytes.u64le(32)

    /** The disk block number of the first segment. */
    val firstDataBlock: Blocknr get() = bytes.u64le(40)
    val blocksPerSegment: Long get() = bytes.u32le(48)
    val rSegmentsPercentage: Long get() = bytes.u32le(52)
    val lastCno: Cno get() = bytes.u64le(56)

    /** The disk block of the partial segment written last: the log that holds the super root. */
    val lastPseg: Blocknr get() = bytes.u64le(64)

    /** The sequence number of the segment written last. */
    val lastSeq: Long get() = bytes.u64le(72)
    val freeBlocksCount: Long get() = bytes.u64le(80)
    val ctime: Long get() = bytes.u64le(88)
    val mtime: Long get() = bytes.u64le(96)
    val wtime: Long get() = bytes.u64le(104)
    val mntCount: Int get() = bytes.u16le(112)
    val maxMntCount: Int get() = bytes.u16le(114)
    val state: Int get() = bytes.u16le(116)
    val errors: Int get() = bytes.u16le(118)
    val lastcheck: Long get() = bytes.u64le(120)
    val checkinterval: Long get() = bytes.u32le(128)
    val creatorOs: Long get() = bytes.u32le(132)
    val firstIno: Ino get() = bytes.u32le(140)
    val inodeSize: Int get() = bytes.u16le(144)
    val datEntrySize: Int get() = bytes.u16le(146)
    val checkpointSize: Int get() = bytes.u16le(148)
    val segmentUsageSize: Int get() = bytes.u16le(150)
    val uuid: Series<Byte> get() = bytes.field(152, 16)
    val volumeName: Series<Byte> get() = bytes.field(168, 80)
    val cInterval: Long get() = bytes.u32le(248)
    val cBlockMax: Long get() = bytes.u32le(252)
    val featureCompat: Long get() = bytes.u64le(256)
    val featureCompatRo: Long get() = bytes.u64le(264)
    val featureIncompat: Long get() = bytes.u64le(272)

    /** The segment whose blocks start at [blocknr]: nilfs_get_segnum_of_block. */
    fun segnumOf(blocknr: Blocknr): Segnum = blocknr / blocksPerSegment

    /** nilfs_get_segment_range: the first block of segment [segnum]; segment 0 starts at s_first_data_block. */
    fun segmentStart(segnum: Segnum): Blocknr = if (segnum == 0L) firstDataBlock else blocksPerSegment * segnum

    /** nilfs_get_segment_range: the last block of segment [segnum]. */
    fun segmentEnd(segnum: Segnum): Blocknr = blocksPerSegment * segnum + blocksPerSegment - 1

    companion object {
        /**
         * The record at [bytes], refused as the kernel refuses it: nilfs_valid_sb (magic, s_bytes, checksum), then
         * nilfs_store_disk_layout (revision, inode size, first inode, segment size, reserved percentage, segment count),
         * nilfs_get_blocksize and nilfs_check_feature_compatibility. Every message names the field and the value.
         */
        fun parse(bytes: Series<Byte>): NilfsSuperBlock {
            require(bytes.size >= NILFS_SUPER_BLOCK_BYTES) { "a nilfs2 superblock is $NILFS_SUPER_BLOCK_BYTES bytes, not ${bytes.size}" }
            val sb = NilfsSuperBlock(bytes)
            require(sb.magic == NILFS_SUPER_MAGIC) { "not a nilfs2 superblock: s_magic is 0x${sb.magic.toString(16)}, not 0x${NILFS_SUPER_MAGIC.toString(16)}" }
            require(sb.sumBytes >= NILFS_SB_SUM_OFFSET + 4 && sb.sumBytes <= NILFS_SUPER_BLOCK_BYTES) {
                "s_bytes is ${sb.sumBytes}: not within ${NILFS_SB_SUM_OFFSET + 4}..$NILFS_SUPER_BLOCK_BYTES"
            }
            val sum = nilfsSuperBlockSum(bytes, sb.crcSeed, sb.sumBytes)
            require(sum == sb.sum) { "nilfs2 superblock checksum 0x${sb.sum.toUInt().toString(16)} does not match the record's 0x${sum.toUInt().toString(16)}" }
            require(sb.revLevel >= NILFS_MIN_SUPP_REV) { "unsupported nilfs2 revision ${sb.revLevel}.${sb.minorRevLevel}, this read path needs $NILFS_MIN_SUPP_REV or later" }
            require(sb.logBlockSize in 0..6) { "bad nilfs2 block size: s_log_block_size ${sb.logBlockSize} is beyond 2^6 KiB" }
            require(sb.inodeSize >= NILFS_MIN_INODE_SIZE && sb.inodeSize <= sb.blockSize) {
                "nilfs2 inode size ${sb.inodeSize} is not within $NILFS_MIN_INODE_SIZE..${sb.blockSize}"
            }
            require(nilfsSuperRootBytes(sb.inodeSize) <= sb.blockSize) { "nilfs2 inode size ${sb.inodeSize} makes a super root larger than a block" }
            require(sb.firstIno >= NILFS_USER_INO) { "nilfs2 s_first_ino ${sb.firstIno} is below $NILFS_USER_INO" }
            require(sb.blocksPerSegment >= NILFS_SEG_MIN_BLOCKS) { "nilfs2 segment of ${sb.blocksPerSegment} blocks is below $NILFS_SEG_MIN_BLOCKS" }
            require(sb.rSegmentsPercentage in 1..99) { "nilfs2 s_r_segments_percentage ${sb.rSegmentsPercentage} is not within 1..99" }
            require(sb.nsegments >= 0 && sb.nsegments <= Long.MAX_VALUE / sb.blocksPerSegment) { "nilfs2 segment count ${sb.nsegments} exceeds the addressable blocks" }
            require(sb.featureIncompat == 0L) { "nilfs2 s_feature_incompat 0x${sb.featureIncompat.toString(16)} holds features this read path does not know" }
            return sb
        }
    }
}

/**
 * nilfs_load_super_block's choice between the two copies: the secondary only when it is valid and the primary is not or
 * its s_last_cno is greater. When the chosen copy places the secondary's offset [secondaryOffset] inside the segment
 * area (nilfs_sb2_bad_offset) the secondary is dropped and the primary stands. Null when no copy stands.
 */
fun nilfsChooseSuperBlock(primary: NilfsSuperBlock?, secondary: NilfsSuperBlock?, secondaryOffset: Long): NilfsSuperBlock? {
    val chosen = if (secondary != null && (primary == null || secondary.lastCno > primary.lastCno)) secondary else primary
    val inSegments = chosen != null && (secondaryOffset shr (chosen.logBlockSize.toInt() + 10)) / chosen.blocksPerSegment < chosen.nsegments
    return if (inSegments) primary else chosen
}

/** nilfsSuperRootBytes(inode_size): the super root's header and its three inodes. */
fun nilfsSuperRootBytes(inodeSize: Int): Int = NILFS_SR_HEADER_BYTES + 3 * inodeSize

/** offsetof(struct nilfs_super_root, sr_dat). */
const val NILFS_SR_HEADER_BYTES = 16
