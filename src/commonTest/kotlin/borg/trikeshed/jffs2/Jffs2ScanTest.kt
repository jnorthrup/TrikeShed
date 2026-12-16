package borg.trikeshed.jffs2

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The medium walk (scan.c jffs2_scan_eraseblock): the live nodes one after another, each a slice, erased and dirty space skipped,
 * bounded by the erase block and by the flash.
 */
class Jffs2ScanTest {
    private fun Series<Jffs2Node>.kinds(): String = view.joinToString(" ") { it.kind?.name ?: "null" }

    @Test
    fun theWalkFindsTheNodesOfAMediumWithErasedSpaceBetweenThem() {
        val flash = flashOf(
            // block 0: a cleanmarker, 12 erased bytes, an inode node (totlen 76), a padding node, erased to the block's end
            eraseBlock(128, CLEAN_LE, erased(12), V1, PADDING_16),
            // block 1: 32 erased bytes, a dirty word, a dirent (totlen 45, padded to 48), a padding node made obsolete in place, a cleanmarker, erased
            eraseBlock(128, erased(32), dirty(4), DIRENT, PADDING_16_OBSOLETE, CLEAN_LE),
        )
        val nodes = flash.toSeries().scanMedium(LE, 128)
        println("walk: ${nodes.size} nodes at ${nodes.view.joinToString { it.at.toString() }} of ${flash.size} bytes: ${nodes.kinds()}")
        assertEquals(5, nodes.size)
        assertContentEquals(_a[0, 24, 100, 164, 228], (nodes α { it.at }).toArray())
        assertEquals("JFFS2_NODETYPE_CLEANMARKER JFFS2_NODETYPE_INODE JFFS2_NODETYPE_PADDING JFFS2_NODETYPE_DIRENT JFFS2_NODETYPE_CLEANMARKER", nodes.kinds())
        assertContentEquals(_a[12, 76, 16, 45, 12], (nodes α { it.totlen }).toArray())
        assertContentEquals(CLEAN_LE, nodes[0].bytes.toArray())
        assertContentEquals(V1, nodes[1].bytes.toArray())
        assertContentEquals(PADDING_16, nodes[2].bytes.toArray())
        assertContentEquals(DIRENT, nodes[3].bytes.toArray())
        assertContentEquals(CLEAN_LE, nodes[4].bytes.toArray())
    }

    @Test
    fun anInodeNodeMadeObsoleteInPlaceIsDirtNotAnIncompatibleNode() {
        // a superseded inode node is nodetype 0xe002 with JFFS2_NODE_ACCURATE cleared: 0xc002, whose JFFS2_COMPAT_MASK bits are INCOMPAT.
        // scan.c tests the bit before it reads the type, so the node is dirt and the medium is not refused; its hdr_crc is still right.
        val superseded = V1.copyOf().also { it[3] = 0xc0.toByte() }
        assertEquals(0xc002, Jffs2Node.parse(superseded.toSeries(), 0, LE).nodetype)
        val nodes = flashOf(eraseBlock(256, superseded, V2)).toSeries().scanMedium(LE, 256)
        assertContentEquals(_a[76], (nodes α { it.at }).toArray())
        assertContentEquals(V2, nodes[0].bytes.toArray())
    }

    @Test
    fun theScanIsWordAlignedAndANodeOffTheGridIsNotSeen() {
        // a valid cleanmarker at 13 of a 64-byte block: the scan steps by words from 0 and never stands on 13
        val flash = (erased(13) + CLEAN_LE).copyOf(64)
        assertEquals(0, flash.toSeries().scanMedium(LE, 64).size)
        assertNull(Jffs2Node.refusal(flash.toSeries(), 13, LE), "the bytes at 13 are a node, were the scan to stand there")
    }

