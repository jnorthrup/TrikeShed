package borg.trikeshed.jffs2

import borg.trikeshed.lib.*

/*
 * struct jffs2_raw_inode (include/uapi/linux/jffs2.h): "Used for storage on physical media", 68 bytes, then csize bytes of data.
 *
 *    0 magic u16   2 nodetype u16   4 totlen u32   8 hdr_crc u32          the jffs2_unknown_node
 *   12 ino u32    16 version u32   20 mode u32 (jmode_t)   24 uid u16   26 gid u16
 *   28 isize u32  "Total resultant size of this inode (used for truncations)"
 *   32 atime u32  36 mtime u32     40 ctime u32
 *   44 offset u32 "Where to begin to write"
 *   48 csize u32  "(Compressed) data size"   52 dsize u32  "Size of the node's data. (after decompression)"
 *   56 compr u8   "Compression algorithm used"   57 usercompr u8   58 flags u16
 *   60 data_crc u32 "CRC for the (compressed) data"   64 node_crc u32 "CRC for the raw inode (excluding data)"
 *   68 data[csize]
 *
 * readinode.c read_dnode: node_crc = crc32(0, rd, sizeof(*rd) - 8), the first 60 bytes, and a node that fails it is marked
 * obsolete; then "Sanity checks": offset must not exceed isize and PAD(csize + sizeof(*rd)) must equal PAD(totlen), else "inode
 * node header CRC is corrupted"; data_crc = crc32(0, data, csize) is checked before the data is used (check_node_data,
 * read.c jffs2_read_dnode) and a failure drops the node.
 */

/** The JFFS2_COMPR_* of the header file: the algorithm that wrote a node's data. */
enum class Jffs2Compr(val compr: Int) {
    JFFS2_COMPR_NONE(0x00),
    JFFS2_COMPR_ZERO(0x01),
    JFFS2_COMPR_RTIME(0x02),
    JFFS2_COMPR_RUBINMIPS(0x03),
    JFFS2_COMPR_COPY(0x04),
    JFFS2_COMPR_DYNRUBIN(0x05),
    JFFS2_COMPR_ZLIB(0x06),
    JFFS2_COMPR_LZO(0x07),
    ;

    companion object {
        fun of(compr: Int): Jffs2Compr? = entries.firstOrNull { it.compr == compr }
    }
}

/** An inode node: the jffs2_raw_inode fields of a [Jffs2Node] of type JFFS2_NODETYPE_INODE, each read from the node's slice. */
class Jffs2RawInode(val node: Jffs2Node) {
    val ino: Ino get() = node.bytes.je32(12, node.order)
    val version: Long get() = node.bytes.je32(16, node.order)
    val mode: Long get() = node.bytes.je32(20, node.order)
    val uid: Int get() = node.bytes.je16(24, node.order)
    val gid: Int get() = node.bytes.je16(26, node.order)
    val isize: Long get() = node.bytes.je32(28, node.order)
    val atime: Long get() = node.bytes.je32(32, node.order)
    val mtime: Long get() = node.bytes.je32(36, node.order)
    val ctime: Long get() = node.bytes.je32(40, node.order)
    val offset: Long get() = node.bytes.je32(44, node.order)
    val csize: Long get() = node.bytes.je32(48, node.order)
    val dsize: Long get() = node.bytes.je32(52, node.order)
    val compr: Int get() = node.bytes[56].toInt() and 0xff
    val usercompr: Int get() = node.bytes[57].toInt() and 0xff
    val flags: Int get() = node.bytes.je16(58, node.order)
    val dataCrc: Long get() = node.bytes.je32(60, node.order)
    val nodeCrc: Long get() = node.bytes.je32(64, node.order)

    /** The (compressed) data: csize bytes after the 68-byte header, a slice of the node. */
    val data: Series<Byte> get() = node.bytes[JFFS2_RAW_INODE_BYTES until JFFS2_RAW_INODE_BYTES + csize.toInt()]

    /**
     * What the node writes into the file: dsize bytes, except that "There was a bug where we wrote hole nodes out with csize/dsize
     * swapped" (JFFS2_COMPR_ZERO, dsize 0, csize not): then the length is csize, and there is no data.
     */
    val length: Long get() = if (compr == Jffs2Compr.JFFS2_COMPR_ZERO.compr && dsize == 0L && csize != 0L) csize else dsize

    companion object {
        /** Why [node] is not an inode node a reader may use, or null when it is one. Every refusal names the field and the bytes. */
        fun refusal(node: Jffs2Node): String? {
            if (node.kind != Jffs2NodeType.JFFS2_NODETYPE_INODE) return "the node at ${node.at} is nodetype 0x${node.nodetype.toString(16)}, not JFFS2_NODETYPE_INODE 0x${Jffs2NodeType.JFFS2_NODETYPE_INODE.nodetype.toString(16)}"
            val bytes = node.bytes
            if (bytes.size < JFFS2_RAW_INODE_BYTES) return "an inode node is the $JFFS2_RAW_INODE_BYTES-byte jffs2_raw_inode, then csize bytes of data: the node at ${node.at} is totlen ${bytes.size}, truncated"
            val nodeCrc = bytes.crc32le(0, JFFS2_RAW_INODE_BYTES - 8)
            if (nodeCrc != bytes.je32(64, node.order)) return "node CRC failed on the inode node at ${node.at}: read 0x${bytes.je32(64, node.order).toString(16)}, calculated 0x${nodeCrc.toString(16)}"
            val raw = Jffs2RawInode(node)
            if (raw.offset > raw.isize || pad(raw.csize + JFFS2_RAW_INODE_BYTES) != pad(bytes.size.toLong())) {
                return "inode node header at ${node.at} is corrupted: offset ${raw.offset} against isize ${raw.isize}, csize ${raw.csize} against totlen ${bytes.size}"
            }
            if (raw.csize > bytes.size - JFFS2_RAW_INODE_BYTES) return "the inode node at ${node.at} has csize ${raw.csize}, but its totlen ${bytes.size} leaves ${bytes.size - JFFS2_RAW_INODE_BYTES} data bytes: truncated"
            val dataCrc = raw.data.crc32le(0, raw.csize.toInt())
            if (dataCrc != raw.dataCrc) return "data CRC 0x${raw.dataCrc.toString(16)} != calculated CRC 0x${dataCrc.toString(16)} for the inode node at ${node.at}"
            return null
        }

        /** [node] as an inode node, refused with [refusal]'s reason when it is not a usable one. */
        fun parse(node: Jffs2Node): Jffs2RawInode {
            refusal(node)?.let { throw IllegalArgumentException(it) }
            return Jffs2RawInode(node)
        }
    }
}
