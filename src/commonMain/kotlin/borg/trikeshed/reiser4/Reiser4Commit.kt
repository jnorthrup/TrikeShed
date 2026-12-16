package borg.trikeshed.reiser4

import borg.trikeshed.lib.*

/*
 * Committing a Reiser4Transaction and replaying it, in the C's order and with the C's records (wander.c: reiser4_write_logs, commit_tx,
 * write_tx_back, replay_transaction, replay_oldest_transaction; the records are the ones Reiser4Journal.kt reads). The C has no log area,
 * no after-image record and no commit record; what it has, and what this writes:
 *
 *   after-image   a whole block written at a wandered place, a free block (alloc_wandered_blocks);
 *   wander record a descriptor of wander_entry pairs (original, wandered) - the block an after-image belongs to and where it waits;
 *   head          the transaction's first block: its record count (total, itself included), prev_tx, the ring's first record and the
 *                 free_blocks / nr_files / next_oid counters, and `id`, the d64 the C declares for the transaction's number and never writes
 *                 (REPORT-6): here it is the generation, the superblock's `flushes` this transaction commits;
 *   header        journal header's last_committed_tx := the head. THIS is the commit: until it is written the transaction is not named;
 *   write-back    the overwrite set written in place, then the journal footer's last_flushed_tx := the head (update_journal_footer).
 *
 * The order, each step followed by a sync (write_jnodes_to_disk_extent / jwait_io): [after-images, wander records, head] [header]
 * [every block but the superblock] [the superblock] [footer]. Replay is the same write-back from the log: the oldest unflushed transaction
 * first, then the footer. The superblock is a member of the overwrite set (log_super_format40) and is written last of the in-place
 * writes, so a superblock whose generation is the transaction's says every other block is in place. It is also the LAST entry of the
 * records (the C leaves the order of the entries open), so a record cut short loses the superblock's entry first: a head with an `id`
 * is complete only when its last entry is the superblock and that after-image's `flushes` is the `id`. The C's own records carry no
 * length or checksum; a head with no `id` (the kernel's) is replayed as the C does, and a torn tail of it is not seen.
 *
 * Not here: allocation. The wandered and head blocks are the lowest free blocks of the bitmap, and the bitmap is not changed (the C
 * allocates them and frees them again after write-back, BA_DEFER, so a completed commit leaves the bitmap as it began); the counters
 * logged are the superblock's own, unchanged. No capture or flush (flush.c), no FUA: the sync is the barrier the order relies on.
 */

/** wander_record_capacity: the wander_entry pairs one wander record holds. */
fun wanderRecordCapacity(blockSize: Int): Int = (blockSize - Reiser4WanderRecord.HEADER_BYTES) / Reiser4WanderRecord.ENTRY_BYTES

/** format_tx_head: a block of zeros, the magic, then total, prev_tx, next_block and the three counters; [id] is the generation, zero where the C leaves it. */
fun txHeadBytes(blockSize: Int, id: Long, total: Int, prevTx: Long, nextBlock: Long, freeBlocks: Long, nrFiles: Long, nextOid: Long): ByteArray =
    ByteArray(blockSize).also {
        TX_HEADER_MAGIC.copyInto(it)
        it.putU64le(8, id)
        it.putU32le(16, total.toLong())
        it.putU64le(24, prevTx)
        it.putU64le(32, nextBlock)
        it.putU64le(40, freeBlocks)
        it.putU64le(48, nrFiles)
        it.putU64le(56, nextOid)
    }

/** format_wander_record and store_entry: a block of zeros, the magic, total, serial, next_block, then the (original, wandered) pairs. */
fun wanderRecordBytes(blockSize: Int, total: Int, serial: Int, nextBlock: Long, entries: Series<Twin<Long>>): ByteArray =
    ByteArray(blockSize).also {
        WANDER_RECORD_MAGIC.copyInto(it)
        it.putU32le(16, total.toLong())
        it.putU32le(20, serial.toLong())
        it.putU64le(24, nextBlock)
        entries.view.forEachIndexed { k, (original, wandered) ->
            it.putU64le(Reiser4WanderRecord.HEADER_BYTES + k * Reiser4WanderRecord.ENTRY_BYTES, original)
            it.putU64le(Reiser4WanderRecord.HEADER_BYTES + k * Reiser4WanderRecord.ENTRY_BYTES + 8, wandered)
        }
    }

/**
 * The commit handle (wander.c commit_handle): the overwrite set - [originals] ascending, each with its [images] and the place it waits, [wandered] -
 * the [head] block and the [records] blocks in ring order, and what the head and the footer carry: [generation] is the head's `id`, zero for a transaction
 * the kernel wrote. The superblock, when in the set, is the last of it. Laid out by [layout], or restored from the log by [replay].
 */
class Reiser4Commit(
    val generation: Long,
    val originals: Series<Long>,
    val images: Series<ByteArray>,
    val wandered: Series<Long>,
    val head: Long,
    val records: Series<Long>,
    val prevTx: Long,
    val freeBlocks: Long,
    val nrFiles: Long,
    val nextOid: Long,
) {
    /** The wander_entry pairs, original then wandered. */
    val entries: Series<Twin<Long>> get() = originals.size j { k: Int -> originals[k] j wandered[k] }
}

