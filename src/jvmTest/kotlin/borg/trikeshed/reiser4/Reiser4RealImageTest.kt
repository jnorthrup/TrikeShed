package borg.trikeshed.reiser4

import borg.trikeshed.btrfs.BtrfsUringFileVolume
import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le
import borg.trikeshed.userspace.nio.channels.UringChannels
import borg.trikeshed.userspace.nio.spi.currentNioCapabilityReport
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The whole real image, mkfs.reiser4's 32 MiB test.reiser4 in the profile scratch, through BtrfsUringFileVolume: the
 * existing file-backed userspace.nio.Volume, read-only, over the uring channel (the emulated backend on a host with
 * no io_uring). Skipped with a reason when the file is absent; the same checks run on the hex-cut blocks in
 * Reiser4ImageTest.
 */
class Reiser4RealImageTest {
    private val path = File(java.lang.System.getProperty("user.home"), ".hermes/profiles/src-trikeshed/cache/scratch/reiser4/test.reiser4")

    /** [file] opened through the uring channel as a Volume, read-only or read-write, and handed to [body] as an image. */
    private fun <T> onFile(file: File, readOnly: Boolean, body: suspend (Reiser4Image) -> T): T = runBlocking {
        coroutineScope {
            val channel = UringChannels.open(this, 8)
            var volume: BtrfsUringFileVolume? = null
            try {
                volume = BtrfsUringFileVolume.open(channel, file.path, 4096, file.length() / 4096, create = false, resize = false,
                    backendReport = currentNioCapabilityReport(), readOnly = readOnly)
                body(Reiser4Image.open(volume))
            } finally {
                try { volume?.drain() } finally { channel.drain() }
            }
        }
    }

    private fun <T> onImage(body: suspend (Reiser4Image) -> T): T {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        return onFile(path, true, body)
    }

    private fun sha256(file: File): String = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun key(locality: Long, type: Reiser4ItemType, objectId: Long) = Reiser4Key.of(locality, type, objectId, 0, large = true)

    @Test
    fun theSuperblocksOfTheRealFileRead() = onImage { image ->
        println("master: block size ${image.blockSize}, format40: blocks ${image.format.blockCount}, root ${image.format.rootBlock}, height ${image.format.treeHeight}, version ${image.format.version}, large keys ${image.format.largeKeys}")
        assertEquals(8192L, image.format.blockCount)
        assertEquals(23L, image.format.rootBlock)
        assertEquals(2, image.format.treeHeight)
        assertEquals(2L, image.format.version)
        assertTrue(image.format.largeKeys)
    }

    @Test
    fun theWalkAndTheLookupsOnTheRealFile() = onImage { image ->
        val walk = image.leftmostLeaf()
        println("walk: ${walk.path.joinToString(" / ")}; leaf range ${walk.range!!.a} .. ${walk.range!!.b}")
        assertEquals(listOf(23L, 24L), walk.path.map { it.block })
        val found = image.lookup(key(41, Reiser4ItemType.STAT_DATA, 42))
        println("lookup (41:1:42:0): ${found.path.joinToString(" / ")}; found ${found.found}")
        assertTrue(found.found)
        val none = image.lookup(key(0xFFFF, Reiser4ItemType.BODY, 1))
        println("lookup (65535:4:1:0): ${none.path.joinToString(" / ")}; found ${none.found}; leaf range ${none.range!!.a} .. ${none.range!!.b}")
        assertTrue(!none.found)
        assertEquals(2, none.position)
    }

    @Test
    fun theMountedRootDirectoryOfTheRealFile() = onImage { image ->
        val vfs = MountedReiser4(image)
        val items = vfs.items(null, 10)
        println("scan: " + (items α { "${it.key} plugin ${it.pluginId}" }).view.joinToString("; "))
        assertEquals(2, items.size)
        val sd = Reiser4StatData.parse(items[0])
        val entries = vfs.entries(sd.objectId)
        println("stat-data: objectid ${sd.objectId} mode 0${sd.mode.toString(8)} nlink ${sd.nlink} size ${sd.size}; entries " +
            (entries α { "'${it.name.text()}' -> ${it.target}" }).view.joinToString(", "))
        assertTrue(sd.isDirectory)
        assertTrue(sd.nlink > 0)
        assertEquals(2, entries.size)
        assertEquals(sd.objectId, vfs.stat(sd.objectId)!!.objectId)
    }

