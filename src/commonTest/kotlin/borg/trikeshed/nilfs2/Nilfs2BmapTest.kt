package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Nilfs2BmapTest {
    private val noBlocks: suspend (Long) -> Series<Byte> = { error("this map reads no blocks") }

    private fun direct(ptrs: Series<Long>): Series<Byte> = ByteArray(56).also { it.directBmapAt(0, ptrs) }.toSeries()

    /** A B-tree root: flags NILFS_BTREE_NODE_ROOT, keys from 8, the three pointers from 8 + 3 * 8. */
    private fun root(level: Int, keys: Series<Long>, ptrs: Series<Long>, nchildren: Int = keys.size): Series<Byte> {
        val b = ByteArray(56)
        b.btreeHeaderAt(0, 1, level, nchildren)
        for (k in 0 until keys.size) {
            b.putLe(8 + 8 * k, keys[k], 8)
            b.putLe(32 + 8 * k, ptrs[k], 8)
        }
        return b.toSeries()
    }

    /** A B-tree block node of 1 KiB: keys from 8 + 8, the 63 pointers from 16 + 63 * 8. */
    private fun node(level: Int, keys: Series<Long>, ptrs: Series<Long>, flags: Int = 0, nchildren: Int = keys.size): Series<Byte> {
        val b = ByteArray(FX_BLOCK)
        b.btreeHeaderAt(0, flags, level, nchildren)
        for (k in 0 until keys.size) {
            b.putLe(16 + 8 * k, keys[k], 8)
            b.putLe(16 + 63 * 8 + 8 * k, ptrs[k], 8)
        }
        return b.toSeries()
    }

    private fun refused(message: String, body: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { body() }
        assertTrue(message in (e.message ?: ""), "expected \"$message\" in \"${e.message}\"")
    }

    @Test
    fun theCapacitiesAreTheCs() {
        assertEquals(6, NILFS_DIRECT_NBLOCKS)
        assertEquals(3, NILFS_BTREE_ROOT_NCHILDREN_MAX)
        assertEquals(63, nilfsBtreeNodeNchildrenMax(1024))
        assertEquals(255, nilfsBtreeNodeNchildrenMax(4096))
    }

    @Test
    fun aDirectMapAnswersItsSixSlots() = runBlocking {
        val m = NilfsBmap(direct(s_[10L, 0L, 12L, 0L, 0L, 15L]), noBlocks)
        assertFalse(m.large)
        assertEquals(10L, m.lookup(0))
        assertNull(m.lookup(1), "a hole")
        assertEquals(12L, m.lookup(2))
        assertEquals(15L, m.lookup(5))
        assertNull(m.lookup(6), "past NILFS_DIRECT_KEY_MAX")
        assertNull(m.lookup(-1))
        val e = m.entries()
        assertSeriesEquals(s_[0L, 2L, 5L], e α { it.a }, "keys")
        assertSeriesEquals(s_[10L, 12L, 15L], e α { it.b }, "pointers")
        Unit
    }

    @Test
    fun aRootOnlyTreeIsSearchedInTheInode() = runBlocking {
        val m = NilfsBmap(root(1, s_[0L, 10L, 20L], s_[100L, 101L, 102L]), noBlocks)
        assertTrue(m.large)
        assertEquals(100L, m.lookup(0))
        assertEquals(101L, m.lookup(10))
        assertEquals(102L, m.lookup(20))
        assertNull(m.lookup(5))
        assertNull(m.lookup(21), "past the last key of a full root")
        assertNull(NilfsBmap(root(1, emptySeriesOf(), emptySeriesOf(), 0), noBlocks).lookup(0), "a root without children")
        assertSeriesEquals(s_[0L, 10L, 20L], m.entries() α { it.a }, "keys")
        assertSeriesEquals(s_[100L, 101L, 102L], m.entries() α { it.b }, "pointers")
        Unit
    }

    private val leafA = node(1, s_[0L, 5L, 9L], s_[1000L, 1005L, 1009L])
    private val leafB = node(1, s_[100L, 101L], s_[2100L, 2101L])
    private val twoLevel = NilfsBmap(root(2, s_[0L, 100L], s_[7L, 8L])) { ptr ->
        when (ptr) {
            7L -> leafA
            8L -> leafB
            else -> error("block $ptr is not in the tree")
        }
    }

    @Test
    fun aTwoLevelTreeIsWalkedToItsLeaf() = runBlocking {
        for ((key, ptr) in s_[0L j 1000L, 5L j 1005L, 9L j 1009L, 100L j 2100L, 101L j 2101L].view) assertEquals(ptr, twoLevel.lookup(key), "key $key")
        for (key in s_[1L, 7L, 10L, 99L, 102L, 5000L].view) assertNull(twoLevel.lookup(key), "key $key")
        val e = twoLevel.entries()
        assertSeriesEquals(s_[0L, 5L, 9L, 100L, 101L], e α { it.a }, "keys")
        assertSeriesEquals(s_[1000L, 1005L, 1009L, 2100L, 2101L], e α { it.b }, "pointers")
        Unit
    }

    @Test
    fun aKeyHeldByAnInternalNodeIsTheLeftmostOfItsChild() = runBlocking {
        // the root's key 100 is leaf B's first key: nilfs_btree_do_lookup takes index 0 below a found key without searching again
        assertEquals(2100L, twoLevel.lookup(100))
        Unit
    }

    @Test
    fun aNodeSearchReportsFoundAndTheSlot() {
        val leaf = NilfsBtreeNode.block(node(1, s_[2L, 4L, 6L], s_[0L, 0L, 0L]), 1)
        for ((key, want) in s_[2L j (true j 0), 4L j (true j 1), 6L j (true j 2), 1L j (false j 0), 3L j (false j 1), 5L j (false j 2), 7L j (false j 3)].view) {
            val got = leaf.lookup(key)
            assertEquals(want.a, got.a, "found $key")
            assertEquals(want.b, got.b, "slot $key")
        }
        val inner = NilfsBtreeNode.block(node(2, s_[0L, 10L, 20L], s_[0L, 0L, 0L]), 2)
        for ((key, want) in s_[0L j (true j 0), 10L j (true j 1), 15L j (false j 1), 25L j (false j 2), 9L j (false j 0)].view) {
            val got = inner.lookup(key)
            assertEquals(want.a, got.a, "found $key")
            assertEquals(want.b, got.b, "child $key")
        }
    }

    @Test
    fun aKeyBelowTheFirstKeyOfAnInternalNodeTakesItsFirstChild() = runBlocking {
        val inner = NilfsBtreeNode.block(node(2, s_[5L, 10L], s_[0L, 0L]), 2)
        val miss = inner.lookup(1)
        assertFalse(miss.a)
        assertEquals(0, miss.b)
        val m = NilfsBmap(root(2, s_[5L], s_[7L])) { leafA }
        assertNull(m.lookup(1), "below the first key of the root: leaf A holds 0, which is not 1")
        Unit
    }

    /** A leaf of 63 keys is full: a key past the last one takes slot 63, one past the block's last pointer, which is never read. */
    @Test
    fun aFullLeafAnswersAKeyPastItsLast() = runBlocking {
        val full = (0 until 63).toSeries() α { it.toLong() }
        val m = NilfsBmap(root(2, s_[0L], s_[7L])) { node(1, full, full α { 500 + it }) }
        assertEquals(562L, m.lookup(62))
        assertNull(m.lookup(63))
        assertNull(m.lookup(1000))
        Unit
    }

    @Test
    fun keysAreUnsigned() {
        val leaf = NilfsBtreeNode.block(node(1, s_[1L, -1L], s_[0L, 0L]), 1)
        val hit = leaf.lookup(-1)
        assertTrue(hit.a)
        assertEquals(1, hit.b)
        val miss = leaf.lookup(2)
        assertFalse(miss.a)
        assertEquals(1, miss.b, "2 sorts before 2^64 - 1")
    }

    @Test
    fun aBrokenBlockNodeIsRefused() {
        refused("unsorted keys at index 0 (5) and 1 (3)") { NilfsBtreeNode.block(node(1, s_[5L, 3L], s_[0L, 0L]), 1) }
        refused("unsorted keys") { NilfsBtreeNode.block(node(1, s_[5L, 5L], s_[0L, 0L]), 1) }
        refused("btree level mismatch: the node is at level 2, its parent said 1") { NilfsBtreeNode.block(node(2, s_[0L], s_[0L]), 1) }
        refused("mark a root") { NilfsBtreeNode.block(node(1, s_[0L], s_[0L], flags = 1), 1) }
        refused("bad btree node: level 0") { NilfsBtreeNode.block(node(0, s_[0L], s_[0L]), 0) }
        refused("bad btree node: level 14") { NilfsBtreeNode.block(node(14, s_[0L], s_[0L]), 14) }
        refused("0 children") { NilfsBtreeNode.block(node(1, emptySeriesOf(), emptySeriesOf(), nchildren = 0), 1) }
        refused("64 children, one to 63") { NilfsBtreeNode.block(node(1, s_[0L], s_[0L], nchildren = 64), 1) }
        val full = (0 until 63).toSeries() α { it.toLong() }
        assertEquals(63, NilfsBtreeNode.block(node(1, full, full), 1).nchildren)
        assertEquals(13, NilfsBtreeNode.block(node(13, s_[0L], s_[0L]), 13).level)
    }

    @Test
    fun aBrokenRootIsRefused() {
        refused("bad btree root: level 0") { NilfsBtreeNode.root(root(0, s_[0L], s_[0L])) }
        refused("bad btree root: level 14") { NilfsBtreeNode.root(root(14, s_[0L], s_[0L])) }
        refused("bad btree root: 4 children, at most 3") { NilfsBtreeNode.root(root(1, s_[0L], s_[0L], nchildren = 4)) }
        refused("level 2 with no children") { NilfsBtreeNode.root(root(2, emptySeriesOf(), emptySeriesOf(), nchildren = 0)) }
        assertEquals(0, NilfsBtreeNode.root(root(1, emptySeriesOf(), emptySeriesOf(), nchildren = 0)).nchildren)
        refused("a nilfs2 bmap root is 56 bytes, not 55") { NilfsBtreeNode.root(ByteArray(55).toSeries()) }
    }

    @Test
    fun aTreeWhoseLeafLiesIsRefusedOnTheWalk() {
        val lying = NilfsBmap(root(2, s_[0L], s_[7L])) { node(2, s_[0L], s_[0L]) }
        refused("btree level mismatch") { runBlocking { lying.lookup(0) } }
        refused("btree level mismatch") { runBlocking { lying.entries() } }
    }
}
