package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The simple key (inum, then block or hash under the key type) and the index node: its branches, the search, and read_znode's refusals. */
class UbifsIndexTest {
    val sb = UbifsSuperblock.parse(leb0(), LEB_BYTES, VOLUME_LEBS)

    fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    fun node(bytes: ByteArray, lnum: Int = 8, offs: Int = 0): UbifsNode {
        val leb = erased(LEB_BYTES).also { bytes.copyInto(it, offs) }.toSeries()
        return UbifsNode.cut(leb, lnum, offs)
    }

    fun idx(bytes: ByteArray) = UbifsIdxNode.parse(node(bytes), sb)

    /** [IDX_LEAF_A] with [edit] applied and re-sealed; its branches are at 28, 48, 68 (lnum, offs, len, key at +12). */
    fun leafA(edit: ByteArray.() -> Unit): ByteArray = IDX_LEAF_A.copyOf().also { it.edit() }.sealed()

    @Test
    fun aKeyIsTheInodeNumberThenTheKeyTypeAndBlockInTheSecondWord() {
        val data = UbifsKey.data(70, 2)
        assertEquals(70L, data.inum); assertEquals(0x20000002L, data.word, "type 1 in the top 3 bits of the second word, block 2 below")
        assertEquals(UbifsKeyType.UBIFS_DATA_KEY, data.kind); assertEquals(1, data.type); assertEquals(2L, data.block); assertFalse(data.hashed)
        assertEquals(0L, UbifsKey.ino(70).word); assertEquals(UbifsKeyType.UBIFS_INO_KEY, UbifsKey.ino(70).kind)
        val dent = UbifsKey(1, (2L shl UBIFS_S_KEY_BLOCK_BITS) or 5)
        assertEquals(UbifsKeyType.UBIFS_DENT_KEY, dent.kind); assertEquals(5L, dent.block, "a directory entry's low bits are its name hash"); assertTrue(dent.hashed)
        assertEquals(null, UbifsKey(1, 5L shl UBIFS_S_KEY_BLOCK_BITS).kind, "types 4 to 7 are no key type")
        assertTrue("does not fit the key's 29 bits" in refusal { UbifsKey.data(1, 1L shl 29) })
    }

    @Test
    fun keysOrderByInodeNumberFirstThenBySecondWordUnsigned() {
        val ordered = s_[UbifsKey.ino(70), UbifsKey.data(70, 0), UbifsKey.data(70, 2), UbifsKey.ino(71), UbifsKey.data(71, 0), UbifsKey.ino(0x80000000L)]
        for (i in 0 until ordered.size - 1) assertTrue(ordered[i] < ordered[i + 1], "key $i < key ${i + 1}")
        assertEquals(0, UbifsKey.data(70, 2).compareTo(UbifsKey(70, 0x20000002L)))
    }

    @Test
    fun aKeyIsReadFromTheTwoWordsOfANodesKeyField() {
        assertEquals(UbifsKey.ino(70), UbifsKey.read(INO_70.toSeries(), UBIFS_CH_SZ))
        assertEquals(UbifsKey.data(70, 2), UbifsKey.read(DATA_70_2.toSeries(), UBIFS_CH_SZ))
        assertEquals(UbifsKey.data(70, 2), UbifsKey.read(IDX_LEAF_A.toSeries(), 28 + 40 + UBIFS_BRANCH_SZ), "and the 8-byte key of an index branch")
    }

    @Test
    fun anIndexNodeHoldsBranchesWithTheirKeysAndWhereTheyPoint() {
        val root = idx(IDX_ROOT)
        assertEquals(1, root.level); assertEquals(2, root.childCnt)
        assertEquals(UbifsKey.ino(70), root.branch(0).key); assertEquals(8, root.branch(0).lnum); assertEquals(72, root.branch(0).offs); assertEquals(88, root.branch(0).len)
        assertEquals(UbifsKey.ino(71), root.branch(1).key); assertEquals(160, root.branch(1).offs); assertEquals(68, root.branch(1).len)
        val a = idx(IDX_LEAF_A)
        assertEquals(0, a.level); assertEquals(3, a.childCnt)
        assertEquals(_l[UbifsKey.ino(70), UbifsKey.data(70, 0), UbifsKey.data(70, 2)], a.branches.view.map { it.key })
        assertEquals(_l[160, 60, 52], a.branches.view.map { it.len }); assertEquals(_l[0, 160, 224], a.branches.view.map { it.offs })
    }