    @Test
    fun aNodeIsASliceOfTheMediumNotACopy() {
        val flash = flashOf(eraseBlock(128, CLEAN_LE, V1))
        val nodes = flash.toSeries().scanMedium(LE, 128)
        assertEquals('A'.code.toByte(), nodes[1].bytes[68])
        flash[12 + 68] = 'B'.code.toByte() // the inode node starts at 12; its data at 68 of it
        assertEquals('B'.code.toByte(), nodes[1].bytes[68], "the node reads the medium's byte, it holds no copy")
    }

    @Test
    fun aNodeMustEndInsideItsEraseBlock() {
        val flash = flashOf(eraseBlock(128, V1))
        assertEquals(1, flash.toSeries().scanMedium(LE, 128).size)
        // the same bytes as two 64-byte blocks: the header is good, the node runs over the end of the block, and the scan goes on a word at a time
        assertEquals(0, flash.toSeries().scanMedium(LE, 64).size)
        // fewer than a header (12 bytes) in a whole block is dirt: the first 8 bytes of a cleanmarker in an 8-byte block
        assertEquals(0, flashOf(eraseBlock(8, CLEAN_LE.copyOf(8))).toSeries().scanMedium(LE, 8).size)
    }

    @Test
    fun aBadHeaderIsSkippedAWordAtATimeAndTheScanGoesOn() {
        val badCrc = CLEAN_LE.copyOf().also { it[8] = (it[8] + 1).toByte() }
        val badMagic = CLEAN_LE.copyOf().also { it[1] = 0x20 } // 0x2085
        val flash = flashOf(eraseBlock(128, badCrc, badMagic, CLEAN_LE))
        assertContentEquals(_a[24], (flash.toSeries().scanMedium(LE, 128) α { it.at }).toArray())
    }

    @Test
    fun theMediumsOrderIsTheCallersAndTheWrongOneFindsNothing() {
        val flash = flashOf(eraseBlock(64, CLEAN_BE)).toSeries()
        assertEquals(1, flash.scanMedium(BE, 64).size)
        assertEquals(0, flash.scanMedium(LE, 64).size, "scan.c: a medium of the other order is nothing but 'Magic bitmask is backwards'")
    }

    @Test
    fun aNodetypeWithNoNameIsAnsweredByItsCompatBits() {
        val flash = flashOf(eraseBlock(128, HDR_RWCOMPAT_DELETE, HDR_ROCOMPAT, HDR_RWCOMPAT_COPY, CLEAN_LE)).toSeries()
        val nodes = flash.scanMedium(LE, 128)
        // RWCOMPAT_DELETE and ROCOMPAT are dirt, RWCOMPAT_COPY is kept
        assertContentEquals(_a[24, 36], (nodes α { it.at }).toArray())
        assertEquals("null JFFS2_NODETYPE_CLEANMARKER", nodes.kinds())
        assertEquals(0x60ff, nodes[0].nodetype)
        val refused = assertFailsWith<IllegalArgumentException> { flashOf(eraseBlock(64, CLEAN_LE, HDR_INCOMPAT)).toSeries().scanMedium(LE, 64) }
        assertTrue(refused.message!!.contains("incompatible feature node 0xe0ff found at offset 12"), refused.message)
    }

    @Test
    fun aTrailingPartialBlockIsNotScanned() {
        // 80 bytes of flash and 64-byte blocks: nr_blocks = flash_size / sector_size = 1
        assertEquals(0, flashOf(eraseBlock(64), eraseBlock(16, CLEAN_LE)).toSeries().scanMedium(LE, 64).size)
    }

    @Test
    fun anEraseBlockIsAPositiveMultipleOfAWord() {
        for (bad in _a[0, -4, 6]) {
            val e = assertFailsWith<IllegalArgumentException> { CLEAN_LE.toSeries().scanMedium(LE, bad) }
            assertTrue(e.message!!.contains("positive multiple of 4 bytes") && e.message!!.endsWith("not $bad"), e.message)
        }
    }
}