    @Test
    fun thePathResolveOnTheRealFile() = onImage { image ->
        val vfs = MountedReiser4(image)
        val root = Reiser4StatData.parse(vfs.items(null, 10)[0]).key
        println("resolve from $root: '.' ${vfs.resolve(root, ".")}, '..' ${vfs.resolve(root, "..")}, 'nope' ${vfs.resolve(root, "nope")}")
        // by fields, not ==: a key is a data class over a Series, whose equality is by reference
        assertEquals(root.toString(), vfs.resolve(root, "")?.toString())
        assertEquals(root.toString(), vfs.resolve(root, ".")?.toString())
        assertEquals(root.toString(), vfs.resolve(root, "..")?.toString()) // in this image the root is its own parent
        assertEquals(null, vfs.resolve(root, "nope"))
    }

    @Test
    fun theAllocationMapOfTheRealFileCountsWhatFormat40Says() = onImage { image ->
        val map = image.bitmap()
        println("bitmap: ${map.blocks.size} block(s) from block ${image.bitmapBlockNumber(0)}; used ${map.usedBlocks}, free ${map.freeBlocks}, sum ${map.usedBlocks + map.freeBlocks}; format40: blocks ${image.format.blockCount}, free ${image.format.freeBlocks}")
        assertEquals(1, map.blocks.size)
        assertEquals(image.format.blockCount, map.usedBlocks + map.freeBlocks)
        assertEquals(image.format.freeBlocks, map.freeBlocks)
        for (nr in _l[16L, 17L, 18L, image.format.rootBlock, 24L]) assertTrue(!map.isFree(nr), "block $nr")
        assertTrue(map.isFree(25) && map.isFree(100) && map.isFree(8191))
    }

    @Test
    fun theJournalOfTheRealFileIsEmpty() = onImage { image ->
        val journal = image.journal()
        println("journal: last_committed_tx ${journal.header.lastCommittedTx}; last_flushed_tx ${journal.footer.lastFlushedTx} free_blocks ${journal.footer.freeBlocks} nr_files ${journal.footer.nrFiles} next_oid ${journal.footer.nextOid}; empty ${journal.empty}")
        assertTrue(journal.empty)
        assertEquals(0L, journal.header.lastCommittedTx)
        assertTrue(image.block(image.masterBlock + JOURNAL_HEADER_AFTER_MASTER).view.all { it == 0.toByte() }, "the header block is all zero")
        assertTrue(image.block(image.masterBlock + JOURNAL_FOOTER_AFTER_MASTER).view.all { it == 0.toByte() }, "the footer block is all zero")
        assertEquals(0, journal.log.records.size)
        assertEquals(null, journal.log.stop)
        assertEquals(0, journal.summary().size)
    }

    @Test
    fun noBlockOfTheRealFileBeginsATransactionHeadOrAWanderRecord() = onImage { image ->
        var heads = 0
        var records = 0
        for (nr in 0 until image.format.blockCount) {
            val block = image.block(nr)
            if (block.hasMagic(0, TX_HEADER_MAGIC)) heads++
            if (block.hasMagic(0, WANDER_RECORD_MAGIC)) records++
        }
        println("log: scanned ${image.format.blockCount} blocks of the real file: $heads begin with TxMagic4, $records with LogMagc4")
        assertEquals(0, heads)
        assertEquals(0, records)
    }

    @Test
    fun theStatusBlockOfTheRealFileIsOkAndTheTransactionManagersOtherDiskStateIsFormat40s() = onImage { image ->
        val status = image.status()
        println("status block at ${image.masterBlock + STATUS_AFTER_MASTER}: magic '${status.magic.field(0, 15).view.joinToString("") { it.toInt().toChar().toString() }}' status ${status.status} extended ${status.extendedStatus} " +
            "stacktrace ${status.stacktrace.view.toList()} message ${status.message.size} bytes; mount ${status.verdict}")
        println("format40: flushes ${image.format.flushes}, mkfs_id ${image.format.mkfsId}; journal header last_committed_tx ${image.journal().header.lastCommittedTx}")
        assertEquals(0L, status.status)
        assertEquals(0L, status.extendedStatus)
        assertTrue(status.stacktrace.view.all { it == 0L })
        assertEquals(0, status.message.size)
        assertEquals(Reiser4MountVerdict.Ok, status.verdict)
        assertEquals(0L, image.format.flushes)
    }

