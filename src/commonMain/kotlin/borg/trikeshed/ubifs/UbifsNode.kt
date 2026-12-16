package borg.trikeshed.ubifs

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * "All UBIFS on-flash objects are stored in the form of nodes. All nodes start with the UBIFS node magic number and have the
 * same common header. Nodes always sit at 8-byte aligned positions on the media" (ubifs-media.h).
 *
 *   struct ubifs_ch, 24 bytes   0 magic le32   4 crc le32   8 sqnum le64   16 len le32   20 node_type u8   21 group_type u8   22 padding[2]
 *
 * io.c's ubifs_check_node checks a node in this order, and so does [UbifsNode.refusal]: the magic, the node type, that the node
 * does not run over the end of its LEB, the length against the node type's range (init_constants_early), then the crc32 of the
 * bytes after the crc word. scan.c's ubifs_scan walks a LEB with it and [scanLeb] is that walk.
 */

/** UBIFS_NODE_MAGIC: "must not have the padding byte first or last". */
const val UBIFS_NODE_MAGIC = 0x06101831L

/** UBIFS_CRC32_INIT. */
const val UBIFS_CRC32_INIT = 0xFFFFFFFFL

/** UBIFS_PADDING_BYTE: the byte pattern that pads where a padding node does not fit. */
const val UBIFS_PADDING_BYTE = 0xCE

/** The node sizes of ubifs-media.h: sizeof of each struct, all multiples of 8 but the padding and index nodes. */
const val UBIFS_CH_SZ = 24
const val UBIFS_INO_NODE_SZ = 160
const val UBIFS_DATA_NODE_SZ = 48
const val UBIFS_DENT_NODE_SZ = 56
const val UBIFS_TRUN_NODE_SZ = 56
const val UBIFS_PAD_NODE_SZ = 28
const val UBIFS_SB_NODE_SZ = 4096
const val UBIFS_MST_NODE_SZ = 512
const val UBIFS_REF_NODE_SZ = 64
const val UBIFS_IDX_NODE_SZ = 28
const val UBIFS_CS_NODE_SZ = 32
const val UBIFS_ORPH_NODE_SZ = 32
const val UBIFS_AUTH_NODE_SZ = 24
const val UBIFS_SIG_NODE_SZ = 64

/** UBIFS_BRANCH_SZ: sizeof(struct ubifs_branch), lnum offs len; the key follows. */
const val UBIFS_BRANCH_SZ = 12

const val UBIFS_BLOCK_SIZE = 4096
const val UBIFS_BLOCK_SHIFT = 12
const val UBIFS_MAX_NLEN = 255
const val UBIFS_MAX_INO_DATA = UBIFS_BLOCK_SIZE
const val UBIFS_MAX_HMAC_LEN = 64
const val UBIFS_MAX_HASH_LEN = 64

/** UBIFS_SK_LEN: the simple key's length, the index branch's key. */
const val UBIFS_SK_LEN = 8

/** UBIFS_MAX_KEY_LEN: the key field of an ino, dent and data node, the simple key padded. */
const val UBIFS_MAX_KEY_LEN = 16

/** The node types (the enum of ubifs-media.h), whose numbers are also the first four key types. */
enum class UbifsNodeType(val nodeType: Int) {
    UBIFS_INO_NODE(0),
    UBIFS_DATA_NODE(1),
    UBIFS_DENT_NODE(2),
    UBIFS_XENT_NODE(3),
    UBIFS_TRUN_NODE(4),
    UBIFS_PAD_NODE(5),
    UBIFS_SB_NODE(6),
    UBIFS_MST_NODE(7),
    UBIFS_REF_NODE(8),
    UBIFS_IDX_NODE(9),
    UBIFS_CS_NODE(10),
    UBIFS_ORPH_NODE(11),
    UBIFS_AUTH_NODE(12),
    UBIFS_SIG_NODE(13),
    ;

