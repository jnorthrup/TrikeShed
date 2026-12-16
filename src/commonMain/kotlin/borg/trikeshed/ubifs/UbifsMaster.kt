package borg.trikeshed.ubifs

import borg.trikeshed.lib.*

/*
 * struct ubifs_mst_node (ubifs-media.h), 512 bytes. The master area is two LEBs (UBIFS_MST_LNUM, +1), each holding a run of master nodes, the
 * last of which is the current one, written twice so that one survives a power cut (master.c scan_for_master).
 *
 *   24 highest_inum le64   32 cmt_no le64   40 flags   44 log_lnum   48 root_lnum   52 root_offs   56 root_len   60 gc_lnum   64 ihead_lnum
 *   68 ihead_offs   72 index_size le64   80 total_free le64   88 total_dirty   96 total_used   104 total_dead   112 total_dark le64
 *  120 lpt_lnum   124 lpt_offs   128 nhead_lnum   132 nhead_offs   136 ltab_lnum   140 ltab_offs   144 lsave_lnum   148 lsave_offs
 *  152 lscan_lnum   156 empty_lebs   160 idx_lebs   164 leb_cnt   168 hash_root_idx[64]   232 hash_lpt[64]   296 hmac[64]   360 padding[152]
 *
 * root_lnum, root_offs and root_len name the root of the index; log_lnum the first LEB of the log; lpt_lnum and lpt_offs the root of the LPT. The totals
 * are the volume's space accounting. validate_master, below as [UbifsMaster.parse], is the C's own: each of its 23 refusals keeps the C's number.
 * Not ported: the recovery of a master area the scan finds torn (ubifs_recover_master_node), the hash and HMAC of an authenticated volume.
 */

const val UBIFS_MST_DIRTY = 1L
const val UBIFS_MST_NO_ORPHS = 2L
const val UBIFS_MST_RCVRY = 4L

/** The offset of the master node's HMAC: ubifs_compare_master_node skips it and the common header. */
const val UBIFS_MST_HMAC_OFFS = 296

/** UBIFS_MAX_NODE_SZ: the largest node, an inode node with its data. */
const val UBIFS_MAX_NODE_SZ = UBIFS_INO_NODE_SZ + UBIFS_MAX_INO_DATA

/** SQNUM_WATERMARK and INUM_WATERMARK (ubifs.h): "file system's life ended". */
const val SQNUM_WATERMARK = 0xFFFFFFFFFF000000uL
const val INUM_WATERMARK = 0xFFFFFF00uL

/** The master node of a volume, its space totals as the mount takes them: a superblock whose leb_cnt grew past the master's grows these too. */
class UbifsMaster(val node: UbifsNode, val sb: UbifsSuperblock) {
    val highestInum: Inum get() = node.bytes.le64(24)
    val cmtNo: Long get() = node.bytes.le64(32)

    /** The flags with the recovery bit clear, as ubifs_read_master leaves them. */
    val flags: Long get() = node.bytes.le32(40) and UBIFS_MST_RCVRY.inv()
    val logLnum: Lnum get() = node.bytes.le32int(44)
    val rootLnum: Lnum get() = node.bytes.le32int(48)
    val rootOffs: Offs get() = node.bytes.le32int(52)
    val rootLen: Int get() = node.bytes.le32int(56)
    val gcLnum: Lnum get() = node.bytes.le32int(60)
    val iheadLnum: Lnum get() = node.bytes.le32int(64)
    val iheadOffs: Offs get() = node.bytes.le32int(68)
    val indexSize: Long get() = node.bytes.le64(72)
    val totalDirty: Long get() = node.bytes.le64(88)
    val totalUsed: Long get() = node.bytes.le64(96)
    val totalDead: Long get() = node.bytes.le64(104)
    val lptLnum: Lnum get() = node.bytes.le32int(120)
    val lptOffs: Offs get() = node.bytes.le32int(124)
    val nheadLnum: Lnum get() = node.bytes.le32int(128)
    val nheadOffs: Offs get() = node.bytes.le32int(132)
    val ltabLnum: Lnum get() = node.bytes.le32int(136)
    val ltabOffs: Offs get() = node.bytes.le32int(140)
    val lsaveLnum: Lnum get() = node.bytes.le32int(144)
    val lsaveOffs: Offs get() = node.bytes.le32int(148)
    val lscanLnum: Lnum get() = node.bytes.le32int(152)
    val idxLebs: Int get() = node.bytes.le32int(160)

