package borg.trikeshed.btrfs

import borg.trikeshed.cas.HashTrie
import borg.trikeshed.job.ContentId
import borg.trikeshed.job.sha256
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.channels.FileChannel
import borg.trikeshed.userspace.nio.file.StandardOpenOption
import borg.trikeshed.userspace.nio.file.spi.FileOperations

/**
 * The Btrfs inode peg cache: each artifact is one inode's data written as [BtrfsInodeExtents] writes it, into the
 * append-only `peg.pack` under [root], and keyed by its ContentId in the [HashTrie] under `root/trie` (fold of the
 * SHA-256, the record's pack offset, length and a caller's kind). Pack offsets are the disk_bytenr space.
 *
 * A record starts on a sector: LE64 inode size, LE32 item count, then per item LE64 key offset, LE32 length and the
 * EXTENT_DATA item; the regular extents' disk bytes follow from the next sector. Inline extents have none. One writer.
 */
class BtrfsPegCache(
    files: FileOperations,
    root: String,
    val compression: BtrfsCompression = BtrfsCompression.ZSTD,
    val generation: Long = 1,
) : AutoCloseable {
    val trie: HashTrie
    val pack: FileChannel

    init {
        files.mkdirs(root)
        trie = HashTrie(files, files.resolvePath(root, "trie"))
        pack = FileChannel.open(files.resolvePath(root, "peg.pack"), StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE)
    }

    /** Pegs [bytes] under its ContentId; an id already held is not written again. Durable at the next [commit]. */
    fun put(bytes: ByteArray, kind: Int): ContentId {
        val digest = sha256(bytes)
        val id = ContentId.of(bytes)
        val fold = HashTrie.fold(digest)
        if (trie.get(fold) != null) return id
        val sector = BtrfsInodeExtents.SECTOR.toLong()
        val at = (pack.size() + sector - 1) / sector * sector
        val regular = (bytes.size + BtrfsInodeExtents.MAX_UNCOMPRESSED - 1) / BtrfsInodeExtents.MAX_UNCOMPRESSED
        val data = at + BtrfsInodeExtents.aligned(HEADER + regular * (ITEM + BtrfsFileExtent.SIZE))
        val disks = mutableListOf<ByteArray>()
        var used = 0L
        val items = BtrfsInodeExtents.write(bytes, compression, generation) { disk ->
            disks.add(disk); (data + used).also { used += disk.size }
        }
        val header = ByteArray(HEADER + (items.view.sumOf { ITEM + it.b.bytes().size }))
        BtrfsDisk.put(header, 0, bytes.size.toULong())
        BtrfsDisk.put(header, 8, items.size.toULong(), 4)
        var p = HEADER
        for ((offset, extent) in items.view) {
            val item = extent.bytes()
            BtrfsDisk.put(header, p, offset.toULong()); BtrfsDisk.put(header, p + 8, item.size.toULong(), 4)
            item.copyInto(header, p + ITEM); p += ITEM + item.size
        }
        val start = if (disks.isEmpty()) at + BtrfsInodeExtents.aligned(header.size) else data
        require(header.size <= start - at) { "Btrfs peg header overruns its extents" }
        val record = ByteArray((start - at + used).toInt())
        header.copyInto(record)
        var q = (start - at).toInt()
        for (disk in disks) { disk.copyInto(record, q); q += disk.size }
        write(at, record)
        trie.put(fold, at, record.size, kind)
        return id
    }

    /** The kind [id] was pegged with, or null. */
    fun kind(id: ContentId): Int? = trie.get(HashTrie.fold(sha256Of(id)))?.kind

    /** The EXTENT_DATA items of [id]'s inode, or null. */
    fun items(id: ContentId): Series<BtrfsExtentItem>? = record(id)?.let { (_, record) -> parse(record).b }

    /** [id]'s bytes read back through its extents and checked against [id]; null when not held. */
    fun get(id: ContentId): ByteArray? {
        val (at, record) = record(id) ?: return null
        val (size, items) = parse(record)
        val bytes = BtrfsInodeExtents.read(items, size) { bytenr, length ->
            val from = (bytenr - at).toInt()
            require(from >= 0 && from <= record.size - length) { "Btrfs peg extent outside its record" }
            record.copyOfRange(from, from + length)
        }
        return bytes.takeIf { ContentId.of(it) == id }
    }

    fun commit() { pack.force(false); trie.commit() }

    override fun close() { trie.close(); pack.close() }

    fun record(id: ContentId): Join<Long, ByteArray>? {
        val row = trie.get(HashTrie.fold(sha256Of(id))) ?: return null
        val b = ByteBuffer.allocate(row.length)
        var read = 0
        while (read < row.length) { val n = pack.read(b, row.offset + read); check(n > 0) { "short peg read" }; read += n }
        return row.offset j b.array()
    }

    fun parse(record: ByteArray): Join<Long, Series<BtrfsExtentItem>> {
        val size = BtrfsDisk.u64(record, 0).toLong()
        val n = BtrfsDisk.u32(record, 8).toInt()
        val items = arrayOfNulls<BtrfsExtentItem>(n)
        var p = HEADER
        for (k in 0 until n) {
            val length = BtrfsDisk.u32(record, p + 8).toInt()
            BtrfsDisk.range(record, p + ITEM, length)
            items[k] = BtrfsDisk.u64(record, p).toLong() j BtrfsFileExtent.read(record.copyOfRange(p + ITEM, p + ITEM + length))
            p += ITEM + length
        }
        return size j (n j { items[it]!! })
    }

    fun write(at: Long, bytes: ByteArray) {
        val b = ByteBuffer.wrap(bytes)
        var written = 0
        while (written < bytes.size) { val n = pack.write(b, at + written); check(n > 0) { "peg write stalled" }; written += n }
    }

    companion object {
        const val HEADER: Int = 12
        const val ITEM: Int = 12

        fun sha256Of(id: ContentId): ByteArray = ByteArray(32) { id.hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
