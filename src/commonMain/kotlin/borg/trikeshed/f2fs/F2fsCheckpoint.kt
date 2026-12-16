package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le
import borg.trikeshed.userspace.nio.Volume

/*
 * struct f2fs_checkpoint (include/linux/f2fs_fs.h), __packed, little-endian. The checkpoint area holds two packs
 * (F2FS_CP_PACKS), one a segment after the other from cp_blkaddr. A pack is its head block, cp_payload more blocks
 * (the SIT version bitmap when it does not fit the head), the orphan blocks, the compact data summaries and the
 * node summaries; cp_pack_total_block_count is its length and its last block is a copy of the head's checkpoint.
 * checkpoint.c's f2fs_get_valid_checkpoint takes the pack whose head and tail agree on a valid crc and a version,
 * and the later version of two such packs (ver_after).
 */

/** f2fs_fs.h CP_*_FLAG: the bits of ckpt_flags this reader acts on. */
const val CP_UMOUNT_FLAG = 0x00000001L
const val CP_COMPACT_SUM_FLAG = 0x00000004L
const val CP_ERROR_FLAG = 0x00000008L
const val CP_FASTBOOT_FLAG = 0x00000020L
const val CP_NAT_BITS_FLAG = 0x00000080L
const val CP_LARGE_NAT_BITMAP_FLAG = 0x00000400L

/** offsetof(struct f2fs_checkpoint, sit_nat_version_bitmap): the header proper ends here. */
const val CP_MIN_CHKSUM_OFFSET = 192

/** segment.h */
const val F2FS_MIN_META_SEGMENTS = 8

/** f2fs.h enum log_type: the six persistent logs, in the order the checkpoint's current-segment arrays use. */
enum class F2fsLog { CURSEG_HOT_DATA, CURSEG_WARM_DATA, CURSEG_COLD_DATA, CURSEG_HOT_NODE, CURSEG_WARM_NODE, CURSEG_COLD_NODE }

/**
 * The checkpoint of one pack: [blocks] are its head block and its cp_payload payload blocks, [packStart] the block
 * the pack begins at (__start_cp_addr: cp_blkaddr, or one segment on for pack 2).
 */
class F2fsCheckpoint(val blocks: Series<Series<Byte>>, val packStart: BlockAddr) {
    val head: Series<Byte> get() = blocks[0]

    /** The checkpoint version: checkpoint_ver. */
    val version: Long get() = head.u64le(0)
    val userBlockCount: Long get() = head.u64le(8)
    val validBlockCount: Long get() = head.u64le(16)
    val rsvdSegmentCount: Long get() = head.u32le(24)
    val overprovSegmentCount: Long get() = head.u32le(28)
    val freeSegmentCount: Long get() = head.u32le(32)
    val ckptFlags: Long get() = head.u32le(132)

    /** The length of the pack, head to last node summary. */
    val cpPackTotalBlockCount: Long get() = head.u32le(136)

    /** The pack's block where the data summaries begin. */
    val cpPackStartSum: Long get() = head.u32le(140)
    val validNodeCount: Long get() = head.u32le(144)
    val validInodeCount: Long get() = head.u32le(148)
    val nextFreeNid: Nid get() = head.u32le(152)
    val sitVerBitmapBytesize: Long get() = head.u32le(156)
    val natVerBitmapBytesize: Long get() = head.u32le(160)
    val checksumOffset: Long get() = head.u32le(164)
    val elapsedTime: Long get() = head.u64le(168)

    fun hasFlag(mask: Long): Boolean = ckptFlags and mask != 0L

    /** The current segment of [log]: cur_data_segno[i] for a data log, cur_node_segno[i] for a node log. */
    fun curSegno(log: F2fsLog): SegNo = if (log.ordinal < NR_CURSEG_DATA_TYPE) head.u32le(84 + 4 * log.ordinal) else head.u32le(36 + 4 * (log.ordinal - NR_CURSEG_DATA_TYPE))

    /** The next block offset to write in the current segment of [log]: cur_data_blkoff[i] or cur_node_blkoff[i]. */
    fun curBlkoff(log: F2fsLog): Int = if (log.ordinal < NR_CURSEG_DATA_TYPE) head.u16le(116 + 2 * log.ordinal) else head.u16le(68 + 2 * (log.ordinal - NR_CURSEG_DATA_TYPE))

    /** The allocation type of the current segment of [log]: alloc_type[i], 0 LFS and 1 SSR. */
    fun allocType(log: F2fsLog): Int = head.u8(176 + log.ordinal)

