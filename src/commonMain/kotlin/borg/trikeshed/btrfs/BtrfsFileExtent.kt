package borg.trikeshed.btrfs

import borg.trikeshed.lib.*
import borg.trikeshed.tilting.lzo.BtrfsLzo
import borg.trikeshed.tilting.lzo.LzoKotlin
import borg.trikeshed.tilting.zran.ZstdDecoder
import borg.trikeshed.tilting.zran.ZstdEncoder

/** `btrfs_file_extent_item.compression`: `BTRFS_COMPRESS_*` of fs/btrfs/compression.h, by ordinal. */
enum class BtrfsCompression {
    NONE, ZLIB, LZO, ZSTD;

    /** One extent's on-disk payload: a zstd frame (window 128 KiB, no checksum) or the LZO segment stream of [BtrfsLzo]. */
    fun compress(src: ByteArray): ByteArray = when (this) {
        NONE -> src.copyOf()
        ZLIB -> TODO("ZLIB extents need a common deflate codec")
        LZO -> BtrfsLzo(LzoKotlin()).encode(src, 0, src.size)
        ZSTD -> ZstdEncoder().compress(src, checksum = false)
    }

    /** The [ram] bytes of an extent read from src[off, off + len); zero padding after the payload is ignored. */
    fun decompress(src: ByteArray, off: Int, len: Int, ram: Int): ByteArray {
        val out = ByteArray(ram)
        val n = when (this) {
            NONE -> { src.copyInto(out, 0, off, off + minOf(len, ram)); minOf(len, ram) }
            ZLIB -> TODO("ZLIB extents need a common inflate codec")
            LZO -> BtrfsLzo(LzoKotlin()).decodeInto(src, off, len, out)
            ZSTD -> ZstdDecoder().run { decodeInto(src, off, off + len, out, 0, ram); ram }
        }
        require(n == ram) { "Btrfs $name extent decoded to $n bytes, item says $ram" }
        return out
    }
}

/** `btrfs_file_extent_item.type`, by ordinal. */
enum class BtrfsExtentType { INLINE, REG, PREALLOC }

/**
 * One EXTENT_DATA item (key type 108) of fs/btrfs/accessors.h `btrfs_file_extent_item`, little endian and packed:
 * generation, ram_bytes, compression, encryption, other_encoding, type at 0..20; an inline extent's data follows at 21,
 * a regular one's disk_bytenr, disk_num_bytes, offset and num_bytes at 21..52. ram_bytes counts decoded bytes; a regular
 * extent addresses decoded bytes [offset, offset + num_bytes). disk_bytenr 0 is a hole.
 */
class BtrfsFileExtent(
    val generation: Long,
    val ramBytes: Long,
    val compression: BtrfsCompression,
    val type: BtrfsExtentType,
    val inline: ByteArray? = null,
    val diskBytenr: Long = 0,
    val diskNumBytes: Long = 0,
    val offset: Long = 0,
    val numBytes: Long = 0,
) {
    fun bytes(): ByteArray {
        val data = inline
        val b = ByteArray(if (type == BtrfsExtentType.INLINE) INLINE_DATA + data!!.size else SIZE)
        BtrfsDisk.put(b, 0, generation.toULong())
        BtrfsDisk.put(b, 8, ramBytes.toULong())
        b[16] = compression.ordinal.toByte()
        b[20] = type.ordinal.toByte()
        if (data != null) data.copyInto(b, INLINE_DATA)
        else {
            BtrfsDisk.put(b, 21, diskBytenr.toULong()); BtrfsDisk.put(b, 29, diskNumBytes.toULong())
            BtrfsDisk.put(b, 37, offset.toULong()); BtrfsDisk.put(b, 45, numBytes.toULong())
        }
        return b
    }

    companion object {
        const val INLINE_DATA: Int = 21
        const val SIZE: Int = 53

        fun read(b: ByteArray): BtrfsFileExtent {
            BtrfsDisk.range(b, 0, INLINE_DATA)
            require(b[17] == 0.toByte() && BtrfsDisk.u16(b, 18) == 0) { "Btrfs extent encryption/encoding is unsupported" }
            val compression = BtrfsCompression.entries.getOrNull(b[16].toInt() and 255)
                ?: throw IllegalArgumentException("Unknown Btrfs extent compression ${b[16]}")
            val type = BtrfsExtentType.entries.getOrNull(b[20].toInt() and 255)
                ?: throw IllegalArgumentException("Unknown Btrfs extent type ${b[20]}")
            val generation = BtrfsDisk.u64(b, 0).toLong()
            val ram = BtrfsDisk.u64(b, 8).toLong()
            if (type == BtrfsExtentType.INLINE) return BtrfsFileExtent(generation, ram, compression, type, b.copyOfRange(INLINE_DATA, b.size))
            require(b.size == SIZE) { "Btrfs regular extent item is ${b.size} bytes" }
            return BtrfsFileExtent(generation, ram, compression, type, null,
                BtrfsDisk.u64(b, 21).toLong(), BtrfsDisk.u64(b, 29).toLong(), BtrfsDisk.u64(b, 37).toLong(), BtrfsDisk.u64(b, 45).toLong())
        }
    }
}