    @Test
    fun theRealFileHasNothingToReplayAndReplayOnOpenWritesNothing() {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        val before = sha256(path)
        // read-only: a replay that tried to write a block would fail on this volume
        onFile(path, readOnly = true) { image ->
            val journal = image.journal()
            val opened = Reiser4Image.open(image.volume, replay = true)
            println("real file: journal header ${journal.header.lastCommittedTx}, footer ${journal.footer.lastFlushedTx} (free_blocks ${journal.footer.freeBlocks}, nr_files ${journal.footer.nrFiles}, next_oid ${journal.footer.nextOid}); " +
                "log ${journal.log.records.size} records, stop ${journal.log.stop}, ${journal.summary().size} transactions; replay played ${image.replay().size}; flushes ${opened.format.flushes}")
            assertTrue(journal.empty)
            assertEquals(0, image.replay().size)
            assertEquals(0L, opened.format.flushes)
        }
        assertEquals(before, sha256(path))
    }

    private fun blocksDiffering(was: File, now: File): List<Int> {
        val a = was.readBytes()
        val b = now.readBytes()
        return (0 until a.size / 4096).filter { n -> !a.copyOfRange(n * 4096, n * 4096 + 4096).contentEquals(b.copyOfRange(n * 4096, n * 4096 + 4096)) }
    }

    /**
     * The commit on a COPY of the real file: the leaf under the root gets an item, as the M7 test does, but through the transaction - the records, the
     * header, the blocks, the superblock, the footer. The copy reopened (with replay) finds the item, flushes is 1, and the blocks that differ from the
     * original are exactly the superblock, the two journal blocks, the leaf, and the log: two after-images, a head and a wander record.
     */
    @Test
    fun aCommittedItemOnACopyOfTheRealFileIsFoundAfterReopeningAndTheOriginalIsUntouched() {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        val original = sha256(path)
        val copy = File.createTempFile("test.reiser4-m8-", ".img", path.parentFile)
        try {
            path.copyTo(copy, overwrite = true)
            val newKey = key(0xFFFF, Reiser4ItemType.BODY, 1)
            onFile(copy, readOnly = false) { image ->
                val walk = image.leftmostLeaf()
                image.commit(image.transaction().capture(walk.path.last().block, walk.leaf.insert(newKey, 6, "item committed by the m8 write-ahead".encodeToByteArray().toSeries()).bytes))
            }
            onFile(copy, readOnly = true) { image ->
                val reopened = Reiser4Image.open(image.volume, replay = true)
                val journal = reopened.journal()
                val found = reopened.lookup(newKey)
                println("committed copy: flushes ${reopened.format.flushes}, header ${journal.header.lastCommittedTx}, footer ${journal.footer.lastFlushedTx} (free_blocks ${journal.footer.freeBlocks}, nr_files ${journal.footer.nrFiles}, next_oid ${journal.footer.nextOid}); lookup found ${found.found} at ${found.position} of ${found.leaf.itemCount}")
                assertEquals(1L, reopened.format.flushes)
                assertTrue(journal.empty)
                assertEquals(27L, journal.footer.lastFlushedTx)
                assertTrue(found.found)
                assertEquals(3, found.leaf.itemCount)
                assertTrue(found.item!!.body.isAscii("item committed by the m8 write-ahead"))
                assertTrue(reopened.lookup(key(41, Reiser4ItemType.STAT_DATA, 42)).found, "the stat-data item is still there")
            }
            val changed = blocksDiffering(path, copy)
            println("blocks that differ between the committed copy and the original: $changed of ${path.length() / 4096}")
            assertEquals(_l[17, 19, 20, 24, 25, 26, 27, 28], changed)
            println("original sha256 before $original, after ${sha256(path)}; committed copy sha256 ${sha256(copy)}")
            assertEquals(original, sha256(path))
        } finally {
            copy.delete()
        }
    }

