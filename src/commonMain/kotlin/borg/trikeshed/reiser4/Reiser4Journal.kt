package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * The journal's control blocks, read only (wander.h, wander.c; reiser4progs plugin/journal/journal40). The format40 superblock holds
 * no journal parameters, and there is no log area: the C has no "log block" or "log size". The two control blocks sit at fixed
 * places, the header at master + 3 and the footer at master + 4 (FORMAT40_JOURNAL_HEADER_BLOCKNR / _FOOTER_BLOCKNR; JOURNAL40_BLOCKNR),
 * and the transactions themselves are wandered blocks elsewhere, found from them:
 *
 *   journal_header  d64 last_committed_tx   the block of the last committed transaction's head. No magic: "journal header has no magic
 *                                           field yet" (check_journal_header).
 *   journal_footer  d64 last_flushed_tx, free_blocks, nr_files, next_oid   the last flushed transaction's block, and the counters
 *                                           logged apart from the superblock. No magic either (check_journal_footer).
 *   tx_header       the magic and the id the brief asks for live here: char magic[8] "TxMagic4", d64 id, d32 total, d32 padding (zero),
 *                   d64 prev_tx, next_block, free_blocks, nr_files, next_oid; 64 bytes, at the block last_committed_tx names.
 *
 * mkfs fills the header and the footer with zeros (journal40_create). The journal is empty when last_committed_tx is last_flushed_tx
 * (reiser4_journal_replay / replay_oldest_transaction: "all transactions are replayed"). Nothing here replays.
 *
 * The records are what the two control blocks bound (journal40_traverse; the kernel's replay_oldest_transaction and replay_transaction
 * do the same reads): the header names the last committed transaction's head, each head's prev_tx names the one before it, and the
 * chain ends at the footer's last_flushed_tx. A transaction is its head and its wander records, a ring: the head's next_block names the
 * first record, each record's next_block the next, and the last one's the head again; the head's total counts all of them, itself
 * included. The log has no commit record and no record that holds an after-image: a wander record is a descriptor, wander_entry
 * pairs (original, wandered) up to the first zero `wandered`, and the after-image is the whole block at `wandered`. Committing is
 * the header's update. Neither format has a checksum or a length: a record is one block. And neither format's d64 id is ever written
 * (wander.c sets total, prev_tx, next_block, ... but no id, after a memset to zero), so the disk names a transaction by the block of
 * its head, not by the id.
 */

/** The journal's control blocks follow the master's by these. */
const val JOURNAL_HEADER_AFTER_MASTER = 3
const val JOURNAL_FOOTER_AFTER_MASTER = 4

/** wander.h TX_HEADER_MAGIC, eight bytes, no NUL. */
val TX_HEADER_MAGIC: ByteArray = "TxMagic4".encodeToByteArray()

class Reiser4JournalHeader(val record: Series<Byte>) {
    val lastCommittedTx: Long get() = record.u64le(0)

    companion object {
        const val BYTES = 8

        /** The header at the start of [block]. */
        fun parse(block: Series<Byte>): Reiser4JournalHeader {
            require(block.size >= BYTES) { "a journal header is a d64 last_committed_tx at 0, $BYTES bytes, not ${block.size}" }
            return Reiser4JournalHeader(block.field(0, BYTES))
        }
    }
}

class Reiser4JournalFooter(val record: Series<Byte>) {
    val lastFlushedTx: Long get() = record.u64le(0)
    val freeBlocks: Long get() = record.u64le(8)
    val nrFiles: Long get() = record.u64le(16)
    val nextOid: Long get() = record.u64le(24)

    companion object {
        const val BYTES = 32

        /** The footer at the start of [block]. */
        fun parse(block: Series<Byte>): Reiser4JournalFooter {
            require(block.size >= BYTES) { "a journal footer is four d64 (last_flushed_tx, free_blocks, nr_files, next_oid) at 0, $BYTES bytes, not ${block.size}" }
            return Reiser4JournalFooter(block.field(0, BYTES))
        }
    }
}

/** One transaction's head: [id] is the transaction's number. */
class Reiser4TxHead(val record: Series<Byte>) {
    val magic: Series<Byte> get() = record.field(0, TX_HEADER_MAGIC.size)
    val id: Long get() = record.u64le(8)
    val total: Long get() = record.u32le(16)
    val prevTx: Long get() = record.u64le(24)
    val nextBlock: Long get() = record.u64le(32)
    val freeBlocks: Long get() = record.u64le(40)
    val nrFiles: Long get() = record.u64le(48)
    val nextOid: Long get() = record.u64le(56)

