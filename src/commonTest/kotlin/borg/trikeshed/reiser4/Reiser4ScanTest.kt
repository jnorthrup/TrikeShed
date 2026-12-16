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
 * The range scan over a hand-built three-level tree of 64 blocks (the real image has one leaf, which crosses nothing):
 * root 20 (level 3) -> twigs 21, 22 (level 2) -> leaves 23, 24 (under 21) and 25, 26 (under 22). Twig 21 also holds an
 * extent item between its two node pointers, which the scan answers in its place.
 *
 *   root 20:  [1 -> 21] [30 -> 22]
 *   twig 21:  [1 -> 23] [extent 5] [10 -> 24]      twig 22:  [30 -> 25] [40 -> 26]
 *   leaf 23: 1 2 3     leaf 24: 10 12     leaf 25: 30 31     leaf 26: 40 45     (localities)
 */
class Reiser4ScanTest {
    fun key(locality: Long) = Reiser4Key.of(locality, Reiser4ItemType.STAT_DATA, 1, 0, large = true)

    fun extentKey(locality: Long) = Reiser4Key.of(locality, Reiser4ItemType.BODY, 1, 0, large = true)

    fun pointer(locality: Long, block: Long) = NodeItem(key(locality), NODE_POINTER_ID, ByteArray(8).also { it.putLe(0, block, 8) })

    fun leaf(vararg localities: Long) = localities.map { NodeItem(key(it), 0, "leaf-$it".encodeToByteArray()) }

    fun node(level: Int, items: List<NodeItem>) = buildNode(Reiser4NodeKind.NODE40, items, level, 4096, 32)

    fun volume(): InMemoryVolume {
        val v = InMemoryVolume(4096, 64)
        val blocks = mapOf(
            16L to masterRecord(),
            17L to format40Record(nodePluginId = 0, rootBlock = 20, height = 3, blockCount = 64),
            20L to node(3, _l[pointer(1, 21), pointer(30, 22)]),
            21L to node(2, _l[pointer(1, 23), NodeItem(extentKey(5), EXTENT_POINTER_ID, ByteArray(16)), pointer(10, 24)]),
            22L to node(2, _l[pointer(30, 25), pointer(40, 26)]),
            23L to node(1, leaf(1, 2, 3)),
            24L to node(1, leaf(10, 12)),
            25L to node(1, leaf(30, 31)),
            26L to node(1, leaf(40, 45)),
        )
        runBlocking { for ((lba, bytes) in blocks) v.write(lba, ByteBuffer.wrap(bytes)) }
        return v
    }

    val image = runBlocking { Reiser4Image.open(volume()) }

    fun scan(from: Reiser4Key?, count: Int): List<Long> = (runBlocking { image.scan(from, count) } α { it.key.locality }).toList()

    @Test
    fun theWholeTreeIsWalkedInKeyOrderAcrossLeavesAndTwigs() {
        assertEquals(_l[1L, 2L, 3L, 5L, 10L, 12L, 30L, 31L, 40L, 45L], scan(null, 100))
        val all = runBlocking { image.scan(null, 100) }
        for (i in 1 until all.size) assertTrue(all[i - 1].key.compareTo(all[i].key) < 0, "item $i is not above item ${i - 1}")
    }

    @Test
    fun aScanStopsAtItsCountAcrossLeafAndTwigBoundaries() {
        assertEquals(_l[1L, 2L, 3L], scan(null, 3)) // exactly the first leaf
        assertEquals(_l[1L, 2L, 3L, 5L], scan(null, 4)) // the fourth is the twig's extent item
        assertEquals(_l[1L, 2L, 3L, 5L, 10L, 12L], scan(null, 6)) // the second leaf, whole
        assertEquals(_l[1L, 2L, 3L, 5L, 10L, 12L, 30L], scan(null, 7)) // across the twig boundary into the next twig's leaf
        assertEquals(_l[1L], scan(null, 1))
    }

    @Test
    fun aScanFromAKeyStartsAtTheFirstItemNotBelowIt() {
        assertEquals(_l[3L, 5L, 10L], scan(key(3), 3)) // an equal key is included
        assertEquals(_l[5L, 10L], scan(key(4), 2)) // between two leaves: the twig's extent is next
        assertEquals(_l[10L, 12L], scan(key(6), 2)) // past the extent: the next leaf
        assertEquals(_l[5L, 10L], scan(extentKey(5), 2)) // the extent's own key
        assertEquals(_l[12L, 30L, 31L], scan(key(11), 3)) // from the middle of a leaf's gap, across twigs
        assertEquals(_l[12L, 30L], scan(key(12), 2))
        assertEquals(_l[31L, 40L, 45L], scan(key(31), 5)) // across the root's pointers, to the end
        assertEquals(_l[1L, 2L], scan(key(0), 2)) // below the first key
        assertEquals(_l[1L, 2L, 3L, 5L, 10L, 12L, 30L, 31L, 40L, 45L], scan(key(0), 99))
    }

    @Test
    fun aScanPastTheEndAnswersNothing() {
        assertEquals(0, scan(key(46), 5).size)
        assertEquals(0, scan(null, 0).size)
        assertEquals(0, scan(key(3), 0).size)
    }

    @Test
    fun theItemsAreTheNodesOwnSlices() {
        val r = runBlocking { image.scan(key(12), 2) }
        assertTrue(r[0].body.isAscii("leaf-12"))
        assertTrue(r[1].body.isAscii("leaf-30"))
        assertEquals(0, r[0].pluginId)
    }

    @Test
    fun aNegativeCountOrAKeyOfTheOtherWidthIsRefused() {
        assertFailsWith<IllegalArgumentException> { scan(null, -1) }
        assertFailsWith<IllegalArgumentException> { scan(Reiser4Key.of(1, Reiser4ItemType.STAT_DATA, 1, 0), 3) }
    }

    @Test
    fun theRealImagesLeafHoldsTwoItemsAndTheScanStopsAtTheCount() {
        val real = runBlocking { Reiser4Image.open(realVolume()) }
        val all = runBlocking { real.scan(null, 10) }
        println("real scan: " + (all α { "${it.key} plugin ${it.pluginId} ${it.body.size} bytes" }).view.joinToString("; "))
        assertEquals(2, all.size)
        assertEquals(_l[0, 2], (all α { it.pluginId }).toList()) // static stat-data, compound directory
        assertEquals(_l[94, 102], (all α { it.body.size }).toList())
        assertEquals(1, runBlocking { real.scan(null, 1) }.size)
        assertEquals(1, runBlocking { real.scan(Reiser4Key.of(42, Reiser4ItemType.FILE_NAME, 0, 0, large = true), 5) }.size)
        assertEquals(0, runBlocking { real.scan(Reiser4Key.of(43, Reiser4ItemType.STAT_DATA, 1, 0, large = true), 5) }.size)
    }
}
