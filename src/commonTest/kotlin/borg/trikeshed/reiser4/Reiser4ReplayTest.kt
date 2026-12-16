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
import kotlin.test.assertTrue

/** The key of the item transaction number [k] puts into the leaf. */
fun pendingKey(k: Int): Reiser4Key = Reiser4Key.of(0xFFFF, Reiser4ItemType.BODY, k.toLong(), 0, large = true)

/** The real image's leaf (block 24 as mkfs wrote it) with items 1..[k] inserted: what transaction [k] writes, whatever the disk holds now. */
fun Reiser4Image.leafWithItems(k: Int): Reiser4Node =
    (1..k).fold(Reiser4Node.parse(realLeaf().toSeries(), keyBytes)) { leaf, i -> leaf.insert(pendingKey(i), 6, "item $i".encodeToByteArray().toSeries()) }

/**
 * Transaction [k] (generation k) laid out by hand and written up to and including the journal header, chained to [prevTx]: `layout` refuses a journal that is
 * not clean, so a second pending transaction is made as the commit's own steps would, with its places chosen. It writes leaf 24 (items 1..k), its own block 100 + k
 * (every byte k) and the superblock with flushes k. Its log is five blocks from [base]: after-images base..base+2, the head at base+3, the one wander record at base+4.
 */
suspend fun Reiser4Image.pend(k: Int, prevTx: Long, base: Long): Reiser4Commit {
    val c = Reiser4Commit(
        k.toLong(), s_[24L, 100L + k, formatBlock],
        s_[leafWithItems(k).bytes.toArray(), ByteArray(blockSize) { k.toByte() }, realFormat40().also { it.putU64le(40, k.toLong()) }],
        s_[base, base + 1, base + 2], base + 3, s_[base + 4], prevTx, 8167, 1, 65536,
    )
    writeRecords(c)
    writeHeader(c)
    return c
}

/**
 * Several transactions pending in one log, on the real image's blocks: A, B, C (and D) are generations 1.., each chained to the one before, heads at 43, 53, 63, 73,
 * records at 44, 54, 64, 74. The C's replay (wander.c replay_oldest_transaction) finds the oldest unflushed transaction from the header back through prev_tx, plays it,
 * and moves the footer to it, until the footer is the header's transaction.
 */
class Reiser4ReplayTest {
    fun refused(vararg parts: String, block: suspend () -> Unit): IllegalArgumentException {
        val e = assertFailsWith<IllegalArgumentException> { runBlocking { block() } }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
        return e
    }

    suspend fun bytesOf(v: Volume): ByteArray = v.readBytes(0, (v.capacity * v.blockSize).toInt())

    fun differing(was: ByteArray, now: ByteArray): List<Int> =
        (0 until was.size / 4096).filter { n -> !was.copyOfRange(n * 4096, n * 4096 + 4096).contentEquals(now.copyOfRange(n * 4096, n * 4096 + 4096)) }

    /** The front half of block [nr] never reached the disk: its magic is gone. */
    suspend fun tear(volume: InMemoryVolume, nr: Long) {
        volume.write(nr, ByteBuffer.wrap(volume.readBytes(nr * 4096, 4096).also { it.fill(0, 0, 2048) }))
    }

    suspend fun state(volume: Volume): String {
        val image = Reiser4Image.read(volume)
        val journal = image.journal()
        return "flushes ${image.format.flushes}, header ${journal.header.lastCommittedTx}, footer ${journal.footer.lastFlushedTx}, items found ${(1..4).filter { image.lookup(pendingKey(it)).found }}"
    }

    @Test
    fun twoTransactionsCommittedIntoOneLogAreBothReplayedOldestFirstAndTheFinalGenerationIsTheNewer() = runBlocking {
        val logged = LoggedVolume(realVolume())
        val image = Reiser4Image.open(logged)
        val a = image.pend(1, 0, 40)
        image.pend(2, a.head, 50)
        assertEquals(_l[43L, 53L], (Reiser4Image.read(logged).journal().summary() α { it.tx }).view.toList(), "two transactions pending, oldest first")
        logged.log.clear()
        val played = Reiser4Image.read(logged).replay()
        val writes = logged.log.filter { !it.startsWith("read") }
        println("two transactions: replay ${played.view.joinToString { "tx ${it.tx} generation ${it.generation} applied ${it.applied}" }}; ${state(logged)}")
        println("two transactions: volume writes of the replay $writes")
        assertEquals(_l[43L, 53L], (played α { it.tx }).view.toList())
        assertEquals(_l[1L, 2L], (played α { it.generation!! }).view.toList())
        assertEquals(_l[true, true], (played α { it.applied }).view.toList())
        // one transaction at a time, the footer between: A's blocks, A's superblock, A's footer, then B's
        assertEquals(_l[
            "write 24 4096", "write 101 4096", "sync", "write 17 4096", "sync", "write 20 4096", "sync",
            "write 24 4096", "write 102 4096", "sync", "write 17 4096", "sync", "write 20 4096", "sync",
        ], writes)
        val opened = Reiser4Image.read(logged)
        assertEquals(2L, opened.format.flushes, "the final generation is the newer transaction's")
        assertTrue(opened.journal().empty)
        assertEquals(53L, opened.journal().footer.lastFlushedTx)
        assertTrue(opened.lookup(pendingKey(1)).found && opened.lookup(pendingKey(2)).found)
        assertEquals(4, opened.lookup(pendingKey(2)).leaf.itemCount)
        assertContentEquals(ByteArray(4096) { 1 }, opened.block(101).toArray())
        assertContentEquals(ByteArray(4096) { 2 }, opened.block(102).toArray())
    }

