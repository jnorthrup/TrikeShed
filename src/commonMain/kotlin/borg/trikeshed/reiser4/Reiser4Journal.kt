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

class Reiser4Journal(val header: Reiser4JournalHeader, val footer: Reiser4JournalFooter) {
    /** The last committed transaction is the last flushed one: there is nothing to replay. */
    val empty: Boolean get() = header.lastCommittedTx == footer.lastFlushedTx
}

/** The journal's header and footer, read. */
suspend fun Reiser4Image.journal(): Reiser4Journal =
    Reiser4Journal(Reiser4JournalHeader.parse(block(masterBlock + JOURNAL_HEADER_AFTER_MASTER)), Reiser4JournalFooter.parse(block(masterBlock + JOURNAL_FOOTER_AFTER_MASTER)))

/** The transaction head at block [nr], e.g. the one the header's [Reiser4JournalHeader.lastCommittedTx] names. */
suspend fun Reiser4Image.txHead(nr: Long): Reiser4TxHead = Reiser4TxHead.parse(block(nr))