    /**
     * A crash after each step, on files: the five steps run on a copy, a copy of that file taken after each; each of those is reopened with replay and
     * must hold the item exactly when the header named the transaction. Then the record is torn - its front half zeroed in a copy of the file taken after
     * the header - and the open with replay refuses, naming the block and its byte offset, with the file's sha256 the same before and after.
     */
    @Test
    fun aCrashAfterEachStepOnFileCopiesReplaysAndATornRecordIsRefusedWithTheFileUnchanged() {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        val made = mutableListOf<File>()
        fun snapshot(of: File, tag: String): File = File.createTempFile("test.reiser4-m8-$tag-", ".img", path.parentFile).also { made.add(it); of.copyTo(it, overwrite = true) }
        try {
            val work = snapshot(path, "work")
            val newKey = key(0xFFFF, Reiser4ItemType.BODY, 1)
            val steps = mutableListOf<Join<String, File>>()
            onFile(work, readOnly = false) { image ->
                val walk = image.leftmostLeaf()
                val c = image.layout(image.transaction().capture(walk.path.last().block, walk.leaf.insert(newKey, 6, "item committed by the m8 write-ahead".encodeToByteArray().toSeries()).bytes))
                image.writeRecords(c); steps.add("records" j snapshot(work, "records"))
                image.writeHeader(c); steps.add("header" j snapshot(work, "header"))
                image.writeBack(c); steps.add("blocks" j snapshot(work, "blocks"))
                image.writeSuper(c); steps.add("superblock" j snapshot(work, "superblock"))
                image.writeFooter(c); steps.add("footer" j snapshot(work, "footer"))
            }
            val torn = snapshot(steps[1].b, "torn") // before the loop: the loop replays the files it reopens
            for ((name, file) in steps) onFile(file, readOnly = false) { image ->
                val before = Reiser4Image.read(image.volume)
                val pending = !before.journal().empty
                val played = before.replay()
                val reopened = Reiser4Image.open(image.volume)
                val found = reopened.lookup(newKey)
                println("crash after the $name: pending $pending, replay ${played.view.joinToString { "tx ${it.tx} generation ${it.generation} applied ${it.applied}" }.ifEmpty { "nothing" }}; reopened flushes ${reopened.format.flushes}, found ${found.found} of ${found.leaf.itemCount} items, journal empty ${reopened.journal().empty}")
                assertEquals(name != "records", found.found, name)
                assertEquals(if (name == "records") 0L else 1L, reopened.format.flushes, name)
                assertEquals(if (name == "records" || name == "footer") 0 else 1, played.size, name)
                assertTrue(reopened.journal().empty, name)
            }
            // a record torn: the front half of the wander record's block (28) never reached the disk, in a copy of the file after the header
            java.io.RandomAccessFile(torn, "rw").use { it.seek(28L * 4096); it.write(ByteArray(2048)) }
            val before = sha256(torn)
            onFile(torn, readOnly = false) { image ->
                val e = kotlin.test.assertFailsWith<IllegalArgumentException> { Reiser4Image.open(image.volume, replay = true) }
                println("torn record: refused: ${e.message}; sha256 before $before, after ${sha256(torn)}")
                assertTrue(e.message!!.contains("the log ends at block 28 (byte offset ${28 * 4096})"), e.message)
            }
            assertEquals(before, sha256(torn), "the torn image is unchanged")
        } finally {
            made.forEach { it.delete() }
        }
    }

