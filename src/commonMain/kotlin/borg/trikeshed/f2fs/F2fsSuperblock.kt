package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le
import borg.trikeshed.userspace.nio.Volume

/*
 * struct f2fs_super_block (include/linux/f2fs_fs.h), 3072 bytes, __packed, every word little-endian. Two copies sit
 * on the device: super.c's read_raw_super_block reads block 0 and block 1 of the block device (a block is a page,
 * log_blocksize == PAGE_SHIFT) and takes the first that passes sanity_check_raw_super; the record starts
 * F2FS_SUPER_OFFSET (1024) bytes into its block. If either copy fails the mount runs on with the recovery flag set.
 *
 * The C compares log_blocksize with the host's PAGE_SHIFT. A reader on no host takes the page shift as a parameter;
 * the default is 12, 4 KiB pages, and a 16 KiB-page host's image reads with pageShift = 14.
 */

const val F2FS_SUPER_OFFSET = 1024

/** f2fs_fs.h */
const val F2FS_MIN_LOG_SECTOR_SIZE = 9
const val F2FS_MAX_EXTENSION = 64
const val MAX_DEVICES = 8
const val F2FS_CP_PACKS = 2

/** The persistent logs: the three data heads and the three node heads (f2fs.h NR_CURSEG_*_TYPE). */
const val NR_CURSEG_DATA_TYPE = 3
const val NR_CURSEG_NODE_TYPE = 3
const val NR_CURSEG_PERSIST_TYPE = NR_CURSEG_DATA_TYPE + NR_CURSEG_NODE_TYPE

/** segment.h: SB + 2 (CP + SIT + NAT) + SSA + MAIN. */
const val F2FS_MIN_SEGMENTS = 9

/** f2fs_fs.h: the 16 TB ceiling of a 4-byte block address on 4 KiB blocks, in segments. */
const val F2FS_MAX_SEGMENT = (16 * 1024 * 1024) / 2

/** f2fs.h F2FS_FEATURE_*: the bits of f2fs_super_block.feature this reader acts on. */
const val F2FS_FEATURE_EXTRA_ATTR = 0x00000008L
const val F2FS_FEATURE_FLEXIBLE_INLINE_XATTR = 0x00000040L
const val F2FS_FEATURE_SB_CHKSUM = 0x00000800L
const val F2FS_FEATURE_RO = 0x00004000L
const val F2FS_FEATURE_DEVICE_ALIAS = 0x00008000L
const val F2FS_FEATURE_PACKED_SSA = 0x00010000L

/** struct f2fs_summary is 7 bytes, struct summary_footer 5 (f2fs_fs.h SUMMARY_SIZE, SUM_FOOTER_SIZE). */
const val SUMMARY_SIZE = 7
const val SUM_FOOTER_SIZE = 5

/** sizeof struct f2fs_nat_entry, f2fs_sit_entry, nat_journal_entry, sit_journal_entry. */
const val NAT_ENTRY_BYTES = 9
const val SIT_ENTRY_BYTES = 74
const val NAT_JOURNAL_ENTRY_BYTES = 4 + NAT_ENTRY_BYTES
const val SIT_JOURNAL_ENTRY_BYTES = 4 + SIT_ENTRY_BYTES

class F2fsSuperblock(val bytes: Series<Byte>) {
    val magic: Long get() = bytes.u32le(0)
    val majorVer: Int get() = bytes.u16le(4)
    val minorVer: Int get() = bytes.u16le(6)
    val logSectorSize: Int get() = bytes.u32le(8).toInt()
    val logSectorsPerBlock: Int get() = bytes.u32le(12).toInt()
    val logBlockSize: Int get() = bytes.u32le(16).toInt()
    val logBlocksPerSeg: Int get() = bytes.u32le(20).toInt()
    val segsPerSec: Long get() = bytes.u32le(24)
    val secsPerZone: Long get() = bytes.u32le(28)
    val checksumOffset: Long get() = bytes.u32le(32)

