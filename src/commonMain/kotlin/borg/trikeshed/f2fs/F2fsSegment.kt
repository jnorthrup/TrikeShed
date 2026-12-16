package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * One segment's records: its SIT entry (segment.h, segment.c) and its summary block in the SSA (f2fs_fs.h).
 *
 * The SIT is the segment information table: a struct f2fs_sit_entry per main-area segment, SIT_ENTRY_PER_BLOCK to a
 * block, every SIT block in two copies sit_blocks apart with the checkpoint's SIT version bitmap choosing (current_sit_addr).
 * The SSA is the segment summary area: one summary block per segment, packed sums_per_block to a block, a struct
 * f2fs_summary per block of the segment saying which node, and which slot in it, owns that block.
 * The cold data log's journal in the checkpoint pack holds newer SIT entries and takes precedence.
 */

/** f2fs_fs.h SIT_VBLOCKS_SHIFT / SIT_VBLOCKS_MASK: vblocks holds the allocation type in [15:10] and the valid block count in [9:0]. */
const val SIT_VBLOCKS_SHIFT = 10
const val SIT_VBLOCKS_MASK = (1 shl SIT_VBLOCKS_SHIFT) - 1

/** struct f2fs_sit_entry, __packed, 74 bytes. */
class F2fsSitEntry(val bytes: Series<Byte>) {
    val vblocks: Int get() = bytes.u16le(0)

    /** GET_SIT_VBLOCKS: how many blocks of the segment are valid. */
    val validBlocks: Int get() = vblocks and SIT_VBLOCKS_MASK

    /** GET_SIT_TYPE: the log type the segment was allocated to (a F2fsLog ordinal for the persistent logs). */
    val type: Int get() = vblocks shr SIT_VBLOCKS_SHIFT

    /** The validity bitmap, a bit per block of the segment, in little-endian bit order (test_bit_le). */
    val validMap: Series<Byte> get() = bytes.field(2, 64)

    /** The segment's age for cleaning. */
    val mtime: Long get() = bytes.u64le(66)

    /** Block [k] of the segment is valid: bit k of the map, least significant bit of each byte first. */
    fun isValid(k: Int): Boolean = validMap.u8(k shr 3) and (1 shl (k and 7)) != 0

    /**
     * check_block_count: the count in vblocks is the number of bits set in the map. A zoned device's usable blocks per segment
     * can be fewer than the 512 the map has bits for; none is modelled here, so the map's 512 bits are all usable.
     */
    fun check(segno: SegNo) {
        var set = 0
        for (k in 0 until validMap.size) set += validMap.u8(k).countOneBits()
        require(validBlocks == set) { "segment $segno: SIT vblocks says $validBlocks valid blocks, the map has $set" }
    }
}

/** current_sit_addr: sit_base_addr + segno / entries-per-block, and the version bitmap bit moves it sit_blocks on (half the SIT's segments' blocks). */
fun F2fsSuperblock.sitBlockAddr(sitBitmap: Series<Byte>, segno: SegNo): BlockAddr {
    require(segno in 0 until segmentCountMain) { "segment $segno is outside the main area's $segmentCountMain segments" }
    val blockOff = (segno / sitEntriesPerBlock).toInt()
    val addr = sitBlkaddr + blockOff
    return if (sitBitmap.testBit(blockOff)) addr + ((segmentCountSit shr 1) shl logBlocksPerSeg) else addr
}

/** The entry of [segno] in the SIT block [block]: entries[segno mod entries-per-block]. */
fun F2fsSuperblock.sitEntryIn(block: Series<Byte>, segno: SegNo): F2fsSitEntry {
    val at = (segno % sitEntriesPerBlock).toInt() * SIT_ENTRY_BYTES
    return F2fsSitEntry(block.field(at, SIT_ENTRY_BYTES))
}

/** struct f2fs_summary, __packed, 7 bytes: the owner of one block of a segment. */
class F2fsSummary(val bytes: Series<Byte>) {
    /** The parent node id: a data block's dnode, or a node block's own nid. */
    val nid: Nid get() = bytes.u32le(0)
    val version: Int get() = bytes.u8(4)

    /** A data block's index in its parent node. */
    val ofsInNode: Int get() = bytes.u16le(5)
}

/** f2fs_fs.h SUM_TYPE_NODE and SUM_TYPE_DATA: the footer's entry_type. */
const val SUM_TYPE_NODE = 1
const val SUM_TYPE_DATA = 0

/**
 * struct f2fs_journal: an entry count (n_nats or n_sits, the one word) and the entries, which of the two kinds the
 * log it belongs to says. f2fs_lookup_journal_in_cursum is a linear search by nid or segno.
 */
class F2fsJournal(val bytes: Series<Byte>) {
    val count: Int get() = bytes.u16le(0)

    /** The NAT entry of [nid] when the journal holds one: struct nat_journal_entry is the nid and a f2fs_nat_entry. */
    fun nat(nid: Nid): F2fsNatEntry? {
        for (i in 0 until count) {
            val at = 2 + i * NAT_JOURNAL_ENTRY_BYTES
            if (bytes.u32le(at) == nid) return F2fsNatEntry(bytes.field(at + 4, NAT_ENTRY_BYTES))
        }
        return null
    }

    /** The SIT entry of [segno] when the journal holds one: struct sit_journal_entry is the segno and a f2fs_sit_entry. */
    fun sit(segno: SegNo): F2fsSitEntry? {
        for (i in 0 until count) {
            val at = 2 + i * SIT_JOURNAL_ENTRY_BYTES
            if (bytes.u32le(at) == segno) return F2fsSitEntry(bytes.field(at + 4, SIT_ENTRY_BYTES))
        }
        return null
    }
}

/** One segment's summary block: struct f2fs_summary entries, then the journal, then the footer, in [F2fsSuperblock.sumBlockSize] bytes. */
class F2fsSummaryBlock(val bytes: Series<Byte>, val sb: F2fsSuperblock) {
    /** The summary of block [k] of the segment. */
    fun entry(k: Int): F2fsSummary {
        require(k in 0 until sb.entriesInSum) { "summary entry $k is outside the block's ${sb.entriesInSum} entries" }
        return F2fsSummary(bytes.field(k * SUMMARY_SIZE, SUMMARY_SIZE))
    }

    /** sum_journal: after the entries, [F2fsSuperblock.sumJournalSize] bytes. */
    val journal: F2fsJournal get() = F2fsJournal(bytes.field(sb.sumEntrySize, sb.sumJournalSize))

    /** struct summary_footer: SUM_TYPE_NODE or SUM_TYPE_DATA, then the checksum. */
    val entryType: Int get() = bytes.u8(sb.sumBlockSize - SUM_FOOTER_SIZE)
    val checkSum: Long get() = bytes.u32le(sb.sumBlockSize - SUM_FOOTER_SIZE + 1)
}

/** GET_SUM_BLOCK: ssa_blkaddr + segno / sums_per_block, the block that holds the summary of [segno]. */
fun F2fsSuperblock.sumBlockAddr(segno: SegNo): BlockAddr {
    require(segno in 0 until segmentCountMain) { "segment $segno is outside the main area's $segmentCountMain segments" }
    return ssaBlkaddr + segno / sumsPerBlock
}

/** The summary block of [segno] within [block], the block [sumBlockAddr] names: SUM_BLK_PAGE_ADDR, segno mod sums_per_block summaries in. */
fun F2fsSuperblock.summaryBlockIn(block: Series<Byte>, segno: SegNo): F2fsSummaryBlock =
    F2fsSummaryBlock(block.field((segno % sumsPerBlock).toInt() * sumBlockSize, sumBlockSize), this)
