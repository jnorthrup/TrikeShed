package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.Volume

/*
 * The on-disk readers (include/uapi/linux/nilfs2_ondisk.h: every word is __le16, __le32 or __le64).
 * Every reader is an offset into a Series<Byte>; a field is a slice of the buffer, never a copy.
 * u32le and u64le are borg.trikeshed.media's; nilfs2 adds the 8-bit and 16-bit words.
 */

/** A physical block number: a filesystem block, counted from the start of the device. */
typealias Blocknr = Long

/** A DAT virtual block number: the pointer every file but the DAT itself keeps in its bmap. */
typealias Vblocknr = Long

typealias Ino = Long

/** A checkpoint number (cno). */
typealias Cno = Long

typealias Segnum = Long

/** An unsigned byte at [at]. */
fun Series<Byte>.u8(at: Int): Int = this[at].toInt() and 0xff

/** A little-endian unsigned 16-bit word (__le16) at [at]. */
fun Series<Byte>.u16le(at: Int): Int = u8(at) or (u8(at + 1) shl 8)

/** [n] bytes at [at] as a view of this buffer; the bound is checked here, the view itself does not. */
fun Series<Byte>.field(at: Int, n: Int): Series<Byte> {
    require(at >= 0 && n >= 0 && at + n <= size) { "field $at+$n is outside a buffer of $size bytes" }
    return n j { i: Int -> this[at + i] }
}

/** Integer ceiling division of positive [a] by positive [b]: DIV_ROUND_UP. */
fun ceilDiv(a: Long, b: Long): Long = (a + b - 1) / b

/** lib/crc32.c's polynomial for crc32_le: the reflected CRC-32. */
val CRC32_LE_POLYNOMIAL: Int = 0xedb88320u.toInt()

/** crc32_le's byte table, built from the polynomial the way crc32.c's gen_crc32table does. */
val CRC32_LE_TABLE: IntArray = IntArray(256) { n ->
    var c = n
    for (bit in 0 until 8) c = if (c and 1 != 0) (c ushr 1) xor CRC32_LE_POLYNOMIAL else c ushr 1
    c
}

/** crc32_le(seed, bytes): the seed goes in and the register comes out raw, with no inversion on either side. */
fun crc32le(seed: Int, bytes: Series<Byte>): Int {
    var crc = seed
    for (b in bytes.view) crc = CRC32_LE_TABLE[(crc xor b.toInt()) and 0xff] xor (crc ushr 8)
    return crc
}

/**
 * [size] bytes at byte offset [at] of this volume as one Series: whole volume blocks are read once, the wanted run is a
 * slice of them. The volume's block size is the device's; a filesystem block is a run of these bytes, not a volume block.
 */
suspend fun Volume.readSeries(at: Long, size: Int): Series<Byte> {
    require(at >= 0 && size > 0 && at <= blockSize.toLong() * capacity - size) { "a read of $size bytes at $at is outside the volume" }
    val skip = (at % blockSize).toInt()
    val count = ((skip.toLong() + size + blockSize - 1) / blockSize).toInt()
    val buffer = read(at / blockSize, count)
    val all = ByteArray(count * blockSize)
    require(buffer.remaining() == all.size) { "short volume read: ${buffer.remaining()} of ${all.size} bytes" }
    buffer.get(all)
    return all.toSeries().field(skip, size)
}
