package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import borg.trikeshed.userspace.nio.Volume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The commit and its replay on the real image's blocks (Reiser4Fixture.realVolume: blocks 0..24 used, 25.. free, journal empty). The edit is one
 * item inserted into the leaf, block 24; the transaction is that leaf and the superblock (block 17) with flushes 1. The log lands on the lowest free
 * blocks, 25 and 26 for the two after-images, 27 for the head, 28 for the wander record; the expected bytes of each are written out by hand from
 * wander.h's layouts, not produced by the writer. A "crash" is a copy of the volume taken after a step: the image that step would leave on the disk.
 */
class Reiser4CommitTest {
    val newKey = Reiser4Key.of(0xFFFF, Reiser4ItemType.BODY, 1, 0, large = true)

    /** TxMagic4, id 1 (the generation), total 2, padding, prev_tx 0, next_block 28, free_blocks 8167, nr_files 1, next_oid 65536 (the real format40's counters). */
    val head27 = "54784d6167696334" + "0100000000000000" + "02000000" + "00000000" + "0000000000000000" + "1c00000000000000" + "e71f000000000000" + "0100000000000000" + "0000010000000000"

    /** LogMagc4, id 0, total 2, serial 1, next_block 27 (the head), then (24 <- 25) and (17 <- 26): the superblock's entry is the last. */
    val record28 = "4c6f674d61676334" + "0000000000000000" + "02000000" + "01000000" + "1b00000000000000" + "1800000000000000" + "1900000000000000" + "1100000000000000" + "1a00000000000000"

    fun refused(vararg parts: String, block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { block() }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
    }

    suspend fun bytesOf(v: Volume): ByteArray = v.readBytes(0, (v.capacity * v.blockSize).toInt())

    suspend fun snapshot(v: Volume): InMemoryVolume = InMemoryVolume(v.blockSize, v.capacity).also { it.write(0, ByteBuffer.wrap(bytesOf(v))) }

    suspend fun editedLeaf(image: Reiser4Image): Reiser4Node = image.node(24, 1).insert(newKey, 6, "tail bytes".encodeToByteArray().toSeries())

    suspend fun leafTransaction(image: Reiser4Image): Reiser4Transaction = image.transaction().capture(24, editedLeaf(image).bytes)

    /** The five steps run on a fresh real volume, a copy of it taken after each: [RECORDS], [HEADER], [BACK], [SUPER], [FOOTER]. */
    class Stages(val commit: Reiser4Commit, val after: List<InMemoryVolume>)

    suspend fun staged(volume: InMemoryVolume = realVolume(), transaction: suspend (Reiser4Image) -> Reiser4Transaction = { leafTransaction(it) }): Stages {
        val image = Reiser4Image.open(volume)
        val c = image.layout(transaction(image))
        val after = mutableListOf<InMemoryVolume>()
        image.writeRecords(c); after.add(snapshot(volume))
        image.writeHeader(c); after.add(snapshot(volume))
        image.writeBack(c); after.add(snapshot(volume))
        image.writeSuper(c); after.add(snapshot(volume))
        image.writeFooter(c); after.add(snapshot(volume))
        return Stages(c, after)
    }

    val RECORDS = 0
    val HEADER = 1
    val BACK = 2
    val SUPER = 3
    val FOOTER = 4

    suspend fun foundOnce(volume: Volume) {
        val found = Reiser4Image.open(volume).lookup(newKey)
        assertTrue(found.found)
        assertTrue(found.item!!.body.isAscii("tail bytes"))
        assertEquals(3, found.leaf.itemCount, "the item is there once")
    }

