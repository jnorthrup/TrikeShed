package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le

/*
 * The node address table (node.h, node.c's f2fs_get_node_info). A node id names one f2fs_nat_entry; the entries are
 * packed NAT_ENTRY_PER_BLOCK to a block, and every NAT block exists twice, one block-pair a segment's width apart
 * in a segment-interleaved layout (current_nat_addr): the checkpoint's NAT version bitmap, a bit per NAT block, says
 * which copy is current. The hot data log's journal in the checkpoint pack holds newer entries, and takes precedence.
 */

/** struct f2fs_nat_entry, __packed, 9 bytes: node_info_from_raw_nat. */
class F2fsNatEntry(val bytes: Series<Byte>) {
    /** The latest version of the node. */
    val version: Int get() = bytes.u8(0)

    /** The inode the node belongs to. */
    val ino: Nid get() = bytes.u32le(1)

    /** Where the node's block is: NULL_ADDR for no node, NEW_ADDR for one allocated and not yet written. */
    val blockAddr: BlockAddr get() = bytes.u32le(5)
}

/**
 * current_nat_addr: block_off = nid / entries-per-block; the pair for block_off starts at
 * nat_blkaddr + 2 * block_off - (block_off mod blocks-per-seg) and the version bitmap bit moves it a segment on.
 */
fun F2fsSuperblock.natBlockAddr(natBitmap: Series<Byte>, nid: Nid): BlockAddr {
    require(nid in 0 until totalNodeCount) { "node id $nid is outside the NAT's $totalNodeCount nodes" }
    val blockOff = (nid / natEntriesPerBlock).toInt()
    val addr = natBlkaddr + (blockOff.toLong() shl 1) - (blockOff.toLong() and (blocksPerSeg - 1))
    return if (natBitmap.testBit(blockOff)) addr + blocksPerSeg else addr
}

/** entries[nid - start_nid] of the NAT block [block], start_nid being the first node id the block holds (f2fs_start_nid). */
fun F2fsSuperblock.natEntryIn(block: Series<Byte>, nid: Nid): F2fsNatEntry {
    val at = (nid % natEntriesPerBlock).toInt() * NAT_ENTRY_BYTES
    return F2fsNatEntry(block.field(at, NAT_ENTRY_BYTES))
}
