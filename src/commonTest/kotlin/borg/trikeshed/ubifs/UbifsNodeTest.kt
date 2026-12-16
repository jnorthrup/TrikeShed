package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The common header, ubifs_check_node's order of refusals, and ubifs_scan's walk of a LEB: padding bytes and nodes skipped, empty space held to the end. */
class UbifsNodeTest {
    val lengths = { type: UbifsNodeType -> type.lengths(LEB_BYTES, 8) }

    fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    /** A LEB of erased bytes with [pieces] at their offsets. */
    fun lebOf(vararg pieces: Pair<Int, ByteArray>): Series<Byte> {
        val leb = erased(LEB_BYTES)
        for ((offs, bytes) in pieces) bytes.copyInto(leb, offs)
        return leb.toSeries()
    }

    fun scan(leb: Series<Byte>, minIo: Int = 8) = leb.scanLeb(3, LEB_BYTES, minIo, lengths)

    @Test
    fun everyGeneratedNodePassesUbifsCheckNodeWithItsExternalCrc() {
        val nodes = _m[
            "sb" j SB_HEAD, "mst1" j MST_1, "mst2" j MST_2, "cs" j CS_NODE, "ref" j REF_NODE, "pad" j PAD_NODE, "root" j IDX_ROOT, "leafA" j IDX_LEAF_A,
            "leafB" j IDX_LEAF_B, "ino70" j INO_70, "ino71" j INO_71, "d70_0" j DATA_70_0, "d70_2" j DATA_70_2, "d71_0" j DATA_71_0,
        ]
        for ((name, bytes) in nodes) assertNull(UbifsNode.refusal(lebOf(0 to bytes), 0, LEB_BYTES, lengths), name)
        println("${nodes.size} nodes: crc32 over bytes 8.. from ~0 agrees with zlib's, as the external generator computed it")
    }

    @Test
    fun theCommonHeaderIsReadFromTheNodesSlice() {
        val node = UbifsNode.cut(lebOf(224 to DATA_70_2), 9, 224)
        assertEquals(UBIFS_NODE_MAGIC, node.magic); assertEquals(0x06101831L, node.magic)
        assertEquals(6L, node.sqnum); assertEquals(52, node.len); assertEquals(1, node.nodeType); assertEquals(0, node.groupType)
        assertEquals(UbifsNodeType.UBIFS_DATA_NODE, node.kind); assertEquals(9, node.lnum); assertEquals(224, node.offs)
        assertEquals(52, node.bytes.size, "a node is its len bytes, a slice of the LEB")
    }

    @Test
    fun aNodeIsRefusedInTheOrderOfUbifsCheckNode() {
        fun refused(offs: Int = 0, edit: ByteArray.() -> Unit) = refusal { UbifsNode.refusal(lebOf(offs to CS_NODE.copyOf().also { it.edit() }), offs, LEB_BYTES, lengths)!!.let { throw IllegalArgumentException(it) } }
        assertTrue("bad magic 0x6101830, expected 0x6101831" in refused { this[0] = 0x30 })
        assertTrue("bad node type 14" in refused { this[20] = 14 })
        assertTrue("bad node length 20000: at 0 of a LEB of 15360 bytes" in refused { putLe32(16, 20000) })
        assertTrue("bad node length 40 for UBIFS_CS_NODE: have to be in 32..32" in refused { putLe32(16, 40) })
        assertTrue("bad CRC" in refused { this[24] = 9 })
        assertTrue("8-aligned offset, not at 4" in refused(4) { })
        val short = CS_NODE.copyOf(20).toSeries()
        assertTrue("not at 0 of a LEB of 15360 bytes (buffer 20)" in refusal { UbifsNode.refusal(short, 0, LEB_BYTES, lengths)!!.let { throw IllegalArgumentException(it) } })
        val cut = CS_NODE.copyOf(30).toSeries()
        assertTrue("truncated: the buffer holds 30" in refusal { UbifsNode.refusal(cut, 0, LEB_BYTES, lengths)!!.let { throw IllegalArgumentException(it) } })
    }

