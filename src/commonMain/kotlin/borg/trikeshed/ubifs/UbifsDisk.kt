package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.Volume

/*
 * The on-disk words. UBIFS (fs/ubifs/ubifs-media.h) is __le16, __le32, __le64 and __packed; the UBI layer under it
 * (drivers/mtd/ubi/ubi-media.h) is __be32, __be64 and __packed. The order is per struct, from the C's field types, so
 * every reader names it and none defaults. A field is a slice of the buffer, never a copy; the readers do not
 * bound-check; the parse that owns a record has checked its length first (a Series view does not stop at its own end).
 */

/** A logical eraseblock number: the C's `int lnum`. */
typealias Lnum = Int

/** A byte offset inside a logical eraseblock: the C's `int offs`. */
typealias Offs = Int

/** An inode number: a key's first __le32 (`ino_t`), unsigned. */
typealias Inum = Long

/** A __le64 sequence number. */
typealias Sqnum = Long

/** An unsigned byte (__u8) at [at]. */
fun Series<Byte>.u8(at: Int): Int = this[at].toInt() and 0xff

/** A little-endian unsigned 16-bit word (__le16) at [at]. */
fun Series<Byte>.le16(at: Int): Int = u8(at) or (u8(at + 1) shl 8)

/** A little-endian unsigned 32-bit word (__le32) at [at]. */
fun Series<Byte>.le32(at: Int): Long = le16(at).toLong() or (le16(at + 2).toLong() shl 16)

/** A __le32 the C keeps in an `int` (an lnum, an offs, a length, a count): the same bits, two's complement. */
fun Series<Byte>.le32int(at: Int): Int = le32(at).toInt()

/** A little-endian 64-bit word (__le64) at [at]. */
fun Series<Byte>.le64(at: Int): Long = le32(at) or (le32(at + 4) shl 32)

/** A big-endian unsigned 16-bit word (__be16) at [at]. */
fun Series<Byte>.be16(at: Int): Int = (u8(at) shl 8) or u8(at + 1)

/** A big-endian unsigned 32-bit word (__be32) at [at]. */
fun Series<Byte>.be32(at: Int): Long = (be16(at).toLong() shl 16) or be16(at + 2).toLong()

/** A big-endian 64-bit word (__be64) at [at]. */
fun Series<Byte>.be64(at: Int): Long = (be32(at) shl 32) or be32(at + 4)

/** The reflected polynomial 0xedb88320's table: lib/crc32.c's crc32_le. */
val CRC32_TABLE: IntArray = ((0 until 256).toSeries() α { n ->
    var c = n
    for (k in 0 until 8) c = if (c and 1 != 0) (c ushr 1) xor 0xedb88320.toInt() else c ushr 1
    c
}).toArray()

/**
 * The C's `crc32(init, p, len)`: crc32_le, the register started at [init] and never inverted, over [n] bytes at [at]. UBI and
 * UBIFS start it at ~0 (UBI_CRC32_INIT, UBIFS_CRC32_INIT); it is not zlib's crc32, which also inverts the result.
 */
fun Series<Byte>.crc32le(init: Long, at: Int, n: Int): Long {
    var c = init.toInt()
    for (k in at until at + n) c = CRC32_TABLE[(c xor this[k].toInt()) and 0xff] xor (c ushr 8)
    return c.toLong() and 0xffffffffL
}

/** lib/crc16.c's table: the reflected polynomial 0xa001 (CRC-16/ARC). */
val CRC16_TABLE: IntArray = ((0 until 256).toSeries() α { n ->
    var c = n
    for (k in 0 until 8) c = if (c and 1 != 0) (c ushr 1) xor 0xa001 else c ushr 1
    c
}).toArray()

/** The C's `crc16(crc, p, len)`: the register started at [init] (the LPT passes -1, 0xffff), over [n] bytes at [at]. */
fun Series<Byte>.crc16(init: Int, at: Int, n: Int): Int {
    var c = init and 0xffff
    for (k in at until at + n) c = (c ushr 8) xor CRC16_TABLE[(c xor this[k].toInt()) and 0xff]
    return c
}

/** fls(): the position of the highest set bit counted from 1, 0 for 0. */
fun fls(x: Int): Int = Int.SIZE_BITS - x.countLeadingZeroBits()

/** DIV_ROUND_UP. */
fun ceilDiv(a: Int, b: Int): Int = (a + b - 1) / b

/** ALIGN(x, 8): nodes sit on 8-byte boundaries. */
fun align8(x: Int): Int = (x + 7) and 7.inv()

/*
 * The Volume glue: the bytes of a UBI volume as a borg.trikeshed.userspace.nio.Volume. LEB n of the volume is bytes
 * [n * lebSize, (n + 1) * lebSize) of it: the LEB data UBI presents, without the PEB headers (the UBI attach that maps PEBs to LEBs is not ported). A read is
 * whole volume blocks cut to the wanted run; everything above it is a slice of that one array.
 */

/** [size] bytes at byte offset [at] of this volume. */
suspend fun Volume.readBytes(at: Long, size: Int): ByteArray {
    require(at >= 0 && size >= 0 && at <= blockSize.toLong() * capacity - size) { "a read of $size bytes at $at is outside the volume of ${blockSize.toLong() * capacity} bytes" }
    val skip = (at % blockSize).toInt()
    val count = ((skip.toLong() + size + blockSize - 1) / blockSize).toInt()
    val buffer = read(at / blockSize, count)
    val all = ByteArray(count * blockSize)
    require(buffer.remaining() == all.size) { "short volume read: ${buffer.remaining()} of ${all.size} bytes" }
    buffer.get(all)
    return if (skip == 0 && size == all.size) all else all.copyOfRange(skip, skip + size)
}