    /**
     * c->ranges[this] (super.c init_constants_early and init_constants_sb): the lengths a node of this type may have on a volume of
     * [lebSize]-byte LEBs and index [fanout]. A type with one length is a range of one; the index node's is from one branch to a full one.
     */
    fun lengths(lebSize: Int, fanout: Int): IntRange = when (this) {
        UBIFS_PAD_NODE -> UBIFS_PAD_NODE_SZ..UBIFS_PAD_NODE_SZ
        UBIFS_SB_NODE -> UBIFS_SB_NODE_SZ..UBIFS_SB_NODE_SZ
        UBIFS_MST_NODE -> UBIFS_MST_NODE_SZ..UBIFS_MST_NODE_SZ
        UBIFS_REF_NODE -> UBIFS_REF_NODE_SZ..UBIFS_REF_NODE_SZ
        UBIFS_TRUN_NODE -> UBIFS_TRUN_NODE_SZ..UBIFS_TRUN_NODE_SZ
        UBIFS_CS_NODE -> UBIFS_CS_NODE_SZ..UBIFS_CS_NODE_SZ
        UBIFS_AUTH_NODE -> UBIFS_AUTH_NODE_SZ..UBIFS_AUTH_NODE_SZ + UBIFS_MAX_HMAC_LEN
        UBIFS_SIG_NODE -> UBIFS_SIG_NODE_SZ..lebSize - UBIFS_SB_NODE_SZ
        UBIFS_INO_NODE -> UBIFS_INO_NODE_SZ..UBIFS_INO_NODE_SZ + UBIFS_MAX_INO_DATA
        UBIFS_ORPH_NODE -> UBIFS_ORPH_NODE_SZ + 8..lebSize
        UBIFS_DENT_NODE, UBIFS_XENT_NODE -> UBIFS_DENT_NODE_SZ..UBIFS_DENT_NODE_SZ + UBIFS_MAX_NLEN + 1
        UBIFS_DATA_NODE -> UBIFS_DATA_NODE_SZ..UBIFS_DATA_NODE_SZ + UBIFS_BLOCK_SIZE
        UBIFS_IDX_NODE -> idxNodeSz(1)..idxNodeSz(fanout)
    }

    companion object {
        fun of(nodeType: Int): UbifsNodeType? = entries.firstOrNull { it.nodeType == nodeType }
    }
}

/** ubifs_idx_node_sz: an index node of [childCnt] branches, each branch its 12 bytes and the 8-byte key (no hash: an unauthenticated volume). */
fun idxNodeSz(childCnt: Int): Int = UBIFS_IDX_NODE_SZ + (UBIFS_BRANCH_SZ + UBIFS_SK_LEN) * childCnt

/** One node: its [bytes] are its len bytes, a slice of the LEB [lnum] that starts at offset [offs] of it. */
class UbifsNode(val lnum: Lnum, val offs: Offs, val bytes: Series<Byte>) {
    val magic: Long get() = bytes.le32(0)
    val crc: Long get() = bytes.le32(4)
    val sqnum: Sqnum get() = bytes.le64(8)
    val len: Int get() = bytes.le32int(16)
    val nodeType: Int get() = bytes.u8(20)
    val groupType: Int get() = bytes.u8(21)

    /** The header file's name for this node's type; null cannot occur for a node that passed [refusal]. */
    val kind: UbifsNodeType? get() = UbifsNodeType.of(nodeType)

    companion object {
        /**
         * ubifs_check_node: why the bytes at [offs] of [leb] are not a node of a volume of [lebSize]-byte LEBs, or null when they are one.
         * [lengths] is c->ranges. The C asserts an aligned [offs] inside the LEB; here a misaligned or out-of-LEB offset is refused.
         */
        fun refusal(leb: Series<Byte>, offs: Offs, lebSize: Int, lengths: (UbifsNodeType) -> IntRange): String? {
            if (offs < 0 || offs and 7 != 0 || offs > lebSize - UBIFS_CH_SZ || leb.size < offs + UBIFS_CH_SZ) {
                return "a node header is magic 0, crc 4, sqnum 8, len 16, node_type 20: $UBIFS_CH_SZ bytes at an 8-aligned offset, not at $offs of a LEB of $lebSize bytes (buffer ${leb.size})"
            }
            val magic = leb.le32(offs)
            if (magic != UBIFS_NODE_MAGIC) return "bad magic ${hexOf(magic)}, expected ${hexOf(UBIFS_NODE_MAGIC)}"
            val type = UbifsNodeType.of(leb.u8(offs + 20)) ?: return "bad node type ${leb.u8(offs + 20)}"
            val len = leb.le32int(offs + 16)
            if (len + offs > lebSize || len < 0) return "bad node length $len: at $offs of a LEB of $lebSize bytes"
            val range = lengths(type)
            if (len !in range) return "bad node length $len for $type: have to be in ${range.first}..${range.last}"
            if (leb.size < offs + len) return "node of length $len at $offs is truncated: the buffer holds ${leb.size}"
            val crc = leb.crc32le(UBIFS_CRC32_INIT, offs + 8, len - 8)
            val stored = leb.le32(offs + 4)
            if (crc != stored) return "bad CRC: calculated ${hexOf(crc)}, read ${hexOf(stored)}"
            return null
        }

        /** The node at [offs] of [leb], its header already checked: len bytes of the LEB. */
        fun cut(leb: Series<Byte>, lnum: Lnum, offs: Offs): UbifsNode = UbifsNode(lnum, offs, leb[offs until offs + leb.le32int(offs + 16)])

        /**
         * ubifs_read_node: the node of type [type] and length [len] at [offs] of LEB [lnum], refused when its type is another, when
         * ubifs_check_node refuses it, or when its length is not the [len] the caller expected (a branch, the master node's table).
         */
        fun read(leb: Series<Byte>, lnum: Lnum, offs: Offs, len: Int, lebSize: Int, type: UbifsNodeType, lengths: (UbifsNodeType) -> IntRange): UbifsNode {
            require(len >= UBIFS_CH_SZ && offs >= 0 && offs + len <= lebSize) { "a node of $len bytes at LEB $lnum:$offs is not inside a LEB of $lebSize bytes" }
            require(offs and 7 == 0) { "a node at LEB $lnum:$offs is not on an 8-byte boundary" }
            val found = if (leb.size >= offs + UBIFS_CH_SZ) leb.u8(offs + 20) else -1
            require(found == type.nodeType) { "bad node type ($found but expected ${type.nodeType} $type) at LEB $lnum:$offs" }
            refusal(leb, offs, lebSize, lengths)?.let { throw IllegalArgumentException("bad node at LEB $lnum:$offs: $it") }
            val node = cut(leb, lnum, offs)
            require(node.len == len) { "bad node length ${node.len}, expected $len at LEB $lnum:$offs" }
            return node
        }
    }
}

