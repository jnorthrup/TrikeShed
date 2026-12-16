package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The node edit primitives (node40.c create_item_node40, compact; node41 the same with a 32-byte header). The oracle for an insert is
 * [buildNode], written from the layout and not from the edit: an insert leaves no stale byte, so the edited block IS the block built
 * from the edited item list - header, offsets, table and, for a node41, a checksum from an independent bitwise crc32c. A remove leaves
 * the bytes of the gap in the free space, as the C's memmove does, so only the header, the bodies and the table are compared.
 */
class Reiser4NodeEditTest {
    val kinds = _l[Reiser4NodeKind.NODE40, Reiser4NodeKind.NODE41]
    val ih = ih40Bytes(Reiser4Key.KEY_BYTES)

    fun key(locality: Long, objectId: Long) = Reiser4Key.of(locality, Reiser4ItemType.BODY, objectId, 0)

    fun item(locality: Long, objectId: Long, plugin: Int, body: String) = NodeItem(key(locality, objectId), plugin, body.encodeToByteArray())

    /** The three items of [nodeRecord]: keys (i, 100 + i), item plugin 7 + i. */
    val three = _l[item(0, 100, 7, "alpha"), item(1, 101, 8, "bravo-bravo"), item(2, 102, 9, "c")]

    fun built(kind: Reiser4NodeKind, items: List<NodeItem>, size: Int = 512) = buildNode(kind, items, 1, size, Reiser4Key.KEY_BYTES)

    fun parsed(bytes: ByteArray) = Reiser4Node.parse(bytes.toSeries(), Reiser4Key.KEY_BYTES)

    fun refused(vararg parts: String, block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { block() }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
    }

    /** What the checksum field must hold: an independent bitwise crc32c of the node40 header and the block past the node41 header. */
    fun independentCsum(block: ByteArray) = crc32cRaw(block.copyOfRange(0, 28) + block.copyOfRange(32, block.size))

    @Test
    fun anInsertIsReadableByKeyItsBytesRoundTripAndTheFreeSpaceIsTheCArithmetic() {
        for (kind in kinds) for (newKey in _l[key(0, 99), key(1, 100), key(5, 1)]) {
            val before = parsed(built(kind, three))
            val new = NodeItem(newKey, 12, "inserted!".encodeToByteArray())
            val after = before.insert(newKey, 12, new.body.toSeries())
            val pos = before.bisect(newKey, past = false)
            // readable by key, bytes and plugin id as given
            val found = after.items[after.bisect(newKey, past = false)]
            assertEquals(0, found.key.compareTo(newKey))
            assertTrue(found.body.isAscii("inserted!"), "$kind $newKey")
            assertEquals(12, found.pluginId)
            assertEquals(pos, after.bisect(newKey, past = false))
            // create_item_node40: free_space -= length + sizeof(item_header40); free_space_start += length; nr_items += 1
            assertEquals(before.freeSpace - 9 - ih, after.freeSpace, "$kind $newKey free space")
            assertEquals(before.freeSpaceStart + 9, after.freeSpaceStart)
            assertEquals(before.itemCount + 1, after.itemCount)
            // the whole block is the one built from the edited item list: offsets, table, header, checksum
            val expected = three.toMutableList().also { it.add(pos, new) }
            assertContentEquals(built(kind, expected), after.bytes.toArray(), "$kind $newKey")
            assertEquals(512 - after.freeSpaceStart - after.itemCount * ih, after.freeSpace)
            if (kind == Reiser4NodeKind.NODE41) assertEquals(independentCsum(after.bytes.toArray()), after.csum)
        }
    }

    @Test
    fun anInsertWritesTheItemsFlagsWhereTheTableKeepsThem() {
        for (kind in kinds) {
            val after = parsed(built(kind, three)).insert(key(1, 100), 12, "inserted!".encodeToByteArray().toSeries(), flags = 0x0102)
            assertEquals(0x0102, after.items[1].flags)
            assertEquals(0, after.items[0].flags)
            assertEquals(0, after.items[2].flags)
            assertEquals(12, after.items[1].pluginId)
        }
    }