    /** The NAT version bitmap, one bit per NAT block: set means the second copy of that block is the current one (__bitmap_ptr). */
    val natBitmap: Series<Byte>
        get() = when {
            hasFlag(CP_LARGE_NAT_BITMAP_FLAG) -> head.field(CP_MIN_CHKSUM_OFFSET + 4, natVerBitmapBytesize.toInt())
            else -> head.field(CP_MIN_CHKSUM_OFFSET + (if (blocks.size > 1) 0 else sitVerBitmapBytesize.toInt()), natVerBitmapBytesize.toInt())
        }

    /** The SIT version bitmap, one bit per SIT block, the same rule as [natBitmap]. */
    val sitBitmap: Series<Byte>
        get() = when {
            hasFlag(CP_LARGE_NAT_BITMAP_FLAG) -> head.field(CP_MIN_CHKSUM_OFFSET + 4 + natVerBitmapBytesize.toInt(), sitVerBitmapBytesize.toInt())
            blocks.size > 1 -> blocks[1].field(0, sitVerBitmapBytesize.toInt())
            else -> head.field(CP_MIN_CHKSUM_OFFSET, sitVerBitmapBytesize.toInt())
        }

    /** __exist_node_summaries: the pack carries the node logs' summaries only after a clean umount or a fastboot. */
    val existNodeSummaries: Boolean get() = hasFlag(CP_UMOUNT_FLAG or CP_FASTBOOT_FLAG)

    /**
     * f2fs_sanity_check_ckpt against [sb]: the layout, the counts, the current segments, the bitmaps and where they sit in the pack.
     * The first failure refuses, in the C's order.
     */
    fun check(sb: F2fsSuperblock) {
        val readOnly = sb.hasFeature(F2FS_FEATURE_RO)
        val fsmeta = sb.segmentCountCkpt + sb.segmentCountSit + sb.segmentCountNat + rsvdSegmentCount + sb.segmentCountSsa
        require(fsmeta < sb.segmentCountAligned) { "wrong layout: the metadata areas take $fsmeta of ${sb.segmentCountAligned} segments" }
        require(readOnly || (fsmeta >= F2FS_MIN_META_SEGMENTS && overprovSegmentCount != 0L && rsvdSegmentCount != 0L)) {
            "wrong layout, check the mkfs version: metadata $fsmeta segments, overprovision $overprovSegmentCount, reserved $rsvdSegmentCount"
        }
        val blocksPerSeg = sb.blocksPerSeg
        val userBlocksCeiling = (sb.segmentCountMain + (if (readOnly) 1 else 0)) shl sb.logBlocksPerSeg
        require(userBlockCount != 0L && userBlockCount < userBlocksCeiling) { "wrong user_block_count: $userBlockCount of at most $userBlocksCeiling" }
        require(validBlockCount <= userBlockCount) { "wrong valid_block_count: $validBlockCount, user_block_count $userBlockCount" }
        val availNodes = sb.totalNodeCount - 3
        require(validNodeCount <= availNodes) { "wrong valid_node_count: $validNodeCount, avail_node_count $availNodes" }
        for (log in F2fsLog.entries) {
            require(curSegno(log) < sb.segmentCountMain && curBlkoff(log) < blocksPerSeg) {
                "$log current segment ${curSegno(log)} offset ${curBlkoff(log)} is outside the main area's ${sb.segmentCountMain} segments of $blocksPerSeg blocks"
            }
        }
        if (!readOnly) for (a in F2fsLog.entries) for (b in F2fsLog.entries) {
            require(a.ordinal >= b.ordinal || curSegno(a) != curSegno(b)) { "$a and $b have the same current segment ${curSegno(a)}" }
        }
        val sitSegs = sb.segmentCountSit
        val natSegs = sb.segmentCountNat
        require(sitVerBitmapBytesize == ((sitSegs / 2) shl sb.logBlocksPerSeg) / 8 && natVerBitmapBytesize == ((natSegs / 2) shl sb.logBlocksPerSeg) / 8) {
            "wrong bitmap size: sit $sitVerBitmapBytesize, nat $natVerBitmapBytesize"
        }
        val sitBlkCnt = (sb.segmentCountMain + sb.sitEntriesPerBlock - 1) / sb.sitEntriesPerBlock
        require(sitVerBitmapBytesize * 8 >= sitBlkCnt) { "wrong bitmap size: sit $sitVerBitmapBytesize bytes for $sitBlkCnt SIT blocks" }
        require(cpPackStartSum >= sb.cpPayload + 1 && cpPackStartSum <= blocksPerSeg - 1 - NR_CURSEG_PERSIST_TYPE) { "wrong cp_pack_start_sum: $cpPackStartSum" }
        val packBytes = (sb.cpPayload + 1) * sb.blockSize
        val natEnd: Long
        val sitEnd: Long
        when {
            hasFlag(CP_LARGE_NAT_BITMAP_FLAG) -> { natEnd = CP_MIN_CHKSUM_OFFSET + 4 + natVerBitmapBytesize; sitEnd = natEnd + sitVerBitmapBytesize }
            sb.cpPayload > 0 -> { natEnd = CP_MIN_CHKSUM_OFFSET + natVerBitmapBytesize; sitEnd = sb.blockSize + sitVerBitmapBytesize }
            else -> { sitEnd = CP_MIN_CHKSUM_OFFSET + sitVerBitmapBytesize; natEnd = sitEnd + natVerBitmapBytesize }
        }
        require(sitEnd <= packBytes && natEnd <= packBytes) { "bitmaps do not fit the checkpoint pack: sit ends at $sitEnd, nat at $natEnd, the pack is $packBytes bytes" }
        require(!hasFlag(CP_LARGE_NAT_BITMAP_FLAG) || checksumOffset == CP_MIN_CHKSUM_OFFSET.toLong()) {
            "the deprecated layout of large_nat_bitmap, checksum_offset $checksumOffset, not $CP_MIN_CHKSUM_OFFSET"
        }
        val natBitsBytes = (natSegs shl sb.logBlocksPerSeg) / 8
        val natBitsBlocks = ((natBitsBytes shl 1) + 8 + sb.blockSize - 1) / sb.blockSize
        require(!hasFlag(CP_NAT_BITS_FLAG) || sb.cpPayload + F2FS_CP_PACKS + NR_CURSEG_PERSIST_TYPE + natBitsBlocks < blocksPerSeg) {
            "insane cp_payload ${sb.cpPayload} with $natBitsBlocks nat_bits blocks"
        }
        require(!hasFlag(CP_ERROR_FLAG)) { "the checkpoint has CP_ERROR_FLAG set: run fsck" }
    }