    @Test
    fun readHoldsTheNodeToTheTypeAndLengthTheCallerExpected() {
        val leb = lebOf(0 to CS_NODE, 32 to IDX_ROOT)
        assertEquals(32, UbifsNode.read(leb, 3, 0, 32, LEB_BYTES, UbifsNodeType.UBIFS_CS_NODE, lengths).len)
        assertTrue("bad node type (10 but expected 8 UBIFS_REF_NODE) at LEB 3:0" in refusal { UbifsNode.read(leb, 3, 0, 32, LEB_BYTES, UbifsNodeType.UBIFS_REF_NODE, lengths) })
        assertTrue("bad node length 68, expected 88 at LEB 3:32" in refusal { UbifsNode.read(leb, 3, 32, 88, LEB_BYTES, UbifsNodeType.UBIFS_IDX_NODE, lengths) })
        assertTrue("not on an 8-byte boundary" in refusal { UbifsNode.read(leb, 3, 4, 32, LEB_BYTES, UbifsNodeType.UBIFS_CS_NODE, lengths) })
        assertTrue("a node of 32 bytes at LEB 3:15344 is not inside a LEB of 15360 bytes" in refusal { UbifsNode.read(leb, 3, 15344, 32, LEB_BYTES, UbifsNodeType.UBIFS_CS_NODE, lengths) })
        assertTrue("a node of 16 bytes at LEB 3:0 is not inside" in refusal { UbifsNode.read(leb, 3, 0, 16, LEB_BYTES, UbifsNodeType.UBIFS_CS_NODE, lengths) }, "under its own header")
        assertTrue("a node of 32 bytes at LEB 3:-8 is not inside" in refusal { UbifsNode.read(leb, 3, -8, 32, LEB_BYTES, UbifsNodeType.UBIFS_CS_NODE, lengths) })
    }

    @Test
    fun aScanSkipsPaddingNodesAndPaddingBytesAndStopsAtEmptySpace() {
        // CS at 0, a padding node at 32 that covers 28 + 12 = 40 bytes, REF at 72, eight 0xCE padding bytes at 136, then erased flash
        val pad = ByteArray(8).also { it.fill(UBIFS_PADDING_BYTE.toByte()) }
        val scan = scan(lebOf(0 to CS_NODE, 32 to PAD_NODE, 72 to REF_NODE, 136 to pad))
        assertEquals(_l[UbifsNodeType.UBIFS_CS_NODE, UbifsNodeType.UBIFS_REF_NODE], scan.nodes.view.map { it.kind })
        assertEquals(_l[0, 72], scan.nodes.view.map { it.offs })
        assertEquals(144, scan.endpt, "empty space starts after the padding bytes")
    }

    @Test
    fun anEmptyLebHasNoNodesAndItsEmptySpaceStartsAtZero() {
        val scan = scan(lebOf())
        assertEquals(0, scan.nodes.size); assertEquals(0, scan.endpt)
    }

    @Test
    fun emptySpaceMustStartOnAMinIoBoundaryAndRunToTheEnd() {
        assertTrue("empty space starts at non-aligned offset 96 in LEB 3 (min. I/O unit 64)" in refusal { scan(lebOf(0 to CS_NODE, 32 to REF_NODE), minIo = 64) })
        assertTrue("corrupt empty space at LEB 3:1000" in refusal { scan(lebOf(0 to CS_NODE, 1000 to _a[0.toByte()])) })
    }

    @Test
    fun aNodeMagicTooCloseToTheEndOfALebForAHeaderIsGarbage() {
        // a padding node that covers the LEB to 16 bytes from its end, then a node magic with no room for its header
        val reach = PAD_NODE.copyOf().also { it.putLe32(24, (LEB_BYTES - 16 - UBIFS_PAD_NODE_SZ).toLong()) }.sealed()
        assertTrue("garbage at LEB 3:15344: a node header needs 24 bytes, 16 remain" in refusal { scan(lebOf(0 to reach, (LEB_BYTES - 16) to hex("31 18 10 06"))) })
    }

    @Test
    fun aScanNeedsTheWholeLeb() {
        assertTrue("LEB 3 is 100 bytes, not the 15360 of a LEB" in refusal { scan(erased(100).toSeries()) })
    }

    @Test
    fun garbageAndABadPaddingNodeAreTheCsEuclean() {
        assertTrue("garbage at LEB 3:0" in refusal { scan(lebOf(0 to ByteArray(8).also { it.fill(0x12) })) })
        assertTrue("garbage at LEB 3:0" in refusal { scan(lebOf(0 to ByteArray(28).also { it.fill(UBIFS_PADDING_BYTE.toByte()) })) }, "28 padding bytes: not a multiple of 8")
        assertTrue("bad pad node at LEB 3:0: pad_len 20000 runs over the LEB" in refusal { scan(lebOf(0 to PAD_NODE.copyOf().also { it.putLe32(24, 20000).sealed() })) })
        assertTrue("bad padding length at LEB 3:0: 28 + 8 is not a multiple of 8" in refusal { scan(lebOf(0 to PAD_NODE.copyOf().also { it.putLe32(24, 8).sealed() })) })
        assertTrue("bad node at LEB 3:0: bad CRC" in refusal { scan(lebOf(0 to CS_NODE.copyOf().also { it[30] = 1 })) })
    }
}
