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
        // nothing to walk: last_committed_tx is last_flushed_tx (replay_oldest_transaction: "all transactions are replayed")
        println("log: ${journal.log.records.size} records, stop ${journal.log.stop}; summary: ${journal.summary().size} transactions")
        assertEquals(0, journal.log.records.size)
        assertEquals(null, journal.log.stop)
        assertEquals(0, journal.summary().size)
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

    // ---- the log: the records the header and the footer bound (wander.h, wander.c, journal40.c) ----

    /** A transaction head: magic, d64 id (the kernel never writes it: zero), d32 total (the head counted), prev_tx, next_block. */
    fun head(prev: Long, next: Long, total: Int, id: Long = 0, magic: String = "TxMagic4") = ByteArray(64).also {
        it.putAscii(0, magic)
        it.putLe(8, id, 8)
        it.putLe(16, total.toLong(), 4)
        it.putLe(24, prev, 8)
        it.putLe(32, next, 8)
    }

    /** A wander record in a block of 4096: magic, id, d32 total, d32 serial, next_block, then wander_entry pairs (original, wandered, original, wandered ...). */
    fun wander(next: Long, total: Int, serial: Int, vararg pairs: Long, magic: String = "LogMagc4") = ByteArray(4096).also {
        it.putAscii(0, magic)
        it.putLe(16, total.toLong(), 4)
        it.putLe(20, serial.toLong(), 4)
        it.putLe(24, next, 8)
        for ((k, w) in pairs.withIndex()) it.putLe(32 + 8 * k, w, 8)
    }

    /** A 64-block image: the journal header at 19 naming [committed], the footer at 20 naming [flushed], and [blocks] written where they say. */
    fun logImage(committed: Long, flushed: Long, vararg blocks: Join<Long, ByteArray>): Reiser4Image = runBlocking {
        val volume = InMemoryVolume(4096, 64)
        for ((lba, bytes) in _l[16L j masterRecord(), 17L j format40Record(nodePluginId = 0, rootBlock = 20, height = 1, blockCount = 64), 19L j le(committed), 20L j le(flushed)] + blocks)
            volume.write(lba, ByteBuffer.wrap(bytes))
        Reiser4Image.open(volume)
    }

    fun Reiser4Journal.walked() = log.records.view.joinToString { "${it.kind}@${it.block}/tx${it.tx}" }

    @Test
    fun aCommitOfTwoBlocksWithItsAfterImagesSummarizesAsOneTransaction() = runBlocking {
        val after50 = ByteArray(4096).also { it.putAscii(0, "after-image of 40") }
        val after51 = ByteArray(4096).also { it.putAscii(0, "after-image of 41") }
        val image = logImage(30, 7, 30L j head(prev = 7, next = 31, total = 2), 31L j wander(30, 2, 1, 40, 50, 41, 51), 50L j after50, 51L j after51)
        val journal = image.journal()
        println("log walked: ${journal.walked()}; stop ${journal.log.stop}")
        assertEquals(null, journal.log.stop)
        assertEquals(2, journal.log.records.size)
        val head = journal.log.records[0]
        val record = journal.log.records[1]
        assertEquals(Reiser4RecordKind.TxHead, head.kind)
        assertEquals(30L, head.block)
        assertEquals(30L, head.tx)
        assertEquals(64, head.record.size)
        assertEquals(Reiser4RecordKind.WanderRecord, record.kind)
        assertEquals(31L, record.block)
        assertEquals(30L, record.tx)
        assertEquals(64, record.record.size) // the header, 32, and the two entries, 32
        assertEquals(0, head.entries.size)
        assertEquals(_l[40L, 41L], (record.entries α { it.original }).toList())
        assertEquals(_l[50L, 51L], (record.entries α { it.wandered }).toList())
        assertEquals("after-image of 40", image.block(record.entries[0].wandered).field(0, 17).text())
        assertEquals("after-image of 41", image.block(record.entries[1].wandered).field(0, 17).text())
        val summary = journal.summary()
        println("summary: ${summary.view.joinToString { "tx ${it.tx} id ${it.id} kinds ${it.kinds.view.toList()} blocks ${it.blocks}" }}")
        assertEquals(1, summary.size)
        assertEquals(30L, summary[0].tx)
        assertEquals(0L, summary[0].id)
        assertEquals(_l[Reiser4RecordKind.TxHead, Reiser4RecordKind.WanderRecord], summary[0].kinds.view.toList())
        assertEquals(2, summary[0].blocks)
    }

    @Test
    fun twoTransactionsWalkOldestFirstFromTheLastCommittedBackToTheLastFlushed() = runBlocking {
        val image = logImage(35, 7,
            30L j head(prev = 7, next = 31, total = 2, id = 6), 31L j wander(30, 2, 1, 40, 50),
            35L j head(prev = 30, next = 36, total = 3, id = 8), 36L j wander(37, 3, 1, 41, 51), 37L j wander(35, 3, 2, 42, 52, 43, 53))
        val journal = image.journal()
        println("log walked: ${journal.walked()}")
        assertEquals(null, journal.log.stop)
        assertEquals("TxHead@30/tx30, WanderRecord@31/tx30, TxHead@35/tx35, WanderRecord@36/tx35, WanderRecord@37/tx35", journal.walked())
        val summary = journal.summary()
        println("summary: ${summary.view.joinToString { "tx ${it.tx} id ${it.id} kinds ${it.kinds.view.toList()} blocks ${it.blocks}" }}")
        assertEquals(_l[30L, 35L], (summary α { it.tx }).toList())
        assertEquals(_l[6L, 8L], (summary α { it.id }).toList())
        assertEquals(_l[1, 3], (summary α { it.blocks }).toList())
        assertEquals(_l[2, 3], (summary α { it.kinds.size }).toList())
        assertEquals(_l[1L, 2L], (journal.log.records.filter { it.tx == 35L && it.kind == Reiser4RecordKind.WanderRecord } α { Reiser4WanderRecord(it.record).serial }).toList())
    }

    @Test
    fun aBadMagicEndsTheWalkAtItsBlockAndOffset() = runBlocking {
        // a wander record that is not one: the head was read, the walk ends at 31 = byte 126976
        val record = logImage(30, 7, 30L j head(prev = 7, next = 31, total = 2), 31L j wander(30, 2, 1, 40, 50, magic = "LogMagc5")).journal()
        println("bad wander magic: ${record.log.stop!!.message}; kept ${record.walked()}")
        assertEquals(31L, record.log.stop!!.block)
        for (part in _l["block 31", "byte offset 126976", "wrong magic"]) assertTrue(record.log.stop!!.message.contains(part), "message '${record.log.stop!!.message}' lacks '$part'")
        assertEquals("TxHead@30/tx30", record.walked())

        // a head that is not one: nothing was read of that transaction, 30 = byte 122880
        val bad = logImage(30, 7, 30L j head(prev = 7, next = 31, total = 2, magic = "TxMagic5")).journal()
        println("bad head magic: ${bad.log.stop!!.message}")
        assertEquals(30L, bad.log.stop!!.block)
        for (part in _l["block 30", "byte offset 122880", "wrong magic"]) assertTrue(bad.log.stop!!.message.contains(part), "message '${bad.log.stop!!.message}' lacks '$part'")
        assertEquals(0, bad.log.records.size)

        // the chain is read heads first, as the C does: the older head is bad, so the newer one is kept and no ring is walked
        val older = logImage(35, 7, 30L j head(prev = 7, next = 31, total = 2, magic = "TxMagic5"), 35L j head(prev = 30, next = 36, total = 2), 36L j wander(35, 2, 1, 41, 51)).journal()
        println("bad older head: ${older.log.stop!!.message}; kept ${older.walked()}")
        assertEquals(30L, older.log.stop!!.block)
        assertEquals("TxHead@35/tx35", older.walked())

        // the older transaction's ring is the bad one: the walk ends there, and the newer transaction, intact, is not reached
        val ring = logImage(35, 7, 30L j head(prev = 7, next = 31, total = 2), 31L j wander(30, 2, 1, 40, 50, magic = "LogMagc5"),
            35L j head(prev = 30, next = 36, total = 2), 36L j wander(35, 2, 1, 41, 51)).journal()
        println("bad older ring: ${ring.log.stop!!.message}; kept ${ring.walked()}")
        assertEquals(31L, ring.log.stop!!.block)
        assertEquals("TxHead@30/tx30", ring.walked())
        assertEquals(1, ring.summary().size)
    }

    @Test
    fun aRecordPastTheEndOfTheFilesystemEndsTheWalkWithItsOffset() = runBlocking {
        // the ring names block 100 of a 64-block filesystem: the record "runs past the log"
        val ring = logImage(30, 7, 30L j head(prev = 7, next = 100, total = 2)).journal()
        println("ring past the end: ${ring.log.stop!!.message}")
        assertEquals(100L, ring.log.stop!!.block)
        for (part in _l["block 100", "byte offset 409600", "outside the filesystem's 64 blocks"]) assertTrue(ring.log.stop!!.message.contains(part), "message '${ring.log.stop!!.message}' lacks '$part'")
        assertEquals("TxHead@30/tx30", ring.walked())

        // the chain names block 1000
        val chain = logImage(30, 7, 30L j head(prev = 1000, next = 31, total = 2)).journal()
        println("chain past the end: ${chain.log.stop!!.message}")
        assertEquals(1000L, chain.log.stop!!.block)
        assertTrue(chain.log.stop!!.message.contains("byte offset 4096000"))
    }

    @Test
    fun moreOrFewerWanderRecordsThanTheHeadsTotalEndTheWalk() = runBlocking {
        // total 2 counts the head and one record, the ring has two (replay_transaction: nr_wander_records == 0 with the ring still going)
        val more = logImage(30, 7, 30L j head(prev = 7, next = 31, total = 2), 31L j wander(32, 2, 1, 40, 50), 32L j wander(30, 2, 2, 41, 51)).journal()
        println("more than the total: ${more.log.stop!!.message}; kept ${more.walked()}")
        assertEquals(32L, more.log.stop!!.block)
        assertTrue(more.log.stop!!.message.contains("counts 2 records, the ring has more"))
        assertTrue(more.log.stop!!.message.contains("byte offset 131072"))
        assertEquals("TxHead@30/tx30, WanderRecord@31/tx30", more.walked())

        // total 3 counts two records, the ring returns to the head after one
        val fewer = logImage(30, 7, 30L j head(prev = 7, next = 31, total = 3), 31L j wander(30, 3, 1, 40, 50)).journal()
        println("fewer than the total: ${fewer.log.stop!!.message}; kept ${fewer.walked()}")
        assertEquals(30L, fewer.log.stop!!.block)
        assertTrue(fewer.log.stop!!.message.contains("counts 3 records, the ring has fewer"))
        assertEquals("TxHead@30/tx30, WanderRecord@31/tx30", fewer.walked())
    }

    @Test
    fun aChainOrARingThatLoopsEndsAtTheFilesystemsBlocks() = runBlocking {
        // the C has no check for it ("FIXME ... not one of the TxH's we have met already"); no log has more records than blocks
        val ring = logImage(30, 7, 30L j head(prev = 7, next = 31, total = 1000000), 31L j wander(31, 1000000, 1, 40, 50)).journal()
        println("a ring that loops: ${ring.log.stop!!.message}; ${ring.log.records.size} records")
        assertTrue(ring.log.stop!!.message.contains("the chain loops"))
        assertTrue(ring.log.records.size <= 64)
        val chain = logImage(30, 7, 30L j head(prev = 30, next = 31, total = 2)).journal()
        println("a chain that loops: ${chain.log.stop!!.message}; ${chain.log.records.size} records")
        assertTrue(chain.log.stop!!.message.contains("the chain loops"))
        assertEquals(30L, chain.log.stop!!.block)
    }

    @Test
    fun aWanderRecordsEntriesRunToTheFirstZeroWanderedOrTheCapacity() {
        val three = Reiser4WanderRecord.parse(wander(30, 2, 1, 40, 50, 41, 51, 42, 52).toSeries())
        assertEquals(3, three.entries.size)
        assertEquals(80, three.record.size) // the header, 32, and three entries, 48
        assertEquals("LogMagc4", three.magic.text())
        assertEquals(1L, three.serial)
        assertEquals(2L, three.total)
        assertEquals(30L, three.nextBlock)
        assertEquals(0, Reiser4WanderRecord.parse(wander(30, 2, 1).toSeries()).entries.size)
        // the end is a zero `wandered`, as replay_transaction tests it: a zero `original` is an entry
        val zeroOriginal = Reiser4WanderRecord.parse(wander(30, 2, 1, 0, 5, 6, 0, 7, 8).toSeries())
        assertEquals(1, zeroOriginal.entries.size)
        assertEquals(0L, zeroOriginal.entries[0].original)
        assertEquals(5L, zeroOriginal.entries[0].wandered)
        // a full block: wander_record_capacity = (4096 - 32) / 16 = 254 entries, none zero
        val full = Reiser4WanderRecord.parse(wander(30, 2, 1, *LongArray(254 * 2) { it + 1L }).toSeries())
        println("a full wander record: ${full.entries.size} entries, ${full.record.size} bytes")
        assertEquals(254, full.entries.size)
        assertEquals(4096, full.record.size)
        assertEquals(1L, full.entries[0].original)
        assertEquals(508L, full.entries[253].wandered)
    }

    @Test
    fun aWanderRecordWithAnotherMagicOrNoRoomForEntriesIsRefused() {
        refused("not a wander record: wrong magic") { Reiser4WanderRecord.parse(wander(30, 2, 1, 40, 50, magic = "TxMagic4").toSeries()) }
        refused("wander record", "next_block at 24", "more than 32 bytes, not 32") { Reiser4WanderRecord.parse(wander(30, 2, 1).copyOf(32).toSeries()) }
        refused("more than 32 bytes, not 31") { Reiser4WanderRecord.parse(wander(30, 2, 1).copyOf(31).toSeries()) }
        refused("more than 32 bytes, not 0") { Reiser4WanderRecord.parse(ByteArray(0).toSeries()) }
        assertEquals(0, Reiser4WanderRecord.parse(wander(30, 2, 1).copyOf(33).toSeries()).entries.size) // one byte past the header holds no whole entry
    }
}