    companion object {
        /**
         * get_checkpoint_version: [block] is one checkpoint block. Its checksum_offset must lie in CP_MIN_CHKSUM_OFFSET..blocksize-4 and the
         * crc there must match f2fs_checkpoint_chksum: crc32_le seeded with the magic over the bytes before it, and over the bytes after
         * it when it is not the last word. Returns the version.
         */
        fun blockVersion(block: Series<Byte>): Long {
            val crcOffset = block.u32le(164)
            val last = block.size - 4
            require(crcOffset in CP_MIN_CHKSUM_OFFSET..last) { "invalid checkpoint crc_offset $crcOffset, not in $CP_MIN_CHKSUM_OFFSET..$last" }
            val at = crcOffset.toInt()
            val before = crc32le(F2FS_SUPER_MAGIC, block[0 until at])
            val crc = if (at < last) crc32le(before, block[at + 4 until block.size]) else before
            require(block.u32le(at) == crc) { "invalid checkpoint crc: stored ${block.u32le(at)} at $at, computed $crc" }
            return block.u64le(0)
        }
    }
}

/**
 * validate_checkpoint for the pack at [start]: the head block's version, the pack length bounded by a segment and over two,
 * and the last block of the pack carrying the same version. Returns the head's bytes, or null for a pack that is not valid.
 */
suspend fun Volume.validPackHead(sb: F2fsSuperblock, start: BlockAddr): Series<Byte>? {
    val blockSize = sb.blockSize
    return try {
        val head = readBytes(start * blockSize, blockSize).toSeries()
        val version = F2fsCheckpoint.blockVersion(head)
        val blocks = head.u32le(136)
        require(blocks <= sb.blocksPerSeg && blocks > F2FS_CP_PACKS) { "invalid cp_pack_total_block_count: $blocks" }
        val tail = readBytes((start + blocks - 1) * blockSize, blockSize).toSeries()
        if (F2fsCheckpoint.blockVersion(tail) == version) head else null
    } catch (e: IllegalArgumentException) {
        null
    }
}

/**
 * f2fs_get_valid_checkpoint: both packs are validated; the one with the later version wins (ver_after: a signed difference), pack 1 on a tie.
 * The winner's payload blocks are read after its head, and f2fs_sanity_check_ckpt runs. Neither pack valid is a refusal.
 */
suspend fun Volume.readCheckpoint(sb: F2fsSuperblock): F2fsCheckpoint {
    val blockSize = sb.blockSize
    val pack1 = sb.cpBlkaddr
    val pack2 = pack1 + sb.blocksPerSeg
    val head1 = validPackHead(sb, pack1)
    val head2 = validPackHead(sb, pack2)
    require(head1 != null || head2 != null) { "no valid checkpoint pack at blocks $pack1 and $pack2" }
    val second = head1 == null || (head2 != null && head2.u64le(0) - head1.u64le(0) > 0)
    val start = if (second) pack2 else pack1
    val head = (if (second) head2 else head1)!!
    val blocks = mutableListOf(head)
    for (k in 1..sb.cpPayload.toInt()) blocks += readBytes((start + k) * blockSize, blockSize).toSeries()
    return F2fsCheckpoint(blocks.toSeries(), start).also { it.check(sb) }
}