    @Test
    fun anInsertDoesNotTouchTheNodeItEditedOrTheHeaderFieldsTheCDoesNotSet() {
        for (kind in kinds) {
            val raw = built(kind, three)
            val before = parsed(raw)
            val copy = raw.copyOf()
            val after = before.insert(key(1, 100), 12, "inserted!".encodeToByteArray().toSeries())
            assertContentEquals(copy, raw, "the node the edit read is unchanged")
            assertEquals(before.kind, after.kind)
            assertEquals(before.level, after.level)
            assertEquals(before.mkfsId, after.mkfsId)
            assertEquals(before.flushId, after.flushId)
            assertEquals(before.flags, after.flags)
        }
    }

    @Test
    fun anInsertIntoAnEmptyNodeTakesTheFirstBytesAfterTheHeader() {
        for (kind in kinds) {
            val after = parsed(built(kind, three.subList(0, 0))).insert(key(3, 3), 5, "xyz".encodeToByteArray().toSeries())
            assertEquals(1, after.itemCount)
            assertEquals(kind.headerBytes, after.offsetOf(0))
            assertContentEquals(built(kind, _l[item(3, 3, 5, "xyz")]), after.bytes.toArray())
        }
    }

    @Test
    fun anInsertThatDoesNotFitIsRefusedNamingTheSizes() {
        // 128 bytes: header 28, one 39-byte item, its 30-byte table slot: free space 31 = one more byte of body and its slot
        val full = parsed(built(Reiser4NodeKind.NODE40, _l[item(0, 1, 7, "x".repeat(39))], 128))
        assertEquals(31, full.freeSpace)
        refused("32 bytes", "2 body + 30 table", "free space 31", "node of 128 bytes") { full.insert(key(0, 2), 7, "ab".encodeToByteArray().toSeries()) }
        val exact = full.insert(key(0, 2), 7, "a".encodeToByteArray().toSeries())
        assertEquals(0, exact.freeSpace)
        assertEquals(2, exact.itemCount)
        refused("31 bytes", "1 body + 30 table", "free space 0", "node of 128 bytes") { exact.insert(key(0, 3), 7, "a".encodeToByteArray().toSeries()) }
        // a node41's header is four bytes wider, and the message says it in the free space it names
        val full41 = parsed(built(Reiser4NodeKind.NODE41, _l[item(0, 1, 7, "x".repeat(39))], 128))
        assertEquals(27, full41.freeSpace)
        refused("31 bytes", "free space 27", "node of 128 bytes") { full41.insert(key(0, 2), 7, "a".encodeToByteArray().toSeries()) }
    }

    @Test
    fun anInsertThatIsNotAnItemIsRefused() {
        val node = parsed(built(Reiser4NodeKind.NODE40, three))
        refused("already in the node, at item 1") { node.insert(key(1, 101), 7, "dup".encodeToByteArray().toSeries()) }
        refused("at least one byte") { node.insert(key(9, 9), 7, emptySeriesOf()) }
        refused("keys are 24 bytes", "32") { node.insert(Reiser4Key.of(9, Reiser4ItemType.BODY, 9, 0, large = true), 7, "a".encodeToByteArray().toSeries()) }
        refused("d16") { node.insert(key(9, 9), 0x10000, "a".encodeToByteArray().toSeries()) }
    }

