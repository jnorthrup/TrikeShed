package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Nilfs2SegmentTest {
    private val sb = NilfsSuperBlock.parse(superBlockRecord().toSeries())

    private fun summary(img: ByteArray = fixtureImage(), block: Int = FX_LOG) = NilfsSegmentSummary.parse(img.toSeries().field(block * FX_BLOCK, FX_BLOCK))

    private fun log(img: ByteArray = fixtureImage()) = NilfsLog.parse(FX_LOG.toLong(), img.toSeries().field(FX_LOG * FX_BLOCK, 16 * FX_BLOCK), FX_BLOCK)

    private fun refused(message: String, body: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { body() }
        assertTrue(message in (e.message ?: ""), "expected \"$message\" in \"${e.message}\"")
    }

    @Test
    fun aSummaryHeaderDecodes() {
        val s = summary()
        assertEquals(0x1eaffa11L, s.magic)
        assertEquals(64, s.headerBytes)
        assertEquals(7, s.flags)
        assertTrue(s.logBegins && s.logEnds && s.hasSuperRoot)
        assertFalse(s.dataSyncOnly || s.cleaner)
        assertEquals(5L, s.seq)
        assertEquals(777L, s.create)
        assertEquals(32L, s.next)
        assertEquals(16L, s.nblocks)
        assertEquals(5L, s.nfinfo)
        assertEquals(392L, s.sumbytes)
        assertEquals(2L, s.cno)
    }

    @Test
    fun theFlagsAreTheirOwnBits() {
        val flags = s_[NILFS_SS_LOGBGN, NILFS_SS_LOGEND, NILFS_SS_SR, NILFS_SS_SYNDT, NILFS_SS_GC]
        for (i in 0 until flags.size) {
            val s = summary(fixtureImage(logFlags = flags[i]))
            assertEquals(i == 0, s.logBegins, "begin $i")
            assertEquals(i == 1, s.logEnds, "end $i")
            assertEquals(i == 2, s.hasSuperRoot, "sr $i")
            assertEquals(i == 3, s.dataSyncOnly, "syndt $i")
            assertEquals(i == 4, s.cleaner, "gc $i")
        }
    }

    @Test
    fun aTruncatedOrForeignSummaryIsRefused() {
        refused("a nilfs2 segment summary is 64 bytes, not 63") { NilfsSegmentSummary.parse(fixtureImage().toSeries().field(FX_LOG * FX_BLOCK, 63)) }
        val img = fixtureImage()
        img[FX_LOG * FX_BLOCK + 8] = 0
        refused("ss_magic") { NilfsSegmentSummary.parse(img.toSeries().field(FX_LOG * FX_BLOCK, FX_BLOCK)) }
        val short = fixtureImage()
        short[FX_LOG * FX_BLOCK + 12] = 63
        refused("ss_bytes is 63") { NilfsSegmentSummary.parse(short.toSeries().field(FX_LOG * FX_BLOCK, FX_BLOCK)) }
    }

    @Test
    fun theBlockMapOfALogDecodesItsFiles() {
        val l = log()
        assertEquals(31L, l.superRoot)
        assertEquals(14, l.blocks.size)
        val files = l.blocks α { it.ino }
        assertSeriesEquals(s_[12L, 12L, 12L, 13L, 13L, 13L, 13L, 13L, 13L, 13L, 13L, 6L, 4L, 3L], files, "inos")
        assertSeriesEquals(s_[17L, 18L, 19L, 20L, 21L, 22L, 23L, 24L, 25L, 26L, 27L, 28L, 29L, 30L], l.blocks α { it.blocknr }, "blocks")
        assertSeriesEquals(s_[2L, 2L, 2L, 2L, 2L, 2L, 2L, 2L, 2L, 2L, 2L, 2L, 0L, 0L], l.blocks α { it.cno }, "cnos")
        for (k in 0 until 3) {
            val b = l.blocks[k].binfo as NilfsBinfo.FileData
            assertEquals(1L + k, b.vblocknr)
            assertEquals(k.toLong(), b.blkoff)
        }
        for (k in 0 until 7) {
            val b = l.blocks[3 + k].binfo as NilfsBinfo.FileData
            assertEquals(4L + k, b.vblocknr)
            assertEquals(k.toLong(), b.blkoff)
        }
        val node = l.blocks[10]
        assertFalse(node.data)
        assertEquals(11L, (node.binfo as NilfsBinfo.FileNode).vblocknr)
        val ifile = l.blocks[11].binfo as NilfsBinfo.FileData
        assertEquals(12L, ifile.vblocknr)
        assertEquals(3L, ifile.blkoff)
        val cpfile = l.blocks[12].binfo as NilfsBinfo.FileData
        assertEquals(13L, cpfile.vblocknr)
        assertEquals(0L, cpfile.blkoff)
        assertEquals(2L, (l.blocks[13].binfo as NilfsBinfo.DatData).blkoff)
        assertTrue(l.blocks[13].data)
    }

    @Test
    fun aLogWithoutASuperRootNamesNone() {
        assertNull(log(fixtureImage(logFlags = 3)).superRoot)
    }

    /** A DAT's node block carries nilfs_binfo_dat: a blkoff and a level, 16 bytes. */
    @Test
    fun aDatNodeBlockCarriesItsLevel() {
        val img = ByteArray(3 * FX_BLOCK)
        img.summaryAt(0, 3, 1, 3, 1, 64 + 24 + 8 + 16, 0, 0)
        img.finfoAt(64, 3, 0, 2, 1)
        img.putLe(88, 5, 8)
        img.putLe(96, 9, 8)
        img[104] = 2
        val l = NilfsLog.parse(100, img.toSeries(), FX_BLOCK)
        assertEquals(2, l.blocks.size)
        assertEquals(5L, (l.blocks[0].binfo as NilfsBinfo.DatData).blkoff)
        val node = l.blocks[1].binfo as NilfsBinfo.DatNode
        assertEquals(9L, node.blkoff)
        assertEquals(2, node.level)
        assertEquals(101L, l.blocks[0].blocknr)
    }

    /** nilfs_segctor_map_segsum_entry: a record that does not fit what is left of a summary block starts the next block. */
    @Test
    fun aBinfoThatDoesNotFitStartsTheNextSummaryBlock() {
        val img = ByteArray(72 * FX_BLOCK)
        img.summaryAt(0, 3, 1, 72, 1, 192 + FX_BLOCK.toLong(), 2, 0)
        img.finfoAt(64, 20, 2, 70, 70)
        for (k in 0 until 70) {
            val at = if (k < 58) 88 + 16 * k else FX_BLOCK + 16 * (k - 58)
            img.putLe(at, 100L + k, 8)
            img.putLe(at + 8, k.toLong(), 8)
        }
        val l = NilfsLog.parse(40, img.toSeries(), FX_BLOCK)
        assertEquals(70, l.blocks.size)
        assertSeriesEquals((0 until 70).toSeries() α { 100L + it }, l.blocks α { (it.binfo as NilfsBinfo.FileData).vblocknr }, "vblocknr")
        assertSeriesEquals((0 until 70).toSeries() α { it.toLong() }, l.blocks α { (it.binfo as NilfsBinfo.FileData).blkoff }, "blkoff")
        assertEquals(42L, l.blocks[0].blocknr)
        assertEquals(111L, l.blocks[69].blocknr)
    }

    @Test
    fun aFinfoThatDoesNotFitStartsTheNextSummaryBlock() {
        val img = ByteArray(61 * FX_BLOCK)
        img.summaryAt(0, 3, 1, 61, 2, 40 + FX_BLOCK.toLong(), 2, 0)
        img.finfoAt(64, 20, 2, 58, 58)
        for (k in 0 until 58) {
            img.putLe(88 + 16 * k, 200L + k, 8)
            img.putLe(88 + 16 * k + 8, k.toLong(), 8)
        }
        img.finfoAt(FX_BLOCK, 21, 2, 1, 1)
        img.putLe(FX_BLOCK + 24, 900, 8)
        img.putLe(FX_BLOCK + 32, 4, 8)
        val l = NilfsLog.parse(0, img.toSeries(), FX_BLOCK)
        assertEquals(59, l.blocks.size)
        assertEquals(21L, l.blocks[58].ino)
        assertEquals(900L, (l.blocks[58].binfo as NilfsBinfo.FileData).vblocknr)
        assertEquals(4L, (l.blocks[58].binfo as NilfsBinfo.FileData).blkoff)
        assertEquals(60L, l.blocks[58].blocknr)
    }

    /** 117 eight-byte node binfos fill a block from byte 88 to exactly 1024; the 118th starts the next block. */
    @Test
    fun aRecordThatEndsOnTheBlockBoundaryStaysInTheBlock() {
        val img = ByteArray(120 * FX_BLOCK)
        img.summaryAt(0, 3, 1, 120, 1, 1032, 2, 0)
        img.finfoAt(64, 20, 2, 118, 0)
        for (k in 0 until 117) img.putLe(88 + 8 * k, 300L + k, 8)
        img.putLe(FX_BLOCK, 417, 8)
        val l = NilfsLog.parse(0, img.toSeries(), FX_BLOCK)
        assertEquals(118, l.blocks.size)
        assertEquals(300L, (l.blocks[0].binfo as NilfsBinfo.FileNode).vblocknr)
        assertEquals(416L, (l.blocks[116].binfo as NilfsBinfo.FileNode).vblocknr)
        assertEquals(417L, (l.blocks[117].binfo as NilfsBinfo.FileNode).vblocknr)
    }

    @Test
    fun theSummaryBytesBoundTheRecords() {
        fun log(sumbytes: Long, logBytes: Int = 4 * FX_BLOCK, nblocks: Long = 3): NilfsLog {
            val img = ByteArray(logBytes)
            img.summaryAt(0, 3, 1, nblocks, 1, sumbytes, 2, 0)
            img.finfoAt(64, 20, 2, 1, 1)
            return NilfsLog.parse(0, img.toSeries(), FX_BLOCK)
        }
        assertEquals(1, log(104).blocks.size)
        refused("runs past the summary's ss_sumbytes 103") { log(103) }
        // the summary blocks may not outnumber the log's blocks even when the bytes are there
        refused("makes 3 summary blocks of a 1-block log") { log(3000, 8 * FX_BLOCK, 1) }
    }

    @Test
    fun aSummaryThatLiesIsRefused() {
        val over = ByteArray(8 * FX_BLOCK)
        over.summaryAt(0, 3, 1, 8, 1, 100, 2, 0)
        over.finfoAt(64, 20, 2, 5, 6)
        refused("fi_ndatablk 6 exceeds fi_nblocks 5") { NilfsLog.parse(0, over.toSeries(), FX_BLOCK) }

        val past = ByteArray(8 * FX_BLOCK)
        past.summaryAt(0, 3, 1, 8, 1, 100, 2, 0)
        past.finfoAt(64, 20, 2, 7, 7)
        refused("runs past the summary") { NilfsLog.parse(0, past.toSeries(), FX_BLOCK) }

        val wide = ByteArray(8 * FX_BLOCK)
        wide.summaryAt(0, 3, 1, 3, 1, 64 + 24 + 16 * 5, 2, 0)
        wide.finfoAt(64, 20, 2, 5, 5)
        refused("the summary maps blocks up to") { NilfsLog.parse(0, wide.toSeries(), FX_BLOCK) }

        val lone = ByteArray(2 * FX_BLOCK)
        lone.summaryAt(0, 3, 1, 1, 0, 3000, 2, 0)
        refused("summary blocks") { NilfsLog.parse(0, lone.toSeries(), FX_BLOCK) }
    }

    @Test
    fun aLogReadsThroughAVolume() = runBlocking {
        val l = fixtureVolume().readLog(sb, FX_LOG.toLong(), 5)
        assertNotNull(l)
        assertEquals(16L, l.summary.nblocks)
        assertEquals(14, l.blocks.size)
        assertEquals(31L, l.superRoot)
    }

    @Test
    fun theTrailEndsWhereTheKernelSaysItDoes() = runBlocking {
        val v = fixtureVolume()
        assertNull(v.readLog(sb, FX_LOG.toLong(), 6), "another sequence number")
        assertNull(v.readLog(sb, 32, 5), "no magic")
        assertNull(v.readLog(sb, 2, 5), "no magic in segment 0")

        val flipped = fixtureImage()
        flipped[20 * FX_BLOCK + 100] = (flipped[20 * FX_BLOCK + 100] + 1).toByte()
        assertNull(volumeOf(flipped).readLog(sb, FX_LOG.toLong(), 5), "a payload byte that the data checksum covers")

        val empty = fixtureImage()
        empty.putLe(FX_LOG * FX_BLOCK + 40, 0, 4)
        assertNull(volumeOf(empty.sealedLog(FX_LOG, 16)).readLog(sb, FX_LOG.toLong(), 5), "ss_nblocks 0")

        // a log of 9 blocks from block 24 ends at 32, one past segment 1's last block; its checksum is good, so only the range refuses it
        val past = fixtureImage()
        past.summaryAt(24 * FX_BLOCK, 3, 5, 9, 0, 64, 2, 0)
        assertNull(volumeOf(past.sealedLog(24, 9)).readLog(sb, 24, 5), "a log past its segment's last block")
        val fits = fixtureImage()
        fits.summaryAt(24 * FX_BLOCK, 3, 5, 8, 0, 64, 2, 0)
        assertNotNull(volumeOf(fits.sealedLog(24, 8)).readLog(sb, 24, 5), "the same log one block shorter ends on the last block")

        val big = fixtureImage()
        big.putLe(FX_LOG * FX_BLOCK + 40, 17, 4)
        assertNull(volumeOf(big.sealedLog(FX_LOG, 17)).readLog(sb, FX_LOG.toLong(), 5), "ss_nblocks beyond s_blocks_per_segment")
        Unit
    }

    @Test
    fun theDataChecksumCoversTheLogAfterItself() = runBlocking {
        val bytes = s_[0, 3, 4, 7, 12, 16 * FX_BLOCK - 1, 5 * FX_BLOCK]
        for (i in 0 until bytes.size) {
            val flipped = fixtureImage()
            flipped[FX_LOG * FX_BLOCK + bytes[i]] = (flipped[FX_LOG * FX_BLOCK + bytes[i]] + 1).toByte()
            assertNull(volumeOf(flipped).readLog(sb, FX_LOG.toLong(), 5), "byte ${bytes[i]} of the log")
        }
        assertNotNull(volumeOf(fixtureImage()).readLog(sb, FX_LOG.toLong(), 5))
        Unit
    }

    @Test
    fun theBlockMapOfASegmentWalksItsLogs() = runBlocking {
        val img = fixtureImage()
        // segment 2: two logs of seq 6, a summary and three payload blocks, then a summary and two
        img.summaryAt(32 * FX_BLOCK, 1, 6, 4, 1, 64 + 24 + 48, 3, 36)
        img.finfoAt(32 * FX_BLOCK + 64, 12, 3, 3, 3)
        for (k in 0 until 3) {
            img.putLe(32 * FX_BLOCK + 88 + 16 * k, 50L + k, 8)
            img.putLe(32 * FX_BLOCK + 88 + 16 * k + 8, k.toLong(), 8)
        }
        img.sealedLog(32, 4)
        img.finfoAt(36 * FX_BLOCK + 64, 13, 3, 2, 2)
        img.putLe(36 * FX_BLOCK + 88, 60, 8)
        img.putLe(36 * FX_BLOCK + 88 + 8, 7, 8)
        img.putLe(36 * FX_BLOCK + 88 + 16, 61, 8)
        img.putLe(36 * FX_BLOCK + 88 + 24, 8, 8)
        img.summaryAt(36 * FX_BLOCK, 2, 6, 3, 1, 64 + 24 + 32, 3, 39)
        img.sealedLog(36, 3)
        val v = volumeOf(img)

        val one = v.segmentLogs(sb, 1, 5)
        assertEquals(1, one.size)
        assertEquals(16L, one[0].start)

        val two = v.segmentLogs(sb, 2, 6)
        assertSeriesEquals(s_[32L, 36L], two α { it.start }, "log starts")
        assertSeriesEquals(s_[3, 2], two α { it.blocks.size }, "mapped blocks")
        assertSeriesEquals(s_[true, false], two α { it.summary.logBegins }, "begin")
        assertSeriesEquals(s_[false, true], two α { it.summary.logEnds }, "end")
        assertEquals(60L, (two[1].blocks[0].binfo as NilfsBinfo.FileData).vblocknr)
        assertEquals(38L, two[1].blocks[1].blocknr)

        assertEquals(0, v.segmentLogs(sb, 2, 5).size, "a segment of another sequence")
        assertEquals(0, v.segmentLogs(sb, 0, 5).size, "segment 0 holds no log")
        assertEquals(0, v.segmentLogs(sb, 3, 6).size, "segment 3 holds no log")
        Unit
    }

    /** nilfs_search_super_root only reads a log while pseg_start < seg_end: a one-block log on the last block is not tried. */
    @Test
    fun theWalkStopsBeforeTheLastBlockOfTheSegment() = runBlocking {
        val img = fixtureImage()
        img.summaryAt(48 * FX_BLOCK, 1, 7, 15, 0, 64, 3, 63)
        img.sealedLog(48, 15)
        img.summaryAt(63 * FX_BLOCK, 2, 7, 1, 0, 64, 3, 64)
        img.sealedLog(63, 1)
        val v = volumeOf(img)
        assertNotNull(v.readLog(sb, 63, 7), "the log on the last block reads when asked for")
        val logs = v.segmentLogs(sb, 3, 7)
        assertSeriesEquals(s_[48L], logs α { it.start }, "log starts")
        Unit
    }
}
