package borg.trikeshed.cas

import borg.trikeshed.tilting.zran.SEEK_TABLE_FOOTER
import borg.trikeshed.tilting.zran.SeekTable
import borg.trikeshed.tilting.zran.ZstdDecoder
import borg.trikeshed.tilting.zran.ZstdEncoder
import borg.trikeshed.tilting.zran.parseSeekTable
import borg.trikeshed.tilting.zran.seekTableLength
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.channels.FileChannel
import borg.trikeshed.userspace.nio.file.StandardOpenOption
import borg.trikeshed.userspace.nio.file.spi.FileOperations
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * The per-section files of one kind of a book (its readings, or one provider's tables): the loose directory
 * `<directory>/<k>.json` and the pack `<directory>.zst` that stands in for it. The pack is a zstd seekable file, one frame
 * per section ordinal, an empty frame for an ordinal the shelf does not hold, the seek table last: `zstd -d` reads it whole
 * and a reader takes one frame through the table. A section reads from the loose file when there is one, else from the
 * pack. A pack is written whole and replaced atomically ([seal], [publish]); a loose file that lands beside it stays loose
 * until the next [seal], which merges it in and removes only the files it merged.
 */
class SectionShelf(private val files: FileOperations, val directory: String) {
    val pack: String = directory + PACK

    private class Packed(val size: Long, val modified: Long, val table: SeekTable)

    private fun loose(k: Int): String = files.resolvePath(directory, "$k.json")

    private fun looseOrdinals(): List<Int> = files.listDir(directory)
        .mapNotNull { it.substringAfterLast('/').takeIf { n -> n.endsWith(".json") }?.removeSuffix(".json")?.toIntOrNull() }
        .filter { it >= 0 }

    /** The pack's seek table, read once per version of the file (its size and modification time); null where there is no pack. */
    private fun packed(): Packed? {
        if (!files.isFile(pack)) return null
        val modified = files.lastModified(pack)
        val channel = try { FileChannel.open(pack, StandardOpenOption.READ) } catch (gone: Exception) { return null }
        try {
            val size = channel.size()
            synchronized(gate) { tables[pack] }?.takeIf { it.size == size && it.modified == modified }?.let { return it }
            if (size < SEEK_TABLE_FOOTER) return null
            val length = seekTableLength(readAt(channel, size - SEEK_TABLE_FOOTER, SEEK_TABLE_FOOTER))
            if (length < 0 || length > size) return null
            val table = parseSeekTable(readAt(channel, size - length, length.toInt())) ?: return null
            return Packed(size, modified, table).also { synchronized(gate) { if (tables.size >= TABLES) tables.clear(); tables[pack] = it } }
        } finally { channel.close() }
    }

    /** Section [k] of the pack; null where the pack holds none. A pack replaced between the table and the frame is read again once. */
    private fun framed(k: Int): ByteArray? {
        for (attempt in 0..1) try {
            val held = packed() ?: return null
            val table = held.table
            if (k < 0 || k >= table.frames) return null
            val size = table.content[k + 1] - table.content[k]
            if (size == 0L) return null
            val channel = FileChannel.open(pack, StandardOpenOption.READ)
            try {
                check(channel.size() == held.size) { "$pack changed since its seek table was read" }
                val frame = readAt(channel, table.packed[k], (table.packed[k + 1] - table.packed[k]).toInt())
                return ZstdDecoder().decompress(frame, 0, frame.size).also {
                    check(it.size.toLong() == size) { "frame $k of $pack decodes to ${it.size} bytes, its table entry says $size" }
                }
            } finally { channel.close() }
        } catch (changed: Exception) {
            synchronized(gate) { tables.remove(pack) }
            if (attempt == 1) throw changed
        }
        return null
    }

    /** Section [k]'s bytes: the loose file when there is one, else the pack's frame; null where the shelf holds none. */
    fun read(k: Int): ByteArray? {
        val file = loose(k)
        if (files.isFile(file)) try { return files.readAllBytes(file) } catch (failed: Exception) { if (files.isFile(file)) throw failed }
        return framed(k)
    }

    /** Whether the shelf holds section [k]. */
    fun has(k: Int): Boolean = files.isFile(loose(k)) || packed()?.table?.let { k >= 0 && k < it.frames && it.content[k + 1] != it.content[k] } == true

    /** Every ordinal the shelf holds, ascending. */
    fun ordinals(): IntArray {
        val held = HashSet<Int>()
        packed()?.table?.let { t -> for (k in 0 until t.frames) if (t.content[k + 1] != t.content[k]) held.add(k) }
        held.addAll(looseOrdinals())
        return held.sorted().toIntArray()
    }

    /** [block] for every section the shelf holds, ascending ordinal. */
    fun each(block: (Int, ByteArray) -> Unit) { for (k in ordinals()) read(k)?.let { block(k, it) } }

    /** What section [k] reads from now: it changes when the bytes do. */
    fun stamp(k: Int): Long {
        val file = loose(k)
        return if (files.isFile(file)) files.lastModified(file) * 31 + 1 else packed()?.let { it.modified * 31 + it.size } ?: 0L
    }

    /** What the whole shelf reads from now. */
    fun stamp(): Long = files.lastModified(directory) * 31 + (packed()?.let { it.modified * 31 + it.size } ?: 0L)

    /**
     * Merges the loose files into the pack: every section either holds, the loose bytes winning, written whole beside the old
     * pack and read back before it replaces it; then the loose files merged are removed, and the directory when it is empty.
     * A loose file that changed while this ran stays.
     */
    fun seal() {
        val merged = looseOrdinals().sorted()
        if (merged.isEmpty()) return
        val stamps = merged.associateWith { files.lastModified(loose(it)) }
        val count = maxOf(merged.last(), packed()?.table?.frames?.minus(1) ?: -1) + 1
        replace(compose(count, ::read), count, ::read)
        for (k in merged) if (files.lastModified(loose(k)) == stamps.getValue(k)) files.deleteRecursively(loose(k))
        if (files.isDir(directory) && files.listDir(directory).isEmpty()) files.deleteRecursively(directory)
    }

    /** The shelf as [stage] holds it: sections 0 until [count] of `<stage>/<k>.json` become the pack, and the loose directory they replace goes. */
    fun publish(stage: String, count: Int) {
        val section = { k: Int -> files.readAllBytes(files.resolvePath(stage, "$k.json")) }
        replace(compose(count, section), count, section)
        files.deleteRecursively(directory)
    }

    /** The pack and the loose directory both. */
    fun delete() { files.deleteRecursively(pack); files.deleteRecursively(directory); synchronized(gate) { tables.remove(pack) } }

    private fun compose(count: Int, section: (Int) -> ByteArray?): ByteArray {
        val encoder = ZstdEncoder()
        val frames = ArrayList<ByteArray>(count)
        val packed = LongArray(count + 1)
        val content = LongArray(count + 1)
        for (k in 0 until count) {
            val bytes = section(k) ?: ByteArray(0)
            val frame = encoder.compress(bytes, 0, bytes.size)
            frames.add(frame)
            packed[k + 1] = packed[k] + frame.size
            content[k + 1] = content[k] + bytes.size
        }
        val table = SeekTable(count, packed, content).bytes()
        val out = ByteArray(packed[count].toInt() + table.size)
        var at = 0
        for (frame in frames) { frame.copyInto(out, at); at += frame.size }
        table.copyInto(out, at)
        return out
    }

    /** Reads [bytes] back through its own seek table against [section], and only then writes it over the pack. */
    private fun replace(bytes: ByteArray, count: Int, section: (Int) -> ByteArray?) {
        val length = seekTableLength(bytes, bytes.size - SEEK_TABLE_FOOTER).toInt()
        val table = requireNotNull(parseSeekTable(bytes, bytes.size - length, length)) { "$pack: the seek table written does not parse" }
        check(table.frames == count) { "$pack: ${table.frames} frames written for $count sections" }
        val decoder = ZstdDecoder()
        for (k in 0 until count) {
            val want = section(k) ?: ByteArray(0)
            val got = decoder.decompress(bytes, table.packed[k].toInt(), table.packed[k + 1].toInt())
            check(got.contentEquals(want)) { "$pack: section $k does not read back as it was written" }
        }
        files.writeAtomically(pack, bytes)
        synchronized(gate) { tables.remove(pack) }
    }

    companion object {
        const val PACK = ".zst"
        private const val TABLES = 256
        private val gate = SynchronizedObject()
        private val tables = HashMap<String, Packed>()
    }
}

private fun readAt(channel: FileChannel, at: Long, length: Int): ByteArray {
    val b = ByteBuffer.allocate(length)
    var read = 0
    while (read < length) {
        val n = channel.read(b, at + read)
        check(n > 0) { "short read at ${at + read}" }
        read += n
    }
    return b.array()
}