    /**
     * Three transactions pending in one log on a COPY of the real file (`pend`: items 1..3 into the leaf, generations 1..3, heads 43, 53, 63). In a copy of that
     * file the third's wander record is torn (its front half zeroed): the open with replay refuses at the record's offset, the first two are in place, and the
     * blocks that differ from the file before the open are the superblock, the footer, the leaf and the first two transactions' own blocks. In the other copy
     * all three are replayed, flushes is 3, and a second replay and a second open with replay change no byte (sha256 before and after). The original is untouched.
     */
    @Test
    fun threePendingTransactionsOnACopyOfTheRealFileAreReplayedOnceAndATornThirdStopsAfterTwo() {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        val original = sha256(path)
        val made = mutableListOf<File>()
        fun snapshot(of: File, tag: String): File = File.createTempFile("test.reiser4-m11-$tag-", ".img", path.parentFile).also { made.add(it); of.copyTo(it, overwrite = true) }
        try {
            val work = snapshot(path, "work")
            onFile(work, readOnly = false) { image ->
                val a = image.pend(1, 0, 40)
                val b = image.pend(2, a.head, 50)
                image.pend(3, b.head, 60)
            }
            val torn = snapshot(work, "torn")
            java.io.RandomAccessFile(torn, "rw").use { it.seek(64L * 4096); it.write(ByteArray(2048)) }
            val pendingTorn = snapshot(torn, "torn-before")
            val tornSha = sha256(torn)
            onFile(torn, readOnly = false) { image ->
                val e = kotlin.test.assertFailsWith<IllegalArgumentException> { Reiser4Image.open(image.volume, replay = true) }
                println("torn third on the file copy: refused: ${e.message}; sha256 before $tornSha, after ${sha256(torn)} (the first two are in place)")
                assertTrue(e.message!!.contains("the log ends at block 64 (byte offset ${64 * 4096})"), e.message)
            }
            onFile(torn, readOnly = true) { image ->
                val journal = image.journal()
                println("torn third on the file copy: flushes ${image.format.flushes}, header ${journal.header.lastCommittedTx}, footer ${journal.footer.lastFlushedTx}, walk stop at block ${journal.log.stop?.block}")
                assertEquals(2L, image.format.flushes)
                assertEquals(_l[53L, 63L], _l[journal.footer.lastFlushedTx, journal.header.lastCommittedTx])
                assertTrue(image.lookup(pendingKey(2)).found && !image.lookup(pendingKey(3)).found)
            }
            println("blocks the open with replay wrote on the torn copy: ${blocksDiffering(pendingTorn, torn)}")
            assertEquals(_l[17, 20, 24, 101, 102], blocksDiffering(pendingTorn, torn))
            // the same three, whole
            onFile(work, readOnly = false) { image ->
                val played = Reiser4Image.open(image.volume, replay = true)
                println("whole copy: replay on open, flushes ${played.format.flushes}, footer ${played.journal().footer.lastFlushedTx}")
                assertEquals(3L, played.format.flushes)
                assertTrue((1..3).all { played.lookup(pendingKey(it)).found })
            }
            val replayed = sha256(work)
            onFile(work, readOnly = false) { image ->
                val second = Reiser4Image.read(image.volume).replay()
                val reopened = Reiser4Image.open(image.volume, replay = true)
                println("a second replay played ${second.size}; flushes ${reopened.format.flushes}; sha256 before $replayed, after ${sha256(work)}")
                assertEquals(0, second.size)
                assertTrue(reopened.journal().empty)
            }
            assertEquals(replayed, sha256(work), "a replay of nothing changes no byte")
            assertEquals(original, sha256(path))
        } finally {
            made.forEach { it.delete() }
        }
    }

    /**
     * The write on real bytes, on a COPY in the profile scratch dir next to the original: insert one item into the leaf under the root, write
     * that block through the read-write volume, reopen the copy from its file, find the item by lookup. The original's sha256 is taken before
     * the copy is made and after the copy is edited, and the copy differs from the original in that one block only.
     */
    @Test
    fun anItemInsertedIntoTheLeafOfACopyIsWrittenAndFoundAfterReopening() {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        val original = sha256(path)
        val copy = File.createTempFile("test.reiser4-m7-", ".img", path.parentFile)
        try {
            path.copyTo(copy, overwrite = true)
            assertEquals(original, sha256(copy), "the copy begins as the original")
            val newKey = key(0xFFFF, Reiser4ItemType.BODY, 1)
            val body = "item written by the m7 edit".encodeToByteArray()
            val FORMATTING_ID = 6
            val leafBlock = onFile(copy, readOnly = false) { image ->
                val walk = image.leftmostLeaf()
                val block = walk.path.last().block
                val edited = walk.leaf.insert(newKey, FORMATTING_ID, body.toSeries())
                println("copy ${copy.name}: leaf block $block, ${walk.leaf.itemCount} items, free space ${walk.leaf.freeSpace} -> ${edited.itemCount} items, free space ${edited.freeSpace}")
                assertEquals(walk.leaf.freeSpace - body.size - ih40Bytes(image.keyBytes), edited.freeSpace)
                image.writeNode(block, edited)
                block
            }
            // reopened from the file: a new channel, a new volume, a new image
            onFile(copy, readOnly = true) { image ->
                val found = image.lookup(newKey)
                println("reopened copy: lookup $newKey found ${found.found} at ${found.position} of ${found.leaf.itemCount} items, path ${found.path.joinToString(" / ")}")
                assertTrue(found.found)
                assertEquals(2, found.position)
                assertEquals(3, found.leaf.itemCount)
                assertEquals(_l[23L, leafBlock], found.path.map { it.block })
                assertTrue(found.item!!.body.isAscii("item written by the m7 edit"))
                assertEquals(FORMATTING_ID, found.item!!.pluginId)
                assertTrue(image.lookup(key(41, Reiser4ItemType.STAT_DATA, 42)).found, "the stat-data item is still there")
                assertEquals(COMPOUND_DIR_ID, image.lookup(Reiser4Key.of(42, Reiser4ItemType.FILE_NAME, 0, 0, large = true)).item!!.pluginId)
            }
            // the copy differs from the original in the leaf block and nowhere else
            val was = path.readBytes()
            val now = copy.readBytes()
            assertEquals(was.size, now.size)
            val changed = (0 until was.size / 4096).filter { b -> !was.copyOfRange(b * 4096, b * 4096 + 4096).contentEquals(now.copyOfRange(b * 4096, b * 4096 + 4096)) }
            println("blocks that differ between the copy and the original: $changed of ${was.size / 4096}")
            assertEquals(_l[leafBlock.toInt()], changed)
            println("original sha256 before ${original}, after ${sha256(path)}; copy sha256 ${sha256(copy)}")
            assertEquals(original, sha256(path), "the original is untouched")
            assertTrue(sha256(copy) != original)
        } finally {
            copy.delete()
        }
    }

