package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real image's blocks (cut from test.reiser4, see Reiser4Fixture) read through a Volume, not a Series. */
class Reiser4ImageTest {
    private fun image() = runBlocking { Reiser4Image.open(realVolume()) }

    private fun key(locality: Long, type: Reiser4ItemType, objectId: Long, offset: Long = 0) = Reiser4Key.of(locality, type, objectId, offset, large = true)

    private fun assertSameKey(expected: Reiser4Key, actual: Reiser4Key) = assertEquals(0, expected.compareTo(actual), "expected $expected, was $actual")

    private fun show(what: String, r: Reiser4Lookup) {
        println("$what: path ${r.path.joinToString(" / ")}; ${if (r.found) "found at ${r.position}" else "not found, would sit at ${r.position}"}; leaf range ${r.range?.a} .. ${r.range?.b}")
    }

    @Test
    fun theSuperblocksReadThroughAVolume() {
        val image = image()
        assertEquals(4096, image.blockSize)
        assertEquals(8192L, image.format.blockCount)
        assertEquals(23L, image.format.rootBlock)
        assertEquals(2, image.format.treeHeight)
        assertEquals(2L, image.format.version)
        assertTrue(image.format.largeKeys)
        assertEquals(Reiser4Key.LARGE_KEY_BYTES, image.keyBytes)
    }

    @Test
    fun aWalkFromTheRootReachesTheLeaf() {
        val r = runBlocking { image().leftmostLeaf() }
        println("leftmost walk: path ${r.path.joinToString(" / ")}; leaf range ${r.range?.a} .. ${r.range?.b}")
        assertEquals(listOf("block 23 level 2 item 0", "block 24 level 1 item 0"), r.path.map { it.toString() })
        assertEquals(2, r.leaf.itemCount)
        assertSameKey(key(41, Reiser4ItemType.STAT_DATA, 42), r.range!!.a)
        assertSameKey(key(42, Reiser4ItemType.FILE_NAME, 0), r.range!!.b)
    }

    @Test
    fun theFirstKeysOfTheLeafAreFound() {
        val image = image()
        val stat = runBlocking { image.lookup(key(41, Reiser4ItemType.STAT_DATA, 42)) }
        show("stat-data of object 42", stat)
        assertTrue(stat.found)
        assertEquals(0, stat.position)
        assertEquals(94, stat.item!!.body.size)
        val dir = runBlocking { image.lookup(key(42, Reiser4ItemType.FILE_NAME, 0)) }
        show("directory item", dir)
        assertEquals(1, dir.position)
        assertEquals(COMPOUND_DIR, dir.item!!.pluginId)
    }

    @Test
    fun aKeyThatCannotExistIsNotFoundAndTheLeafRangeIsAnswered() {
        val image = image()
        val cases = listOf(
            Triple("locality 0xFFFF", key(0xFFFF, Reiser4ItemType.BODY, 1), 2),
            Triple("between the two items", key(41, Reiser4ItemType.BODY, 42), 1),
            Triple("below the first key (the brief's (0:0:42:0))", key(0, Reiser4ItemType.FILE_NAME, 42), 0),
        )
        for ((what, target, position) in cases) {
            val r = runBlocking { image.lookup(target) }
            show(what, r)
            assertTrue(!r.found, what)
            assertNull(r.item, what)
            assertEquals(position, r.position, what)
            assertNotNull(r.range, what)
            assertSameKey(key(41, Reiser4ItemType.STAT_DATA, 42), r.range!!.a)
            assertSameKey(key(42, Reiser4ItemType.FILE_NAME, 0), r.range!!.b)
            assertEquals(listOf(23L, 24L), r.path.map { it.block })
        }
    }

    @Test
    fun aVolumeOfAnotherBlockSizeReadsTheSame() {
        val flat = ByteArray(8192 * 4096)
        for ((lba, bytes) in listOf(16 to realMaster(), 17 to realFormat40(), 23 to realRootNode(), 24 to realLeaf())) bytes.copyInto(flat, lba * 4096)
        // 512: a filesystem block is eight volume blocks; 8192: format40's block 17 starts half way into a volume block
        for (volumeBlock in listOf(512, 8192)) {
            val v = InMemoryVolume(volumeBlock, flat.size.toLong() / volumeBlock)
            runBlocking { v.write(0, ByteBuffer.wrap(flat)) }
            val image = runBlocking { Reiser4Image.open(v) }
            assertEquals(23L, image.format.rootBlock, "volume block $volumeBlock")
            val r = runBlocking { image.lookup(key(42, Reiser4ItemType.FILE_NAME, 0)) }
            assertTrue(r.found, "volume block $volumeBlock")
            assertEquals(listOf(23L, 24L), r.path.map { it.block })
        }
    }

    @Test
    fun aTargetOfTheWrongWidthIsRefused() {
        assertFailsWith<IllegalArgumentException> { runBlocking { image().lookup(Reiser4Key.of(41, Reiser4ItemType.STAT_DATA, 42, 0)) } }
    }

    @Test
    fun aVolumeSmallerThanTheFilesystemIsRefused() {
        val small = superVolume(realMaster(), realFormat40(), blocks = 100)
        assertFailsWith<IllegalArgumentException> { runBlocking { Reiser4Image.open(small) } }
    }

    @Test
    fun aBadMasterThroughAVolumeIsRefused() {
        val v = superVolume(masterRecord(magic = "ReIsEr5"), realFormat40(), blocks = 8192)
        assertFailsWith<IllegalArgumentException> { runBlocking { Reiser4Image.open(v) } }
    }

    private companion object {
        const val COMPOUND_DIR = 2
    }
}
