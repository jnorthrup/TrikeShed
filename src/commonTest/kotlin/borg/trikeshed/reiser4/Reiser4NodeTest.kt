package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Reiser4NodeTest {
    private val bodies = listOf("alpha", "bravo-bravo", "c")

    @Test
    fun aNode40HeaderAndItemsRead() {
        val n = Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies, level = 2).toSeries())
        assertEquals(Reiser4NodeKind.NODE40, n.kind)
        assertEquals(2, n.level)
        assertEquals(3, n.itemCount)
        assertEquals(28 + 5 + 11 + 1, n.freeSpaceStart)
        assertEquals(512 - n.freeSpaceStart - 3 * IH40_BYTES, n.freeSpace)
        assertEquals(0xbeefL, n.mkfsId)
        assertEquals(9L, n.flushId)
        assertNull(n.csum)
        for ((i, body) in bodies.withIndex()) {
            val item = n.items[i]
            assertEquals(i.toLong(), item.key.locality)
            assertEquals(Reiser4ItemType.BODY, item.key.type)
            assertEquals(100L + i, item.key.objectId)
            assertEquals(7 + i, item.pluginId)
            assertTrue(item.body.isAscii(body), "item $i")
        }
    }

    @Test
    fun aNode41HasAChecksumAndAWiderHeader() {
        val n = Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE41, bodies).toSeries())
        assertEquals(Reiser4NodeKind.NODE41, n.kind)
        assertEquals(0x1234abcdL, n.csum)
        assertEquals(3, n.itemCount)
        assertEquals(1, n.level)
        assertEquals(32, n.items[0].offset)
        for ((i, body) in bodies.withIndex()) assertTrue(n.items[i].body.isAscii(body), "item $i")
    }

    @Test
    fun anItemIsASliceOfTheNodeNotACopy() {
        val raw = nodeRecord(Reiser4NodeKind.NODE40, bodies)
        val n = Reiser4Node.parse(raw.toSeries())
        raw[28] = 'Z'.code.toByte()
        assertEquals('Z'.code.toByte(), n.items[0].body[0])
    }

    @Test
    fun anEmptyNodeHasNoItems() {
        val n = Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, emptyList()).toSeries())
        assertEquals(0, n.itemCount)
        assertEquals(0, n.items.size)
    }

    @Test
    fun aCountLargerThanTheBytesIsRefused() {
        val raw = nodeRecord(Reiser4NodeKind.NODE40, bodies).also { it.putLe(2, 0xffff, 2) }
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(raw.toSeries()) }
        val tight = nodeRecord(Reiser4NodeKind.NODE40, bodies).also { it.putLe(2, ((512 - 28) / IH40_BYTES + 1).toLong(), 2) }
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(tight.toSeries()) }
    }

    @Test
    fun aWrongMagicOrPluginIdOrShortNodeIsRefused() {
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies).also { it.putLe(8, 1, 4) }.toSeries()) }
        // node40's magic under node41's plugin id
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies).also { it.putLe(0, 1, 2) }.toSeries()) }
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies).copyOf(20).toSeries()) }
    }

    @Test
    fun anItemTableOutOfOrderIsRefused() {
        val raw = nodeRecord(Reiser4NodeKind.NODE40, bodies)
        raw.putLe(ih40At(512, 1) + IH40_OFFSET, 20, 2)
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(raw.toSeries()) }
    }

    @Test
    fun theRootNodeOfARealMkfsImageReads() {
        val sb = Reiser4Format40Super.parse(realFormat40().toSeries())
        val n = Reiser4Node.parse(realRootNode().toSeries())
        assertEquals(Reiser4NodeKind.NODE40, n.kind)
        assertEquals(sb.treeHeight, n.level) // the root is the numerically largest level
        assertEquals(sb.mkfsId, n.mkfsId)
        assertEquals(1, n.itemCount)
        assertEquals(36, n.freeSpaceStart)
        // mkfs wrote 4022, 8 less than blocksize - free_space_start - table: free_space is the header's own count, not derived
        assertEquals(4022, n.freeSpace)
        val item = n.items[0]
        assertEquals(0L, item.key.locality)
        assertEquals(42L, item.key.objectId) // the root directory's objectid
        assertEquals(0L, item.key.offset)
        assertEquals(3, item.pluginId)
        assertEquals(28, item.offset)
        assertEquals(8, item.body.size) // a node pointer: one d64 block number
        assertEquals(24L, item.body.u64le(0))
    }
}
