package borg.trikeshed.jffs2

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteOrder

/*
 * The raw node (include/uapi/linux/jffs2.h):
 *
 *   struct jffs2_unknown_node   "All start like this"
 *   {   jint16_t magic;  jint16_t nodetype;  jint32_t totlen;  jint32_t hdr_crc;   }   totlen: "So we can skip over nodes we don't grok"
 *
 * 12 bytes. ino and version are not in it: they follow the header in a jffs2_raw_inode (ino 12, version 16) and in a
 * jffs2_raw_dirent (pino 12, version 16, ino 20), see Jffs2Inode.kt.
 *
 * scan.c checks a header in this order, and so does [Jffs2Node.refusal]: the magic, then hdr_crc, then that the node
 * does not run over the end of its erase block. hdr_crc is crc32(0) over the first 8 bytes with JFFS2_NODE_ACCURATE
 * set in nodetype (`crcnode.nodetype = cpu_to_je16(je16_to_cpu(node->nodetype) | JFFS2_NODE_ACCURATE)`), so a node
 * made obsolete in place, its ACCURATE bit cleared, keeps a valid header.
 */

/** The JFFS2_NODETYPE_* of the header file, each `JFFS2_FEATURE_* | JFFS2_NODE_ACCURATE | n`. */
enum class Jffs2NodeType(val nodetype: Int) {
    JFFS2_NODETYPE_DIRENT(JFFS2_FEATURE_INCOMPAT or JFFS2_NODE_ACCURATE or 1),
    JFFS2_NODETYPE_INODE(JFFS2_FEATURE_INCOMPAT or JFFS2_NODE_ACCURATE or 2),
    JFFS2_NODETYPE_CLEANMARKER(JFFS2_FEATURE_RWCOMPAT_DELETE or JFFS2_NODE_ACCURATE or 3),
    JFFS2_NODETYPE_PADDING(JFFS2_FEATURE_RWCOMPAT_DELETE or JFFS2_NODE_ACCURATE or 4),
    JFFS2_NODETYPE_SUMMARY(JFFS2_FEATURE_RWCOMPAT_DELETE or JFFS2_NODE_ACCURATE or 6),
    JFFS2_NODETYPE_XATTR(JFFS2_FEATURE_INCOMPAT or JFFS2_NODE_ACCURATE or 8),
    JFFS2_NODETYPE_XREF(JFFS2_FEATURE_INCOMPAT or JFFS2_NODE_ACCURATE or 9),
    ;

    companion object {
        /** The type of a live node's nodetype, null for a nodetype the header file has no name for (and for an obsolete one). */
        fun of(nodetype: Int): Jffs2NodeType? = entries.firstOrNull { it.nodetype == nodetype }
    }
}

/** hdr_crc as scan.c computes it: crc32(0) over magic, nodetype with JFFS2_NODE_ACCURATE set, and totlen. */
fun Flash.hdrCrc(at: Int, order: ByteOrder): Long {
    val accurate = at + if (order == ByteOrder.BIG_ENDIAN) 2 else 3 // the byte of nodetype that holds 0x2000
    val crcnode: Series<Byte> = 8 j { i: Int -> if (at + i == accurate) (this[at + i].toInt() or (JFFS2_NODE_ACCURATE ushr 8)).toByte() else this[at + i] }
    return crcnode.crc32le(0, 8)
}

/** One node: the node's [bytes] are its totlen bytes, a slice of the medium that starts at the medium's offset [at]. */
class Jffs2Node(val at: Int, val order: ByteOrder, val bytes: Series<Byte>) {
    val magic: Int get() = bytes.je16(0, order)
    val nodetype: Int get() = bytes.je16(2, order)
    val totlen: Int get() = bytes.je32(4, order).toInt()
    val hdrCrc: Long get() = bytes.je32(8, order)

    /** The header file's name for this live node's type, null for a type it has none for. */
    val kind: Jffs2NodeType? get() = Jffs2NodeType.of(nodetype)

    /** JFFS2_NODE_ACCURATE clear: the node was superseded where it stands, and the scan counts its space as dirt. */
    val obsolete: Boolean get() = nodetype and JFFS2_NODE_ACCURATE == 0

    companion object {
        /**
         * Why the bytes at [at] of [medium] are not a node, or null when they are one. [limit] is the end of the node's erase
         * block (the whole medium for the first node): a node must end by it.
         */
        fun refusal(medium: Flash, at: Int, order: ByteOrder, limit: Int = medium.size): String? {
            if (at < 0 || limit > medium.size || at > limit - JFFS2_UNKNOWN_NODE_BYTES) {
                return "a node header is magic 0, nodetype 2, totlen 4, hdr_crc 8: $JFFS2_UNKNOWN_NODE_BYTES bytes at $at, and ${(limit - at).coerceAtLeast(0)} remain before $limit (medium ${medium.size})"
            }
            val magic = medium.je16(at, order)
            if (magic != JFFS2_MAGIC_BITMASK) {
                return if (magic == KSAMTIB_CIGAM_2SFFJ) "magic bitmask is backwards at $at: 0x${magic.toString(16)}, not 0x${JFFS2_MAGIC_BITMASK.toString(16)} (wrong endian medium?)"
                else "magic bitmask 0x${JFFS2_MAGIC_BITMASK.toString(16)} not found at $at: 0x${magic.toString(16)} instead"
            }
            val crc = medium.hdrCrc(at, order)
            val stored = medium.je32(at + 8, order)
            if (crc != stored) return "node at $at has invalid hdr_crc 0x${stored.toString(16)} (calculated 0x${crc.toString(16)})"
            val totlen = medium.je32(at + 4, order)
            if (totlen < JFFS2_UNKNOWN_NODE_BYTES) return "node at $at has totlen $totlen, less than its own $JFFS2_UNKNOWN_NODE_BYTES-byte header"
            if (totlen > limit - at) return "node at $at has totlen $totlen but only ${limit - at} bytes remain before $limit: truncated"
            return null
        }

        /** The node whose header is at [at], its header already checked: totlen bytes of the medium. */
        fun cut(medium: Flash, at: Int, order: ByteOrder): Jffs2Node = Jffs2Node(at, order, medium[at until at + medium.je32(at + 4, order).toInt()])

        /** The node at [at] of [medium], refused with [refusal]'s reason when it is not one. */
        fun parse(medium: Flash, at: Int, order: ByteOrder, limit: Int = medium.size): Jffs2Node {
            refusal(medium, at, order, limit)?.let { throw IllegalArgumentException(it) }
            return cut(medium, at, order)
        }
    }
}