    /** The keys of the file's tree in walk order and then [added], sorted: what a walk after the edits must answer. */
    fun inOrder(was: List<Reiser4Key>, added: List<Reiser4Key>): List<String> = (was + added).sortedWith { a, b -> a.compareTo(b) }.map { it.toString() }

    /**
     * M9 on a COPY of the real file: four items of 1500 bytes go into the leaf (block 24, 3796 bytes free) through one transaction. The third does not
     * fit, so the leaf splits at the insertion point - the end - and the fresh leaf, the bitmap's first free block 25, holds it and the fourth. The parent,
     * the root (block 23), gets the pointer. Committed, reopened with replay: the walk reaches the two original keys and the four new ones in order, and
     * the blocks that differ from the original are the superblock, the bitmap, the two journal blocks, the root, the two leaves and the log.
     */
    @Test
    fun aLeafThatSplitsOnACopyOfTheRealFileIsCommittedAndEveryKeyIsFoundAfterReopeningAndTheOriginalIsUntouched() {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        val original = sha256(path)
        val copy = File.createTempFile("test.reiser4-m9-", ".img", path.parentFile)
        try {
            path.copyTo(copy, overwrite = true)
            val added = (0 until 4).map { key(0x1000L + it, Reiser4ItemType.BODY, 1) }
            val was = onFile(copy, readOnly = true) { image -> image.items(null).toList().map { it.key } }
            onFile(copy, readOnly = false) { image ->
                val tx = image.transaction()
                added.forEachIndexed { i, k -> image.insert(tx, k, 6, ByteArray(1500) { (i + it).toByte() }.toSeries()) }
                println("split copy: dirty blocks ${tx.dirty.view.toList()}, root now ${image.within(tx).root().itemCount} pointers")
                image.commit(tx)
            }
            onFile(copy, readOnly = true) { image ->
                val reopened = Reiser4Image.open(image.volume, replay = true)
                val journal = reopened.journal()
                val root = reopened.root()
                println("split copy reopened: flushes ${reopened.format.flushes}, free_blocks ${reopened.format.freeBlocks}, height ${reopened.format.treeHeight}, root ${root.itemCount} pointers -> ${root.items.view.map { it.body.u64le(0) }}")
                assertEquals(1L, reopened.format.flushes)
                assertTrue(journal.empty)
                assertEquals(2, root.itemCount)
                assertEquals(_l[24L, 25L], root.items.view.map { it.body.u64le(0) })
                assertEquals(inOrder(was, added), reopened.items(null).toList().map { it.key.toString() })
                for (k in added) assertTrue(reopened.lookup(k).found, "$k")
                assertEquals(8166L, reopened.format.freeBlocks)
                assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
                assertTrue(reopened.lookup(key(41, Reiser4ItemType.STAT_DATA, 42)).found, "the stat-data item is still there")
            }
            val changed = blocksDiffering(path, copy)
            println("blocks that differ between the split copy and the original: $changed of ${path.length() / 4096}")
            assertEquals(_l[17, 18, 19, 20, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32], changed)
            println("original sha256 before $original, after ${sha256(path)}; split copy sha256 ${sha256(copy)}")
            assertEquals(original, sha256(path))
            assertTrue(sha256(copy) != original)
        } finally {
            copy.delete()
        }
    }