    @Test
    fun theSearchFindsTheBranchOrTheOneToItsLeft() {
        val a = idx(IDX_LEAF_A)
        assertEquals(true to 0, a.search(UbifsKey.ino(70)).let { it.exact to it.n })
        assertEquals(true to 1, a.search(UbifsKey.data(70, 0)).let { it.exact to it.n })
        assertEquals(true to 2, a.search(UbifsKey.data(70, 2)).let { it.exact to it.n })
        assertEquals(false to 1, a.search(UbifsKey.data(70, 1)).let { it.exact to it.n }, "block 1 would sit between branches 1 and 2: the slot to its left")
        assertEquals(false to -1, a.search(UbifsKey.ino(69)).let { it.exact to it.n }, "every key is greater: -1")
        assertEquals(false to 2, a.search(UbifsKey.data(70, 3)).let { it.exact to it.n })
        val root = idx(IDX_ROOT)
        assertEquals(false to 0, root.search(UbifsKey.data(70, 2)).let { it.exact to it.n }, "under the root, the branch that starts at or before the key")
        assertEquals(false to 1, root.search(UbifsKey.data(71, 9)).let { it.exact to it.n })
    }

    @Test
    fun anIndexNodeIsRefusedForItsCountsBranchesKeysAndOrder() {
        assertTrue("bad indexing node at LEB 8:0: current fanout 8, branch count 9" in refusal { idx(leafA { putLe16(24, 9) }) })
        assertTrue("5 branches take 128 bytes, the node is 88: truncated" in refusal { idx(leafA { putLe16(24, 5) }) })
        assertTrue("bad branch 0 of the indexing node at LEB 8:0: LEB 7:0" in refusal { idx(leafA { putLe32(28, 7) }) })
        assertTrue("bad branch 0" in refusal { idx(leafA { putLe32(28, 18) }) }, "a branch to LEB 18, past leb_cnt")
        assertTrue("bad branch 2" in refusal { idx(leafA { putLe32(72, 15350) }) }, "offs 15350 + len 52 past the LEB")
        assertTrue("bad key type at slot 1" in refusal { idx(leafA { putLe32(64, 0xA0000000L) }) })
        assertTrue("bad target node (type 1) length (8) at slot 2" in refusal { idx(leafA { putLe32(76, 8) }) })
        assertTrue("bad key order (keys 1 and 2)" in refusal { idx(leafA { putLe32(64, 0x20000002L); putLe32(84, 0x20000000L) }) })
        assertTrue("not UBIFS_IDX_NODE" in refusal { UbifsIdxNode.parse(node(CS_NODE), sb) })
    }

    @Test
    fun equalKeysAreAllowedOnlyForHashedOnesAndAnUpperLevelIsNotHeldToLeafLengths() {
        // two directory-entry keys with one hash collide and may sit side by side; two inode keys may not
        val dent = (2L shl UBIFS_S_KEY_BLOCK_BITS) or 9
        val twinned = IDX_LEAF_B.copyOf().also {
            it.putLe32(28 + 12, 1); it.putLe32(28 + 16, dent); it.putLe32(28 + 8, 60); it.putLe32(48 + 12, 1); it.putLe32(48 + 16, dent); it.putLe32(48 + 8, 60)
        }.sealed()
        assertEquals(2, idx(twinned).childCnt)
        assertTrue("are not hashed but equivalent" in refusal { idx(IDX_LEAF_B.copyOf().also { it.putLe32(28 + 12, 71); it.putLe32(28 + 16, 0); it.putLe32(48 + 12, 71); it.putLe32(48 + 16, 0); it.putLe32(28 + 8, 160); it.putLe32(48 + 8, 160) }.sealed()) })
        assertEquals(8, idx(IDX_ROOT.copyOf().also { it.putLe32(28 + 8, 8) }.sealed()).branch(0).len, "a level-1 branch's length is an index node's, not checked as a leaf's")
    }
}
