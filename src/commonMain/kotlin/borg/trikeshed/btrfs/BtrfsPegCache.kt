@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package borg.trikeshed.btrfs

import borg.trikeshed.cas.HashTrie
import borg.trikeshed.collections.MinMaxHeap
import borg.trikeshed.collections.associative.LinearHashMap
import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.job.sha256
import borg.trikeshed.lib.*
import borg.trikeshed.util.toLowerHex
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/** Heap key of a resident batch from the generation that wrote it and the read tick that touched it. Min end evicts first. */
typealias PegOrder = (generation: Long, tick: Long) -> Long

/**
 * The Btrfs inode peg cache. Storage is not Btrfs: each artifact is framed as [BtrfsInodeExtents] frames an inode,
 * and each compressed (or raw) extent it emits is one batch, put in [cas] and keyed in [trie] by the fold of its
 * SHA-256, which is also its disk_bytenr. The trie row holds the generation that first wrote the batch, its disk
 * bytes and kind 0. The same batch from any artifact, or any cache over the same [trie] and [cas], is one row.
 *
 * The inode record (LE64 size, LE32 kind, LE32 item count, per item LE64 key offset, LE32 length, the EXTENT_DATA
 * item, then the 32-byte digest of a regular extent's batch) is put in [cas], and its digest is pinned in two trie
 * rows keyed by the artifact digest's second and third words. Another cache over the same trie and CAS reads an
 * artifact as soon as it is put, without reopening.
 *
 * Resident batches are the compressed disk bytes, at most [resident] of them, in a [MinMaxHeap] keyed by [order]:
 * the transaction generation by default, so the oldest generation sits at the min end and is evicted first. A
 * cache is a coroutine context element; coroutines sharing it share one resident set.
 */
