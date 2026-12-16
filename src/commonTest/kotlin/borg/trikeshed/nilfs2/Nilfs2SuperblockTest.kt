package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Nilfs2SuperblockTest {
    private fun parse(r: ByteArray = superBlockRecord()) = NilfsSuperBlock.parse(r.toSeries())

    private fun refused(message: String, r: ByteArray) {
        val e = assertFailsWith<IllegalArgumentException> { parse(r) }
        assertTrue(message in (e.message ?: ""), "expected \"$message\" in \"${e.message}\"")
    }

    @Test
    fun crc32leMatchesTheStandardVector() {
        // zlib's crc32 is ~crc32_le(~0, data): the check value of "123456789" is 0xcbf43926
        assertEquals(0xcbf43926u.toInt(), crc32le(-1, hex("313233343536373839").toSeries()).inv())
        assertEquals(0, crc32le(0, hex("").toSeries()))
        assertEquals(7, crc32le(7, hex("").toSeries()))
    }

    @Test
    fun aHandBuiltSuperBlockParses() {
        val sb = parse()
        assertEquals(2L, sb.revLevel)
        assertEquals(0x3434, sb.magic)
        assertEquals(1024, sb.blockSize)
        assertEquals(7L, sb.nsegments)
        assertEquals(131072L, sb.devSize)
        assertEquals(2L, sb.firstDataBlock)
        assertEquals(16L, sb.blocksPerSegment)
        assertEquals(5L, sb.rSegmentsPercentage)
        assertEquals(2L, sb.lastCno)
        assertEquals(16L, sb.lastPseg)
        assertEquals(5L, sb.lastSeq)
        assertEquals(1000L, sb.wtime)
        assertEquals(1, sb.state)
        assertEquals(11L, sb.firstIno)
        assertEquals(128, sb.inodeSize)
        assertEquals(32, sb.datEntrySize)
        assertEquals(192, sb.checkpointSize)
        assertEquals(16, sb.segmentUsageSize)
        assertEquals(16, sb.uuid.size)
        assertEquals(0xa5.toByte(), sb.uuid[5])
        assertEquals('n'.code.toByte(), sb.volumeName[0])
    }

    @Test
    fun theBlockSizeIsOneKiBShiftedByTheLog() {
        for (shift in 0L..6L) assertEquals(1024 shl shift.toInt(), parse(superBlockRecord(logBlockSize = shift)).blockSize)
    }

    @Test
    fun theSegmentRangesFollowTheFirstDataBlock() {
        val sb = parse()
        assertEquals(2L, sb.segmentStart(0))
        assertEquals(15L, sb.segmentEnd(0))
        assertEquals(16L, sb.segmentStart(1))
        assertEquals(31L, sb.segmentEnd(1))
        assertEquals(1L, sb.segnumOf(31))
        assertEquals(2L, sb.segnumOf(32))
        assertEquals(0L, sb.segnumOf(2))
    }

    @Test
    fun theSecondaryOffsetIsTheLastWholeFourKiB() {
        assertEquals(126976L, nilfsSecondaryOffset(131072))
        assertEquals(126976L, nilfsSecondaryOffset(131072 + 4095))
        assertEquals(4096L, nilfsSecondaryOffset(8192))
    }

    @Test
    fun aWrongMagicIsRefused() {
        refused("s_magic is 0x3435", superBlockRecord(magic = 0x3435))
        refused("s_magic is 0x0", superBlockRecord(magic = 0))
    }

    @Test
    fun aBadBlockSizeIsRefused() {
        refused("bad nilfs2 block size", superBlockRecord(logBlockSize = 7))
        refused("bad nilfs2 block size", superBlockRecord(logBlockSize = 0xffffffffL))
    }

    @Test
    fun aTruncatedRecordIsRefused() {
        assertFailsWith<IllegalArgumentException> { parse(superBlockRecord().copyOf(1023)) }
        assertFailsWith<IllegalArgumentException> { parse(superBlockRecord().copyOf(0)) }
        refused("a nilfs2 superblock is 1024 bytes, not 279", superBlockRecord().copyOf(279))
    }

    @Test
    fun aBrokenChecksumIsRefused() {
        val r = superBlockRecord()
        r[100] = (r[100] + 1).toByte()
        refused("checksum", r)
        val inSum = superBlockRecord()
        inSum[16] = (inSum[16] + 1).toByte()
        refused("checksum", inSum)
    }

    @Test
    fun theChecksumCoversOnlySBytes() {
        val r = superBlockRecord()
        r[800] = 0x55 // s_reserved: past s_bytes, outside the sum
        assertEquals(2L, parse(r).lastCno)
        val inside = superBlockRecord()
        inside[279] = 0x55
        refused("checksum", inside)
    }

    @Test
    fun theSumBytesAreBounded() {
        refused("s_bytes is 19", superBlockRecord(sumBytes = 19))
        refused("s_bytes is 1025", superBlockRecord(sumBytes = 1025))
        assertEquals(2L, parse(superBlockRecord(sumBytes = 1024)).lastCno)
        assertEquals(2L, parse(superBlockRecord(sumBytes = 20)).lastCno)
    }

    @Test
    fun theLayoutIsRefusedAsTheKernelRefusesIt() {
        refused("unsupported nilfs2 revision 1", superBlockRecord(rev = 1))
        refused("inode size 127", superBlockRecord(inodeSize = 127))
        refused("inode size 2048", superBlockRecord(inodeSize = 2048))
        refused("super root larger than a block", superBlockRecord(inodeSize = 400))
        refused("s_first_ino 10", superBlockRecord(firstIno = 10))
        refused("segment of 15 blocks", superBlockRecord(blocksPerSegment = 15))
        refused("s_r_segments_percentage 0", superBlockRecord(percentage = 0))
        refused("s_r_segments_percentage 100", superBlockRecord(percentage = 100))
        refused("s_feature_incompat 0x1", superBlockRecord(incompat = 1))
        assertEquals(128, parse(superBlockRecord(inodeSize = 128)).inodeSize)
        assertEquals(336, parse(superBlockRecord(inodeSize = 336)).inodeSize)
        refused("super root larger than a block", superBlockRecord(inodeSize = 337))
    }

    @Test
    fun theSecondaryIsChosenOnlyWhenValidAndNewer() {
        val old = parse(superBlockRecord(lastCno = 3, wtime = 1))
        val older = parse(superBlockRecord(lastCno = 2, wtime = 2))
        val newer = parse(superBlockRecord(lastCno = 4, wtime = 3))
        val outside = 126976L
        assertSame(old, nilfsChooseSuperBlock(old, older, outside))
        assertSame(newer, nilfsChooseSuperBlock(old, newer, outside))
        assertSame(old, nilfsChooseSuperBlock(old, parse(superBlockRecord(lastCno = 3, wtime = 9)), outside))
        assertSame(older, nilfsChooseSuperBlock(null, older, outside))
        assertSame(old, nilfsChooseSuperBlock(old, null, outside))
        assertNull(nilfsChooseSuperBlock(null, null, outside))
    }

    @Test
    fun aSecondaryInsideTheSegmentAreaIsDropped() {
        val primary = parse(superBlockRecord(lastCno = 3))
        val secondary = parse(superBlockRecord(lastCno = 9))
        // 7 segments of 16 one-KiB blocks end at block 112: an offset below byte 114688 lies in a segment
        assertSame(primary, nilfsChooseSuperBlock(primary, secondary, 112L * 1024 - 1))
        assertSame(secondary, nilfsChooseSuperBlock(primary, secondary, 112L * 1024))
        assertNull(nilfsChooseSuperBlock(null, secondary, 4096))
    }
}