/**
 * [tx] laid out for commit: the superblock joins its overwrite set with `flushes` set to the transaction's generation, which must be the next one on the
 * disk (a transaction made before another commit is stale); the journal must hold nothing unflushed (replay first); and the log's blocks are found.
 */
suspend fun Reiser4Image.layout(tx: Reiser4Transaction): Reiser4Commit {
    val onDisk = Reiser4Format40Super.parse(block(formatBlock))
    require(tx.generation == onDisk.flushes + 1) { "the transaction is generation ${tx.generation}, the superblock's flushes ${onDisk.flushes} make ${onDisk.flushes + 1} the next" }
    val journal = journal()
    require(journal.empty) { "the journal names transaction ${journal.header.lastCommittedTx}, flushed only to ${journal.footer.lastFlushedTx}: replay before a commit" }
    val control = _s[masterBlock + JOURNAL_HEADER_AFTER_MASTER, masterBlock + JOURNAL_FOOTER_AFTER_MASTER]
    require(tx.blocks.keys.none { it in control }) { "blocks $control are the journal's own and are written by the commit" }
    val superImage = (tx.blocks[formatBlock] ?: block(formatBlock)).toArray().also { it.putU64le(40, tx.generation) }
    val originals = ((tx.blocks.keys - formatBlock).sorted() + formatBlock).toSeries()
    val images = originals α { nr -> if (nr == formatBlock) superImage else tx.blocks[nr]!!.toArray() }
    val recordCount = (originals.size - 1) / wanderRecordCapacity(blockSize) + 1
    val need = originals.size + recordCount + 1
    val map = bitmap()
    val places = mutableListOf<Long>()
    var nr = 0L
    // never the block the header already names: a head there would leave the header as it is, and the new transaction unnamed
    while (places.size < need && nr < format.blockCount) {
        if (map.isFree(nr) && nr !in tx.blocks && nr != journal.header.lastCommittedTx) places.add(nr)
        nr++
    }
    require(places.size == need) { "the transaction needs $need free blocks for its log (${originals.size} after-images, a head and $recordCount wander records), the bitmap has ${places.size}" }
    val committed = Reiser4Format40Super.parse(superImage.toSeries()) // the counters the head and the footer log are the superblock this commit writes
    return Reiser4Commit(
        tx.generation, originals, images, places.subList(0, originals.size).toSeries(), places[originals.size], places.subList(originals.size + 1, need).toSeries(),
        journal.header.lastCommittedTx, committed.freeBlocks, committed.fileCount, committed.oid,
    )
}

/** The after-images at their wandered places, the head and the wander records; sync. The transaction is written and not yet named. */
suspend fun Reiser4Image.writeRecords(c: Reiser4Commit) {
    c.wandered.view.forEachIndexed { k, at -> volume.writeBytes(at * blockSize, c.images[k]) }
    val total = c.records.size + 1
    volume.writeBytes(c.head * blockSize, txHeadBytes(blockSize, c.generation, total, c.prevTx, c.records[0], c.freeBlocks, c.nrFiles, c.nextOid))
    val capacity = wanderRecordCapacity(blockSize)
    c.records.view.forEachIndexed { r, at ->
        val next = if (r + 1 < c.records.size) c.records[r + 1] else c.head
        volume.writeBytes(at * blockSize, wanderRecordBytes(blockSize, total, r + 1, next, c.entries[r * capacity until minOf(c.entries.size, (r + 1) * capacity)]))
    }
    volume.sync()
}

/** The journal header names the head (update_journal_header); sync. This write is the commit: a crash after it is replayed, a crash before it is not. */
suspend fun Reiser4Image.writeHeader(c: Reiser4Commit) {
    val at = masterBlock + JOURNAL_HEADER_AFTER_MASTER
    volume.writeBytes(at * blockSize, block(at).toArray().also { it.putU64le(0, c.head) })
    volume.sync()
}

/** Every block of the overwrite set but the superblock, in place (write_tx_back); sync. */
suspend fun Reiser4Image.writeBack(c: Reiser4Commit) {
    c.originals.view.forEachIndexed { k, nr -> if (nr != formatBlock) volume.writeBytes(nr * blockSize, c.images[k]) }
    volume.sync()
}

/** The superblock, in place, when the overwrite set holds it: its generation is the transaction's from here on; sync. */
suspend fun Reiser4Image.writeSuper(c: Reiser4Commit) {
    val k = c.originals.view.indexOf(formatBlock)
    if (k >= 0) volume.writeBytes(formatBlock * blockSize, c.images[k])
    volume.sync()
}

/** The journal footer names the head as flushed and carries the counters (update_journal_footer); sync. */
suspend fun Reiser4Image.writeFooter(c: Reiser4Commit) {
    val at = masterBlock + JOURNAL_FOOTER_AFTER_MASTER
    volume.writeBytes(at * blockSize, block(at).toArray().also {
        it.putU64le(0, c.head)
        it.putU64le(8, c.freeBlocks)
        it.putU64le(16, c.nrFiles)
        it.putU64le(24, c.nextOid)
    })
    volume.sync()
}

