package borg.trikeshed.reiser4

import borg.trikeshed.lib.*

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