class BtrfsPegCache(
    val cas: CasStore,
    val trie: HashTrie,
    val compression: BtrfsCompression = BtrfsCompression.ZSTD,
    val resident: Long = 64L * BtrfsInodeExtents.MAX_UNCOMPRESSED,
    val order: PegOrder = GENERATION,
    var generation: Long = 1,
) : CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<BtrfsPegCache> {
        val GENERATION: PegOrder = { generation, _ -> generation }
        val RECENCY: PegOrder = { _, tick -> tick }

        fun word(digest: ByteArray, w: Int): Long { var f = 0L; for (i in 8 * w until 8 * w + 8) f = (f shl 8) or (digest[i].toLong() and 0xff); return f }

        fun sha256Of(id: ContentId): ByteArray = ByteArray(32) { id.hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

        fun idOf(words: LongArray): ContentId = ContentId("sha256:" + ByteArray(32) { (words[it / 8] ushr (56 - 8 * (it % 8))).toByte() }.toLowerHex())
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val hot: LinearHashMap<Long, ByteArray> = LinearHashMap()
    val keys: LinearHashMap<Long, Long> = LinearHashMap()
    val heap: MinMaxHeap = MinMaxHeap((2 * resident / BtrfsInodeExtents.SECTOR + 16).toInt())
    var held: Long = 0
    var tick: Long = 0
    val latch = AtomicBoolean(false)

    inline fun <T> locked(block: () -> T): T {
        while (!latch.compareAndSet(false, true)) Unit
        try { return block() } finally { latch.store(false) }
    }

    /** Pegs [bytes] under its ContentId with [kind]; an id already pinned, and every batch already keyed, is not put again. */
    fun put(bytes: ByteArray, kind: Int): ContentId {
        val digest = sha256(bytes)
        val id = ContentId.of(bytes)
        if (pinned(digest) != null) return id
        val batches = mutableListOf<ByteArray>()
        val gen = generation
        val items = BtrfsInodeExtents.write(bytes, compression, gen) { disk ->
            val d = sha256(disk)
            val bytenr = word(d, 0)
            check(bytenr != 0L) { "batch fold 0 reads as a hole" }
            locked { if (trie.get(bytenr) == null) { cas.put(disk); trie.put(bytenr, gen, disk.size, 0) } }
            batches.add(d)
            bytenr
        }
        val encoded = items.view.map { it.b.bytes() }
        val record = ByteArray(16 + encoded.sumOf { 12 + it.size } + 32 * batches.size)
        BtrfsDisk.put(record, 0, bytes.size.toULong())
        BtrfsDisk.put(record, 8, kind.toUInt().toULong(), 4)
        BtrfsDisk.put(record, 12, items.size.toULong(), 4)
        var p = 16
        var b = 0
        for (k in 0 until items.size) {
            val item = encoded[k]
            BtrfsDisk.put(record, p, items[k].a.toULong()); BtrfsDisk.put(record, p + 8, item.size.toULong(), 4)
            item.copyInto(record, p + 12); p += 12 + item.size
            if (items[k].b.type == BtrfsExtentType.REG) { batches[b++].copyInto(record, p); p += 32 }
        }
        val rd = sha256Of(cas.put(record))
        locked {
            if (pinned(digest) == null) {
                val w1 = word(rd, 1); val w3 = word(rd, 3)
                trie.put(word(digest, 1), word(rd, 0), (w1 ushr 32).toInt(), w1.toInt())
                trie.put(word(digest, 2), word(rd, 2), (w3 ushr 32).toInt(), w3.toInt())
            }
        }
        return id
    }

    /** The inode record's id pinned for [digest], or null. */
    fun pinned(digest: ByteArray): ContentId? {
        val a = trie.get(word(digest, 1)) ?: return null
        val c = trie.get(word(digest, 2)) ?: return null
        return idOf(longArrayOf(a.offset, (a.length.toLong() shl 32) or (a.kind.toLong() and 0xffffffffL),
            c.offset, (c.length.toLong() shl 32) or (c.kind.toLong() and 0xffffffffL)))
    }

    /** [id]'s inode record: size, kind, its EXTENT_DATA items and the batch id behind each regular extent's disk_bytenr. */
    fun record(id: ContentId): PegInode? {
        val record = cas.get(pinned(sha256Of(id)) ?: return null) ?: return null
        val size = BtrfsDisk.u64(record, 0).toLong()
        val kind = BtrfsDisk.u32(record, 8).toInt()
        val n = BtrfsDisk.u32(record, 12).toInt()
        val items = arrayOfNulls<BtrfsExtentItem>(n)
        val batches = LinearHashMap<Long, ContentId>()
        var p = 16
        for (k in 0 until n) {
            val length = BtrfsDisk.u32(record, p + 8).toInt()
            BtrfsDisk.range(record, p + 12, length)
            val extent = BtrfsFileExtent.read(record.copyOfRange(p + 12, p + 12 + length))
            items[k] = BtrfsDisk.u64(record, p).toLong() j extent
            p += 12 + length
            if (extent.type == BtrfsExtentType.REG) {
                BtrfsDisk.range(record, p, 32)
                val d = record.copyOfRange(p, p + 32)
                require(word(d, 0) == extent.diskBytenr) { "Btrfs peg batch is not its disk_bytenr" }
                batches[extent.diskBytenr] = idOf(LongArray(4) { word(d, it) })
                p += 32
            }
        }
        return PegInode(size, kind, n j { items[it]!! }, batches)
    }

    /** The kind [id] was pegged with, or null. */
    fun kind(id: ContentId): Int? = record(id)?.kind

    /** The EXTENT_DATA items of [id]'s inode, or null. */
    fun items(id: ContentId): Series<BtrfsExtentItem>? = record(id)?.items

    /** [id]'s bytes read back through its extents and resident batches, checked against [id]; null when not pinned. */
    fun get(id: ContentId): ByteArray? {
        val inode = record(id) ?: return null
        val bytes = BtrfsInodeExtents.read(inode.items, inode.size) { bytenr, length ->
            batch(bytenr, inode.batches[bytenr]!!).also { require(it.size == length) { "Btrfs peg batch length" } }
        }
        return bytes.takeIf { ContentId.of(it) == id }
    }

    /** The disk bytes of batch [bytenr], resident or read from [cas] and admitted. */
    fun batch(bytenr: Long, id: ContentId): ByteArray {
        locked { hot[bytenr]?.let { touch(bytenr); return it } }
        val disk = checkNotNull(cas.get(id)) { "Btrfs peg batch missing from CAS" }
        return locked {
            hot[bytenr] ?: disk.also { hot[bytenr] = it; held += it.size; touch(bytenr); evict() }
        }
    }

    /** Re-keys a resident batch; a key that did not move leaves the heap as it is. */
    fun touch(bytenr: Long) {
        val key = order(trie.get(bytenr)?.offset ?: generation, ++tick)
        if (keys[bytenr] == key) return
        keys[bytenr] = key
        if (heap.size == heap.capacity) { heap.clear(); for ((b, k) in keys.entries().view) if (b != bytenr) heap.push(k, b) }
        heap.push(key, bytenr)
    }

    /** Evicts from the min end, past stale keys, until the resident bytes fit. */
    fun evict() {
        while (held > resident && heap.size > 0) {
            val k = heap.minKey; val b = heap.minPayload
            heap.popMin()
            if (keys[b] != k) continue
            keys.remove(b); held -= hot.remove(b)!!.size
        }
    }

    /** The resident batch at the max end of [order], or null. */
    fun hottest(): Long? = locked {
        while (heap.size > 0 && keys[heap.maxPayload] != heap.maxKey) heap.popMax()
        if (heap.size > 0) heap.maxPayload else null
    }

    /** Closes a transaction: later batches carry the next generation. */
    fun commit() { locked { generation++ }; trie.commit(); cas.sync() }
}

class PegInode(val size: Long, val kind: Int, val items: Series<BtrfsExtentItem>, val batches: LinearHashMap<Long, ContentId>)
