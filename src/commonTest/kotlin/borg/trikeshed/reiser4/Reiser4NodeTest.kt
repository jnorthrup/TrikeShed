package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le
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
        val n = Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies, level = 2).toSeries(), 24)
        assertEquals(Reiser4NodeKind.NODE40, n.kind)
        assertEquals(2, n.level)
        assertEquals(3, n.itemCount)
        assertEquals(28 + 5 + 11 + 1, n.freeSpaceStart)
        assertEquals(512 - n.freeSpaceStart - 3 * ih40Bytes(24), n.freeSpace)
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
        val n = Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE41, bodies).toSeries(), 24)
        assertEquals(Reiser4NodeKind.NODE41, n.kind)
        assertEquals(n.computedCsum, n.csum)
        assertEquals(3, n.itemCount)
        assertEquals(1, n.level)
        assertEquals(32, n.items[0].offset)
        for ((i, body) in bodies.withIndex()) assertTrue(n.items[i].body.isAscii(body), "item $i")
    }

    @Test
    fun anItemIsASliceOfTheNodeNotACopy() {
        val raw = nodeRecord(Reiser4NodeKind.NODE40, bodies)
        val n = Reiser4Node.parse(raw.toSeries(), 24)
        raw[28] = 'Z'.code.toByte()
        assertEquals('Z'.code.toByte(), n.items[0].body[0])
    }

    @Test
    fun anEmptyNodeHasNoItems() {
        val n = Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, emptyList()).toSeries(), 24)
        assertEquals(0, n.itemCount)
        assertEquals(0, n.items.size)
    }

    @Test
    fun aCountLargerThanTheBytesIsRefused() {
        val raw = nodeRecord(Reiser4NodeKind.NODE40, bodies).also { it.putLe(2, 0xffff, 2) }
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(raw.toSeries(), 24) }
        val tight = nodeRecord(Reiser4NodeKind.NODE40, bodies).also { it.putLe(2, ((512 - 28) / ih40Bytes(24) + 1).toLong(), 2) }
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(tight.toSeries(), 24) }
    }

    @Test
    fun aWrongMagicOrPluginIdOrShortNodeIsRefused() {
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies).also { it.putLe(8, 1, 4) }.toSeries(), 24) }
        // node40's magic under node41's plugin id
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies).also { it.putLe(0, 1, 2) }.toSeries(), 24) }
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies).copyOf(20).toSeries(), 24) }
    }

    @Test
    fun anItemTableOutOfOrderIsRefused() {
        val raw = nodeRecord(Reiser4NodeKind.NODE40, bodies)
        raw.putLe(ih40At(512, 1, 24) + 24, 20, 2)
        assertFailsWith<IllegalArgumentException> { Reiser4Node.parse(raw.toSeries(), 24) }
    }

    @Test
    fun aLargeKeyNodeHasThirtyEightByteItemHeaders() {
        val n = Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies, keyBytes = 32).toSeries(), 32)
        assertEquals(3, n.itemCount)
        assertEquals(512 - n.freeSpaceStart - 3 * 38, n.freeSpace)
        for ((i, body) in bodies.withIndex()) {
            assertTrue(n.items[i].key.large)
            assertEquals(100L + i, n.items[i].key.objectId)
            assertTrue(n.items[i].body.isAscii(body), "item $i")
        }
        // read with the wrong width the table is not the one written: refused or different, never the same items
        val wrong = runCatching { Reiser4Node.parse(nodeRecord(Reiser4NodeKind.NODE40, bodies, keyBytes = 32).toSeries(), 24).items[0].key.objectId }
        assertTrue(wrong.isFailure || wrong.getOrNull() != 100L)
    }

    @Test
    fun aNode41ChecksumIsVerifiedOnParse() {
        val good = hex(NODE41_EMPTY)
        val n = Reiser4Node.parse(good.toSeries(), 32)
        assertEquals(0xe8bd7815L, n.csum) // from a Python crc32c of the header, less the csum field, and the body
        assertEquals(0xe8bd7815L, n.computedCsum)
        for (at in listOf(5, 28, 40)) { // a header byte, the stored csum, a body byte
            val bad = good.copyOf().also { it[at] = (it[at] + 1).toByte() }
            assertFailsWith<IllegalArgumentException>("byte $at") { Reiser4Node.parse(bad.toSeries(), 32) }
        }
    }

    @Test
    fun theRootNodeOfARealMkfsImageReads() {
        val sb = Reiser4Format40Super.parse(realFormat40().toSeries())
        val n = Reiser4Node.parse(realRootNode().toSeries(), Reiser4Key.LARGE_KEY_BYTES)
        assertEquals(Reiser4NodeKind.NODE40, n.kind)
        assertEquals(sb.treeHeight, n.level) // the root is the numerically largest level
        assertEquals(sb.mkfsId, n.mkfsId)
        assertEquals(1, n.itemCount)
        assertEquals(36, n.freeSpaceStart)
        assertEquals(4096 - 36 - 38, n.freeSpace) // free_space is what the table's 38 bytes leave: the size says the key is 32
        val item = n.items[0]
        assertTrue(item.key.large)
        assertEquals(41L, item.key.locality)
        assertEquals(Reiser4ItemType.STAT_DATA, item.key.type)
        assertEquals(42L, item.key.objectId)
        assertEquals(0L, item.key.offset)
        assertEquals(NODE_POINTER_ID, item.pluginId)
        assertEquals(28, item.offset)
        assertEquals(8, item.body.size) // a node pointer: one d64 block number
        assertEquals(24L, item.body.u64le(0))
    }

    @Test
    fun theLeafOfARealMkfsImageReads() {
        val n = Reiser4Node.parse(realLeaf().toSeries(), Reiser4Key.LARGE_KEY_BYTES)
        assertEquals(1, n.level)
        assertEquals(2, n.itemCount)
        assertEquals(4096 - 224 - 2 * 38, n.freeSpace)
        val stat = n.items[0]
        assertEquals(41L, stat.key.locality)
        assertEquals(Reiser4ItemType.STAT_DATA, stat.key.type)
        assertEquals(42L, stat.key.objectId)
        assertEquals(0, stat.pluginId) // STATIC_STAT_DATA_ID
        assertEquals(94, stat.body.size)
        val dir = n.items[1]
        assertEquals(42L, dir.key.locality)
        assertEquals(Reiser4ItemType.FILE_NAME, dir.key.type)
        assertEquals(2, dir.pluginId) // COMPOUND_DIR_ID
        assertEquals(102, dir.body.size)
        assertEquals(122, dir.offset)
    }
}
