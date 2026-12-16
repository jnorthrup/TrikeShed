package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import borg.trikeshed.userspace.nio.Volume
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The split and the drop (carry.c make_space's fresh node, tree_mod.c reiser4_add_tree_root). The oracle for a split node is [buildNode], written
 * from the layout and not from the split: the nodes a split answers ARE the nodes built from the item lists the C's rule gives - the items right of
 * the insertion point in the fresh node - header fields, offsets, table and a node41's independent crc32c included. The tree tests run on the real
 * image's blocks (leaf 24 under a level-2 root, block 23, node40, large keys) and on a hand-built height-1 tree of either node plugin.
 */
class Reiser4BalanceTest {
    val kinds = _l[Reiser4NodeKind.NODE40, Reiser4NodeKind.NODE41]
    val ih = ih40Bytes(Reiser4Key.KEY_BYTES)

    fun key(locality: Long, objectId: Long) = Reiser4Key.of(locality, Reiser4ItemType.BODY, objectId, 0)

    fun item(locality: Long, objectId: Long, plugin: Int, bytes: Int, fill: Char) = NodeItem(key(locality, objectId), plugin, ByteArray(bytes) { fill.code.toByte() })

    fun built(kind: Reiser4NodeKind, items: List<NodeItem>) = buildNode(kind, items, 1, 512, Reiser4Key.KEY_BYTES)

    fun parsed(bytes: ByteArray) = Reiser4Node.parse(bytes.toSeries(), Reiser4Key.KEY_BYTES)

    fun refused(vararg parts: String, block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { block() }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
    }

    /** Three items of 512-byte nodes with [free] bytes left over: bodies of 100 and 120 and the rest, keys (0,100) (1,101) (2,102). */
    fun fullOf(kind: Reiser4NodeKind, free: Int): List<NodeItem> =
        _l[item(0, 100, 7, 100, 'a'), item(1, 101, 8, 120, 'b'), item(2, 102, 9, 512 - free - kind.headerBytes - 3 * ih - 220, 'c')]

    @Test
    fun aLeafOneByteShortOfTheNewItemSplitsIntoTwoNodesHoldingTheOriginalsAndTheNewOneInOrder() {
        for (kind in kinds) {
            val items = fullOf(kind, 69)
            val full = parsed(built(kind, items))
            val fresh = item(1, 100, 12, 40, 'n') // 40 + the 30 byte table slot = 70, one byte more than the 69 free
            assertEquals(69, full.freeSpace)
            refused("does not fit") { full.insert(fresh.key, 12, fresh.body.toSeries()) }
            val nodes = full.split(fresh.key, 12, fresh.body.toSeries())
            println("$kind: 69 free, item of 70: ${nodes.size} nodes of ${(nodes α { it.itemCount }).view.joinToString("+")} items, free ${(nodes α { it.freeSpace }).view.joinToString("/")}")
            assertEquals(2, nodes.size)
            // the insertion point is after item 0: the item stays with it, the items right of the point are the fresh node
            assertContentEquals(built(kind, _l[items[0], fresh]), nodes[0].bytes.toArray(), "$kind first")
            assertContentEquals(built(kind, _l[items[1], items[2]]), nodes[1].bytes.toArray(), "$kind second")
            // the same header fields in all three nodes: plugin, magic, mkfs id, flush id, flags, level
            for (n in nodes.view) {
                assertContentEquals(full.bytes.toArray().copyOfRange(8, 28), n.bytes.toArray().copyOfRange(8, 28))
                assertEquals(full.kind, n.kind)
                assertEquals(1, n.level)
            }
            // together: the originals and the new item, once each, ascending
            val keys = nodes.view.flatMap { n -> n.items.view.map { it.key } }
            assertEquals(4, keys.size)
            assertTrue((1 until keys.size).all { keys[it - 1].compareTo(keys[it]) < 0 })
            assertEquals(1, keys.count { it.compareTo(fresh.key) == 0 })
            // one byte more room and the item fits: an insert, and nothing to split
            val roomyItems = fullOf(kind, 70)
            val roomy = parsed(built(kind, roomyItems))
            assertContentEquals(built(kind, _l[roomyItems[0], fresh, roomyItems[1], roomyItems[2]]), roomy.insert(fresh.key, 12, fresh.body.toSeries()).bytes.toArray())
            refused("fits", "nothing to split") { roomy.split(fresh.key, 12, fresh.body.toSeries()) }
        }
    }

    @Test
    fun theSplitPointIsTheInsertionPointAndTheItemGoesByWhatFitsNotByAMidpoint() {
        for (kind in kinds) {
            val items = fullOf(kind, 69)
            val full = parsed(built(kind, items))
            // after the last item: the item is the fresh node's first, alone; the first node is the items as they were
            val tail = item(5, 1, 12, 40, 'n')
            val atEnd = full.split(tail.key, 12, tail.body.toSeries())
            assertEquals(2, atEnd.size)
            assertContentEquals(built(kind, items), atEnd[0].bytes.toArray(), "$kind end, first")
            assertContentEquals(built(kind, _l[tail]), atEnd[1].bytes.toArray(), "$kind end, second")
            // before the first item: everything is right of the point, so the whole node moves; the item is alone where the node was
            val head = item(0, 1, 12, 40, 'n')
            val atFront = full.split(head.key, 12, head.body.toSeries())
            assertEquals(2, atFront.size)
            assertContentEquals(built(kind, _l[head]), atFront[0].bytes.toArray(), "$kind front, first")
            assertContentEquals(built(kind, items), atFront[1].bytes.toArray(), "$kind front, second")
            println("$kind: split at the end -> ${(atEnd α { it.itemCount }).view.joinToString("+")} items; at the front -> ${(atFront α { it.itemCount }).view.joinToString("+")}")
        }
    }

    @Test
    fun anItemTheLeftPartLeavesNoRoomForGetsANodeOfItsOwnBetweenTheTwoParts() {
        for (kind in kinds) {
            val items = _l[item(0, 100, 7, 180, 'a'), item(1, 101, 8, 100, 'b'), item(2, 102, 9, 100, 'c')]
            val full = parsed(built(kind, items))
            val fresh = item(1, 100, 12, 250, 'n') // the left part, item 0 (210 bytes), and this (280) are 490: a node holds 484 (node40) or 480
            val nodes = full.split(fresh.key, 12, fresh.body.toSeries())
            assertEquals(3, nodes.size, "$kind")
            assertContentEquals(built(kind, _l[items[0]]), nodes[0].bytes.toArray(), "$kind left")
            assertContentEquals(built(kind, _l[fresh]), nodes[1].bytes.toArray(), "$kind the item")
            assertContentEquals(built(kind, _l[items[1], items[2]]), nodes[2].bytes.toArray(), "$kind right")
        }
    }

    @Test
    fun theItemStaysWithTheLeftPartExactlyWhenTheTwoFillANodeToTheLastByte() {
        for (kind in kinds) {
            val items = fullOf(kind, 69)
            val full = parsed(built(kind, items))
            val room = 512 - kind.headerBytes - (100 + ih) - ih // what the left part, item 0, leaves for a body
            val exact = item(1, 100, 12, room, 'n')
            val twoNodes = full.split(exact.key, 12, exact.body.toSeries())
            assertEquals(2, twoNodes.size, "$kind: the left part and the item are exactly a node")
            assertContentEquals(built(kind, _l[items[0], exact]), twoNodes[0].bytes.toArray())
            assertEquals(0, twoNodes[0].freeSpace)
            assertContentEquals(built(kind, _l[items[1], items[2]]), twoNodes[1].bytes.toArray())
            val over = item(1, 100, 12, room + 1, 'n')
            assertEquals(3, full.split(over.key, 12, over.body.toSeries()).size, "$kind: one byte more and the item is a node of its own")
        }
    }

    @Test
    fun aSplitRefusesAnItemThatFitsADuplicateKeyAnItemNoNodeCouldHoldAndAKeyOfAnotherWidth() {
        for (kind in kinds) {
            val full = parsed(built(kind, fullOf(kind, 69)))
            val fresh = item(1, 100, 12, 40, 'n')
            refused("already in the node") { full.split(full.keyAt(1), 12, fresh.body.toSeries()) }
            refused("does not fit even an empty node") { full.split(fresh.key, 12, ByteArray(500).toSeries()) }
            refused("keys are 24 bytes") { full.split(Reiser4Key.of(1, Reiser4ItemType.BODY, 100, 0, large = true), 12, fresh.body.toSeries()) }
            refused("at least one byte") { full.split(fresh.key, 12, ByteArray(0).toSeries()) }
        }
    }

    // --- the tree, on the real image's blocks --------------------------------------------------------------------------------------------

    fun lkey(locality: Long, objectId: Long) = Reiser4Key.of(locality, Reiser4ItemType.BODY, objectId, 0, large = true)

    fun filler(seed: Int, bytes: Int): Series<Byte> = ByteArray(bytes) { (seed + it).toByte() }.toSeries()

    suspend fun keysOf(image: Reiser4Image): List<String> = image.items(null).toList().map { it.key.toString() }

    suspend fun bytesOf(v: Volume): ByteArray = v.readBytes(0, (v.capacity * v.blockSize).toInt())

    /** The keys of [original] and [added] in key order, as the walk must answer them. */
    fun inOrder(original: List<Reiser4Key>, added: List<Reiser4Key>): List<String> = (original + added).sortedWith { a, b -> a.compareTo(b) }.map { it.toString() }

    suspend fun originalKeys(image: Reiser4Image): List<Reiser4Key> = image.items(null).toList().map { it.key }

    @Test
    fun aLeafOneByteShortOfTheNewItemSplitsTheRealLeafAndTheParentHasOnePointerMore() = runBlocking {
        val image = Reiser4Image.open(realVolume())
        val leaf = image.node(24, 1)
        val ihLarge = ih40Bytes(image.keyBytes)
        val fit = leaf.freeSpace - ihLarge // the body that fills the leaf to the last byte
        val newKey = lkey(41, 7) // after the stat-data (41, SD), before the directory (42): the point is item 1
        val was = originalKeys(image)

        // exactly the room: an insert, no node is allocated, the parent and the bitmap are not touched
        val exact = image.insert(image.transaction(), newKey, 6, filler(1, fit))
        assertEquals(_l[24L], exact.dirty.view.toList())
        assertEquals(0, image.within(exact).node(24, 1).freeSpace)

        // one byte more: two leaves
        val tx = image.insert(image.transaction(), newKey, 6, filler(1, fit + 1))
        println("leaf 24: ${leaf.itemCount} items, free ${leaf.freeSpace}; item of ${fit + 1 + ihLarge} bytes with its slot -> dirty blocks ${tx.dirty.view.toList()}")
        assertEquals(_l[17L, 18L, 23L, 24L, 25L], tx.dirty.view.toList())
        val view = image.within(tx)
        val first = view.node(24, 1)
        val second = view.node(25, 1)
        assertEquals(_l[leaf.keyAt(0).toString(), newKey.toString()], first.items.view.map { it.key.toString() })
        assertEquals(_l[leaf.keyAt(1).toString()], second.items.view.map { it.key.toString() })
        assertTrue(first.items[1].body.toArray().contentEquals(filler(1, fit + 1).toArray()))
        for (n in _l[first, second]) {
            assertContentEquals(leaf.bytes.toArray().copyOfRange(8, 28), n.bytes.toArray().copyOfRange(8, 28), "the header fields are the leaf's")
            assertEquals(1, n.level)
        }
        // the parent: one pointer more, keyed by the fresh leaf's first key, the first pointer as it was
        val root = view.node(23, 2)
        assertEquals(image.node(23, 2).itemCount + 1, root.itemCount)
        assertEquals(image.node(23, 2).keyAt(0).toString(), root.keyAt(0).toString())
        assertEquals(second.keyAt(0).toString(), root.keyAt(1).toString())
        assertEquals(_l[NODE_POINTER_ID, NODE_POINTER_ID], root.items.view.map { it.pluginId })
        assertEquals(_l[24L, 25L], root.items.view.map { it.body.u64le(0) })
        // the bitmap through the allocator: block 25 is the first free; the counter and the bitmap agree; the checksum is the independent adler32
        assertTrue(view.bitmap().isFree(26) && !view.bitmap().isFree(25))
        assertEquals(8166L, view.format.freeBlocks)
        assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
        assertContentEquals(bitmapRecord(4096, (0..25).toList(), padFrom = 8192), view.block(18).toArray())
        // every key, once, in order
        assertEquals(inOrder(was, _l[newKey]), keysOf(view))
        assertTrue(view.lookup(newKey).found)
        // committed and reopened
        image.commit(tx)
        val reopened = Reiser4Image.open(image.volume, replay = true)
        assertEquals(inOrder(was, _l[newKey]), keysOf(reopened))
        assertEquals(1L, reopened.format.flushes)
        assertEquals(8166L, reopened.format.freeBlocks)
        assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
        Unit
    }

    /** A 64-block image of [kind]: root = leaf 24, height 1, three items of 1300 bytes (4042 of 4068 bytes used); blocks 0..24 used. */
    fun smallVolume(kind: Reiser4NodeKind): InMemoryVolume {
        val items = (0 until 3).map { NodeItem(lkey(100L + it, 1), 6, ByteArray(1300) { b -> (it + b).toByte() }) }
        val leaf = buildNode(kind, items, 1, 4096, Reiser4Key.LARGE_KEY_BYTES)
        val format = format40Record(nodePluginId = kind.pluginId, rootBlock = 24, height = 1, blockCount = 64).also { it.putLe(8, 39, 8) }
        return superVolume(masterRecord(), format, 64).also { v ->
            runBlocking {
                v.write(18, ByteBuffer.wrap(bitmapRecord(4096, (0..24).toList(), padFrom = 64)))
                v.write(24, ByteBuffer.wrap(leaf))
            }
        }
    }

    @Test
    fun theSplitOfAFullRootMakesANewRootOneLevelUpWithTwoChildrenAndAWalkFindsEveryKey() = runBlocking {
        for (kind in kinds) {
            val volume = smallVolume(kind)
            val image = Reiser4Image.open(volume)
            assertEquals(1, image.format.treeHeight)
            assertEquals(3, image.root().itemCount)
            val newKey = lkey(200, 1)
            val tx = image.insert(image.transaction(), newKey, 6, filler(9, 1300))
            val view = image.within(tx)
            println("$kind: root ${image.format.rootBlock} height ${image.format.treeHeight} -> root ${view.format.rootBlock} height ${view.format.treeHeight}; dirty ${tx.dirty.view.toList()}")
            assertEquals(2, view.format.treeHeight)
            assertEquals(26L, view.format.rootBlock) // the fresh node took 25, the root the next free block
            val root = view.root()
            assertEquals(2, root.level)
            assertEquals(2, root.itemCount)
            assertEquals(_l[24L, 25L], root.items.view.map { it.body.u64le(0) })
            assertTrue(root.keyAt(0).bytes.toArray().all { it == 0.toByte() }, "the old root's pointer carries the minimum key")
            assertEquals(newKey.toString(), root.keyAt(1).toString())
            assertEquals(_l[3, 1], _l[view.node(24, 1).itemCount, view.node(25, 1).itemCount])
            assertEquals(kind, root.kind)
            assertContentEquals(image.root().bytes.toArray().copyOfRange(8, 26), root.bytes.toArray().copyOfRange(8, 26), "the root has the old root's header fields")
            // the allocator's bitmap block against the independent builder, and the counter
            assertContentEquals(bitmapRecord(4096, (0..26).toList(), padFrom = 64), view.block(18).toArray())
            assertEquals(37L, view.format.freeBlocks)
            assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
            assertEquals(_l[lkey(100, 1).toString(), lkey(101, 1).toString(), lkey(102, 1).toString(), newKey.toString()], keysOf(view))
            for (k in _l[lkey(100, 1), lkey(101, 1), lkey(102, 1), newKey]) assertTrue(view.lookup(k).found, "$kind $k")
            assertEquals(_l[26L, 25L], _l[view.lookup(newKey).path[0].block, view.lookup(newKey).path[1].block])
            // committed and reopened from the volume
            image.commit(tx)
            val reopened = Reiser4Image.open(volume)
            assertEquals(2, reopened.format.treeHeight)
            assertEquals(26L, reopened.format.rootBlock)
            assertEquals(_l[lkey(100, 1).toString(), lkey(101, 1).toString(), lkey(102, 1).toString(), newKey.toString()], keysOf(reopened))
            assertEquals(image.format.flushes + 1, reopened.format.flushes, "format40Record's flushes is 5; the commit makes it 6")
            assertEquals(37L, reopened.format.freeBlocks)
        }
    }

    @Test
    fun anItemThatTakesANodeOfItsOwnGivesTheParentTwoPointersAndANewRootThreeChildren() = runBlocking {
        // the real leaf [stat-data, directory]: a body that fills a node leaves no room beside the stat-data, so the item is leaf 25 between 24 and 26
        val real = Reiser4Image.open(realVolume())
        val was = originalKeys(real)
        val newKey = lkey(41, 7)
        val tx = real.insert(real.transaction(), newKey, 6, filler(3, 4000))
        val view = real.within(tx)
        val root = view.node(23, 2)
        assertEquals(_l[24L, 25L, 26L], root.items.view.map { it.body.u64le(0) })
        assertEquals(_l[was[0].toString(), newKey.toString(), was[1].toString()], root.items.view.map { it.key.toString() })
        assertEquals(_l[1, 1, 1], _l[view.node(24, 1).itemCount, view.node(25, 1).itemCount, view.node(26, 1).itemCount])
        assertEquals(_l[newKey.toString()], view.node(25, 1).items.view.map { it.key.toString() })
        assertEquals(8165L, view.format.freeBlocks)
        assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
        assertEquals(inOrder(was, _l[newKey]), keysOf(view))
        real.commit(tx)
        assertEquals(inOrder(was, _l[newKey]), keysOf(Reiser4Image.open(real.volume, replay = true)))
        // the small tree's root leaf [100, 101, 102] takes the item between 100 and 101: the root splits in three, and the new root has three children
        for (kind in kinds) {
            val volume = smallVolume(kind)
            val image = Reiser4Image.open(volume)
            val key = lkey(100, 5)
            val tx2 = image.insert(image.transaction(), key, 6, filler(5, 4000))
            val v = image.within(tx2)
            assertEquals(_l[2L, 27L], _l[v.format.treeHeight.toLong(), v.format.rootBlock], "$kind")
            val top = v.root()
            assertEquals(_l[24L, 25L, 26L], top.items.view.map { it.body.u64le(0) })
            assertTrue(top.keyAt(0).bytes.toArray().all { it == 0.toByte() })
            assertEquals(_l[key.toString(), lkey(101, 1).toString()], _l[top.keyAt(1).toString(), top.keyAt(2).toString()])
            assertEquals(_l[1, 1, 2], _l[v.node(24, 1).itemCount, v.node(25, 1).itemCount, v.node(26, 1).itemCount])
            assertEquals(v.format.freeBlocks, v.bitmap().freeBlocks)
            assertEquals(_l[lkey(100, 1).toString(), key.toString(), lkey(101, 1).toString(), lkey(102, 1).toString()], keysOf(v))
            image.commit(tx2)
            assertEquals(_l[lkey(100, 1).toString(), key.toString(), lkey(101, 1).toString(), lkey(102, 1).toString()], keysOf(Reiser4Image.open(volume)))
        }
    }

    @Test
    fun aRootThatFillsWithPointersSplitsAndTheTreeGrowsToHeightThreeOnTheRealBlocks() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        val was = originalKeys(image)
        val tx = image.transaction()
        val added = mutableListOf<Reiser4Key>()
        while (image.within(tx).format.treeHeight < 3) {
            val k = lkey(0x1000L + added.size, 1)
            image.insert(tx, k, 6, filler(added.size, 1500))
            added.add(k)
            check(added.size < 400) { "the tree did not grow in 400 inserts" }
        }
        val view = image.within(tx)
        val root = view.root()
        println("height 3 after ${added.size} inserts of 1500 bytes: root block ${view.format.rootBlock} (${root.itemCount} pointers), ${tx.dirty.size} dirty blocks, free ${view.format.freeBlocks}")
        assertEquals(3, root.level)
        assertEquals(2, root.itemCount)
        assertTrue(root.keyAt(0).bytes.toArray().all { it == 0.toByte() })
        assertEquals(23L, root.items[0].body.u64le(0), "the old root, the level-2 node, is the first child")
        val old = view.node(23, 2)
        val fresh = view.node(root.items[1].body.u64le(0), 2)
        assertEquals(root.keyAt(1).toString(), fresh.keyAt(0).toString())
        assertEquals(1, fresh.itemCount, "an append splits at the end: the fresh node holds the new pointer alone")
        assertTrue(old.itemCount > 80, "the old root held ${old.itemCount} pointers when it filled")
        assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
        assertEquals(inOrder(was, added), keysOf(view))
        for (k in added) assertTrue(view.lookup(k).found, "$k")
        image.commit(tx)
        val reopened = Reiser4Image.open(volume, replay = true)
        assertEquals(3, reopened.format.treeHeight)
        assertEquals(inOrder(was, added), keysOf(reopened))
        assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
        Unit
    }

    @Test
    fun aRemoveThatEmptiesALeafDropsItFromTheParentAndFreesItsBlockAndAnOnlyChildStaysEmpty() = runBlocking {
        val volume = realVolume()
        val image = Reiser4Image.open(volume)
        val was = originalKeys(image)
        val sd = was[0]
        val dir = was[1]
        val newKey = lkey(41, 7)
        val tx = image.insert(image.transaction(), newKey, 6, filler(1, image.node(24, 1).freeSpace - ih40Bytes(image.keyBytes) + 1))
        assertEquals(_l[24L, 25L], image.within(tx).root().items.view.map { it.body.u64le(0) })
        // leaf 25 holds the directory only: removing it empties the leaf, whose parent holds another pointer: the leaf is dropped
        image.remove(tx, dir)
        var view = image.within(tx)
        assertEquals(_l[24L], view.root().items.view.map { it.body.u64le(0) })
        assertTrue(view.bitmap().isFree(25), "block 25 is free again")
        assertEquals(8167L, view.format.freeBlocks, "the split took block 25 and the drop gave it back")
        assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
        assertEquals(_l[sd.toString(), newKey.toString()], keysOf(view))
        // the first leaf's items go: the leaf empties, but it is its parent's only child, so it stays as an empty node and the tree still walks
        image.remove(tx, newKey)
        image.remove(tx, sd)
        view = image.within(tx)
        assertEquals(0, keysOf(view).size)
        assertEquals(_l[24L], view.root().items.view.map { it.body.u64le(0) })
        assertEquals(0, view.node(24, 1).itemCount)
        assertTrue(!view.lookup(sd).found)
        // committed and reopened
        image.commit(tx)
        val reopened = Reiser4Image.open(volume, replay = true)
        assertEquals(0, keysOf(reopened).size)
        assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
        refused("is not in the tree") { runBlocking { reopened.remove(reopened.transaction(), sd) } }
        Unit
    }

    @Test
    fun aDroppedLeftmostLeafLeavesTheSecondTheFirstChildAndKeysBelowItStillFindIt() = runBlocking {
        val image = Reiser4Image.open(realVolume())
        val was = originalKeys(image)
        val newKey = lkey(41, 7)
        val tx = image.insert(image.transaction(), newKey, 6, filler(1, image.node(24, 1).freeSpace - ih40Bytes(image.keyBytes) + 1))
        // leaf 24 holds [stat-data, new], leaf 25 the directory: empty leaf 24 and it is dropped, the pointer to 25 is the root's first
        image.remove(tx, was[0])
        image.remove(tx, newKey)
        val view = image.within(tx)
        assertEquals(_l[25L], view.root().items.view.map { it.body.u64le(0) })
        assertTrue(view.bitmap().isFree(24), "the dropped leaf's block is free")
        assertEquals(_l[was[1].toString()], keysOf(view))
        assertTrue(view.lookup(was[1]).found)
        assertTrue(!view.lookup(was[0]).found, "a key below the first pointer's key takes the leftmost child and is not there")
        assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
    }

    @Test
    fun aTransactionVolumeReadsItsDirtyBlocksWritesOnlyTheTransactionAndTheAllocatorTakesTheLowestFreeBlocks() = runBlocking {
        val volume = realVolume()
        val before = bytesOf(volume)
        val image = Reiser4Image.open(volume)
        val tx = image.transaction()
        val over = Reiser4TransactionVolume(volume, tx)
        over.write(30, ByteBuffer.wrap(ByteArray(4096) { 7 }))
        assertEquals(_l[30L], tx.dirty.view.toList())
        val got = ByteArray(3 * 4096)
        over.read(29, 3).get(got)
        assertContentEquals(before.copyOfRange(29 * 4096, 30 * 4096), got.copyOfRange(0, 4096), "block 29 is the volume's")
        assertTrue(got.copyOfRange(4096, 8192).all { it == 7.toByte() }, "block 30 is the transaction's")
        assertContentEquals(before.copyOfRange(31 * 4096, 32 * 4096), got.copyOfRange(8192, 12288))
        assertContentEquals(before, bytesOf(volume), "nothing reached the volume")
        refused("is not whole blocks") { runBlocking { over.write(31, ByteBuffer.wrap(ByteArray(100))) } }
        // the allocator, through an image over it: first fit, in order, the bitmap block the independent builder's, the counter one less each
        val view = image.within(tx)
        assertEquals(_l[25L, 26L, 27L], _l[view.allocate(), view.allocate(), view.allocate()])
        assertContentEquals(bitmapRecord(4096, (0..27).toList(), padFrom = 8192), view.block(18).toArray())
        assertContentEquals(realBitmap(), bitmapRecord(4096, (0..24).toList(), padFrom = 8192))
        assertEquals(8164L, image.within(tx).format.freeBlocks)
        view.deallocate(26)
        assertEquals(26L, view.allocate(), "the lowest free block is the one just freed")
        refused("already free") { runBlocking { view.deallocate(40) } }
        refused("already used") { runBlocking { view.setUsed(25, true) } }
        assertContentEquals(before, bytesOf(volume), "the volume is still as it was")
    }

    // --- the remove: a node that leaves, a root that is killed, a node that moves left ----------------------------------------------------------

    fun nodeOf(kind: Reiser4NodeKind, level: Int, items: List<NodeItem>): ByteArray = buildNode(kind, items, level, 4096, Reiser4Key.LARGE_KEY_BYTES)

    /** A node pointer to [block], keyed by [first] - the child's first key, or the minimum key (all zero) when null. */
    fun pointer(first: Reiser4Key?, block: Long) =
        NodeItem(first ?: Reiser4Key(ByteArray(Reiser4Key.LARGE_KEY_BYTES).toSeries()), NODE_POINTER_ID, ByteArray(8).also { it.putLe(0, block, 8) })

    fun entry(locality: Long, bytes: Int) = NodeItem(lkey(locality, 1), 6, ByteArray(bytes) { (locality + it).toByte() })

    /** A 64-block image of [kind]: [nodes] at blocks 24, 25, ..., the root at block [root] of height [height]; blocks 0 until 24 + nodes.size used. */
    fun treeVolume(kind: Reiser4NodeKind, root: Long, height: Int, nodes: List<ByteArray>): InMemoryVolume {
        val used = 24 + nodes.size
        val format = format40Record(nodePluginId = kind.pluginId, rootBlock = root, height = height, blockCount = 64).also { it.putLe(8, (64 - used).toLong(), 8) }
        return superVolume(masterRecord(), format, 64).also { v ->
            runBlocking {
                v.write(18, ByteBuffer.wrap(bitmapRecord(4096, (0 until used).toList(), padFrom = 64)))
                nodes.forEachIndexed { i, n -> v.write(24L + i, ByteBuffer.wrap(n)) }
            }
        }
    }

    fun blocksOf(walk: Reiser4Lookup): List<Long> = walk.path.map { it.block }

    /**
     * [actual] is the node [expected] lays out: the header up to the node40 header's end, the bodies from the header to the free space start and the item
     * table are byte for byte; the free space is not compared, because a remove leaves the bytes it moved there (node40.c compact clears nothing), and so
     * is not a node41's checksum, which covers them.
     */
    fun assertSameNode(expected: ByteArray, actual: Reiser4Node, message: String) {
        val oracle = Reiser4Node.parse(expected.toSeries(), Reiser4Key.LARGE_KEY_BYTES)
        val bytes = actual.bytes.toArray()
        assertContentEquals(expected.copyOfRange(0, 28), bytes.copyOfRange(0, 28), "$message: header")
        assertContentEquals(expected.copyOfRange(oracle.kind.headerBytes, oracle.freeSpaceStart), bytes.copyOfRange(oracle.kind.headerBytes, oracle.freeSpaceStart), "$message: bodies")
        val table = 4096 - oracle.itemCount * ih40Bytes(Reiser4Key.LARGE_KEY_BYTES)
        assertContentEquals(expected.copyOfRange(table, 4096), bytes.copyOfRange(table, 4096), "$message: item table")
    }

    /** Three leaves of 1500-byte items (a leaf holds two at most, and the leftovers of one never fit the leaf on its left) under a twig root at block 24. */
    fun threeLeaves(kind: Reiser4NodeKind): InMemoryVolume = treeVolume(kind, 24, 2, _l[
        nodeOf(kind, 2, _l[pointer(null, 25), pointer(lkey(200, 1), 26), pointer(lkey(300, 1), 27)]),
        nodeOf(kind, 1, _l[entry(100, 1500), entry(101, 1500)]), nodeOf(kind, 1, _l[entry(200, 1500)]), nodeOf(kind, 1, _l[entry(300, 1500)])])

    @Test
    fun aLeafTheRemoveEmptiesLeavesTheTreeItsParentHasOnePointerFewerAndNoWalkReachesItsBlock() = runBlocking {
        for (kind in kinds) {
            val volume = threeLeaves(kind)
            val image = Reiser4Image.open(volume)
            assertEquals(36L, image.format.freeBlocks)
            val tx = image.remove(image.transaction(), lkey(200, 1))
            val view = image.within(tx)
            println("$kind: removed the only item of leaf 26: dirty ${tx.dirty.view.toList()}, root ${view.root().items.view.map { it.body.u64le(0) }}, free_blocks ${view.format.freeBlocks}")
            // the parent: the pointer to 26 gone, the others as they were, byte for byte
            assertSameNode(nodeOf(kind, 2, _l[pointer(null, 25), pointer(lkey(300, 1), 27)]), view.root(), "$kind root")
            assertEquals(_l[17L, 18L, 24L], tx.dirty.view.toList(), "the superblock, the bitmap and the parent: the dropped leaf is not written")
            // the block is free in the bitmap, against the independent builder; the counter and the bitmap agree
            assertTrue(view.bitmap().isFree(26) && !view.bitmap().isFree(25) && !view.bitmap().isFree(27))
            assertContentEquals(bitmapRecord(4096, (0..27).filter { it != 26 }, padFrom = 64), view.block(18).toArray())
            assertEquals(37L, view.format.freeBlocks)
            assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
            // the walk: every other key, once, in order, never through block 26; the removed key is not there
            assertEquals(_l[lkey(100, 1).toString(), lkey(101, 1).toString(), lkey(300, 1).toString()], keysOf(view))
            assertEquals(_l[24L, 25L], blocksOf(view.lookup(lkey(101, 1))))
            assertEquals(_l[24L, 27L], blocksOf(view.lookup(lkey(300, 1))))
            assertTrue(!view.lookup(lkey(200, 1)).found)
            assertTrue(26L !in blocksOf(view.lookup(lkey(200, 1))))
            // committed and reopened
            image.commit(tx)
            val reopened = Reiser4Image.open(volume)
            assertSameNode(nodeOf(kind, 2, _l[pointer(null, 25), pointer(lkey(300, 1), 27)]), reopened.root(), "$kind reopened root")
            assertTrue(reopened.bitmap().isFree(26))
            assertEquals(37L, reopened.format.freeBlocks)
            assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
            assertEquals(_l[lkey(100, 1).toString(), lkey(101, 1).toString(), lkey(300, 1).toString()], keysOf(reopened))
        }
    }

    @Test
    fun aRootLeftWithOneChildAboveTheTwigLevelIsKilledTheChildIsTheRootAndTheWalkIsUnchanged() = runBlocking {
        for (kind in kinds) {
            // root 24 (level 3) over twigs 25 (two leaves) and 26 (one leaf, 29); the only item of leaf 29 goes, so 26 is empty and the root is left with 25
            val volume = treeVolume(kind, 24, 3, _l[
                nodeOf(kind, 3, _l[pointer(null, 25), pointer(lkey(200, 1), 26)]),
                nodeOf(kind, 2, _l[pointer(lkey(100, 1), 27), pointer(lkey(150, 1), 28)]), nodeOf(kind, 2, _l[pointer(lkey(200, 1), 29)]),
                nodeOf(kind, 1, _l[entry(100, 300)]), nodeOf(kind, 1, _l[entry(150, 300)]), nodeOf(kind, 1, _l[entry(200, 300)])])
            val image = Reiser4Image.open(volume)
            assertEquals(3, image.format.treeHeight)
            assertEquals(34L, image.format.freeBlocks)
            val tx = image.remove(image.transaction(), lkey(200, 1))
            val view = image.within(tx)
            println("$kind: height ${image.format.treeHeight} -> ${view.format.treeHeight}, root ${image.format.rootBlock} -> ${view.format.rootBlock}, dirty ${tx.dirty.view.toList()}, free_blocks ${view.format.freeBlocks}")
            assertEquals(2, view.format.treeHeight)
            assertEquals(25L, view.format.rootBlock)
            assertContentEquals(image.node(25, 2).bytes.toArray(), view.root().bytes.toArray(), "the child is the root, as it was")
            assertEquals(_l[17L, 18L], tx.dirty.view.toList(), "only the superblock and the bitmap: the killed root, the empty twig and the empty leaf are not written")
            // the root, the empty twig and the empty leaf are free; the live nodes are not
            assertContentEquals(bitmapRecord(4096, (0..29).filter { it != 24 && it != 26 && it != 29 }, padFrom = 64), view.block(18).toArray())
            assertEquals(37L, view.format.freeBlocks)
            assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
            // the walk is the same for every key that was left, one level shorter
            assertEquals(_l[lkey(100, 1).toString(), lkey(150, 1).toString()], keysOf(view))
            assertEquals(_l[25L, 27L], blocksOf(view.lookup(lkey(100, 1))))
            assertEquals(_l[25L, 28L], blocksOf(view.lookup(lkey(150, 1))))
            assertTrue(!view.lookup(lkey(200, 1)).found)
            image.commit(tx)
            val reopened = Reiser4Image.open(volume)
            assertEquals(_l[2L, 25L], _l[reopened.format.treeHeight.toLong(), reopened.format.rootBlock])
            assertEquals(_l[lkey(100, 1).toString(), lkey(150, 1).toString()], keysOf(reopened))
            assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
        }
    }

    @Test
    fun theLastPointerOfARootAtTheTwigLevelAndARootLeafStayAsEmptyNodesAndTheTreeStillWalks() = runBlocking {
        for (kind in kinds) {
            val volume = treeVolume(kind, 24, 2, _l[nodeOf(kind, 2, _l[pointer(null, 25)]), nodeOf(kind, 1, _l[entry(100, 300)])])
            val image = Reiser4Image.open(volume)
            val tx = image.remove(image.transaction(), lkey(100, 1))
            val view = image.within(tx)
            assertEquals(_l[25L], tx.dirty.view.toList(), "the empty leaf is written, nothing else")
            assertEquals(0, view.node(25, 1).itemCount)
            assertContentEquals(image.root().bytes.toArray(), view.root().bytes.toArray())
            assertEquals(_l[2L, 24L, 38L], _l[view.format.treeHeight.toLong(), view.format.rootBlock, view.format.freeBlocks])
            assertEquals(0, keysOf(view).size)
            assertEquals(_l[24L, 25L], blocksOf(view.lookup(lkey(100, 1))))
            // a root that is a leaf: all three items go, the leaf stays the root
            val small = Reiser4Image.open(smallVolume(kind))
            val tx2 = small.transaction()
            for (n in 0 until 3) small.remove(tx2, lkey(100L + n, 1))
            val empty = small.within(tx2)
            assertEquals(_l[1L, 24L, 39L], _l[empty.format.treeHeight.toLong(), empty.format.rootBlock, empty.format.freeBlocks])
            assertEquals(0, empty.root().itemCount)
            assertEquals(0, keysOf(empty).size)
        }
    }

    @Test
    fun aRemoveThatLeavesANodeItemsMovesThemIntoItsLeftNeighbourWhenTheyAllFitAndEveryRemainingKeyIsStillFound() = runBlocking {
        for (kind in kinds) {
            val left = _l[entry(100, 300), entry(101, 300)]
            val right = _l[entry(200, 300), entry(201, 300), entry(202, 300)]
            val top = _l[pointer(null, 25), pointer(lkey(200, 1), 26)]
            val volume = treeVolume(kind, 24, 2, _l[nodeOf(kind, 2, top), nodeOf(kind, 1, left), nodeOf(kind, 1, right)])
            val image = Reiser4Image.open(volume)
            assertEquals(37L, image.format.freeBlocks)
            val tx = image.remove(image.transaction(), lkey(201, 1))
            val view = image.within(tx)
            println("$kind: removed an item of the right leaf, 2 items left: dirty ${tx.dirty.view.toList()}, root ${view.root().items.view.map { it.body.u64le(0) }}, free_blocks ${view.format.freeBlocks}")
            // the left neighbour holds its own items and then the right's, byte for byte what the layout builds; its pointer is as it was
            assertContentEquals(nodeOf(kind, 1, _l[left[0], left[1], right[0], right[2]]), view.node(25, 1).bytes.toArray(), "$kind left neighbour")
            assertSameNode(nodeOf(kind, 2, _l[top[0]]), view.root(), "$kind root: the pointer to the right leaf is gone")
            assertEquals(_l[17L, 18L, 24L, 25L], tx.dirty.view.toList())
            assertTrue(view.bitmap().isFree(26) && !view.bitmap().isFree(25))
            assertEquals(38L, view.format.freeBlocks)
            assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
            val kept = _l[lkey(100, 1), lkey(101, 1), lkey(200, 1), lkey(202, 1)]
            assertEquals(kept.map { it.toString() }, keysOf(view))
            for (k in kept) assertEquals(_l[24L, 25L], blocksOf(view.lookup(k)), "$kind $k")
            assertTrue(!view.lookup(lkey(201, 1)).found)
            // the first child has no left neighbour: a remove from it only writes it
            val tx2 = image.remove(image.transaction(), lkey(100, 1))
            val first = image.within(tx2)
            assertEquals(_l[25L], tx2.dirty.view.toList())
            assertEquals(_l[25L, 26L], first.root().items.view.map { it.body.u64le(0) })
            assertEquals(_l[lkey(101, 1).toString()], first.node(25, 1).items.view.map { it.key.toString() })
            image.commit(tx)
            val reopened = Reiser4Image.open(volume)
            assertEquals(kept.map { it.toString() }, keysOf(reopened))
            assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
        }
    }

    @Test
    fun anExtentBetweenTwoPointersMakesTheLeavesNonAdjacentSoNothingMovesAndTheLastPointerOfATwigStaysBesideExtents() = runBlocking {
        for (kind in kinds) {
            // twig root [pointer 25, an extent (item plugin 4, a 16-byte unit) keyed between, pointer 26]: the extent's keys lie between the two leaves
            val extent = NodeItem(lkey(150, 1), 4, ByteArray(16) { it.toByte() })
            val top = _l[pointer(null, 25), extent, pointer(lkey(200, 1), 26)]
            val image = Reiser4Image.open(treeVolume(kind, 24, 2, _l[nodeOf(kind, 2, top), nodeOf(kind, 1, _l[entry(100, 300)]), nodeOf(kind, 1, _l[entry(200, 300), entry(201, 300)])]))
            val tx = image.remove(image.transaction(), lkey(201, 1))
            assertEquals(_l[26L], tx.dirty.view.toList(), "$kind: the right leaf keeps its item and is written; the leaf on the other side of the extent is not its neighbour")
            assertEquals(_l[25L, 26L], image.within(tx).root().items.view.filter { it.pluginId == NODE_POINTER_ID }.map { it.body.u64le(0) })
            assertEquals(_l[lkey(200, 1).toString()], image.within(tx).node(26, 1).items.view.map { it.key.toString() })
            // the leaf on the left empties: its pointer goes, and the extent stays beside the last pointer
            image.remove(tx, lkey(100, 1))
            var view = image.within(tx)
            assertEquals(_l[4, NODE_POINTER_ID], view.root().items.view.map { it.pluginId })
            assertTrue(view.bitmap().isFree(25))
            // the last pointer of the twig stays even with an extent beside it: the walk needs a pointer in every node, so the empty leaf stays
            image.remove(tx, lkey(200, 1))
            view = image.within(tx)
            assertEquals(_l[4, NODE_POINTER_ID], view.root().items.view.map { it.pluginId })
            assertEquals(0, view.node(26, 1).itemCount)
            assertTrue(!view.bitmap().isFree(26))
            assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
        }
    }

    @Test
    fun theLeftNeighbourTakesTheItemsExactlyWhenTheyFillItToTheLastByteAndNotOneByteMore() = runBlocking {
        for (kind in kinds) {
            val capacity = 4096 - kind.headerBytes
            val lone = entry(100, 2000)
            val room = capacity - (2000 + ih40Bytes(Reiser4Key.LARGE_KEY_BYTES)) - ih40Bytes(Reiser4Key.LARGE_KEY_BYTES) // the body that fills the neighbour: its free space less the table slot
            for (extra in 0..1) {
                val right = _l[entry(200, room + extra), entry(201, 100)]
                val top = _l[pointer(null, 25), pointer(lkey(200, 1), 26)]
                val image = Reiser4Image.open(treeVolume(kind, 24, 2, _l[nodeOf(kind, 2, top), nodeOf(kind, 1, _l[lone]), nodeOf(kind, 1, right)]))
                val view = image.within(image.remove(image.transaction(), lkey(201, 1)))
                if (extra == 0) {
                    assertContentEquals(nodeOf(kind, 1, _l[lone, right[0]]), view.node(25, 1).bytes.toArray(), "$kind exact fit")
                    assertEquals(0, view.node(25, 1).freeSpace)
                    assertEquals(_l[25L], view.root().items.view.map { it.body.u64le(0) })
                    assertTrue(view.bitmap().isFree(26))
                } else {
                    assertContentEquals(nodeOf(kind, 1, _l[lone]), view.node(25, 1).bytes.toArray(), "$kind one byte short: the neighbour is as it was")
                    assertEquals(_l[25L, 26L], view.root().items.view.map { it.body.u64le(0) })
                    assertEquals(_l[lkey(200, 1).toString()], view.node(26, 1).items.view.map { it.key.toString() })
                    assertTrue(!view.bitmap().isFree(26))
                }
                assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
                assertEquals(_l[lkey(100, 1).toString(), lkey(200, 1).toString()], keysOf(view), "$kind $extra")
            }
        }
    }

    @Test
    fun aReleasedBlockIsFreeInTheBitmapAndTheNextInsertThatSplitsAllocatesItAgain() = runBlocking {
        for (kind in kinds) {
            val volume = threeLeaves(kind)
            val image = Reiser4Image.open(volume)
            val tx = image.remove(image.transaction(), lkey(200, 1)) // leaf 26 leaves: free; blocks 28 and up were free all along
            assertTrue(image.within(tx).bitmap().isFree(26))
            // leaf 25 [100, 101] is 992 bytes short of a third 1500-byte item: it splits at the new key, and the fresh node is the lowest free block
            val split = lkey(100, 5)
            image.insert(tx, split, 6, filler(1, 1500))
            val view = image.within(tx)
            println("$kind: freed block 26, then a split: root ${view.root().items.view.map { it.body.u64le(0) }}, dirty ${tx.dirty.view.toList()}, free_blocks ${view.format.freeBlocks}")
            assertEquals(_l[25L, 26L, 27L], view.root().items.view.map { it.body.u64le(0) })
            assertEquals(_l[lkey(101, 1).toString()], view.node(26, 1).items.view.map { it.key.toString() })
            assertEquals(_l[lkey(100, 1).toString(), split.toString()], view.node(25, 1).items.view.map { it.key.toString() })
            assertEquals(lkey(101, 1).toString(), view.root().keyAt(1).toString())
            assertTrue(!view.bitmap().isFree(26) && view.bitmap().isFree(28))
            assertContentEquals(bitmapRecord(4096, (0..27).toList(), padFrom = 64), view.block(18).toArray(), "block 26 is used again, exactly as before the remove")
            assertEquals(36L, view.format.freeBlocks)
            assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
            image.commit(tx)
            val reopened = Reiser4Image.open(volume)
            assertEquals(_l[lkey(100, 1), split, lkey(101, 1), lkey(300, 1)].map { it.toString() }, keysOf(reopened))
            assertEquals(reopened.format.freeBlocks, reopened.bitmap().freeBlocks)
        }
    }

    @Test
    fun aBlockTheRealTreeLetGoComesBackWithTheNextSplit() = runBlocking {
        val image = Reiser4Image.open(realVolume())
        val was = originalKeys(image)
        val tx = image.insert(image.transaction(), lkey(41, 7), 6, filler(1, image.node(24, 1).freeSpace - ih40Bytes(image.keyBytes) + 1))
        assertEquals(_l[24L, 25L], image.within(tx).root().items.view.map { it.body.u64le(0) }, "the first split took block 25")
        image.remove(tx, was[1]) // the directory, alone in leaf 25: the leaf leaves, block 25 is free
        assertTrue(image.within(tx).bitmap().isFree(25))
        assertEquals(8167L, image.within(tx).format.freeBlocks)
        // leaf 24 is nearly full, so an item after its last key starts a leaf - and that is block 25 again
        val after = lkey(0x2000, 1)
        image.insert(tx, after, 6, filler(2, 1000))
        val view = image.within(tx)
        assertEquals(_l[24L, 25L], view.root().items.view.map { it.body.u64le(0) })
        assertEquals(_l[after.toString()], view.node(25, 1).items.view.map { it.key.toString() })
        assertTrue(!view.bitmap().isFree(25))
        assertEquals(8166L, view.format.freeBlocks)
        assertEquals(view.format.freeBlocks, view.bitmap().freeBlocks)
        assertEquals(inOrder(was.take(1), _l[lkey(41, 7), after]), keysOf(view))
    }
}