    /** Total user blocks. */
    val blockCount: Long get() = bytes.u64le(36)
    val sectionCount: Long get() = bytes.u32le(44)
    val segmentCount: Long get() = bytes.u32le(48)

    /**
     * segment_count as the mount holds it: sanity_check_area_boundary shortens it in memory (it logs "Fix alignment") when the
     * main area ends before the last segment, so that the segments end where the main area does. Equal to [segmentCount] when it does not.
     */
    val segmentCountAligned: Long get() = (mainEndBlkaddr - segment0Blkaddr) shr logBlocksPerSeg
    val segmentCountCkpt: Long get() = bytes.u32le(52)
    val segmentCountSit: Long get() = bytes.u32le(56)
    val segmentCountNat: Long get() = bytes.u32le(60)
    val segmentCountSsa: Long get() = bytes.u32le(64)
    val segmentCountMain: Long get() = bytes.u32le(68)

    /** The start block of segment 0, the checkpoint area, the SIT, the NAT, the SSA and the main area. */
    val segment0Blkaddr: BlockAddr get() = bytes.u32le(72)
    val cpBlkaddr: BlockAddr get() = bytes.u32le(76)
    val sitBlkaddr: BlockAddr get() = bytes.u32le(80)
    val natBlkaddr: BlockAddr get() = bytes.u32le(84)
    val ssaBlkaddr: BlockAddr get() = bytes.u32le(88)
    val mainBlkaddr: BlockAddr get() = bytes.u32le(92)
    val rootIno: Nid get() = bytes.u32le(96)
    val nodeIno: Nid get() = bytes.u32le(100)
    val metaIno: Nid get() = bytes.u32le(104)
    val uuid: Series<Byte> get() = bytes.field(108, 16)

    /** __le16 volume_name[512], UTF-16LE, as the record holds it. */
    val volumeName: Series<Byte> get() = bytes.field(124, 1024)
    val extensionCount: Long get() = bytes.u32le(1148)

    /** Extra checkpoint blocks after the first: the SIT bitmap's block when it does not fit the first. */
    val cpPayload: Long get() = bytes.u32le(1664)
    val feature: Long get() = bytes.u32le(2180)
    val hotExtCount: Int get() = bytes.u8(2757)
    val crc: Long get() = bytes.u32le(CRC_OFFSET)

    fun hasFeature(mask: Long): Boolean = feature and mask != 0L

    /** F2FS_BLKSIZE: 1 << log_blocksize. */
    val blockSize: Int get() = 1 shl logBlockSize
    val blocksPerSeg: Long get() = 1L shl logBlocksPerSeg

    /** init_sb_info: how many NAT and SIT entries one block holds. */
    val natEntriesPerBlock: Int get() = blockSize / NAT_ENTRY_BYTES
    val sitEntriesPerBlock: Int get() = blockSize / SIT_ENTRY_BYTES

    /** init_sb_info: a summary block is a whole block, or 4096 bytes of one with packed_ssa. */
    val sumBlockSize: Int get() = if (hasFeature(F2FS_FEATURE_PACKED_SSA)) 4096 else blockSize
    val sumsPerBlock: Int get() = blockSize / sumBlockSize
    val entriesInSum: Int get() = sumBlockSize / 8
    val sumEntrySize: Int get() = SUMMARY_SIZE * entriesInSum

    /** The journal's slot in a summary block: what is left after the entries and the footer. */
    val sumJournalSize: Int get() = sumBlockSize - SUM_FOOTER_SIZE - sumEntrySize
    val natJournalEntries: Int get() = (sumJournalSize - 2) / NAT_JOURNAL_ENTRY_BYTES
    val sitJournalEntries: Int get() = (sumJournalSize - 2) / SIT_JOURNAL_ENTRY_BYTES

    /** sbi->total_node_count: the node ids the NAT's live half can hold. */
    val totalNodeCount: Long get() = (segmentCountNat / 2 * blocksPerSeg) * natEntriesPerBlock

