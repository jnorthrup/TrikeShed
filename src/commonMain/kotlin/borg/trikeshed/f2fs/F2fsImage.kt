package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.Volume

/*
 * The read path: a f2fs image as blocks of a borg.trikeshed.userspace.nio.Volume. Open reads the superblock (both
 * copies), the valid checkpoint pack and the journals the pack carries; from there a node id resolves through the
 * NAT to a block, and an inode's node tree is a walk of slices of the blocks it names. A block read is one
 * ByteArray, and everything above it is a slice of that array.
 */

class F2fsImage(
    val volume: Volume,
    val read: F2fsSuperRead,
    val checkpoint: F2fsCheckpoint,
    /** The hot data log's journal: NAT entries newer than the NAT blocks. */
    val natJournal: F2fsJournal,
    /** The cold data log's journal: SIT entries newer than the SIT blocks. */
    val sitJournal: F2fsJournal,
) {
    val sb: F2fsSuperblock get() = read.superblock

    /** MAX_BLKADDR: the first block past segment 0 and the mount's segment count. */
    val maxBlkaddr: BlockAddr get() = sb.segment0Blkaddr + (sb.segmentCountAligned shl sb.logBlocksPerSeg)

    /** Filesystem block [addr] as the bytes of the volume. */
    suspend fun block(addr: BlockAddr): Series<Byte> {
        require(addr in sb.segment0Blkaddr until maxBlkaddr) { "block $addr is outside the filesystem's ${sb.segment0Blkaddr} until $maxBlkaddr" }
        return volume.readBytes(addr * sb.blockSize, sb.blockSize).toSeries()
    }

    /** f2fs_get_node_info for [nid]: the journal's entry when it has one, else the entry in the current copy of its NAT block. */
    suspend fun natEntry(nid: Nid): F2fsNatEntry {
        val entry = natJournal.nat(nid) ?: sb.natEntryIn(block(sb.natBlockAddr(checkpoint.natBitmap, nid)), nid)
        val addr = entry.blockAddr
        require(addr == NULL_ADDR || addr == NEW_ADDR || addr == COMPRESS_ADDR || addr in sb.mainBlkaddr until maxBlkaddr) {
            "inconsistent NAT entry: node $nid is at block $addr, outside the main area ${sb.mainBlkaddr} until $maxBlkaddr"
        }
        return entry
    }

    /** The SIT entry of [segno]: the journal's when it has one, else the entry in the current copy of its SIT block; check_block_count runs on it. */
    suspend fun sitEntry(segno: SegNo): F2fsSitEntry {
        val entry = sitJournal.sit(segno) ?: sb.sitEntryIn(block(sb.sitBlockAddr(checkpoint.sitBitmap, segno)), segno)
        entry.check(segno)
        return entry
    }

    /** The SSA's summary block of [segno]. */
    suspend fun summary(segno: SegNo): F2fsSummaryBlock = sb.summaryBlockIn(block(sb.sumBlockAddr(segno)), segno)

    /** The node block of [nid], resolved through the NAT; the footer must name [nid]. A node with no block is a refusal. */
    suspend fun node(nid: Nid): F2fsNode {
        val addr = natEntry(nid).blockAddr
        require(addr != NULL_ADDR && addr != NEW_ADDR && addr != COMPRESS_ADDR) { "node $nid has no block: its NAT entry says $addr" }
        val node = F2fsNode(block(addr))
        require(node.nid == nid) { "inconsistent node block: node $nid at block $addr has a footer for node ${node.nid}" }
        return node
    }

    /** The inode [ino]: its node block, refused when the footer does not name an inode. */
    suspend fun inode(ino: Nid): F2fsInode = F2fsInode.of(node(ino), sb)

    /**
     * The node blocks of inode [ino] as slices, in the order of the file's node tree (node.c get_node_path): the inode, then each of
     * its five i_nid in turn - direct, direct, indirect, indirect, double indirect - each followed by the nodes beneath it. A zero node id
     * is a hole and has no block; a direct node's blocks are data, so the walk stops there.
     */
    suspend fun nodeBlocks(ino: Nid): Series<F2fsNode> {
        val inode = inode(ino)
        val tree = mutableListOf(inode.node)
        suspend fun below(nid: Nid, depth: Int) {
            val child = node(nid)
            require(!child.isInode) { "node $nid under inode $ino is an inode" }
            tree += child
            if (depth > 0) for (k in 0 until child.pointersPerBlock) {
                val grandchild = child.nidAt(k)
                if (grandchild != 0L) below(grandchild, depth - 1)
            }
        }
        for (k in 0 until DEF_NIDS_PER_INODE) {
            val nid = inode.nidAt(k)
            if (nid != 0L) below(nid, if (k < 2) 0 else if (k < 4) 1 else 2)
        }
        return tree.toSeries()
    }

    companion object {
        /**
         * The image on [volume]: the first valid superblock copy, the valid checkpoint pack, and the NAT and SIT journals. With
         * CP_COMPACT_SUM_FLAG the pack's first summary block holds both journals, NAT first (read_compacted_summaries); without it each
         * sits in its log's own summary block, the hot data log's and the cold data log's (read_normal_summaries). A journal with more
         * entries than its slot holds is a refusal (restore_curseg_summaries).
         */
        suspend fun open(volume: Volume, pageShift: Int = 12): F2fsImage {
            val read = volume.readSuperblock(pageShift)
            val sb = read.superblock
            val checkpoint = volume.readCheckpoint(sb)
            val blockSize = sb.blockSize
            suspend fun packBlock(at: BlockAddr) = volume.readBytes(at * blockSize, blockSize).toSeries()
            val journals = if (checkpoint.hasFlag(CP_COMPACT_SUM_FLAG)) {
                val sum = packBlock(checkpoint.packStart + checkpoint.cpPackStartSum)
                F2fsJournal(sum.field(0, sb.sumJournalSize)) j F2fsJournal(sum.field(sb.sumJournalSize, sb.sumJournalSize))
            } else {
                val base = if (checkpoint.existNodeSummaries) NR_CURSEG_PERSIST_TYPE else NR_CURSEG_DATA_TYPE
                fun sumBlockOf(log: F2fsLog) = checkpoint.packStart + checkpoint.cpPackTotalBlockCount - (base + 1) + log.ordinal
                val hot = packBlock(sumBlockOf(F2fsLog.CURSEG_HOT_DATA))
                val cold = packBlock(sumBlockOf(F2fsLog.CURSEG_COLD_DATA))
                F2fsJournal(hot.field(sb.sumEntrySize, sb.sumJournalSize)) j F2fsJournal(cold.field(sb.sumEntrySize, sb.sumJournalSize))
            }
            val (nat, sit) = journals
            require(nat.count <= sb.natJournalEntries && sit.count <= sb.sitJournalEntries) {
                "invalid journal entries: nats ${nat.count} of ${sb.natJournalEntries}, sits ${sit.count} of ${sb.sitJournalEntries}"
            }
            return F2fsImage(volume, read, checkpoint, nat, sit)
        }
    }
}