    /**
     * The same copy, inserts until the root splits: each 1500-byte item that does not fit makes a leaf and a pointer to it, the level-2 root (block 23,
     * 4022 bytes free, 46 a pointer) fills, and the insert that does not fit it splits it. Both halves are level-2 nodes, a new root over them is level 3
     * with the minimum key's pointer to block 23 first, and format40 says height 3 and the new root's block. Committed and reopened: the walk reaches
     * every key.
     */
    @Test
    fun aRootThatSplitsOnACopyOfTheRealFileGrowsTheTreeAndEveryKeyIsFoundAfterReopeningAndTheOriginalIsUntouched() {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        val original = sha256(path)
        val copy = File.createTempFile("test.reiser4-m9-", ".img", path.parentFile)
        try {
            path.copyTo(copy, overwrite = true)
            val was = onFile(copy, readOnly = true) { image -> image.items(null).toList().map { it.key } }
            val added = mutableListOf<Reiser4Key>()
            onFile(copy, readOnly = false) { image ->
                val tx = image.transaction()
                while (image.within(tx).format.treeHeight < 3) {
                    val k = key(0x1000L + added.size, Reiser4ItemType.BODY, 1)
                    image.insert(tx, k, 6, ByteArray(1500) { (added.size + it).toByte() }.toSeries())
                    added.add(k)
                    check(added.size < 400) { "the tree did not grow in 400 inserts" }
                }
                println("grown copy: ${added.size} inserts, ${tx.dirty.size} dirty blocks, root block ${image.within(tx).format.rootBlock}")
                image.commit(tx)
            }
            onFile(copy, readOnly = true) { image ->
                val reopened = Reiser4Image.open(image.volume, replay = true)
                val root = reopened.root()
                println("grown copy reopened: flushes ${reopened.format.flushes}, height ${reopened.format.treeHeight}, root block ${reopened.format.rootBlock} level ${root.level} with ${root.itemCount} pointers, free_blocks ${reopened.format.freeBlocks}")
                assertEquals(3, reopened.format.treeHeight)
                assertEquals(3, root.level)
                assertEquals(2, root.itemCount)
                assertTrue(root.keyAt(0).bytes.toArray().all { it == 0.toByte() }, "the first pointer carries the minimum key")
                assertEquals(23L, root.items[0].body.u64le(0))
                assertEquals(1L, reopened.format.flushes)
                assertTrue(reopened.journal().empty)
                assertEquals(inOrder(was, added), reopened.items(null).toList().map { it.key.toString() })
                for (k in added) assertTrue(reopened.lookup(k).found, "$k")
                assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
            }
            println("original sha256 before $original, after ${sha256(path)}; grown copy sha256 ${sha256(copy)}")
            assertEquals(original, sha256(path))
            assertTrue(sha256(copy) != original)
        } finally {
            copy.delete()
        }
    }

    /**
     * M10 on a COPY of the real file: both items of the leaf (block 24, the stat-data and the directory) are removed through one transaction. The leaf is
     * the only child of the level-2 root, so carry_delete keeps the pointer and the leaf stays as an empty node. Committed, reopened with replay: the walk
     * reaches nothing, the tree is as high as it was, the bitmap is the original's block for block, and the original file's sha256 is unchanged.
     */
    @Test
    fun theItemsOfTheRootLeafRemovedOnACopyOfTheRealFileLeaveAnEmptyWalkAfterReopeningAndTheOriginalIsUntouched() {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        val original = sha256(path)
        val copy = File.createTempFile("test.reiser4-m10-", ".img", path.parentFile)
        try {
            path.copyTo(copy, overwrite = true)
            val was = onFile(copy, readOnly = true) { image -> image.items(null).toList().map { it.key } }
            assertEquals(2, was.size)
            onFile(copy, readOnly = false) { image ->
                val tx = image.transaction()
                for (k in was) image.remove(tx, k)
                println("emptied copy: dirty blocks ${tx.dirty.view.toList()}, root ${image.within(tx).root().items.view.map { it.body.u64le(0) }}")
                image.commit(tx)
            }
            onFile(copy, readOnly = true) { image ->
                val reopened = Reiser4Image.open(image.volume, replay = true)
                println("emptied copy reopened: flushes ${reopened.format.flushes}, height ${reopened.format.treeHeight}, free_blocks ${reopened.format.freeBlocks}, leaf items ${reopened.node(24, 1).itemCount}")
                assertEquals(1L, reopened.format.flushes)
                assertTrue(reopened.journal().empty)
                assertEquals(0, reopened.items(null).toList().size)
                for (k in was) assertTrue(!reopened.lookup(k).found, "$k")
                assertEquals(2, reopened.format.treeHeight)
                assertEquals(_l[24L], reopened.root().items.view.map { it.body.u64le(0) })
                assertEquals(0, reopened.node(24, 1).itemCount)
                assertEquals(8167L, reopened.format.freeBlocks)
                assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
            }
            println("original sha256 before $original, after ${sha256(path)}; emptied copy sha256 ${sha256(copy)}")
            assertEquals(original, sha256(path))
            assertTrue(sha256(copy) != original)
        } finally {
            copy.delete()
        }
    }

