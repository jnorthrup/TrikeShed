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
 * A three-level tree of 64 blocks, hand-built (the real image has one root pointer and one leaf, which bisects
 * nothing): root 20 (level 3) -> twigs 21, 22 (level 2) -> leaves 23, 24 (under 21) and 25, 26 (under 22).
 * Twig 21 also holds an extent item between its two node pointers; the descent must pass over it.
 *
 *   root 20:  [1 -> 21] [30 -> 22]
 *   twig 21:  [1 -> 23] [extent 5] [10 -> 24]      twig 22:  [30 -> 25] [40 -> 26]
 *   leaf 23: 1 2 3     leaf 24: 10 12     leaf 25: 30 31     leaf 26: 40 45     (localities)
 */
class Reiser4TreeTest {
    private fun key(locality: Long) = Reiser4Key.of(locality, Reiser4ItemType.STAT_DATA, 1, 0, large = true)

    private fun pointer(locality: Long, block: Long) = NodeItem(key(locality), NODE_POINTER_ID, ByteArray(8).also { it.putLe(0, block, 8) })

    private fun leaf(vararg localities: Long) = localities.map { NodeItem(key(it), 0, "leaf-$it".encodeToByteArray()) }

    private fun node(level: Int, items: List<NodeItem>, kind: Reiser4NodeKind = Reiser4NodeKind.NODE40) = buildNode(kind, items, level, 4096, 32)

    private fun volume(twig21: List<NodeItem> = listOf(pointer(1, 23), NodeItem(Reiser4Key.of(5, Reiser4ItemType.BODY, 1, 0, large = true), 5, ByteArray(16)), pointer(10, 24)), nodePlugin: Int = 0, claimed: Long = 64): InMemoryVolume {
        val v = InMemoryVolume(4096, 64)
        val blocks = mapOf(
            16L to masterRecord(),
            17L to format40Record(nodePluginId = nodePlugin, rootBlock = 20, height = 3, blockCount = claimed),
            20L to node(3, listOf(pointer(1, 21), pointer(30, 22))),
            21L to node(2, twig21),
            22L to node(2, listOf(pointer(30, 25), pointer(40, 26))),
            23L to node(1, leaf(1, 2, 3)),
            24L to node(1, leaf(10, 12)),
            25L to node(1, leaf(30, 31)),
            26L to node(1, leaf(40, 45)),
            62L to node(1, leaf(7)), // a good leaf past the 60 blocks the short claim allows
        )
        runBlocking { for ((lba, bytes) in blocks) v.write(lba, ByteBuffer.wrap(bytes)) }
        return v
    }

    private fun image(v: InMemoryVolume = volume()) = runBlocking { Reiser4Image.open(v) }

    private fun at(r: Reiser4Lookup) = r.path.map { it.block to it.item }

    private fun localities(r: Reiser4Lookup) = r.range!!.let { listOf(it.a.locality, it.b.locality) }

    @Test
    fun theLeftmostWalkTakesTheFirstPointerOfEachLevel() {
        val r = runBlocking { image().leftmostLeaf() }
        assertEquals(listOf(20L to 0, 21L to 0, 23L to 0), at(r))
        assertEquals(listOf(3, 2, 1), r.path.map { it.level })
        assertEquals(listOf(1L, 3L), localities(r))
    }

    @Test
    fun aKeyIsFoundThroughTheBisectedPath() {
        val image = image()
        val a = runBlocking { image.lookup(key(12)) }
        assertTrue(a.found)
        assertEquals(listOf(20L to 0, 21L to 2, 24L to 1), at(a)) // past the extent: the pointer at item 2
        assertTrue(a.item!!.body.isAscii("leaf-12"))
        val b = runBlocking { image.lookup(key(45)) }
        assertEquals(listOf(20L to 1, 22L to 1, 26L to 1), at(b))
        assertTrue(b.item!!.body.isAscii("leaf-45"))
        val c = runBlocking { image.lookup(key(30)) }
        assertEquals(listOf(20L to 1, 22L to 0, 25L to 0), at(c)) // equal to a left delimiting key goes right
    }

    @Test
    fun aKeyAfterAnExtentFallsToThePointerBeforeIt() {
        val r = runBlocking { image().lookup(key(6)) } // 5 is the extent; the leaf is 23's
        assertEquals(listOf(20L to 0, 21L to 0, 23L to 3), at(r))
        assertTrue(!r.found)
        assertEquals(listOf(1L, 3L), localities(r))
    }

    @Test
    fun aKeyBetweenLeavesIsNotFoundAndTheLeafRangeIsAnswered() {
        val r = runBlocking { image().lookup(key(35)) }
        assertEquals(listOf(20L to 1, 22L to 0, 25L to 2), at(r))
        assertTrue(!r.found)
        assertEquals(listOf(30L, 31L), localities(r))
    }

    @Test
    fun theEndsOfTheTreeAreReachedWithoutAnError() {
        val image = image()
        val low = runBlocking { image.lookup(key(0)) }
        assertEquals(listOf(20L to 0, 21L to 0, 23L to 0), at(low))
        val high = runBlocking { image.lookup(Reiser4Key.of(Long.MAX_VALUE shr 4, Reiser4ItemType.BODY, 1, 0, large = true)) }
        assertEquals(listOf(20L to 1, 22L to 1, 26L to 2), at(high))
        assertTrue(!high.found)
    }

    @Test
    fun aPointerToTheWrongLevelIsRefused() {
        // twig 21's first pointer to block 22, a level-2 node where level 1 is due
        val image = image(volume(twig21 = listOf(pointer(1, 22), pointer(10, 24))))
        assertFailsWith<IllegalArgumentException> { runBlocking { image.leftmostLeaf() } }
    }

    @Test
    fun aPointerOutsideTheFilesystemIsRefused() {
        val image = image(volume(twig21 = listOf(pointer(1, 64), pointer(10, 24))))
        assertFailsWith<IllegalArgumentException> { runBlocking { image.leftmostLeaf() } }
    }

    @Test
    fun aPointerPastTheClaimedBlockCountIsRefusedThoughTheVolumeHoldsIt() {
        val image = image(volume(twig21 = listOf(pointer(1, 62), pointer(10, 24)), claimed = 60))
        assertFailsWith<IllegalArgumentException> { runBlocking { image.leftmostLeaf() } }
    }

    @Test
    fun aNodeOfAnotherPluginThanTheSuperblockNamesIsRefused() {
        val image = image(volume(nodePlugin = 1)) // format40 says node41; the blocks are node40
        assertFailsWith<IllegalArgumentException> { runBlocking { image.leftmostLeaf() } }
    }

    @Test
    fun aTwigWithNoNodePointerIsRefused() {
        val extentOnly = listOf(NodeItem(Reiser4Key.of(5, Reiser4ItemType.BODY, 1, 0, large = true), 5, ByteArray(16)))
        assertFailsWith<IllegalArgumentException> { runBlocking { image(volume(twig21 = extentOnly)).lookup(key(2)) } }
    }
}
