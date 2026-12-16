package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The NAT, SIT and SSA arithmetic and records, on the superblock and blocks alone: no Volume. */
class F2fsSegmentTest {
    private val sb = F2fsSuperblock.parse(superRecord().toSeries())

    private fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    @Test
    fun aNatBlockIsOneEntryPerNodeIdAndTheVersionBitmapChoosesTheCopy() {
        val none = ByteArray(64).toSeries()
        assertEquals(NAT_AREA, sb.natBlockAddr(none, 0))
        assertEquals(NAT_AREA, sb.natBlockAddr(none, 454))                         // the last node id of block 0
        assertEquals(NAT_AREA + 1, sb.natBlockAddr(none, 455))                     // the first of block 1
        val second = bitmapWith(64, 1).toSeries()                                  // block 1's bit: MSB-first, byte 0 = 0x40
        assertEquals(0x40, second.u8(0))
        assertEquals(NAT_AREA + 1 + 512, sb.natBlockAddr(second, 455))
        assertEquals(NAT_AREA, sb.natBlockAddr(second, 0))                         // block 0's bit is clear
        assertEquals(NAT_AREA + 511 + 512, sb.natBlockAddr(bitmapWith(64, 511).toSeries(), 511L * 455))
    }

    @Test
    fun aNatBlockPairSitsASegmentApartAndThePairsInterleaveBySegment() {
        // 4 NAT segments: two live segments of 512 blocks; block 512 is the first of the second, and its pair starts a segment pair on
        val big = F2fsSuperblock.parse(superRecord(SuperSpec(natSegs = 4)).toSeries())
        val none = ByteArray(128).toSeries()
        assertEquals(big.natBlkaddr + 1024, big.natBlockAddr(none, 512L * 455))
        assertEquals(big.natBlkaddr + 1025, big.natBlockAddr(none, 513L * 455))
        assertEquals(big.natBlkaddr + 1024 + 512, big.natBlockAddr(bitmapWith(128, 512).toSeries(), 512L * 455))
        assertEquals(1024L * 455, big.totalNodeCount)
    }

    @Test
    fun aNodeIdOutsideTheNatIsRefused() {
        val none = ByteArray(64).toSeries()
        assertTrue("outside the NAT" in refusal { sb.natBlockAddr(none, sb.totalNodeCount) })
        assertTrue("outside the NAT" in refusal { sb.natBlockAddr(none, -1) })
        assertEquals(NAT_AREA + 511, sb.natBlockAddr(none, sb.totalNodeCount - 1))         // the last node id, in the last block of the live half
    }

    @Test
    fun aNatEntryIsNineBytesAtItsIndexInTheBlock() {
        val block = natBlock(Triple(5, 50L, 4242L), Triple(6, 60L, 4343L), Triple(454, 7L, 4444L)).toSeries()
        val five = sb.natEntryIn(block, 5)
        assertEquals(0, five.version); assertEquals(50L, five.ino); assertEquals(4242L, five.blockAddr)
        assertEquals(60L, sb.natEntryIn(block, 6).ino)
        assertEquals(4444L, sb.natEntryIn(block, 454).blockAddr)
        assertEquals(4242L, sb.natEntryIn(block, 5 + 455).blockAddr)               // the same index in the next block's nid range
        assertEquals(0L, sb.natEntryIn(block, 7).blockAddr)
    }

    @Test
    fun theJournalHoldsNewerNatEntries() {
        val journal = F2fsJournal(natJournal(s_[Triple(3L, 3L, 4100L), Triple(77L, 12L, 4200L)]).toSeries())
        assertEquals(2, journal.count)
        assertEquals(4100L, assertNotNull(journal.nat(3)).blockAddr)
        val seventySeven = assertNotNull(journal.nat(77))
        assertEquals(12L, seventySeven.ino); assertEquals(4200L, seventySeven.blockAddr)
        assertNull(journal.nat(4))
        assertNull(F2fsJournal(natJournal(emptySeriesOf()).toSeries()).nat(3))
    }