    @Test
    fun aFullCommitWritesTheRecordsAndTheBlocksAndIsFoundAfterReopening() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        val edited = editedLeaf(image)
        image.commit(image.transaction().capture(24, edited.bytes))
        val reopened = Reiser4Image.open(volume)
        val journal = reopened.journal()
        println("committed: flushes ${reopened.format.flushes}, header ${journal.header.lastCommittedTx}, footer ${journal.footer.lastFlushedTx}; empty ${journal.empty}")
        foundOnce(volume)
        assertEquals(1L, reopened.format.flushes)
        assertTrue(journal.empty)
        assertEquals(27L, journal.header.lastCommittedTx)
        assertEquals(27L, journal.footer.lastFlushedTx)
        assertEquals(_l[8167L, 1L, 65536L], _l[journal.footer.freeBlocks, journal.footer.nrFiles, journal.footer.nextOid])
        // the blocks in place: the leaf is the edit; the superblock is the old one but for flushes
        assertContentEquals(edited.bytes.toArray(), reopened.block(24).toArray())
        assertContentEquals(realFormat40().also { it[40] = 1 }, reopened.block(17).toArray())
        // the log, byte for byte; the rest of each block is zero
        val head = reopened.block(27).toArray()
        assertContentEquals(hex(head27), head.copyOfRange(0, 64))
        assertTrue(head.copyOfRange(64, 4096).all { it == 0.toByte() })
        val record = reopened.block(28).toArray()
        assertContentEquals(hex(record28), record.copyOfRange(0, 64))
        assertTrue(record.copyOfRange(64, 4096).all { it == 0.toByte() })
        assertContentEquals(edited.bytes.toArray(), reopened.block(25).toArray(), "the after-image of the leaf")
        assertContentEquals(realFormat40().also { it[40] = 1 }, reopened.block(26).toArray(), "the after-image of the superblock, the last entry")
        assertContentEquals(hex("1b00000000000000"), reopened.block(19).toArray().copyOfRange(0, 8))
        assertContentEquals(hex("1b00000000000000" + "e71f000000000000" + "0100000000000000" + "0000010000000000"), reopened.block(20).toArray().copyOfRange(0, 32))
        // the bitmap is as it began
        assertContentEquals(realBitmap(), reopened.block(18).toArray())
        // and a replay of it has nothing to do
        assertEquals(0, reopened.replay().size)
    }

    @Test
    fun theStepsAreWrittenInTheCsOrderEachFollowedByASync() = runBlocking {
        val volume = LoggedVolume(realVolume())
        val image = Reiser4Image.open(volume)
        val tx = leafTransaction(image)
        volume.log.clear()
        image.commit(tx)
        val calls = volume.log.filter { !it.startsWith("read") }
        println("volume writes of a commit: $calls")
        assertEquals(_l[
            "write 25 4096", "write 26 4096", "write 27 4096", "write 28 4096", "sync",   // after-images, head, wander record
            "write 19 4096", "sync",                                                       // the header: the commit
            "write 24 4096", "sync",                                                       // the dirty blocks in place
            "write 17 4096", "sync",                                                       // the superblock, last
            "write 20 4096", "sync",                                                       // the footer
        ], calls)
    }

    @Test
    fun aCrashAfterTheRecordsButBeforeTheHeaderLeavesTheTransactionUnnamedAndReplayDoesNothing() = runBlocking {
        val crashed = staged().after[RECORDS]
        val before = bytesOf(crashed)
        val image = Reiser4Image.open(crashed)
        val journal = image.journal()
        println("crash after the records: header ${journal.header.lastCommittedTx}, footer ${journal.footer.lastFlushedTx}, flushes ${image.format.flushes}; the head at block 27 is on disk: ${image.block(27).hasMagic(0, TX_HEADER_MAGIC)}")
        assertTrue(journal.empty)
        assertTrue(image.block(27).hasMagic(0, TX_HEADER_MAGIC), "the records are there")
        assertTrue(image.block(28).hasMagic(0, WANDER_RECORD_MAGIC))
        val opened = Reiser4Image.open(crashed, replay = true)
        assertEquals(0L, opened.format.flushes)
        assertTrue(!opened.lookup(newKey).found, "an unnamed transaction is not applied")
        assertEquals(0, opened.replay().size)
        assertContentEquals(before, bytesOf(crashed), "nothing was written")
    }

    @Test
    fun aCrashAfterTheHeaderIsReplayedAndTheGenerationIsThenTheNewOne() = runBlocking {
        val crashed = staged().after[HEADER]
        val image = Reiser4Image.open(crashed)
        val journal = image.journal()
        println("crash after the header: header ${journal.header.lastCommittedTx}, footer ${journal.footer.lastFlushedTx}, flushes ${image.format.flushes}, item found ${image.lookup(newKey).found}; log ${journal.summary().view.joinToString { "tx ${it.tx} ${it.kinds.view.toList()} ${it.blocks} blocks" }}")
        assertTrue(!journal.empty)
        assertEquals(0L, image.format.flushes)
        assertTrue(!image.lookup(newKey).found, "nothing is in place yet")
        assertEquals(1, journal.summary().size)
        assertEquals(27L, journal.summary()[0].tx)
        assertEquals(_l[Reiser4RecordKind.TxHead, Reiser4RecordKind.WanderRecord], journal.summary()[0].kinds.view.toList())
        assertEquals(2, journal.summary()[0].blocks)
        val played = image.replay()
        println("replay: ${played.view.joinToString { "tx ${it.tx} generation ${it.generation} applied ${it.applied}" }}")
        assertEquals(1, played.size)
        assertEquals(_l[27L, 1L, true], _l[played[0].tx, played[0].generation, played[0].applied])
        val reopened = Reiser4Image.open(crashed)
        foundOnce(crashed)
        assertEquals(1L, reopened.format.flushes)
        assertTrue(reopened.journal().empty)
        assertEquals(27L, reopened.journal().footer.lastFlushedTx)
    }

    @Test
    fun aCrashAfterTheBlocksButBeforeTheSuperblockIsReplayedAndTheLogsGenerationWins() = runBlocking {
        val crashed = staged().after[BACK]
        val image = Reiser4Image.open(crashed)
        println("crash after the blocks: flushes ${image.format.flushes}, item found ${image.lookup(newKey).found}")
        assertEquals(0L, image.format.flushes, "the superblock is still the old one")
        assertTrue(image.lookup(newKey).found, "the leaf is already in place")
        val opened = Reiser4Image.open(crashed, replay = true)
        foundOnce(crashed)
        assertEquals(1L, opened.format.flushes)
        assertTrue(opened.journal().empty)
    }

    @Test
    fun aCrashAfterTheSuperblockButBeforeTheFooterOnlyWritesTheFooter() = runBlocking {
        val crashed = staged().after[SUPER]
        val volume = LoggedVolume(crashed)
        val image = Reiser4Image.open(volume)
        assertEquals(1L, image.format.flushes)
        assertTrue(!image.journal().empty, "the header still names a transaction the footer has not flushed")
        volume.log.clear()
        val played = image.replay()
        println("replay of a transaction whose superblock is in place: generation ${played[0].generation} applied ${played[0].applied}; volume writes ${volume.log.filter { !it.startsWith("read") }}")
        assertEquals(_l[1L, false], _l[played[0].generation, played[0].applied])
        assertEquals(_l["write 20 4096", "sync"], volume.log.filter { !it.startsWith("read") })
        foundOnce(crashed)
        assertTrue(Reiser4Image.open(crashed).journal().empty)
    }

    @Test
    fun aCrashAfterTheFooterIsACompleteCommit() = runBlocking {
        val whole = staged()
        val crashed = whole.after[FOOTER]
        val volume = LoggedVolume(crashed)
        val image = Reiser4Image.open(volume, replay = true)
        assertTrue(volume.log.none { it.startsWith("write") }, "replay wrote nothing")
        assertEquals(1L, image.format.flushes)
        foundOnce(crashed)
    }

    @Test
    fun everyCrashPointReopensWithTheItemExactlyWhenTheTransactionWasNamed() = runBlocking {
        val whole = staged()
        for ((step, name) in _l[RECORDS j "records", HEADER j "header", BACK j "blocks", SUPER j "superblock", FOOTER j "footer"]) {
            val volume = snapshot(whole.after[step])
            val image = Reiser4Image.open(volume, replay = true)
            val found = image.lookup(newKey)
            println("reopened after the $name: found ${found.found}, flushes ${image.format.flushes}, journal empty ${image.journal().empty}")
            assertEquals(step != RECORDS, found.found, name)
            assertEquals(if (step == RECORDS) 0L else 1L, image.format.flushes, name)
            assertTrue(image.journal().empty, name)
        }
    }

    @Test
    fun aTornWanderRecordIsRefusedWithItsOffsetAndNothingIsWritten() = runBlocking {
        val crashed = staged().after[HEADER]
        // the front half of the record's block never reached the disk: its magic is gone
        val record = Reiser4Image.open(crashed).block(28).toArray()
        record.fill(0, 0, 2048)
        crashed.write(28, ByteBuffer.wrap(record))
        val before = bytesOf(crashed)
        refused("the log ends at block 28 (byte offset ${28 * 4096})", "not a wander record") { runBlocking { Reiser4Image.open(crashed, replay = true) } }
        refused("byte offset 114688") { runBlocking { Reiser4Image.read(crashed).replay() } }
        assertContentEquals(before, bytesOf(crashed), "the image is unchanged")
    }

    @Test
    fun aTornHeadIsRefusedWithItsOffsetAndNothingIsWritten() = runBlocking {
        val crashed = staged().after[HEADER]
        val head = Reiser4Image.open(crashed).block(27).toArray()
        head.fill(0, 0, 2048)
        crashed.write(27, ByteBuffer.wrap(head))
        val before = bytesOf(crashed)
        refused("the log ends at block 27 (byte offset ${27 * 4096})", "not a transaction head") { runBlocking { Reiser4Image.open(crashed, replay = true) } }
        assertContentEquals(before, bytesOf(crashed), "the image is unchanged")
    }

    @Test
    fun anEntryOutsideTheFilesystemIsRefusedBeforeAnythingIsWritten() = runBlocking {
        val crashed = staged().after[HEADER]
        val record = Reiser4Image.open(crashed).block(28).toArray()
        record.putU64le(32 + 16 + 8, 9999999) // the second entry's wandered block
        crashed.write(28, ByteBuffer.wrap(record))
        val before = bytesOf(crashed)
        refused("the log ends at block 28 (byte offset 114688)", "names block 17 wandered to 9999999", "8192 blocks") { runBlocking { Reiser4Image.open(crashed, replay = true) } }
        assertContentEquals(before, bytesOf(crashed))
    }

    /** The volume after the header, block 28 (the wander record) patched by [patch], and the refusal [parts] a replay gives, the volume unchanged. */
    suspend fun refusedAfterPatching(block: Long, vararg parts: String, patch: (ByteArray) -> Unit) {
        val crashed = staged().after[HEADER]
        val bytes = Reiser4Image.open(crashed).block(block).toArray()
        patch(bytes)
        crashed.write(block, ByteBuffer.wrap(bytes))
        val before = bytesOf(crashed)
        val e = assertFailsWith<IllegalArgumentException> { Reiser4Image.open(crashed, replay = true) }
        println("refused: ${e.message}")
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
        assertContentEquals(before, bytesOf(crashed), "the image is unchanged")
    }

    @Test
    fun aRecordCutShortLosesTheSuperblocksEntryFirstAndIsRefusedAtItsOffset() = runBlocking {
        // the record's used bytes are 64: the second half is the superblock's entry
        refusedAfterPatching(28, "the log ends at block 28 (byte offset 114688)", "its last entry must be the superblock 17, not 24") { it.fill(0, 48, 64) }
        // and the record's whole body gone: the header alone is a record that names nothing
        refusedAfterPatching(28, "the log ends at block 28 (byte offset 114688)", "not null") { it.fill(0, 32, 64) }
    }

    @Test
    fun aSuperblockAfterImageThatIsNotTheTransactionsGenerationIsRefused() = runBlocking {
        // block 26 holds the superblock's after-image: its flushes (at 40) is 1, the head's id says 1
        refusedAfterPatching(26, "the log ends at block 28 (byte offset 114688)", "generation 1", "has flushes 5") { it[40] = 5 }
        refusedAfterPatching(26, "after-image at block 26", "wrong magic") { it.fill(0, 52, 67) }
    }

    @Test
    fun anEntryNamingBlockZeroIsRefused() = runBlocking {
        // wander.c asserts the original of an entry is not zero (zam-603)
        refusedAfterPatching(28, "the log ends at block 28 (byte offset 114688)", "an entry names block 0 wandered to 25") { it.putU64le(32, 0) }
    }

    @Test
    fun aTransactionOfExactlyOneFullRecordIsOneRecordAndOneEntryMoreIsTwo() = runBlocking {
        val image = Reiser4Image.open(realVolume())
        suspend fun records(dirty: Int): Int =
            image.layout(image.transaction().also { t -> for (nr in 100L until 100L + dirty) t.capture(nr, ByteArray(4096).toSeries()) }).records.size
        // the superblock is one more entry: 253, 254 and 255 entries, 254 to a record
        assertEquals(_l[1, 1, 2], _l[records(252), records(253), records(254)])
    }

    @Test
    fun aRecordThatIsNotTheLastAndIsNotFullIsRefusedAtItsOffset() = runBlocking {
        val dirty = (100L..354L).toList()
        val crashed = staged(realVolume()) { it.transaction().also { t -> for (nr in dirty) t.capture(nr, ByteArray(4096) { 3 }.toSeries()) } }.after[HEADER]
        val first = Reiser4Image.open(crashed).journal().log.records[1] // the first of two wander records
        val bytes = Reiser4Image.open(crashed).block(first.block).toArray()
        bytes.fill(0, 32 + 16 * 10, 4096) // cut after its tenth entry
        crashed.write(first.block, ByteBuffer.wrap(bytes))
        val before = bytesOf(crashed)
        refused("the log ends at block ${first.block} (byte offset ${first.block * 4096})", "a wander record that is not the last holds 10 entries, 254 fill one") { runBlocking { Reiser4Image.open(crashed, replay = true) } }
        assertContentEquals(before, bytesOf(crashed))
    }

    @Test
    fun aTransactionWithoutASuperblockAfterImageIsReplayedAsTheCDoes() = runBlocking {
        val volume = realVolume()
        val after = ByteArray(4096) { 7 }
        for ((lba, bytes) in _l[
            30L j after,
            31L j wanderRecordBytes(4096, 2, 1, 29, s_[24L j 30L]),
            29L j txHeadBytes(4096, 0, 2, 0, 31, 8000, 3, 70000),
            19L j ByteArray(4096).also { it.putU64le(0, 29) },
        ]) volume.write(lba, ByteBuffer.wrap(bytes))
        val image = Reiser4Image.open(volume)
        val played = image.replay()
        println("kernel-style transaction: generation ${played[0].generation} applied ${played[0].applied}")
        assertNull(played[0].generation)
        assertTrue(played[0].applied)
        assertContentEquals(after, image.block(24).toArray())
        val footer = Reiser4Image.open(volume).journal().footer
        assertEquals(_l[29L, 8000L, 3L, 70000L], _l[footer.lastFlushedTx, footer.freeBlocks, footer.nrFiles, footer.nextOid])
        assertEquals(0L, Reiser4Image.open(volume).format.flushes, "no kernel code changes flushes")
    }

    @Test
    fun aTransactionOfMoreBlocksThanOneWanderRecordHoldsIsARingOfRecords() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        fun body(nr: Long) = ByteArray(4096) { ((nr + it) % 251).toByte() }
        val dirty = (100L..354L).toList() // 255 blocks, and the superblock makes 256: 254 entries fill one record
        val tx = image.transaction().also { t -> for (nr in dirty) t.capture(nr, body(nr).toSeries()) }
        val c = image.layout(tx)
        assertEquals(2, c.records.size)
        assertTrue(c.wandered.view.none { it in dirty }, "the after-images do not land on a block the transaction writes")
        val crashed = staged(realVolume()) { it.transaction().also { t -> for (nr in dirty) t.capture(nr, body(nr).toSeries()) } }.after[HEADER]
        val journal = Reiser4Image.open(crashed).journal()
        val records = journal.log.records
        val wander = records.filter { it.kind == Reiser4RecordKind.WanderRecord }
        println("ring: ${journal.summary().view.joinToString { "tx ${it.tx} ${it.kinds.view.toList()} ${it.blocks} blocks" }}; entries per record ${(wander α { it.entries.size }).view.toList()}")
        assertEquals(null, journal.log.stop)
        assertEquals(_l[Reiser4RecordKind.TxHead, Reiser4RecordKind.WanderRecord, Reiser4RecordKind.WanderRecord], (records α { it.kind }).view.toList())
        assertEquals(_l[254, 2], (wander α { it.entries.size }).view.toList())
        assertEquals(3L, Reiser4TxHead(records[0].record).total)
        assertEquals(_l[1L, 2L], (wander α { Reiser4WanderRecord(it.record).serial }).view.toList())
        val opened = Reiser4Image.open(crashed, replay = true)
        for (nr in dirty) assertContentEquals(body(nr), opened.block(nr).toArray(), "block $nr")
        assertEquals(1L, opened.format.flushes)
    }

    @Test
    fun aStaleTransactionAndAPendingJournalAreRefusedBeforeAnythingIsWritten() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        val stale = leafTransaction(image)
        image.commit(leafTransaction(image))
        refused("the transaction is generation 1", "flushes 1 make 2 the next") { runBlocking { image.commit(stale) } }
        val pending = LoggedVolume(staged().after[HEADER])
        val behind = Reiser4Image.open(pending)
        pending.log.clear()
        refused("replay before a commit") { runBlocking { behind.commit(behind.transaction().capture(30, ByteArray(4096).toSeries())) } }
        assertTrue(pending.log.none { it.startsWith("write") })
    }

    @Test
    fun aTransactionNeedsFreeBlocksForItsLogAndNeverWritesTheJournalsOwn() = runBlocking {
        val full = realVolume().also { it.write(18, ByteBuffer.wrap(bitmapRecord(4096, _l[0], padFrom = 0))) }
        val logged = LoggedVolume(full)
        val image = Reiser4Image.open(logged)
        logged.log.clear()
        refused("needs 4 free blocks for its log", "the bitmap has 0") { runBlocking { image.commit(leafTransaction(image)) } }
        assertTrue(logged.log.none { it.startsWith("write") })
        val open = Reiser4Image.open(realVolume())
        refused("are the journal's own") { runBlocking { open.commit(open.transaction().capture(19, ByteArray(4096).toSeries())) } }
        refused("are the journal's own") { runBlocking { open.commit(open.transaction().capture(20, ByteArray(4096).toSeries())) } }
    }

    @Test
    fun aSecondCommitIsNamedByAHeaderThatChangesAndChainsToTheFirst() = runBlocking {
        val volume = realVolume()
        Reiser4Image.open(volume).let { it.commit(leafTransaction(it)) }
        val secondKey = Reiser4Key.of(0xFFFF, Reiser4ItemType.BODY, 2, 0, large = true)
        val image = Reiser4Image.open(volume)
        val edited = image.node(24, 1).insert(secondKey, 6, "second item".encodeToByteArray().toSeries())
        val c = image.layout(image.transaction().capture(24, edited.bytes))
        println("second commit: wandered ${c.wandered.view.toList()}, head ${c.head}, records ${c.records.view.toList()}, prev_tx ${c.prevTx}")
        assertEquals(_l[25L, 26L], c.wandered.view.toList())
        assertEquals(28L, c.head, "27 is the block the header names: a head there would not change it")
        assertEquals(27L, c.prevTx)
        image.writeRecords(c)
        image.writeHeader(c)
        val crashed = snapshot(volume)
        val journal = Reiser4Image.open(crashed).journal()
        assertTrue(!journal.empty)
        assertEquals(null, journal.log.stop)
        assertEquals(_l[28L], (journal.summary() α { it.tx }).view.toList(), "the walk ends at the footer's flushed transaction: only the second is pending")
        assertEquals(27L, Reiser4TxHead(journal.log.records[0].record).prevTx)
        val opened = Reiser4Image.open(crashed, replay = true)
        assertEquals(2L, opened.format.flushes)
        assertEquals(28L, opened.journal().footer.lastFlushedTx)
        assertTrue(opened.lookup(newKey).found && opened.lookup(secondKey).found)
        assertEquals(4, opened.lookup(secondKey).leaf.itemCount)
    }

    @Test
    fun twoPendingTransactionsAreReplayedOldestFirst() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        // A: the first item, through the commit's own steps up to the header
        val a = image.layout(leafTransaction(image))
        image.writeRecords(a)
        image.writeHeader(a)
        // B: a second item on A's leaf, generation 2, laid out by hand at blocks 40..43 and chained to A: layout refuses a journal that is not clean
        val secondKey = Reiser4Key.of(0xFFFF, Reiser4ItemType.BODY, 2, 0, large = true)
        val leaf = editedLeaf(image).insert(secondKey, 6, "second item".encodeToByteArray().toSeries())
        val b = Reiser4Commit(2, s_[24L, 17L], s_[leaf.bytes.toArray(), realFormat40().also { it.putU64le(40, 2) }], s_[40L, 41L], 42, s_[43L], a.head, 8167, 1, 65536)
        image.writeRecords(b)
        image.writeHeader(b)
        val journal = Reiser4Image.open(volume).journal()
        assertEquals(_l[27L, 42L], (journal.summary() α { it.tx }).view.toList(), "two transactions pending, oldest first")
        val played = Reiser4Image.open(volume).replay()
        println("two pending: ${played.view.joinToString { "tx ${it.tx} generation ${it.generation} applied ${it.applied}" }}")
        assertEquals(_l[27L, 42L], (played α { it.tx }).view.toList())
        assertEquals(_l[1L, 2L], (played α { it.generation!! }).view.toList())
        val opened = Reiser4Image.open(volume)
        assertEquals(2L, opened.format.flushes)
        assertEquals(42L, opened.journal().footer.lastFlushedTx)
        assertTrue(opened.journal().empty)
        assertTrue(opened.lookup(newKey).found && opened.lookup(secondKey).found)
        assertEquals(4, opened.lookup(secondKey).leaf.itemCount)
    }

    @Test
    fun theCountersTheHeadAndFooterLogAreThoseOfTheSuperblockBeingCommitted() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        // the caller changed free_blocks, oid and file_count in the superblock it captured: 8100, 70000, 5
        val changed = realFormat40().also { it.putU64le(8, 8100); it.putU64le(24, 70000); it.putU64le(32, 5) }
        image.commit(image.transaction().capture(17, changed.toSeries()))
        val reopened = Reiser4Image.open(volume)
        val journal = reopened.journal()
        println("superblock committed: head ${journal.header.lastCommittedTx}, footer ${journal.footer.freeBlocks} ${journal.footer.nrFiles} ${journal.footer.nextOid}, flushes ${reopened.format.flushes}")
        assertEquals(_l[8100L, 5L, 70000L], _l[journal.footer.freeBlocks, journal.footer.nrFiles, journal.footer.nextOid])
        val head = reopened.txHead(journal.header.lastCommittedTx)
        assertEquals(_l[8100L, 5L, 70000L], _l[head.freeBlocks, head.nrFiles, head.nextOid])
        assertEquals(_l[8100L, 5L, 70000L, 1L], _l[reopened.format.freeBlocks, reopened.format.fileCount, reopened.format.oid, reopened.format.flushes])
    }

    @Test
    fun theRealImageHasNothingToReplay() = runBlocking {
        val volume = LoggedVolume(realVolume())
        val image = Reiser4Image.open(volume, replay = true)
        val journal = image.journal()
        println("real image: replay on open wrote ${volume.log.count { it.startsWith("write") }} blocks; header ${journal.header.lastCommittedTx}, footer ${journal.footer.lastFlushedTx}, log ${journal.log.records.size} records, stop ${journal.log.stop}")
        assertEquals(0, image.replay().size)
        assertTrue(volume.log.none { it.startsWith("write") })
    }
}