    @Test
    fun aRemoveKeepsTheOthersInOrderAndFreesExactlyTheirTableAndBody() {
        for (kind in kinds) for (pos in 0 until 3) {
            val before = parsed(built(kind, three))
            val gone = three[pos].body.size
            val after = before.remove(pos)
            val rest = three.toMutableList().also { it.removeAt(pos) }
            // compact: free_space += freed + sizeof(item_header40); free_space_start -= freed; nr_items -= 1
            assertEquals(before.freeSpace + gone + ih, after.freeSpace, "$kind remove $pos")
            assertEquals(before.freeSpaceStart - gone, after.freeSpaceStart)
            assertEquals(2, after.itemCount)
            for ((i, kept) in rest.withIndex()) {
                assertEquals(0, after.keyAt(i).compareTo(kept.key), "$kind remove $pos item $i key")
                assertEquals(kept.pluginId, after.pluginIdAt(i))
                assertTrue(after.items[i].body.isAscii(kept.body.decodeToString()), "$kind remove $pos item $i body")
            }
            // header, bodies and table are the built node's; the gap's bytes stay in the free space as the C leaves them
            val expected = built(kind, rest)
            val actual = after.bytes.toArray()
            val head = 28
            assertContentEquals(expected.copyOfRange(0, head), actual.copyOfRange(0, head), "$kind remove $pos header")
            assertContentEquals(expected.copyOfRange(kind.headerBytes, after.freeSpaceStart), actual.copyOfRange(kind.headerBytes, after.freeSpaceStart), "$kind remove $pos bodies")
            val table = 512 - 2 * ih
            assertContentEquals(expected.copyOfRange(table, 512), actual.copyOfRange(table, 512), "$kind remove $pos table")
            assertEquals(512 - after.freeSpaceStart - after.itemCount * ih, after.freeSpace)
            if (kind == Reiser4NodeKind.NODE41) assertEquals(independentCsum(actual), after.csum)
        }
    }

    @Test
    fun aRemoveOfTheOnlyItemLeavesAnEmptyNodeAndARemoveOutsideTheTableIsRefused() {
        for (kind in kinds) {
            val empty = parsed(built(kind, _l[item(0, 1, 7, "solo")])).remove(0)
            assertEquals(0, empty.itemCount)
            assertEquals(kind.headerBytes, empty.freeSpaceStart)
            assertEquals(512 - kind.headerBytes, empty.freeSpace)
        }
        val node = parsed(built(Reiser4NodeKind.NODE40, three))
        refused("item 3 is outside the node's 3 items") { node.remove(3) }
        refused("item -1") { node.remove(-1) }
    }

    @Test
    fun anInsertThenARemoveOfTheSameItemGivesBackTheItemsAndTheFreeSpace() {
        for (kind in kinds) {
            val before = parsed(built(kind, three))
            val back = before.insert(key(1, 100), 12, "inserted!".encodeToByteArray().toSeries()).remove(1)
            assertEquals(before.freeSpace, back.freeSpace)
            assertEquals(before.freeSpaceStart, back.freeSpaceStart)
            assertEquals(before.itemCount, back.itemCount)
            for (i in 0 until 3) {
                assertEquals(0, before.keyAt(i).compareTo(back.keyAt(i)))
                assertEquals(before.offsetOf(i), back.offsetOf(i))
                assertContentEquals(before.items[i].body.toArray(), back.items[i].body.toArray())
            }
        }
    }

    @Test
    fun aRealNodeIsEditedByTheSameArithmetic() {
        // the real leaf (mkfs.reiser4, 32-byte keys, 38-byte table slots): two items, free space 3796 at free_space_start 224
        val leaf = Reiser4Node.parse(realLeaf().toSeries(), Reiser4Key.LARGE_KEY_BYTES)
        assertEquals(3796, leaf.freeSpace)
        val new = Reiser4Key.of(0xFFFF, Reiser4ItemType.BODY, 1, 0, large = true)
        val after = leaf.insert(new, 6, "tail bytes".encodeToByteArray().toSeries())
        println("real leaf: free space ${leaf.freeSpace} -> ${after.freeSpace} (10 body + 38 table), free_space_start ${leaf.freeSpaceStart} -> ${after.freeSpaceStart}, items ${leaf.itemCount} -> ${after.itemCount}")
        assertEquals(3796 - 10 - 38, after.freeSpace)
        assertEquals(224 + 10, after.freeSpaceStart)
        assertEquals(3, after.itemCount)
        assertEquals(2, after.bisect(new, past = false))
        // the two items already there are the same bytes at the same offsets
        for (i in 0 until 2) {
            assertEquals(leaf.offsetOf(i), after.offsetOf(i))
            assertContentEquals(leaf.items[i].body.toArray(), after.items[i].body.toArray())
        }
        val gone = after.remove(2)
        assertEquals(leaf.freeSpace, gone.freeSpace)
        assertEquals(leaf.freeSpaceStart, gone.freeSpaceStart)
    }
}