/** [tx] committed: the records, the header, the blocks, the superblock, the footer, each synced before the next. The image's own `format` is as it was opened: reopen. */
suspend fun Reiser4Image.commit(tx: Reiser4Transaction) {
    val c = layout(tx)
    writeRecords(c)
    writeHeader(c)
    writeBack(c)
    writeSuper(c)
    writeFooter(c)
}

/** A transaction replay played: [tx] its head's block, [generation] the head's `id` (null for a transaction the kernel wrote), [applied] whether its blocks were written. */
class Reiser4TxReplay(val tx: Long, val generation: Long?, val applied: Boolean)

/**
 * The transactions the header names and the footer has not flushed, oldest first, each completed (replay_oldest_transaction, replay_transaction), one at a
 * time as the C does: a transaction's entries and after-images are read and checked, its blocks are written back, the footer names it flushed, and only then
 * is the next taken. So a log that cannot be taken is refused at the first transaction that cannot be, with the block and byte offset it ends at, and the
 * transactions before it stay replayed and flushed (the C's mount fails the same way, after the footer has moved), nothing of it or of the ones after it written.
 * What cannot be taken: the walk's own stop (a wrong magic, a block outside the filesystem, a ring that is not the head's `total`), an entry outside the
 * filesystem, a record that is not the last holding fewer entries than fill one (the C fills them in order), and, for a head with an `id`, a last entry
 * that is not the superblock with `flushes` the `id`. A head that cannot be read ends the chain the walk follows back from the header, and the oldest pending
 * transaction is never reached, so nothing is played (replay_oldest_transaction's search fails the same way). A transaction whose generation is newer than
 * the superblock's is written back; one that is not newer is already in place (the superblock is written last) and only has its footer written; one with
 * no `id`, as the kernel writes them, is written back as the C does. Nothing pending: an empty result. The records stay where they are: the footer is
 * the C's only mark, and a log whose footer names the header's transaction is replayed.
 */
suspend fun Reiser4Image.replay(): Series<Reiser4TxReplay> {
    val journal = journal()
    if (journal.empty) return emptySeriesOf()
    val stop = journal.log.stop
    val records = journal.log.records
    val heads = records.filter { it.kind == Reiser4RecordKind.TxHead }
    val whole = if (stop == null) heads.size else heads.size - 1 // the walk keeps, last, the head of the transaction whose ring it could not take
    val capacity = wanderRecordCapacity(blockSize)
    val played = mutableListOf<Reiser4TxReplay>()
    var flushed = journal.footer.lastFlushedTx
    fun at(nr: Long, why: String) = "the log ends at block $nr (byte offset ${nr * blockSize}): $why"
    for (head in heads.take(whole).view) {
        val txHead = Reiser4TxHead(head.record)
        if (txHead.prevTx != flushed) break // a chain the walk could not follow to the footer: this head is not the oldest pending one
        val own = records.filter { it.tx == head.tx && it.kind == Reiser4RecordKind.WanderRecord }
        val originals = mutableListOf<Long>()
        val wandered = mutableListOf<Long>()
        val images = mutableListOf<ByteArray>()
        for ((r, record) in own.view.withIndex()) {
            require(r == own.size - 1 || record.entries.size == capacity) { at(record.block, "a wander record that is not the last holds ${record.entries.size} entries, $capacity fill one") }
            for (e in record.entries.view) {
                require(e.original in 1 until format.blockCount && e.wandered in 1 until format.blockCount) {
                    at(record.block, "an entry names block ${e.original} wandered to ${e.wandered}, outside the filesystem's ${format.blockCount} blocks")
                }
                originals.add(e.original)
                wandered.add(e.wandered)
                images.add(block(e.wandered).toArray())
            }
        }
        val generation = if (txHead.id == 0L) null else txHead.id
        if (generation != null) {
            val tail = if (own.size > 0) own[own.size - 1].block else head.tx
            require(originals.lastOrNull() == formatBlock) { at(tail, "the transaction is generation $generation, its last entry must be the superblock $formatBlock, not ${originals.lastOrNull()}") }
            val flushes = try {
                Reiser4Format40Super.parse(images.last().toSeries()).flushes
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException(at(tail, "the superblock's after-image at block ${wandered.last()}: ${e.message}"))
            }
            require(flushes == generation) { at(tail, "the transaction is generation $generation, the superblock's after-image at block ${wandered.last()} has flushes $flushes") }
        }
        val applied = generation == null || generation > Reiser4Format40Super.parse(block(formatBlock)).flushes
        val c = Reiser4Commit(
            txHead.id, originals.toSeries(), images.toSeries(), wandered.toSeries(), head.tx, own α { it.block },
            txHead.prevTx, txHead.freeBlocks, txHead.nrFiles, txHead.nextOid,
        )
        if (applied) {
            writeBack(c)
            writeSuper(c)
        }
        writeFooter(c)
        flushed = head.tx
        played.add(Reiser4TxReplay(head.tx, generation, applied))
    }
    require(stop == null) { stop!!.message }
    return played.toSeries()
}