    companion object {
        const val BYTES = 64

        /** The transaction head at the start of [block]: its magic must be "TxMagic4" (check_tx_head). */
        fun parse(block: Series<Byte>): Reiser4TxHead {
            require(block.size >= BYTES) { "a transaction head is a magic at 0, id at 8, total at 16, prev_tx at 24 ... next_oid at 56, $BYTES bytes, not ${block.size}" }
            require(block.hasMagic(0, TX_HEADER_MAGIC)) { "not a transaction head: wrong magic" }
            return Reiser4TxHead(block.field(0, BYTES))
        }
    }
}

/** wander.h WANDER_RECORD_MAGIC, eight bytes, no NUL. */
val WANDER_RECORD_MAGIC: ByteArray = "LogMagc4".encodeToByteArray()

/** wander_entry: a block's place in the filesystem, and the place its after-image was written to first. */
class Reiser4WanderEntry(val record: Series<Byte>) {
    val original: Long get() = record.u64le(0)
    val wandered: Long get() = record.u64le(8)
}

/**
 * wander_record_header: char magic[8] "LogMagc4", d64 id, d32 total, d32 serial, d64 next_block; 32 bytes, then wander_entry pairs.
 * [record] is the header and the used entries only: the run to the first zero `wandered` (replay_transaction stops there), or to the
 * block's capacity, (block size - 32) / 16 (wander_record_capacity).
 */
class Reiser4WanderRecord(val record: Series<Byte>) {
    val magic: Series<Byte> get() = record.field(0, WANDER_RECORD_MAGIC.size)
    val id: Long get() = record.u64le(8)
    val total: Long get() = record.u32le(16)
    val serial: Long get() = record.u32le(20)
    val nextBlock: Long get() = record.u64le(24)
    val entries: Series<Reiser4WanderEntry> get() = ((record.size - HEADER_BYTES) / ENTRY_BYTES) j { k: Int ->
        Reiser4WanderEntry(record.field(HEADER_BYTES + k * ENTRY_BYTES, ENTRY_BYTES))
    }

    companion object {
        const val HEADER_BYTES = 32
        const val ENTRY_BYTES = 16

        /** The wander record at the start of [block]: its magic must be "LogMagc4" (check_wander_record), and the block holds more than the header (format_wander_record). */
        fun parse(block: Series<Byte>): Reiser4WanderRecord {
            require(block.size > HEADER_BYTES) { "a wander record is a magic at 0, id at 8, total at 16, serial at 20, next_block at 24, then 16-byte entries: a block of more than $HEADER_BYTES bytes, not ${block.size}" }
            require(block.hasMagic(0, WANDER_RECORD_MAGIC)) { "not a wander record: wrong magic" }
            val capacity = (block.size - HEADER_BYTES) / ENTRY_BYTES
            var used = 0
            while (used < capacity && block.u64le(HEADER_BYTES + used * ENTRY_BYTES + 8) != 0L) used++
            return Reiser4WanderRecord(block.field(0, HEADER_BYTES + used * ENTRY_BYTES))
        }
    }
}

/** What a log block is (journal40_block_t JB_TXH, JB_LGR): the head of a transaction, or one of its wander records. */
enum class Reiser4RecordKind { TxHead, WanderRecord }

/**
 * A record of the log, a slice of the block it was read from: [block] is where, [tx] the block of its transaction's head (the head's
 * own block for a head), [record] the head's 64 bytes or a wander record's header and used entries.
 */
class Reiser4LogRecord(val block: Long, val tx: Long, val kind: Reiser4RecordKind, val record: Series<Byte>) {
    /** The d64 both formats keep at 8; the kernel never writes it, so a log the kernel wrote reads zero here. */
    val id: Long get() = record.u64le(8)

    /** The blocks the record names: a wander record's entries; a head names none. */
    val entries: Series<Reiser4WanderEntry> get() = if (kind == Reiser4RecordKind.WanderRecord) Reiser4WanderRecord(record).entries else emptySeriesOf()
}

/** Why a walk of the log ended short: the record at [block] could not be taken. [message] carries the block, its byte offset and the reason. */
class Reiser4LogStop(val block: Long, val message: String)

/**
 * The log as far as it could be walked: [records] in replay order, the oldest transaction first and each head followed by its wander
 * records; [stop] is null when the walk reached the footer's last flushed transaction.
 */
class Reiser4Log(val records: Series<Reiser4LogRecord>, val stop: Reiser4LogStop?)