/** An EXTENT_DATA item under its key offset: the file offset its decoded bytes start at. */
typealias BtrfsExtentItem = Join<Long, BtrfsFileExtent>

/**
 * A regular file's data as fs/btrfs/inode.c lays it out under a compression mount option. A file no longer than one
 * sector whose stored bytes fit [MAX_INLINE] is one inline extent (compressed when that is smaller; uncompressed only
 * when it does not fill the sector). Otherwise each 128 KiB ([MAX_UNCOMPRESSED]) of the sector-padded data is one
 * regular extent, compressed when that saves a sector and stored raw when it does not, so ram_bytes and num_bytes are
 * the padded length and the inode size trims the tail.
 */
object BtrfsInodeExtents {
    const val SECTOR: Int = 4096
    const val MAX_UNCOMPRESSED: Int = 128 * 1024
    /** BTRFS_DEFAULT_MAX_INLINE */
    const val MAX_INLINE: Int = 2048

    fun aligned(n: Int): Int = (n + SECTOR - 1) / SECTOR * SECTOR

    /** The items of [data]; [allocate] receives each sector-aligned disk extent and returns its disk_bytenr. */
    fun write(data: ByteArray, compression: BtrfsCompression, generation: Long, allocate: (ByteArray) -> Long): Series<BtrfsExtentItem> {
        if (data.isEmpty()) return emptySeriesOf()
        if (data.size <= SECTOR) {
            val packed = if (compression == BtrfsCompression.NONE) null else compression.compress(data).takeIf { it.size < data.size }
            val stored = packed ?: data.takeIf { it.size < SECTOR }
            if (stored != null && stored.size <= MAX_INLINE) return s_[0L j BtrfsFileExtent(generation, data.size.toLong(),
                if (packed != null) compression else BtrfsCompression.NONE, BtrfsExtentType.INLINE, stored.copyOf())]
        }
        // Eager: each extent's disk bytes are allocated once, in file order.
        val items = arrayOfNulls<BtrfsExtentItem>((data.size + MAX_UNCOMPRESSED - 1) / MAX_UNCOMPRESSED)
        for (k in items.indices) {
            val at = k * MAX_UNCOMPRESSED
            val ram = aligned(minOf(MAX_UNCOMPRESSED, data.size - at))
            val chunk = data.copyOfRange(at, minOf(data.size, at + ram)).copyOf(ram)
            val packed = if (compression == BtrfsCompression.NONE) null else compression.compress(chunk).takeIf { aligned(it.size) < ram }
            val disk = (packed ?: chunk).let { it.copyOf(aligned(it.size)) }
            items[k] = at.toLong() j BtrfsFileExtent(generation, ram.toLong(), if (packed != null) compression else BtrfsCompression.NONE,
                BtrfsExtentType.REG, null, allocate(disk), disk.size.toLong(), 0, ram.toLong())
        }
        return items.size j { items[it]!! }
    }

    /** The first [size] bytes the items describe; [disk] reads disk_num_bytes at a disk_bytenr. Holes and preallocated ranges read as zeros. */
    fun read(items: Series<BtrfsExtentItem>, size: Long, disk: (Long, Int) -> ByteArray): ByteArray {
        require(size in 0..Int.MAX_VALUE) { "Btrfs inode size $size" }
        val out = ByteArray(size.toInt())
        var end = 0L
        for ((at, e) in items.view.sortedBy { it.a }) {
            require(at >= end && at <= size) { "Overlapping Btrfs file extents" }
            require(e.ramBytes in 0..MAX_UNCOMPRESSED.toLong() || e.compression == BtrfsCompression.NONE) { "Btrfs compressed extent exceeds 128 KiB" }
            when (e.type) {
                BtrfsExtentType.INLINE -> {
                    val data = e.inline!!
                    require(at == 0L && e.ramBytes <= SECTOR) { "Invalid Btrfs inline extent" }
                    val bytes = if (e.compression == BtrfsCompression.NONE) data.also { require(it.size.toLong() == e.ramBytes) { "Invalid Btrfs inline extent" } }
                        else e.compression.decompress(data, 0, data.size, e.ramBytes.toInt())
                    bytes.copyInto(out, 0, 0, minOf(bytes.size.toLong(), size).toInt())
                    end = e.ramBytes
                }
                BtrfsExtentType.REG, BtrfsExtentType.PREALLOC -> {
                    require(e.offset >= 0 && e.numBytes >= 0 && e.offset + e.numBytes <= e.ramBytes) { "Invalid Btrfs regular extent" }
                    if (e.type == BtrfsExtentType.REG && e.diskBytenr != 0L) {
                        require(e.diskNumBytes in 0..Int.MAX_VALUE) { "Invalid Btrfs regular extent" }
                        val raw = disk(e.diskBytenr, e.diskNumBytes.toInt())
                        val bytes = if (e.compression == BtrfsCompression.NONE) raw
                            else e.compression.decompress(raw, 0, raw.size, e.ramBytes.toInt())
                        val n = minOf(e.numBytes, size - at).toInt()
                        bytes.copyInto(out, at.toInt(), e.offset.toInt(), e.offset.toInt() + n)
                    }
                    end = at + e.numBytes
                }
            }
        }
        return out
    }
}