    /**
     * The grown copy of M9 (177 items of 1500 bytes: height 3, root block 114 over the level-2 node 23 and a fresh level-2 node) committed, then every
     * added item removed in a second transaction and committed again. Leaves empty and are dropped, thin ones move left, the fresh level-2 node empties
     * and goes, and the root left with one pointer above the twig level is killed: the tree is height 2 and block 23 is the root again. Every block the
     * growth allocated is free, so the bitmap block is the original's byte for byte, and the walk is the two original keys.
     */
    @Test
    fun aGrownCopyOfTheRealFileShrinksBackWhenEveryAddedItemIsRemovedAndTheBitmapIsTheOriginalsAgain() {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        val original = sha256(path)
        val copy = File.createTempFile("test.reiser4-m10-", ".img", path.parentFile)
        try {
            path.copyTo(copy, overwrite = true)
            val was = onFile(copy, readOnly = true) { image -> image.items(null).toList().map { it.key } }
            val bitmapWas = onFile(copy, readOnly = true) { image -> image.block(18).toArray() }
            val added = mutableListOf<Reiser4Key>()
            onFile(copy, readOnly = false) { image ->
                val tx = image.transaction()
                while (image.within(tx).format.treeHeight < 3) {
                    val k = key(0x1000L + added.size, Reiser4ItemType.BODY, 1)
                    image.insert(tx, k, 6, ByteArray(1500) { (added.size + it).toByte() }.toSeries())
                    added.add(k)
                    check(added.size < 400) { "the tree did not grow in 400 inserts" }
                }
                image.commit(tx)
            }
            onFile(copy, readOnly = true) { image ->
                val grown = Reiser4Image.open(image.volume, replay = true)
                assertEquals(3, grown.format.treeHeight)
                assertEquals(8077L, grown.format.freeBlocks)
            }
            onFile(copy, readOnly = false) { image ->
                val reopened = Reiser4Image.open(image.volume, replay = true)
                val tx = reopened.transaction()
                added.forEach { reopened.remove(tx, it) }
                val view = reopened.within(tx)
                println("shrunk copy: ${added.size} removes, dirty blocks ${tx.dirty.view.toList()}, height ${view.format.treeHeight}, root block ${view.format.rootBlock}, free_blocks ${view.format.freeBlocks}")
                reopened.commit(tx)
            }
            onFile(copy, readOnly = true) { image ->
                val reopened = Reiser4Image.open(image.volume, replay = true)
                println("shrunk copy reopened: flushes ${reopened.format.flushes}, height ${reopened.format.treeHeight}, root block ${reopened.format.rootBlock}, free_blocks ${reopened.format.freeBlocks}")
                assertEquals(2L, reopened.format.flushes)
                assertTrue(reopened.journal().empty)
                assertEquals(2, reopened.format.treeHeight)
                assertEquals(23L, reopened.format.rootBlock)
                assertEquals(was.map { it.toString() }, reopened.items(null).toList().map { it.key.toString() })
                for (k in added) assertTrue(!reopened.lookup(k).found, "$k")
                for (k in was) assertTrue(reopened.lookup(k).found, "$k")
                assertEquals(8167L, reopened.format.freeBlocks)
                assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
                assertTrue(bitmapWas.contentEquals(reopened.block(18).toArray()), "every block the growth took is free: the bitmap block is the original's")
            }
            println("original sha256 before $original, after ${sha256(path)}; shrunk copy sha256 ${sha256(copy)}")
            assertEquals(original, sha256(path))
        } finally {
            copy.delete()
        }
    }
}