    @Test
    fun aTornThirdTransactionStopsTheWalkAtItsOffsetAfterTheFirstTwoAreApplied() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        val a = image.pend(1, 0, 40)
        val b = image.pend(2, a.head, 50)
        val c = image.pend(3, b.head, 60)
        tear(volume, c.records[0])
        val before = bytesOf(volume)
        val e = refused("the log ends at block 64 (byte offset ${64 * 4096})", "not a wander record") { Reiser4Image.read(volume).replay() }
        val after = bytesOf(volume)
        val journal = Reiser4Image.read(volume).journal()
        println("torn third: refused: ${e.message}")
        println("torn third: ${state(volume)}; blocks written ${differing(before, after)}; walk stop at block ${journal.log.stop!!.block}")
        assertEquals(_l[17, 20, 24, 101, 102], differing(before, after), "the superblock, the footer, the leaf and the first two transactions' own blocks")
        assertEquals(2L, Reiser4Image.read(volume).format.flushes)
        assertEquals(_l[53L, 63L], _l[journal.footer.lastFlushedTx, journal.header.lastCommittedTx], "the footer moved to the second; the header still names the third")
        assertEquals(64L, journal.log.stop!!.block)
        val opened = Reiser4Image.read(volume)
        assertTrue(opened.lookup(pendingKey(1)).found && opened.lookup(pendingKey(2)).found)
        assertTrue(!opened.lookup(pendingKey(3)).found, "the third's leaf is not in place")
        assertContentEquals(before.copyOfRange(103 * 4096, 104 * 4096), opened.block(103).toArray(), "the third's own block is unchanged")
        // a second replay stops at the same place and writes nothing more
        val again = refused("the log ends at block 64 (byte offset ${64 * 4096})") { Reiser4Image.read(volume).replay() }
        assertEquals(e.message, again.message)
        assertContentEquals(after, bytesOf(volume))
    }

    @Test
    fun aTornSecondTransactionAppliesTheFirstAndNeitherTheSecondNorTheIntactThirdAfterIt() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        val a = image.pend(1, 0, 40)
        val b = image.pend(2, a.head, 50)
        image.pend(3, b.head, 60)
        tear(volume, b.records[0])
        val before = bytesOf(volume)
        val e = refused("the log ends at block 54 (byte offset ${54 * 4096})", "not a wander record") { Reiser4Image.read(volume).replay() }
        println("torn second: refused: ${e.message}; ${state(volume)}; blocks written ${differing(before, bytesOf(volume))}")
        assertEquals(_l[17, 20, 24, 101], differing(before, bytesOf(volume)))
        assertEquals(1L, Reiser4Image.read(volume).format.flushes)
        assertEquals(43L, Reiser4Image.read(volume).journal().footer.lastFlushedTx)
    }

    @Test
    fun aTornHeadInTheMiddleOfTheChainHidesTheOldestPendingTransactionSoNothingIsPlayed() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        val a = image.pend(1, 0, 40)
        val b = image.pend(2, a.head, 50)
        val c = image.pend(3, b.head, 60)
        image.pend(4, c.head, 70)
        tear(volume, b.head)
        val before = bytesOf(volume)
        val journal = Reiser4Image.read(volume).journal()
        println("torn head: the walk keeps ${(journal.log.records α { it.block }).view.toList()}, stop at block ${journal.log.stop!!.block}")
        // the heads the walk reached are the two newer than the torn one: neither is the oldest pending, A is behind the torn head
        assertEquals(_l[63L, 73L], (journal.log.records α { it.block }).view.toList())
        refused("the log ends at block 53 (byte offset ${53 * 4096})", "not a transaction head") { Reiser4Image.read(volume).replay() }
        assertContentEquals(before, bytesOf(volume), "nothing was played: the image is unchanged")
    }

    @Test
    fun aLogThatRunsPastTheEndOfTheVolumeAndWrapsToItsStartIsWalkedByItsLinksAndReplayedOldestFirst() = runBlocking {
        val volume = LoggedVolume(realVolume())
        val image = Reiser4Image.open(volume)
        // A at the low blocks, replayed: its records stay on disk, the footer says it is flushed
        val a = image.pend(1, 0, 40)
        assertEquals(1, Reiser4Image.read(volume).replay().size)
        // B: 255 entries, two wander records; its head is the second last block of the volume, its first record the last, its second record back at block 30
        val fillers = (300L..552L).toList()
        val originals = (_l[24L] + fillers + _l[image.formatBlock]).toSeries()
        val body = { nr: Long -> ByteArray(4096) { (nr % 251 + 1).toByte() } }
        val b = Reiser4Commit(
            2, originals,
            originals α { nr -> if (nr == 24L) image.leafWithItems(2).bytes.toArray() else if (nr == image.formatBlock) realFormat40().also { it.putU64le(40, 2) } else body(nr) },
            (0 until originals.size).toSeries() α { 1000L + it }, 8190, s_[8191L, 30L], a.head, 8167, 1, 65536,
        )
        image.writeRecords(b)
        image.writeHeader(b)
        // C at the start again, after B in the chain
        val c = image.pend(3, b.head, 60)
        val journal = Reiser4Image.read(volume).journal()
        val walked = (journal.log.records α { it.block }).view.toList()
        println("wrapped: the walk, oldest first: $walked; A's records still at ${_l[40, 41, 42, 43, 44]}")
        assertEquals(null, journal.log.stop)
        assertEquals(_l[8190L, 8191L, 30L, 63L, 64L], walked, "B's ring runs past the end and back to block 30; C follows B, below it")
        assertEquals(_l[254, 1], (journal.log.records.filter { it.kind == Reiser4RecordKind.WanderRecord && it.tx == 8190L } α { it.entries.size }).view.toList())
        volume.log.clear()
        val played = Reiser4Image.read(volume).replay()
        val writes = volume.log.filter { !it.startsWith("read") }
        println("wrapped: replay ${played.view.joinToString { "tx ${it.tx} generation ${it.generation} applied ${it.applied}" }}; ${state(volume)}")
        assertEquals(_l[8190L, 63L], (played α { it.tx }).view.toList(), "B then C; A, below them in block order and already flushed, is not played again")
        assertEquals(_l[2L, 3L], (played α { it.generation!! }).view.toList())
        assertEquals(_l[true, true], (played α { it.applied }).view.toList())
        assertTrue("write 101 4096" !in writes, "A's own block is not written again")
        val opened = Reiser4Image.read(volume)
        assertEquals(3L, opened.format.flushes)
        assertEquals(c.head, opened.journal().footer.lastFlushedTx)
        assertTrue((1..3).all { opened.lookup(pendingKey(it)).found })
        for (nr in _l[300L, 427L, 552L]) assertContentEquals(body(nr), opened.block(nr).toArray(), "B's block $nr")
        assertContentEquals(ByteArray(4096) { 3 }, opened.block(103).toArray())
    }

    @Test
    fun aSecondReplayAppliesNothingWritesNothingAndTheRecordsStayWhereTheyAre() = runBlocking {
        val logged = LoggedVolume(realVolume())
        val image = Reiser4Image.open(logged)
        val a = image.pend(1, 0, 40)
        val b = image.pend(2, a.head, 50)
        image.pend(3, b.head, 60)
        val first = Reiser4Image.read(logged).replay()
        val afterFirst = bytesOf(logged)
        logged.log.clear()
        val second = Reiser4Image.read(logged).replay()
        val reopened = Reiser4Image.open(logged, replay = true)
        println("first replay played ${first.size}, applied ${first.view.count { it.applied }}; second replay played ${second.size}; the open with replay wrote ${logged.log.count { it.startsWith("write") }} blocks; ${state(logged)}")
        assertEquals(3, first.size)
        assertEquals(0, second.size)
        assertTrue(logged.log.none { it.startsWith("write") || it == "sync" })
        assertContentEquals(afterFirst, bytesOf(logged))
        assertEquals(3L, reopened.format.flushes)
        // the C marks no record and resets no log: the records are on disk, and only the footer says they are flushed
        assertTrue(reopened.block(43).hasMagic(0, TX_HEADER_MAGIC) && reopened.block(64).hasMagic(0, WANDER_RECORD_MAGIC))
        assertEquals(_l[63L, 63L], _l[reopened.journal().header.lastCommittedTx, reopened.journal().footer.lastFlushedTx])
    }
}
