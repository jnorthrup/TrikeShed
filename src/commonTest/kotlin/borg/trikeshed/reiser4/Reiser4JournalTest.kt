package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The journal's control blocks (wander.h, journal40.h). The C has no log block, log size, magic or generation in the superblock or the
 * header: the header is a d64 last_committed_tx at master + 3, the footer four d64 at master + 4, and the magic "TxMagic4" and the id
 * are the transaction head's. mkfs zero-fills the header and the footer (journal40_create), and the real image's blocks 19 and 20 are
 * all zero. A journal with a transaction is built by hand from the C's layouts: header and footer at 19 and 20, a transaction head at 30.
 */
class Reiser4JournalTest {
    fun le(vararg words: Long) = ByteArray(8 * words.size).also { for ((i, w) in words.withIndex()) it.putLe(8 * i, w, 8) }

    /** A transaction head as wander.h lays it out: magic, id, total + padding, prev_tx, next_block, free_blocks, nr_files, next_oid. */
    fun txHead(magic: String = "TxMagic4") = ByteArray(64).also {
        it.putAscii(0, magic)
        it.putLe(8, 5, 8)
        it.putLe(16, 3, 4)
        it.putLe(24, 7, 8)
        it.putLe(32, 31, 8)
        it.putLe(40, 1234, 8)
        it.putLe(48, 9, 8)
        it.putLe(56, 77, 8)
    }

    fun volumeWith(header: ByteArray, footer: ByteArray, head: ByteArray = txHead()): InMemoryVolume = InMemoryVolume(4096, 64).also { v ->
        runBlocking {
            for ((lba, bytes) in _l[16L j masterRecord(), 17L j format40Record(nodePluginId = 0, rootBlock = 20, height = 1, blockCount = 64), 19L j header, 20L j footer, 30L j head])
                v.write(lba, ByteBuffer.wrap(bytes))
        }
    }

    fun refused(vararg parts: String, block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { block() }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
    }

    @Test
    fun theRealImagesJournalIsEmptyBecauseMkfsZeroedBothBlocks() = runBlocking {
        val image = Reiser4Image.open(realVolume())
        val journal = image.journal()
        println("journal: header at block ${image.masterBlock + JOURNAL_HEADER_AFTER_MASTER} last_committed_tx ${journal.header.lastCommittedTx}; footer at ${image.masterBlock + JOURNAL_FOOTER_AFTER_MASTER} " +
            "last_flushed_tx ${journal.footer.lastFlushedTx} free_blocks ${journal.footer.freeBlocks} nr_files ${journal.footer.nrFiles} next_oid ${journal.footer.nextOid}; empty ${journal.empty}")
        assertEquals(19L, image.masterBlock + JOURNAL_HEADER_AFTER_MASTER)
        assertEquals(20L, image.masterBlock + JOURNAL_FOOTER_AFTER_MASTER)
        assertEquals(0L, journal.header.lastCommittedTx)
        assertEquals(0L, journal.footer.lastFlushedTx)
        assertEquals(0L, journal.footer.freeBlocks + journal.footer.nrFiles + journal.footer.nextOid)
        assertTrue(journal.empty)
    }

    @Test
    fun aJournalWithATransactionNamesItsHeadAndIsNotEmpty() = runBlocking {
        val image = Reiser4Image.open(volumeWith(le(30), le(7, 1234, 9, 77)))
        val journal = image.journal()
        assertEquals(30L, journal.header.lastCommittedTx)
        assertEquals(7L, journal.footer.lastFlushedTx)
        assertEquals(1234L, journal.footer.freeBlocks)
        assertEquals(9L, journal.footer.nrFiles)
        assertEquals(77L, journal.footer.nextOid)
        assertTrue(!journal.empty)
        val head = image.txHead(journal.header.lastCommittedTx)
        println("transaction head at block ${journal.header.lastCommittedTx}: magic '${head.magic.text()}' id ${head.id} total ${head.total} prev_tx ${head.prevTx} next_block ${head.nextBlock} free_blocks ${head.freeBlocks} nr_files ${head.nrFiles} next_oid ${head.nextOid}")
        assertEquals("TxMagic4", head.magic.text())
        assertEquals(5L, head.id)
        assertEquals(3L, head.total)
        assertEquals(7L, head.prevTx)
        assertEquals(31L, head.nextBlock)
        assertEquals(1234L, head.freeBlocks)
        assertEquals(9L, head.nrFiles)
        assertEquals(77L, head.nextOid)
    }

    @Test
    fun theJournalIsEmptyWhenTheLastCommittedIsTheLastFlushedNotWhenZero() = runBlocking {
        assertTrue(Reiser4Image.open(volumeWith(le(7), le(7))).journal().empty)
        assertTrue(!Reiser4Image.open(volumeWith(le(0), le(7))).journal().empty)
    }

    @Test
    fun aTransactionHeadWithAnotherMagicIsRefused() {
        refused("not a transaction head: wrong magic") { Reiser4TxHead.parse(txHead("LogMagc4").toSeries()) }
        refused("not a transaction head: wrong magic") { runBlocking { Reiser4Image.open(volumeWith(le(30), le(7), txHead("TxMagic5"))).txHead(30) } }
    }

    @Test
    fun aTruncatedJournalBlockIsRefusedNotShortRead() {
        refused("journal header", "last_committed_tx at 0", "8 bytes, not 7") { Reiser4JournalHeader.parse(le(30).copyOf(7).toSeries()) }
        refused("journal footer", "next_oid", "32 bytes, not 31") { Reiser4JournalFooter.parse(le(7, 1, 2, 3).copyOf(31).toSeries()) }
        refused("transaction head", "next_oid at 56", "64 bytes, not 63") { Reiser4TxHead.parse(txHead().copyOf(63).toSeries()) }
        refused("transaction head", "64 bytes, not 0") { Reiser4TxHead.parse(ByteArray(0).toSeries()) }
        Reiser4JournalHeader.parse(le(30).toSeries()) // the exact size is read
    }
}