/** One transaction as the log names it: [tx] the block of its head, [id] the head's d64, the kinds of its records in order, and how many blocks they name. */
class Reiser4TxSummary(val tx: Long, val id: Long, val kinds: Series<Reiser4RecordKind>, val blocks: Int) {
    companion object {
        /** The transaction whose head is [head], from the [records] of the log: its records are the ones with its block for `tx`. */
        fun of(records: Series<Reiser4LogRecord>, head: Reiser4LogRecord): Reiser4TxSummary {
            val own = records.filter { it.tx == head.tx }
            return Reiser4TxSummary(head.tx, head.id, own α { it.kind }, own.view.sumOf { it.entries.size })
        }
    }
}

class Reiser4Journal(val header: Reiser4JournalHeader, val footer: Reiser4JournalFooter, val log: Reiser4Log) {
    /** The last committed transaction is the last flushed one: there is nothing to replay. */
    val empty: Boolean get() = header.lastCommittedTx == footer.lastFlushedTx

    /** The transactions the walk reached, oldest first, each with the kinds of its records and the number of blocks they name: a summary, not a replay. */
    fun summary(): Series<Reiser4TxSummary> {
        val records = log.records // a local, and no lambda inside the α lambda: that is a class of its own, and cannot reach this one's field or its synthetic methods
        return records.filter { it.kind == Reiser4RecordKind.TxHead } α { Reiser4TxSummary.of(records, it) }
    }
}

/**
 * The log walked as journal40_traverse does it: the heads first, from the header's last committed back through prev_tx to the footer's
 * last flushed; then, oldest first, each transaction's ring of wander records, `total - 1` of them (replay_transaction). A block outside
 * the filesystem, a wrong magic, or a ring with more or fewer records than the head's total ends the walk, and [Reiser4Log.stop] says
 * where; the records before it are kept. No log holds more records than the filesystem has blocks, so more than that is a loop: the C
 * does not check for one (journal40_traverse: "FIXME ... not one of the TxH's we have met already") and would not end.
 */
suspend fun Reiser4Image.log(header: Reiser4JournalHeader, footer: Reiser4JournalFooter): Reiser4Log {
    val records = mutableListOf<Reiser4LogRecord>()
    val heads = mutableListOf<Join<Long, Reiser4TxHead>>()
    var stop: Reiser4LogStop? = null
    var budget = format.blockCount

    fun stopAt(nr: Long, why: String?) {
        stop = Reiser4LogStop(nr, "the log ends at block $nr (byte offset ${nr * blockSize}): $why")
    }

    suspend fun <T> take(nr: Long, parse: (Series<Byte>) -> T): T? =
        try {
            require(budget-- > 0) { "more records than the filesystem has blocks, the chain loops" }
            parse(block(nr))
        } catch (e: IllegalArgumentException) {
            stopAt(nr, e.message)
            null
        }

    var at = header.lastCommittedTx
    while (at != footer.lastFlushedTx) {
        val head = take(at) { Reiser4TxHead.parse(it) } ?: break
        heads.add(at j head)
        at = head.prevTx
    }
    val chained = stop == null

    for (k in heads.indices.reversed()) {
        val (nr, head) = heads[k]
        records.add(Reiser4LogRecord(nr, nr, Reiser4RecordKind.TxHead, head.record))
        if (!chained) continue
        var next = head.nextBlock
        var left = head.total - 1
        while (next != nr) {
            if (left == 0L) {
                stopAt(next, "the head at block $nr counts ${head.total} records, the ring has more")
                break
            }
            val wander = take(next) { Reiser4WanderRecord.parse(it) } ?: break
            records.add(Reiser4LogRecord(next, nr, Reiser4RecordKind.WanderRecord, wander.record))
            next = wander.nextBlock
            left--
        }
        if (stop == null && left != 0L) stopAt(nr, "the head counts ${head.total} records, the ring has fewer")
        if (stop != null) break
    }
    return Reiser4Log(records.toSeries(), stop)
}

/** The journal's header and footer, read, and the log they bound, walked. */
suspend fun Reiser4Image.journal(): Reiser4Journal {
    val header = Reiser4JournalHeader.parse(block(masterBlock + JOURNAL_HEADER_AFTER_MASTER))
    val footer = Reiser4JournalFooter.parse(block(masterBlock + JOURNAL_FOOTER_AFTER_MASTER))
    return Reiser4Journal(header, footer, log(header, footer))
}

/** The transaction head at block [nr], e.g. the one the header's [Reiser4JournalHeader.lastCommittedTx] names. */
suspend fun Reiser4Image.txHead(nr: Long): Reiser4TxHead = Reiser4TxHead.parse(block(nr))