/** What ubifs_scan returns of a LEB: its [nodes] in order, each a slice, and [endpt], the offset where its empty space starts (`sleb->endpt`). */
class UbifsScan(val nodes: Series<UbifsNode>, val endpt: Offs)

/**
 * ubifs_scan of one LEB: [this] is the LEB's [lebSize] bytes. Padding bytes and padding nodes are skipped; the first 0xFFFFFFFF magic is
 * the start of empty space, which must start on a [minIoSize] boundary and run unbroken to the end of the LEB. Anything else (garbage, a
 * corrupt node, a bad padding node) is the C's -EUCLEAN, "the LEB needs recovery": refused, the recovery is not ported.
 */
fun Series<Byte>.scanLeb(lnum: Lnum, lebSize: Int, minIoSize: Int, lengths: (UbifsNodeType) -> IntRange): UbifsScan {
    require(size >= lebSize) { "LEB $lnum is $size bytes, not the $lebSize of a LEB" }
    val out = SeriesBuffer<UbifsNode>()
    var offs = 0 // the stride is the node's length: the offset is state
    while (lebSize - offs >= 8) {
        val magic = le32(offs)
        if (magic == 0xFFFFFFFFL) break // SCANNED_EMPTY_SPACE
        if (magic != UBIFS_NODE_MAGIC) { // scan_padding_bytes
            val most = minOf(UBIFS_PAD_NODE_SZ, lebSize - offs)
            var pad = 0
            while (pad < most && u8(offs + pad) == UBIFS_PADDING_BYTE) pad++
            require(pad != 0 && pad and 7 == 0) { "garbage at LEB $lnum:$offs: not a node, and $pad padding bytes" }
            offs += pad
            continue
        }
        require(lebSize - offs >= UBIFS_CH_SZ) { "garbage at LEB $lnum:$offs: a node header needs $UBIFS_CH_SZ bytes, ${lebSize - offs} remain" }
        UbifsNode.refusal(this, offs, lebSize, lengths)?.let { throw IllegalArgumentException("bad node at LEB $lnum:$offs: $it") }
        val node = UbifsNode.cut(this, lnum, offs)
        if (node.kind == UbifsNodeType.UBIFS_PAD_NODE) {
            val padLen = node.bytes.le32(UBIFS_CH_SZ)
            require(offs + node.len + padLen <= lebSize) { "bad pad node at LEB $lnum:$offs: pad_len $padLen runs over the LEB" }
            require((node.len + padLen) and 7L == 0L) { "bad padding length at LEB $lnum:$offs: ${node.len} + $padLen is not a multiple of 8" }
            offs += (node.len + padLen).toInt()
            continue
        }
        out.append(node)
        offs += align8(node.len)
    }
    require(offs % minIoSize == 0) { "empty space starts at non-aligned offset $offs in LEB $lnum (min. I/O unit $minIoSize)" }
    for (k in offs until lebSize) require(u8(k) == 0xff) { "corrupt empty space at LEB $lnum:$k" }
    return UbifsScan(out.drain(), offs)
}
