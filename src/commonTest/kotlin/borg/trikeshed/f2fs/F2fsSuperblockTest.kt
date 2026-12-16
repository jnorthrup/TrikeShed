package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class F2fsSuperblockTest {
    private fun parse(record: ByteArray, pageShift: Int = 12) = F2fsSuperblock.parse(record.toSeries(), pageShift)

    private fun refusal(record: ByteArray, pageShift: Int = 12): String = assertFailsWith<IllegalArgumentException> { parse(record, pageShift) }.message!!

    @Test
    fun aHandBuiltSuperblockParses() {
        val sb = parse(superRecord())
        assertEquals(F2FS_SUPER_MAGIC, sb.magic)
        assertEquals(1, sb.majorVer); assertEquals(14, sb.minorVer)
        assertEquals(9, sb.logSectorSize); assertEquals(3, sb.logSectorsPerBlock)
        assertEquals(12, sb.logBlockSize); assertEquals(4096, sb.blockSize)
        assertEquals(9, sb.logBlocksPerSeg); assertEquals(512L, sb.blocksPerSeg)
        assertEquals(1L, sb.segsPerSec); assertEquals(1L, sb.secsPerZone)
        assertEquals(3068L, sb.checksumOffset)
        assertEquals(7168L, sb.blockCount)
        assertEquals(6L, sb.sectionCount); assertEquals(13L, sb.segmentCount)
        assertEquals(2L, sb.segmentCountCkpt); assertEquals(2L, sb.segmentCountSit); assertEquals(2L, sb.segmentCountNat)
        assertEquals(1L, sb.segmentCountSsa); assertEquals(6L, sb.segmentCountMain)
        assertEquals(SEG0, sb.segment0Blkaddr); assertEquals(SEG0, sb.cpBlkaddr)
        assertEquals(SIT_AREA, sb.sitBlkaddr); assertEquals(NAT_AREA, sb.natBlkaddr)
        assertEquals(SSA_AREA, sb.ssaBlkaddr); assertEquals(MAIN_AREA, sb.mainBlkaddr)
        assertEquals(3L, sb.rootIno); assertEquals(1L, sb.nodeIno); assertEquals(2L, sb.metaIno)
        assertEquals(0xb0, sb.uuid.u8(0)); assertEquals(0xbf, sb.uuid.u8(15))
        assertEquals('f'.code, sb.volumeName.u16le(0)); assertEquals('e'.code, sb.volumeName.u16le(16)); assertEquals(0, sb.volumeName.u16le(18))
        assertEquals(0L, sb.extensionCount); assertEquals(0L, sb.cpPayload)
        assertTrue(sb.hasFeature(F2FS_FEATURE_SB_CHKSUM)); assertFalse(sb.hasFeature(F2FS_FEATURE_PACKED_SSA))
        assertEquals(MAIN_AREA + (6L shl 9), sb.mainEndBlkaddr)
    }

    @Test
    fun theDerivedGeometryIsTheCs() {
        val sb = parse(superRecord())
        assertEquals(455, sb.natEntriesPerBlock)                    // 4096 / 9
        assertEquals(55, sb.sitEntriesPerBlock)                     // 4096 / 74
        assertEquals(4096, sb.sumBlockSize); assertEquals(1, sb.sumsPerBlock)
        assertEquals(512, sb.entriesInSum); assertEquals(3584, sb.sumEntrySize)
        assertEquals(507, sb.sumJournalSize)                        // 4096 - 5 - 3584
        assertEquals(38, sb.natJournalEntries); assertEquals(6, sb.sitJournalEntries)
        assertEquals(232960L, sb.totalNodeCount)                    // (2 / 2 * 512) * 455
    }

    @Test
    fun theCrcIsOnlyCheckedWhenTheFeatureSaysSo() {
        assertEquals(F2FS_SUPER_MAGIC, parse(superRecord(SuperSpec(feature = 0, corruptCrc = true))).magic)
        assertTrue("invalid superblock checksum:" in refusal(superRecord(SuperSpec(corruptCrc = true))))
    }

    @Test
    fun aTruncatedRecordIsRefused() {
        assertTrue("3072 bytes" in refusal(superRecord().copyOf(3071)))
        assertTrue("not 0" in refusal(ByteArray(0)))
    }

    @Test
    fun aWrongMagicIsRefused() {
        assertTrue("magic" in refusal(superRecord().patched(0, 4, F2FS_SUPER_MAGIC xor 1).sealed()))
    }

    @Test
    fun aBadBlockSizeIsRefused() {
        assertTrue("invalid log_blocksize (13)" in refusal(superRecord(SuperSpec(logBlockSize = 13, logSectorsPerBlock = 3))))
        assertTrue("invalid log_blocksize (12)" in refusal(superRecord(), pageShift = 14))
    }

    @Test
    fun aSixteenKiBPageHostReadsItsOwnBlockSize() {
        val sb = parse(superRecord(SuperSpec(logBlockSize = 14, feature = F2FS_FEATURE_SB_CHKSUM or F2FS_FEATURE_PACKED_SSA)), pageShift = 14)
        assertEquals(16384, sb.blockSize)
        assertEquals(1820, sb.natEntriesPerBlock); assertEquals(221, sb.sitEntriesPerBlock)     // 16384 / 9, 16384 / 74
        assertEquals(4096, sb.sumBlockSize); assertEquals(4, sb.sumsPerBlock)                  // packed_ssa: four summary blocks to a block
    }

    @Test
    fun everyGuardOfTheSanityCheckRefuses() {
        class Case(val name: String, val record: ByteArray, val expected: String)
        val base = superRecord()
        val cases = s_[
            Case("log_blocks_per_seg 8", base.patched(20, 4, 8).sealed(), "invalid log_blocks_per_seg"),
            Case("log_sectorsize 8", base.patched(8, 4, 8).sealed(), "invalid log_sectorsize"),
            Case("log_sectorsize 13", base.patched(8, 4, 13).sealed(), "invalid log_sectorsize"),
            Case("log_sectors_per_block 4", base.patched(12, 4, 4).sealed(), "invalid log_sectors_per_block"),
            Case("segment_count 8", base.patched(48, 4, 8).sealed(), "invalid segment_count (8)"),
            Case("segment_count over the ceiling", base.patched(48, 4, F2FS_MAX_SEGMENT + 1L).sealed(), "invalid segment_count"),
            Case("section_count 0", base.patched(44, 4, 0).sealed(), "invalid section_count"),
            Case("section_count over main", base.patched(44, 4, 7).sealed(), "invalid section_count"),
            Case("segs_per_sec 0", base.patched(24, 4, 0).sealed(), "invalid section_count"),
            Case("segs_per_sec over segments", base.patched(24, 4, 14).sealed(), "invalid section_count"),
            Case("segs_per_sec 2", base.patched(24, 4, 2).sealed(), "invalid segment_count_main"),
            Case("main under the sections", base.patched(44, 4, 10).patched(68, 4, 10).patched(48, 4, 9).sealed(), "small segment_count"),
            Case("block_count under segments", base.patched(36, 8, 512L * 5).sealed(), "wrong segment_count / block_count"),
            Case("secs_per_zone 0", base.patched(28, 4, 0).sealed(), "wrong secs_per_zone"),
            Case("secs_per_zone over sections", base.patched(28, 4, 7).sealed(), "wrong secs_per_zone"),
            Case("extension_count 65", base.patched(1148, 4, 65).sealed(), "corrupted extension count"),
            Case("hot_ext_count 65", base.patched(2757, 1, 65).sealed(), "corrupted extension count"),
            Case("extensions together over 64", base.patched(1148, 4, 40).patched(2757, 1, 25).sealed(), "corrupted extension count"),
            Case("cp_payload 504", base.patched(1664, 4, 504).sealed(), "insane cp_payload"),
            Case("node_ino 2", base.patched(100, 4, 2).sealed(), "invalid reserved inodes"),
            Case("meta_ino 1", base.patched(104, 4, 1).sealed(), "invalid reserved inodes"),
            Case("root_ino 4", base.patched(96, 4, 4).sealed(), "invalid reserved inodes"),
            Case("cp_blkaddr off segment 0", base.patched(76, 4, SEG0 + 1).sealed(), "mismatch start address"),
            Case("sit_blkaddr off", base.patched(80, 4, SIT_AREA + 1).sealed(), "wrong CP boundary"),
            Case("nat_blkaddr off", base.patched(84, 4, NAT_AREA + 1).sealed(), "wrong SIT boundary"),
            Case("ssa_blkaddr off", base.patched(88, 4, SSA_AREA + 1).sealed(), "wrong NAT boundary"),
            Case("main_blkaddr off", base.patched(92, 4, MAIN_AREA + 1).sealed(), "wrong SSA boundary"),
            Case("main area past the segments", base.patched(48, 4, 12).sealed(), "wrong MAIN_AREA boundary"),
            Case("devices disagree with segment_count", base.patched(2201, 1, 1).patched(2201 + 64, 4, 3).sealed(), "mismatches the total segments"),
            Case("device alias with one device", base.patched(2201, 1, 1).patched(2201 + 64, 4, 13).patched(2180, 4, SuperSpec().feature or F2FS_FEATURE_DEVICE_ALIAS).sealed(), "device aliasing requires"),
            Case("device alias without devices", base.patched(2180, 4, SuperSpec().feature or F2FS_FEATURE_DEVICE_ALIAS).sealed(), "device aliasing requires"),
            Case("checksum_offset moved", base.patched(32, 4, 100).sealed(), "invalid superblock checksum_offset"),
        ]
        for (c in cases.view) assertTrue(c.expected in refusal(c.record), "${c.name}: expected \"${c.expected}\" in the refusal, got \"${assertFailsWith<IllegalArgumentException> { parse(c.record) }.message}\"")
    }

    @Test
    fun aMainAreaThatEndsBeforeTheLastSegmentIsAcceptedAndTheSegmentCountShortened() {
        // sanity_check_area_boundary: main_end < seg_end is fixed in memory ("Fix alignment"), not refused
        val sb = parse(superRecord().patched(48, 4, 14).sealed())
        assertEquals(14L, sb.segmentCount); assertEquals(13L, sb.segmentCountAligned)
        assertEquals(13L, parse(superRecord()).segmentCountAligned)
    }

    @Test
    fun deviceTotalsThatAddUpAreAccepted() {
        val devices = superRecord().patched(2201, 1, 1).patched(2201 + 64, 4, 8).patched(2201 + 68, 1, 1).patched(2201 + 68 + 64, 4, 5).sealed()
        assertEquals(13L, parse(devices).segmentCount)
    }

    private fun volumeOf(super0: ByteArray, super1: ByteArray) = f2fsVolume(ImageSpec(super0 = super0, super1 = super1))

    @Test
    fun bothCopiesAreReadAndTheFirstValidWins() {
        val both = runBlocking { volumeOf(superRecord(), superRecord(SuperSpec(rootIno = 3))).readSuperblock() }
        assertEquals(0, both.copy); assertFalse(both.recovery)
        val firstBad = runBlocking { volumeOf(superRecord(SuperSpec(magic = 0)), superRecord()).readSuperblock() }
        assertEquals(1, firstBad.copy); assertTrue(firstBad.recovery)
        assertEquals(13L, firstBad.superblock.segmentCount)
        val secondBad = runBlocking { volumeOf(superRecord(), superRecord(SuperSpec(magic = 0))).readSuperblock() }
        assertEquals(0, secondBad.copy); assertTrue(secondBad.recovery)
    }

    @Test
    fun bothCopiesRefusedIsARefusalNamingBoth() {
        val message = assertFailsWith<IllegalArgumentException> { runBlocking { volumeOf(superRecord(SuperSpec(magic = 0)), superRecord(SuperSpec(rootIno = 4))).readSuperblock() } }.message!!
        assertTrue("copy 0: " in message && "magic" in message && "copy 1: " in message && "invalid reserved inodes" in message, message)
    }

    @Test
    fun theCrcOfTheMagicSeededRegisterIsTheStandardOne() {
        // crc32_le(~0, "123456789") with the final inversion is CRC-32/ISO-HDLC's check value 0xCBF43926
        val digits = "123456789".toSeries() α { it.code.toByte() }
        assertEquals(0xCBF43926L, crc32le(0xffffffffL, digits) xor 0xffffffffL)
    }
}