    /** The first block past the main area: main_blkaddr plus segment_count_main segments. */
    val mainEndBlkaddr: BlockAddr get() = mainBlkaddr + (segmentCountMain shl logBlocksPerSeg)

    /** Device [i]'s path byte 0 and total_segments (struct f2fs_device, 68 bytes from 2201). */
    fun deviceUsed(i: Int): Boolean = bytes.u8(2201 + 68 * i) != 0
    fun deviceSegments(i: Int): Long = bytes.u32le(2201 + 68 * i + 64)

    companion object {
        /** sizeof(struct f2fs_super_block), and the offset of its crc, the last word. */
        const val BYTES = 3072
        const val CRC_OFFSET = 3068

        /**
         * sanity_check_raw_super over the record at [record] (the 3072 bytes from F2FS_SUPER_OFFSET of the block). The
         * checks run in the C's order and the first failure refuses; the device-is-zoned test needs the host's block
         * device and is not made.
         */
        fun parse(record: Series<Byte>, pageShift: Int = 12): F2fsSuperblock {
            require(record.size >= BYTES) { "a f2fs superblock is $BYTES bytes (struct f2fs_super_block), not ${record.size}" }
            val sb = F2fsSuperblock(record[0 until BYTES])
            require(sb.magic == F2FS_SUPER_MAGIC) { "not a f2fs superblock: magic at 0 is 0x${sb.magic.toString(16)}, not 0x${F2FS_SUPER_MAGIC.toString(16)}" }
            if (sb.hasFeature(F2FS_FEATURE_SB_CHKSUM)) {
                require(sb.checksumOffset == CRC_OFFSET.toLong()) { "invalid superblock checksum_offset ${sb.checksumOffset}, the crc is at $CRC_OFFSET" }
                val crc = crc32le(F2FS_SUPER_MAGIC, record[0 until CRC_OFFSET])
                require(sb.crc == crc) { "invalid superblock checksum: crc at $CRC_OFFSET is ${sb.crc}, the bytes before it make $crc" }
            }
            require(sb.logBlockSize == pageShift) { "invalid log_blocksize (${sb.logBlockSize}), this reader's page shift is $pageShift" }
            require(sb.logBlocksPerSeg == 9) { "invalid log_blocks_per_seg (${sb.logBlocksPerSeg}), a segment is 512 blocks" }
            require(sb.logSectorSize in F2FS_MIN_LOG_SECTOR_SIZE..pageShift) { "invalid log_sectorsize (${sb.logSectorSize}), not in $F2FS_MIN_LOG_SECTOR_SIZE..$pageShift" }
            require(sb.logSectorsPerBlock + sb.logSectorSize == pageShift) {
                "invalid log_sectors_per_block (${sb.logSectorsPerBlock}) with log_sectorsize (${sb.logSectorSize}), together they are the page shift $pageShift"
            }
            val segments = sb.segmentCount
            val main = sb.segmentCountMain
            val sections = sb.sectionCount
            val perSec = sb.segsPerSec
            require(segments in F2FS_MIN_SEGMENTS..F2FS_MAX_SEGMENT) { "invalid segment_count ($segments), not in $F2FS_MIN_SEGMENTS..$F2FS_MAX_SEGMENT" }
            require(sections <= main && sections >= 1 && perSec <= segments && perSec != 0L) { "invalid section_count ($sections) x segs_per_sec ($perSec) in $segments segments" }
            require(main == sections * perSec) { "invalid segment_count_main ($main), not section_count ($sections) * segs_per_sec ($perSec)" }
            require(segments / perSec >= sections) { "small segment_count ($segments), under section_count ($sections) * segs_per_sec ($perSec)" }
            require(segments <= (sb.blockCount shr 9)) { "wrong segment_count / block_count ($segments segments, ${sb.blockCount} blocks)" }
            require(!sb.hasFeature(F2FS_FEATURE_DEVICE_ALIAS) || (sb.deviceUsed(0) && sb.deviceUsed(1))) { "device aliasing requires a multi-device configuration" }
            if (sb.deviceUsed(0)) {
                var devSegments = 0L
                var i = 0
                while (i < MAX_DEVICES && sb.deviceUsed(i)) devSegments += sb.deviceSegments(i++)
                require(segments == devSegments) { "segment_count ($segments) mismatches the total segments of the $i devices ($devSegments)" }
            }
            require(sb.secsPerZone <= sections && sb.secsPerZone != 0L) { "wrong secs_per_zone (${sb.secsPerZone}) in $sections sections" }
            require(sb.extensionCount + sb.hotExtCount <= F2FS_MAX_EXTENSION) {
                "corrupted extension count (${sb.extensionCount} + ${sb.hotExtCount} > $F2FS_MAX_EXTENSION)"
            }
            val payloadMax = sb.blocksPerSeg - F2FS_CP_PACKS - NR_CURSEG_PERSIST_TYPE
            require(sb.cpPayload < payloadMax) { "insane cp_payload (${sb.cpPayload} >= $payloadMax)" }
            require(sb.nodeIno == 1L && sb.metaIno == 2L && sb.rootIno == 3L) { "invalid reserved inodes: node ${sb.nodeIno} meta ${sb.metaIno} root ${sb.rootIno}, not 1, 2, 3" }
            sb.checkAreaBoundary()
            return sb
        }
    }

