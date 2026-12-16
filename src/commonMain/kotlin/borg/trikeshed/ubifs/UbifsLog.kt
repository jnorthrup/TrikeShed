package borg.trikeshed.ubifs

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * The log and the journal heads (log.c, replay.c). "The log is a fixed area on the flash which does not contain any data but refers to buds. The log
 * is a part of the journal." Writes since the last commit go to bud LEBs in the main area, one bud at a time per journal head; the log records which:
 *
 *   struct ubifs_cs_node   commit start, 32 bytes    24 cmt_no le64
 *   struct ubifs_ref_node  LEB reference, 64 bytes   24 lnum le32   28 offs le32   32 jhead le32   36 padding[28]
 *
 * The log starts at the master's log_lnum with a commit start node whose cmt_no is the master's, and runs through the log LEBs in a ring (ubifs_next_log_lnum),
 * each LEB a run of reference nodes after its first node. replay_log_leb reads a LEB and stops at the first one whose first node is older than the commit
 * start (a committed LEB UBIFS only un-mapped, not erased). The last LEB with nodes holds the log head: lhead_lnum and, at the end of its nodes, lhead_offs.
 *
 * A bud's nodes are applied over the committed index on mount (replay_buds); that replay is not ported, so an image with a non-empty journal reads as
 * its last commit. The log the kernel formats an empty volume with (sb.c create_default_filesystem) is the commit start node alone; what mkfs.ubifs
 * (mtd-utils, not in this tree) and an unmount leave in it has not been checked.
 */

/** The journal heads (UBIFS_GC_HEAD and its kin): which head a bud belongs to. */
enum class UbifsJhead(val jhead: Int) {
    UBIFS_GC_HEAD(0),
    UBIFS_BASE_HEAD(1),
    UBIFS_DATA_HEAD(2),
    ;

    companion object {
        fun of(jhead: Int): UbifsJhead? = entries.firstOrNull { it.jhead == jhead }
    }
}

/** A commit start node: [node] starts the log of commit [cmtNo]. */
class UbifsCs(val node: UbifsNode) {
    val cmtNo: Long get() = node.bytes.le64(UBIFS_CH_SZ)
}

/** A reference node: the bud of journal head [jhead] is LEB [lnum], its nodes starting at [offs]. */
class UbifsRef(val node: UbifsNode) {
    val lnum: Lnum get() = node.bytes.le32int(UBIFS_CH_SZ)
    val offs: Offs get() = node.bytes.le32int(UBIFS_CH_SZ + 4)
    val jhead: Int get() = node.bytes.le32int(UBIFS_CH_SZ + 8)

    /** The header file's name of [jhead], null for a head number that is no journal head. */
    val head: UbifsJhead? get() = UbifsJhead.of(jhead)

    companion object {
        /** validate_ref (without its look at the buds already seen): the head exists, the LEB is in the main area, the offset on a min. I/O unit. */
        fun parse(node: UbifsNode, sb: UbifsSuperblock): UbifsRef {
            require(node.kind == UbifsNodeType.UBIFS_REF_NODE) { "the node at LEB ${node.lnum}:${node.offs} is ${node.kind}, not UBIFS_REF_NODE" }
            val ref = UbifsRef(node)
            require(ref.jhead >= 0 && ref.jhead < sb.jheadCnt && ref.lnum < sb.lebCnt && ref.lnum >= sb.mainFirst && ref.offs <= sb.lebSize && ref.offs and (sb.minIoSize - 1) == 0) {
                "bad reference node at LEB ${node.lnum}:${node.offs}: head ${ref.jhead} of ${sb.jheadCnt}, bud LEB ${ref.lnum}:${ref.offs} (main area LEBs ${sb.mainFirst} to ${sb.lebCnt - 1}, LEB size ${sb.lebSize}, min. I/O unit ${sb.minIoSize})"
            }
            return ref
        }
    }
}

/** The journal as the log gives it: the buds, [refs] in log order, and the log head, [headLnum] and [headOffs]. */
class UbifsJournal(val commit: UbifsCs, val refs: Series<UbifsRef>, val headLnum: Lnum, val headOffs: Offs)

/** ubifs_next_log_lnum: the log LEB after [lnum], the first once past the last. */
fun UbifsSuperblock.nextLogLnum(lnum: Lnum): Lnum = if (lnum + 1 > logLast) UBIFS_LOG_LNUM else lnum + 1

/**
 * ubifs_replay_journal's log pass: [leb] is the bytes of LEB number n, [master] the master node. Starting at the master's log_lnum, each log LEB is
 * scanned and its reference nodes taken until a LEB is empty, a LEB's first node is older than the commit start node, or the ring comes round. The first
 * LEB's first node must be the commit start node of the master's commit; every other node must be a reference node, or a commit start node at offset 0.
 */
suspend fun UbifsMaster.journal(leb: suspend (Lnum) -> Series<Byte>): UbifsJournal {
    val start = logLnum
    var lnum = start
    var cs: UbifsCs? = null
    val refs = SeriesBuffer<UbifsRef>()
    var headLnum = start
    var headOffs = 0
    do {
        val scan = leb(lnum).scanLeb(lnum, sb.lebSize, sb.minIoSize) { sb.lengths(it) }
        if (scan.nodes.size == 0) break
        val first = scan.nodes[0]
        val commit = cs ?: run {
            require(first.kind == UbifsNodeType.UBIFS_CS_NODE) { "first log node at LEB $lnum:${first.offs} is not CS node" }
            UbifsCs(first).also {
                require(it.cmtNo == cmtNo) { "first CS node at LEB $lnum:${first.offs} has wrong commit number ${it.cmtNo} expected $cmtNo" }
                cs = it
            }
        }
        val csSqnum = commit.node.sqnum.toULong()
        if (first.sqnum.toULong() < csSqnum) break // an older, committed LEB: the end of the log
        require(first.offs == 0) { "first node is not at zero offset in log LEB $lnum" }
        for (node in scan.nodes.view) {
            require(node.sqnum.toULong() >= csSqnum && node.sqnum.toULong() < SQNUM_WATERMARK) { "bad sqnum ${node.sqnum} at LEB $lnum:${node.offs}, commit sqnum ${commit.node.sqnum}" }
            when (node.kind) {
                UbifsNodeType.UBIFS_REF_NODE -> refs.append(UbifsRef.parse(node, sb))
                UbifsNodeType.UBIFS_CS_NODE -> require(node.offs == 0) { "unexpected node in log: a CS node at LEB $lnum:${node.offs}" }
                else -> throw IllegalArgumentException("unexpected node in log: ${node.kind} at LEB $lnum:${node.offs}")
            }
        }
        if (scan.endpt != 0) {
            headLnum = lnum
            headOffs = scan.endpt
        }
        lnum = sb.nextLogLnum(lnum)
    } while (lnum != start)
    val first = requireNotNull(cs) { "the log of LEB $start holds no node: not even the commit start node of commit $cmtNo" }
    return UbifsJournal(first, refs.drain(), headLnum, headOffs)
}