    /** The LEB count the master was written under: [sb]'s leb_cnt is not less, and more when the volume was resized since. */
    val lebCnt: Int get() = node.bytes.le32int(164)

    /** The LEBs the volume has gained since: ubifs_read_master's `growth`. */
    val growth: Int get() = sb.lebCnt - lebCnt

    /** c->dark_wm: ALIGN(UBIFS_MAX_NODE_SZ, min_io_size). */
    val darkWm: Int get() = (UBIFS_MAX_NODE_SZ + sb.minIoSize - 1) and (sb.minIoSize - 1).inv()
    val emptyLebs: Int get() = node.bytes.le32int(156) + growth
    val totalFree: Long get() = node.bytes.le64(80) + growth.toLong() * sb.lebSize
    val totalDark: Long get() = node.bytes.le64(112) + growth.toLong() * darkWm

    val dirty: Boolean get() = flags and UBIFS_MST_DIRTY != 0L
    val noOrphs: Boolean get() = flags and UBIFS_MST_NO_ORPHS != 0L

    companion object {
        /**
         * scan_for_master over the two master LEBs ([leb1] and [leb2], each [sb]'s lebSize bytes) and then ubifs_read_master's checks: the last node of each LEB is a
         * master node, at one offset, equal but for the common header and the HMAC; the volume has not shrunk since; validate_master holds. A master
         * area that does not scan so (the C's -EUCLEAN) is refused: the recovery that would rebuild it is not ported.
         */
        fun read(leb1: Series<Byte>, leb2: Series<Byte>, sb: UbifsSuperblock, lpt: UbifsLptGeometry): UbifsMaster {
            val first = leb1.scanLeb(UBIFS_MST_LNUM, sb.lebSize, sb.minIoSize) { sb.lengths(it) }.nodes
            val second = leb2.scanLeb(UBIFS_MST_LNUM + 1, sb.lebSize, sb.minIoSize) { sb.lengths(it) }.nodes
            fun last(nodes: Series<UbifsNode>): UbifsNode = nodes[nodes.size - 1].also {
                require(it.kind == UbifsNodeType.UBIFS_MST_NODE) { "unexpected node type ${it.nodeType} master LEB ${it.lnum}:${it.offs}" }
            }
            require(first.size > 0 && second.size == first.size) { "the master area needs recovery: ${first.size} nodes in LEB $UBIFS_MST_LNUM, ${second.size} in LEB ${UBIFS_MST_LNUM + 1}" }
            val m1 = last(first)
            val m2 = last(second)
            require(m1.offs == m2.offs) { "the master area needs recovery: the last master node is at offset ${m1.offs} of one LEB and ${m2.offs} of the other" }
            require(m1.bytes.same(m2.bytes, UBIFS_CH_SZ, UBIFS_MST_HMAC_OFFS) && m1.bytes.same(m2.bytes, UBIFS_MST_HMAC_OFFS + UBIFS_MAX_HMAC_LEN, UBIFS_MST_NODE_SZ)) {
                "the master area needs recovery: the master nodes of its two LEBs differ"
            }
            return parse(m1, sb, lpt)
        }

        /** [node] as a master node of [sb]'s volume: the resize check of ubifs_read_master and validate_master's 23 checks. */
        fun parse(node: UbifsNode, sb: UbifsSuperblock, lpt: UbifsLptGeometry): UbifsMaster {
            require(node.kind == UbifsNodeType.UBIFS_MST_NODE && node.len == UBIFS_MST_NODE_SZ) { "the node at LEB ${node.lnum}:${node.offs} is not a $UBIFS_MST_NODE_SZ-byte master node" }
            val m = UbifsMaster(node, sb)
            require(m.lebCnt == sb.lebCnt || (sb.lebCnt >= m.lebCnt && sb.lebCnt >= UBIFS_MIN_LEB_CNT)) { "bad leb_cnt on master node: ${m.lebCnt} against the superblock's ${sb.lebCnt}" }
            fun failed(err: Int, why: String): Nothing = throw IllegalArgumentException("bad master node at offset ${node.offs} error $err: $why")
            val mainSz = sb.mainLebs.toLong() * sb.lebSize
            val maxSqnum = node.sqnum
            if (maxSqnum.toULong() >= SQNUM_WATERMARK) failed(1, "sqnum $maxSqnum")
            if (m.cmtNo.toULong() >= maxSqnum.toULong()) failed(2, "cmt_no ${m.cmtNo} at or past sqnum $maxSqnum")
            if (m.highestInum.toULong() >= INUM_WATERMARK) failed(3, "highest_inum ${m.highestInum}")
            if (m.logLnum < UBIFS_LOG_LNUM || m.logLnum >= UBIFS_LOG_LNUM + sb.logLebs) failed(4, "log_lnum ${m.logLnum} outside the log LEBs $UBIFS_LOG_LNUM..${sb.logLast}")
            if (m.rootLnum >= sb.lebCnt || m.rootLnum < sb.mainFirst || m.rootOffs >= sb.lebSize || m.rootOffs and 7 != 0) failed(5, "root ${m.rootLnum}:${m.rootOffs}")
            val idx = sb.lengths(UbifsNodeType.UBIFS_IDX_NODE)
            if (m.rootLen !in idx) failed(6, "root_len ${m.rootLen} outside ${idx.first}..${idx.last}")
            if (m.gcLnum >= sb.lebCnt || m.gcLnum < sb.mainFirst) failed(7, "gc_lnum ${m.gcLnum}")
            if (m.iheadLnum >= sb.lebCnt || m.iheadLnum < sb.mainFirst || m.iheadOffs % sb.minIoSize != 0 || m.iheadOffs < 0 || m.iheadOffs > sb.lebSize || m.iheadOffs and 7 != 0) {
                failed(8, "ihead ${m.iheadLnum}:${m.iheadOffs}")
            }
            if (m.indexSize and 7L != 0L || m.indexSize >= mainSz) failed(9, "index_size ${m.indexSize}")
            if (m.lptLnum < sb.lptFirst || m.lptLnum > sb.lptLast || m.lptOffs < 0 || m.lptOffs + lpt.nnodeSz > sb.lebSize) failed(10, "lpt ${m.lptLnum}:${m.lptOffs}")
            if (m.nheadLnum < sb.lptFirst || m.nheadLnum > sb.lptLast || m.nheadOffs < 0 || m.nheadOffs % sb.minIoSize != 0 || m.nheadOffs > sb.lebSize) failed(11, "nhead ${m.nheadLnum}:${m.nheadOffs}")
            if (m.ltabLnum < sb.lptFirst || m.ltabLnum > sb.lptLast || m.ltabOffs < 0 || m.ltabOffs + lpt.ltabSz > sb.lebSize) failed(12, "ltab ${m.ltabLnum}:${m.ltabOffs}")
            if (sb.bigLpt && (m.lsaveLnum < sb.lptFirst || m.lsaveLnum > sb.lptLast || m.lsaveOffs < 0 || m.lsaveOffs + lpt.lsaveSz > sb.lebSize)) failed(13, "lsave ${m.lsaveLnum}:${m.lsaveOffs}")
            if (m.lscanLnum < sb.mainFirst || m.lscanLnum >= sb.lebCnt) failed(14, "lscan_lnum ${m.lscanLnum}")
            if (m.emptyLebs < 0 || m.emptyLebs > sb.mainLebs - 2) failed(15, "empty_lebs ${m.emptyLebs}")
            if (m.idxLebs < 0 || m.idxLebs > sb.mainLebs - 1) failed(16, "idx_lebs ${m.idxLebs}")
            if (m.totalFree < 0 || m.totalFree > mainSz || m.totalFree and 7L != 0L) failed(17, "total_free ${m.totalFree}")
            if (m.totalDirty < 0 || m.totalDirty and 7L != 0L) failed(18, "total_dirty ${m.totalDirty}")
            if (m.totalUsed < 0 || m.totalUsed and 7L != 0L) failed(19, "total_used ${m.totalUsed}")
            if (m.totalFree + m.totalDirty + m.totalUsed > mainSz) failed(20, "free + dirty + used ${m.totalFree + m.totalDirty + m.totalUsed} over the main area $mainSz")
            if (m.totalDead + m.totalDark + m.totalUsed + m.indexSize > mainSz) failed(21, "dead + dark + used + index ${m.totalDead + m.totalDark + m.totalUsed + m.indexSize} over the main area $mainSz")
            if (m.totalDead < 0 || m.totalDead > m.totalFree + m.totalDirty || m.totalDead and 7L != 0L) failed(22, "total_dead ${m.totalDead}")
            if (m.totalDark < 0 || m.totalDark > m.totalFree + m.totalDirty || m.totalDark and 7L != 0L) failed(23, "total_dark ${m.totalDark}")
            return m
        }
    }
}

/** The bytes [from] until [to] of this buffer and of [other] are the same. */
fun Series<Byte>.same(other: Series<Byte>, from: Int, to: Int): Boolean {
    for (k in from until to) if (this[k] != other[k]) return false
    return true
}
