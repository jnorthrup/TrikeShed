package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.Volume

/*
 * The on-disk readers (include/linux/f2fs_fs.h: every field is __le16, __le32 or __le64, structs are __packed).
 * Every reader is an offset into a Series<Byte>; a field is a slice of the buffer, never a copy.
 * u32le and u64le are borg.trikeshed.media's; f2fs adds the 16-bit and 8-bit words.
 */

/** block_t (a __le32 block address), nid_t (a node id) and a segment number are 32 bits wide on disk, held as Long so the top bit is not a sign. */
typealias BlockAddr = Long
typealias Nid = Long
typealias SegNo = Long

/** f2fs_fs.h: NULL_ADDR, NEW_ADDR and COMPRESS_ADDR are block_t values that name no block. */
const val NULL_ADDR: BlockAddr = 0L
const val NEW_ADDR: BlockAddr = 0xffffffffL
const val COMPRESS_ADDR: BlockAddr = 0xfffffffeL

/** include/uapi/linux/magic.h */
const val F2FS_SUPER_MAGIC = 0xF2F52010L

/** An unsigned byte (__u8) at [at]. */
fun Series<Byte>.u8(at: Int): Int = this[at].toInt() and 0xff

/** A little-endian unsigned 16-bit word (__le16) at [at]. */
fun Series<Byte>.u16le(at: Int): Int = (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8)

/** [n] bytes at [at] as a view of this buffer; the bound is checked here, the view itself does not. */
fun Series<Byte>.field(at: Int, n: Int): Series<Byte> {
    require(at >= 0 && n >= 0 && at + n <= size) { "field $at+$n is outside a buffer of $size bytes" }
    return this[at until at + n]
}

/** f2fs_test_bit: bit [nr] of a bitmap, most significant bit of each byte first (mask BIT(7 - (nr & 7))). */
fun Series<Byte>.testBit(nr: Int): Boolean = u8(nr shr 3) and (0x80 shr (nr and 7)) != 0

/**
 * crc32_le(seed, bytes): the kernel's raw register, reflected polynomial 0xedb88320, no inversion on entry or exit.
 * f2fs_crc32 seeds it with F2FS_SUPER_MAGIC; f2fs_chksum continues a running value. The seed is a 32-bit value.
 */
fun crc32le(seed: Long, bytes: Series<Byte>): Long {
    var c = seed
    for (k in 0 until bytes.size) {
        c = c xor (bytes[k].toLong() and 0xff)
        repeat(8) { c = if (c and 1L != 0L) (c ushr 1) xor 0xedb88320L else c ushr 1 }
    }
    return c
}

/*
 * The Volume glue: f2fs blocks as bytes of a borg.trikeshed.userspace.nio.Volume. A read is whole volume blocks
 * cut to the wanted run; everything above it is a slice of that one array.
 */

/** [size] bytes at byte offset [at] of this volume: whole blocks are read, the wanted run is cut out. */
suspend fun Volume.readBytes(at: Long, size: Int): ByteArray {
    require(at >= 0 && size >= 0 && at <= blockSize.toLong() * capacity - size) { "a read of $size bytes at $at is outside the volume" }
    val skip = (at % blockSize).toInt()
    val count = ((skip.toLong() + size + blockSize - 1) / blockSize).toInt()
    val buffer = read(at / blockSize, count)
    val all = ByteArray(count * blockSize)
    require(buffer.remaining() == all.size) { "short volume read: ${buffer.remaining()} of ${all.size} bytes" }
    buffer.get(all)
    return if (skip == 0 && size == all.size) all else all.copyOfRange(skip, skip + size)
}