    @Test
    fun aSitBlockHoldsOneEntryPerSegmentAndTheVersionBitmapChoosesTheCopy() {
        val none = ByteArray(64).toSeries()
        assertEquals(SIT_AREA, sb.sitBlockAddr(none, 0))
        assertEquals(SIT_AREA, sb.sitBlockAddr(none, 5))
        assertEquals(SIT_AREA + 512, sb.sitBlockAddr(bitmapWith(64, 0).toSeries(), 5))     // the second copy is half the SIT's segments' blocks on
        assertTrue("outside the main area" in refusal { sb.sitBlockAddr(none, 6) })
        assertTrue("outside the main area" in refusal { sb.sitBlockAddr(none, -1) })
    }

    @Test
    fun aSitEntryDecodesItsCountItsTypeItsMapAndItsAge() {
        val e = F2fsSitEntry(sitEntryBytes(3, 0b11, mapBit9 = true).toSeries())
        assertEquals(3, e.validBlocks); assertEquals(1, e.type); assertEquals(12345L, e.mtime)
        assertEquals((1 shl 10) or 3, e.vblocks)
        assertTrue(e.isValid(0) && e.isValid(1) && e.isValid(9))
        assertFalse(e.isValid(2) || e.isValid(8) || e.isValid(10) || e.isValid(511))
        assertEquals(64, e.validMap.size)
        e.check(3)
        val block = ByteArray(4096).also { sitEntryBytes(3, 0b11, mapBit9 = true).copyInto(it, 3 * SIT_ENTRY_BYTES) }.toSeries()
        assertEquals(3, sb.sitEntryIn(block, 3).validBlocks)
        assertEquals(3, sb.sitEntryIn(block, 3 + 55).validBlocks)                  // the same index in the next block's segment range
        assertEquals(0, sb.sitEntryIn(block, 4).validBlocks)
    }

    @Test
    fun theSitBlockOfASegmentIsItsSegnoOverTheEntriesPerBlock() {
        val many = F2fsSuperblock.parse(superRecord(SuperSpec(mainSegs = 200)).toSeries())
        val none = ByteArray(64).toSeries()
        assertEquals(SIT_AREA, many.sitBlockAddr(none, 54))
        assertEquals(SIT_AREA + 1, many.sitBlockAddr(none, 55))
        assertEquals(SIT_AREA + 3, many.sitBlockAddr(none, 199))
        assertEquals(SIT_AREA + 1 + 512, many.sitBlockAddr(bitmapWith(64, 1).toSeries(), 55))
        assertEquals(SIT_AREA, many.sitBlockAddr(bitmapWith(64, 1).toSeries(), 54))
    }

    @Test
    fun aSitCountUsesTenBitsAndTheTypeTheSixAbove() {
        val w = RecordWriter(SIT_ENTRY_BYTES)
        w.u16((5 shl 10) or 300)
        for (k in 0 until 37) w.u8(0xff)
        w.u8(0x0f)                                                                 // 37 * 8 + 4 = 300 bits
        w.skip(64 - 38)
        w.u64(9)
        val e = F2fsSitEntry(w.bytes.toSeries())
        assertEquals(300, e.validBlocks); assertEquals(5, e.type)
        e.check(0)
        val full = RecordWriter(SIT_ENTRY_BYTES)
        full.u16((63 shl 10) or 512)                                              // vblocks' top bit is the 10th count bit, 0x200
        for (k in 0 until 64) full.u8(0xff)
        val f = F2fsSitEntry(full.bytes.toSeries())
        assertEquals(512, f.validBlocks); assertEquals(63, f.type)
        f.check(0)
    }