    /** sanity_check_area_boundary: CP, SIT, NAT, SSA and main area follow one another from segment 0, and the main area ends inside the volume. */
    fun checkAreaBoundary() {
        fun area(name: String, start: BlockAddr, segments: Long, next: BlockAddr) =
            require(start + (segments shl logBlocksPerSeg) == next) { "wrong $name boundary, start($start) end($next) blocks(${segments shl logBlocksPerSeg})" }
        require(segment0Blkaddr == cpBlkaddr) { "mismatch start address, segment0($segment0Blkaddr) cp_blkaddr($cpBlkaddr)" }
        area("CP", cpBlkaddr, segmentCountCkpt, sitBlkaddr)
        area("SIT", sitBlkaddr, segmentCountSit, natBlkaddr)
        area("NAT", natBlkaddr, segmentCountNat, ssaBlkaddr)
        area("SSA", ssaBlkaddr, segmentCountSsa, mainBlkaddr)
        val segmentsEnd = segment0Blkaddr + (segmentCount shl logBlocksPerSeg)
        require(mainEndBlkaddr <= segmentsEnd) { "wrong MAIN_AREA boundary, start($mainBlkaddr) end($segmentsEnd) blocks(${segmentCountMain shl logBlocksPerSeg})" }
    }
}

/** What read_raw_super_block returns: the first valid copy, which copy it was, and the recovery flag the mount carries when the other was not valid. */
class F2fsSuperRead(val superblock: F2fsSuperblock, val copy: Int, val recovery: Boolean)

/**
 * read_raw_super_block: copy 0 and copy 1 at F2FS_SUPER_OFFSET of block 0 and block 1 (a block is a page of 1 shl [pageShift] bytes);
 * the first copy that parses is taken, the other is parsed too so its refusal sets the recovery flag. Both refused is a refusal.
 */
suspend fun Volume.readSuperblock(pageShift: Int = 12): F2fsSuperRead {
    val pageBytes = 1L shl pageShift
    val refusals = mutableListOf<String>()
    var first: F2fsSuperRead? = null
    for (copy in 0..1) {
        try {
            val sb = F2fsSuperblock.parse(readBytes(copy * pageBytes + F2FS_SUPER_OFFSET, F2fsSuperblock.BYTES).toSeries(), pageShift)
            if (first == null) first = F2fsSuperRead(sb, copy, false)
        } catch (e: IllegalArgumentException) {
            refusals += "copy $copy: ${e.message}"
        }
    }
    require(first != null) { "no valid f2fs superblock: ${refusals.joinToString("; ")}" }
    return F2fsSuperRead(first.superblock, first.copy, refusals.isNotEmpty())
}
