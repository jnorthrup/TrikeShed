package borg.trikeshed.jffs2

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteOrder

/*
 * The on-flash words (include/uapi/linux/jffs2.h; fs/jffs2/nodelist.h).
 *
 * Every word is a jint16_t or jint32_t, and the C reads them through je16_to_cpu / je32_to_cpu, which nodelist.h
 * defines under `#define JFFS2_NATIVE_ENDIAN`: a medium is in the byte order of the machine that wrote it, and the
 * kernel reads it as its own. Nothing on the medium names the order (the magic 0x1985 is the only hint: scan.c warns
 * "Magic bitmask is backwards ... Wrong endian filesystem?" when it reads KSAMTIB_CIGAM_2SFFJ, 0x8519, at the start
 * of a block). So every reader here takes the order and no reader has a default.
 *
 * A field is a slice of the medium, never a copy; the readers do not bound-check, the caller has checked the node's
 * totlen first (a Series view does not stop at its own end).
 */

/** The flash image: the bytes the scan walks. */
typealias Flash = Series<Byte>

/** An inode number (jint32_t ino). */
typealias Ino = Long

/** JFFS2_MAGIC_BITMASK: the magic of a node. */
const val JFFS2_MAGIC_BITMASK = 0x1985

/** KSAMTIB_CIGAM_2SFFJ: the magic read in the other order, "For detecting wrong-endian fs". */
const val KSAMTIB_CIGAM_2SFFJ = 0x8519

/** JFFS2_NODE_ACCURATE: set in a live node's nodetype, cleared when the node is made obsolete in place. */
const val JFFS2_NODE_ACCURATE = 0x2000

/** JFFS2_COMPAT_MASK: "What do to if an unknown nodetype is found", and its four answers. */
const val JFFS2_COMPAT_MASK = 0xc000
const val JFFS2_FEATURE_INCOMPAT = 0xc000
const val JFFS2_FEATURE_RWCOMPAT_COPY = 0x4000
const val JFFS2_FEATURE_RWCOMPAT_DELETE = 0x0000

/** sizeof(struct jffs2_unknown_node): magic, nodetype, totlen, hdr_crc. */
const val JFFS2_UNKNOWN_NODE_BYTES = 12

/** sizeof(struct jffs2_raw_inode): the header and the inode's own fields, before the data. */
const val JFFS2_RAW_INODE_BYTES = 68

/** PAD(x): nodes sit on word boundaries. */
fun pad(x: Int): Int = (x + 3) and 3.inv()

/** PAD(x) of a jint32_t, which does not fit an Int. */
fun pad(x: Long): Long = (x + 3) and 3L.inv()

/** [n] bytes at [at] as one unsigned word in [order]. */
fun Series<Byte>.je(at: Int, n: Int, order: ByteOrder): Long {
    var v = 0L
    for (k in 0 until n) v = v or ((this[at + k].toLong() and 0xff) shl (if (order == ByteOrder.BIG_ENDIAN) 8 * (n - 1 - k) else 8 * k))
    return v
}

/** je16_to_cpu: the jint16_t at [at]. */
fun Series<Byte>.je16(at: Int, order: ByteOrder): Int = je(at, 2, order).toInt()

/** je32_to_cpu: the jint32_t at [at]. */
fun Series<Byte>.je32(at: Int, order: ByteOrder): Long = je(at, 4, order)

/** The reflected polynomial 0xedb88320's table: lib/crc32.c's crc32_le. */
val CRC32_TABLE: IntArray = ((0 until 256).toSeries() α { n ->
    var c = n
    for (k in 0 until 8) c = if (c and 1 != 0) (c ushr 1) xor 0xedb88320.toInt() else c ushr 1
    c
}).toArray()

/**
 * The C's `crc32(0, p, len)`: crc32_le with the register started at 0 and never inverted, over [n] bytes at [at]. It is not
 * zlib's crc32, which starts at ~0 and inverts at the end; the same register with the two inversions undone is this one.
 */
fun Series<Byte>.crc32le(at: Int, n: Int): Long {
    var c = 0
    for (k in at until at + n) c = CRC32_TABLE[(c xor this[k].toInt()) and 0xff] xor (c ushr 8)
    return c.toLong() and 0xffffffffL
}
