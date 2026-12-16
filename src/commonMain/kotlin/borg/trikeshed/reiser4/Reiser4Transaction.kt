package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.Volume

/*
 * The transaction model, in memory only: the set of blocks an edit has made dirty and the generation they would be
 * written as. The kernel's atom (txnmgr.h txn_atom) is this and more - captured jnodes, flush queues, an id from the
 * mount's counter (txnmgr.c:746) that no record keeps - and the disk keeps no generation but format40's `flushes`,
 * "number of times super block was flushed" (disk_format40.h:39), which mkfs writes as 0 and no kernel or progs code
 * ever changes. So the generation here is that field plus one: what a superblock written by this transaction would carry.
 *
 * Not here: committing (writing the dirty blocks and the superblock, atomically - wander.c: write_tx_back,
 * reiser4_write_logs; flush.c; the journal header's last_committed_tx) and replay (replay_oldest_transaction).
 * Until those, a block written with [Reiser4Image.writeBlock] is an in-place overwrite no crash can undo.
 */

/** The dirty blocks of one transaction: block number to the block's bytes as they would be written. */
class Reiser4Transaction(val generation: Long, val blockSize: Int, val blockCount: Long) {
    val blocks = mutableMapOf<Long, Series<Byte>>()

    /** The dirty block numbers, ascending. */
    val dirty: Series<Long> get() = blocks.keys.sorted().toSeries()

    /** Block [nr] as [bytes]; a block dirtied twice is its last image, as the one jnode is. */
    fun capture(nr: Long, bytes: Series<Byte>): Reiser4Transaction {
        require(nr >= 0 && nr < blockCount) { "block $nr is outside the filesystem's $blockCount blocks" }
        require(bytes.size == blockSize) { "block $nr is $blockSize bytes, not ${bytes.size}" }
        blocks[nr] = bytes
        return this
    }
}

/** A transaction over this image: generation `flushes + 1`, no block dirty. */
fun Reiser4Image.transaction(): Reiser4Transaction = Reiser4Transaction(format.flushes + 1, blockSize, format.blockCount)

/**
 * The volume a transaction would leave: a read is the volume's block unless the transaction holds that block, and a write is a capture - the
 * block is dirty in the transaction and nothing reaches [volume]. An image read over it ([within]) is the tree as the edits so far leave it,
 * and every [Reiser4Image.writeBlock] / [Reiser4Image.writeNode] on that image dirties the transaction; [commit] then writes the dirty set.
 */
class Reiser4TransactionVolume(val volume: Volume, val transaction: Reiser4Transaction) : Volume {
    init {
        require(volume.blockSize == transaction.blockSize) { "the volume's blocks are ${volume.blockSize} bytes, the transaction's ${transaction.blockSize}" }
    }

    override val blockSize: Int get() = volume.blockSize
    override val capacity: Long get() = volume.capacity

    override suspend fun read(lba: Long, count: Int): ByteBuffer {
        val all = ByteArray(count * blockSize)
        volume.read(lba, count).get(all)
        for (k in 0 until count) transaction.blocks[lba + k]?.let { all.putSeries(k * blockSize, it) }
        return ByteBuffer.wrap(all)
    }

    override suspend fun write(lba: Long, data: ByteBuffer) {
        val all = ByteArray(data.remaining())
        data.get(all)
        require(all.size % blockSize == 0) { "a write of ${all.size} bytes is not whole blocks of $blockSize" }
        for (k in 0 until all.size / blockSize) transaction.capture(lba + k, all.copyOfRange(k * blockSize, (k + 1) * blockSize).toSeries())
    }

    /** Nothing is on the disk until the commit: there is nothing to sync. */
    override suspend fun sync() {}
}

/** This image as [tx] would leave it, read again: its superblock, root and height are the transaction's if it holds them. */
suspend fun Reiser4Image.within(tx: Reiser4Transaction): Reiser4Image = Reiser4Image.read(Reiser4TransactionVolume(volume, tx))
