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

/**
 * The block write through the Volume and the in-memory transaction. The real file's write is Reiser4RealImageTest; here the real image's
 * blocks are the in-memory volume of Reiser4Fixture, and a format40 record with `flushes` 5 gives the generation.
 */
/** A Volume that says what was asked of it, in order; InMemoryVolume's sync is a no-op and could not show that one was made. */
class LoggedVolume(val inner: Volume) : Volume {
    val log = mutableListOf<String>()
    override val blockSize: Int get() = inner.blockSize
    override val capacity: Long get() = inner.capacity
    override suspend fun read(lba: Long, count: Int): ByteBuffer = inner.read(lba, count).also { log.add("read $lba $count") }
    override suspend fun write(lba: Long, data: ByteBuffer) {
        log.add("write $lba ${data.remaining()}")
        inner.write(lba, data)
    }
    override suspend fun sync() {
        log.add("sync")
        inner.sync()
    }
}

class Reiser4TransactionTest {
    val newKey = Reiser4Key.of(0xFFFF, Reiser4ItemType.BODY, 1, 0, large = true)

    fun refused(vararg parts: String, block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { block() }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
    }

    @Test
    fun anEditedLeafIsWrittenThroughTheVolumeAndFoundAfterReopening() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        val leaf = image.node(24, 1)
        val edited = leaf.insert(newKey, 6, "tail bytes".encodeToByteArray().toSeries())
        image.writeNode(24, edited)
        val reopened = Reiser4Image.open(volume)
        val found = reopened.lookup(newKey)
        println("in-memory volume, reopened: lookup $newKey found ${found.found} at ${found.position}, leaf ${found.leaf.itemCount} items, free space ${found.leaf.freeSpace}")
        assertTrue(found.found)
        assertTrue(found.item!!.body.isAscii("tail bytes"))
        assertEquals(3, found.leaf.itemCount)
        assertContentEquals(edited.bytes.toArray(), reopened.block(24).toArray())
        // only block 24 was written: the root above it is the bytes the image began with
        assertContentEquals(realRootNode(), reopened.block(23).toArray())
        // and the items that were there are still found
        assertTrue(reopened.lookup(Reiser4Key.of(41, Reiser4ItemType.STAT_DATA, 42, 0, large = true)).found)
    }

    @Test
    fun aBlockWriteIsOneVolumeWriteOfTheWholeBlockThenASync() = runBlocking {
        val volume = LoggedVolume(realVolume())
        val image = Reiser4Image.open(volume)
        volume.log.clear()
        image.writeBlock(24, ByteArray(4096) { 9 }.toSeries())
        println("volume calls for one block write: ${volume.log}")
        assertEquals(_l["write 24 4096", "sync"], volume.log)
        assertContentEquals(ByteArray(4096) { 9 }, image.block(24).toArray())
    }

    @Test
    fun aBlockWriteIsRefusedOutsideTheFilesystemOrOfTheWrongSizeOrNodePlugin() = runBlocking {
        val image = Reiser4Image.open(realVolume())
        val block = ByteArray(4096).toSeries()
        refused("block 8192 is outside the filesystem's 8192 blocks") { runBlocking { image.writeBlock(8192, block) } }
        refused("block -1") { runBlocking { image.writeBlock(-1, block) } }
        refused("block 24 is 4096 bytes, not 100") { runBlocking { image.writeBlock(24, ByteArray(100).toSeries()) } }
        val node41 = Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE41, _l["a"], size = 4096, keyBytes = Reiser4Key.LARGE_KEY_BYTES).toSeries(), Reiser4Key.LARGE_KEY_BYTES)
        refused("is not the superblock's node plugin 0") { runBlocking { image.writeNode(24, node41) } }
        val small = Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, _l["a"], size = 4096).toSeries(), Reiser4Key.KEY_BYTES)
        refused("keys are 24 bytes, the image's 32") { runBlocking { image.writeNode(24, small) } }
    }

    @Test
    fun aVolumeWriteIsWholeBlocksOnly() = runBlocking {
        val volume = InMemoryVolume(4096, 4)
        refused("is not whole blocks") { runBlocking { volume.writeBytes(100, ByteArray(4096)) } }
        refused("is not whole blocks") { runBlocking { volume.writeBytes(0, ByteArray(100)) } }
        refused("is not whole blocks") { runBlocking { volume.writeBytes(3 * 4096L, ByteArray(8192)) } }
        volume.writeBytes(4096, ByteArray(4096) { 7 })
        assertContentEquals(ByteArray(4096) { 7 }, volume.readBytes(4096, 4096))
    }

    @Test
    fun aTransactionIsTheDirtyBlocksAndTheNextSuperblockGeneration() = runBlocking {
        val image = Reiser4Image.open(superVolume(masterRecord(), format40Record(blockCount = 64), 64))
        assertEquals(5L, image.format.flushes)
        val t = image.transaction()
        assertEquals(6L, t.generation)
        assertEquals(0, t.dirty.size)
        val a = ByteArray(4096) { 1 }.toSeries()
        val b = ByteArray(4096) { 2 }.toSeries()
        t.capture(30, a).capture(10, a).capture(20, a).capture(30, b)
        println("transaction: generation ${t.generation}, dirty ${t.dirty.view.toList()}")
        assertEquals(_l[10L, 20L, 30L], t.dirty.view.toList())
        assertEquals(2, t.blocks[30]!![0].toInt(), "a block dirtied twice is its last image")
        refused("block 64 is outside the filesystem's 64 blocks") { t.capture(64, a) }
        refused("block 5 is 4096 bytes, not 10") { t.capture(5, ByteArray(10).toSeries()) }
        assertEquals(_l[10L, 20L, 30L], t.dirty.view.toList(), "a refused capture dirties nothing")
    }

    @Test
    fun theRealImageStartsAtGenerationOne() = runBlocking {
        val t = Reiser4Image.open(realVolume()).transaction()
        println("real image: format40 flushes ${Reiser4Image.open(realVolume()).format.flushes}, next generation ${t.generation}")
        assertEquals(1L, t.generation)
        assertEquals(8192L, t.blockCount)
    }
}