    @Test
    fun theSitJournalIsSearchedPastItsFirstEntry() {
        val journal = F2fsJournal(sitJournalOf(1L to 1, 2L to 2, 6L to 2).toSeries())
        assertEquals(3, journal.count)
        assertEquals(1, assertNotNull(journal.sit(1)).validBlocks)
        assertEquals(2, assertNotNull(journal.sit(2)).validBlocks)
        assertEquals(2, assertNotNull(journal.sit(6)).validBlocks); assertEquals(12345L, assertNotNull(journal.sit(6)).mtime)
        assertNull(journal.sit(3))
    }

    @Test
    fun aSitCountThatDisagreesWithItsMapIsRefused() {
        assertTrue("vblocks says 4" in refusal { F2fsSitEntry(sitEntryBytes(4, 0b11, mapBit9 = true).toSeries()).check(3) })
        assertTrue("vblocks says 2" in refusal { F2fsSitEntry(sitEntryBytes(2, 0b11, mapBit9 = true).toSeries()).check(3) })
        F2fsSitEntry(sitEntryBytes(0, 0).toSeries()).check(0)
    }

    @Test
    fun theSitJournalHoldsNewerSitEntries() {
        val journal = F2fsJournal(sitJournal(2, 2).toSeries())
        assertEquals(1, journal.count)
        assertEquals(2, assertNotNull(journal.sit(2)).validBlocks)
        assertNull(journal.sit(3))
    }

    @Test
    fun aSummaryBlockHoldsOneSummaryPerBlockOfTheSegment() {
        val w = RecordWriter(4096)
        w.u32(5); w.u8(0); w.u16(0)
        w.u32(6); w.u8(1); w.u16(7)
        w.at = 4096 - SUM_FOOTER_SIZE
        w.u8(SUM_TYPE_NODE); w.u32(0xdeadbeefL)
        val block = F2fsSummaryBlock(w.bytes.toSeries(), sb)
        assertEquals(5L, block.entry(0).nid); assertEquals(0, block.entry(0).version); assertEquals(0, block.entry(0).ofsInNode)
        assertEquals(6L, block.entry(1).nid); assertEquals(1, block.entry(1).version); assertEquals(7, block.entry(1).ofsInNode)
        assertEquals(0L, block.entry(2).nid)
        assertEquals(SUM_TYPE_NODE, block.entryType); assertEquals(0xdeadbeefL, block.checkSum)
        assertTrue("outside the block's 512 entries" in refusal { block.entry(512) })
        assertEquals(0L, block.entry(511).nid)
    }

    @Test
    fun aSummaryBlocksJournalFollowsTheEntries() {
        val block = F2fsSummaryBlock(normalSummary(natJournal(s_[Triple(3L, 3L, 4100L)])).toSeries(), sb)
        assertEquals(4100L, assertNotNull(block.journal.nat(3)).blockAddr)
    }

    @Test
    fun theSummaryBlockOfASegmentIsInTheSsa() {
        assertEquals(SSA_AREA, sb.sumBlockAddr(0))
        assertEquals(SSA_AREA + 5, sb.sumBlockAddr(5))
        assertTrue("outside the main area" in refusal { sb.sumBlockAddr(6) })
    }

    @Test
    fun packedSummariesShareABlockOnALargeBlock() {
        val packed = F2fsSuperblock.parse(superRecord(SuperSpec(logBlockSize = 14, feature = F2FS_FEATURE_SB_CHKSUM or F2FS_FEATURE_PACKED_SSA)).toSeries(), pageShift = 14)
        assertEquals(packed.ssaBlkaddr, packed.sumBlockAddr(3)); assertEquals(packed.ssaBlkaddr + 1, packed.sumBlockAddr(4))
        val block = ByteArray(16384).also { it[2 * 4096 + 0] = 9; it[3 * 4096 + 4091] = 1 }.toSeries()
        assertEquals(9L, packed.summaryBlockIn(block, 2).entry(0).nid)             // segment 2 is the third summary block of its block
        assertEquals(0L, packed.summaryBlockIn(block, 3).entry(0).nid)
        assertEquals(1, packed.summaryBlockIn(block, 3).entryType)                 // segment 3's footer, 4091 bytes into its 4096
    }
}
