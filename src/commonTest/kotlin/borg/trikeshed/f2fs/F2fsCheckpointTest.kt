package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class F2fsCheckpointTest {
    private val sb = F2fsSuperblock.parse(superRecord().toSeries())

    private fun checkpoint(block: ByteArray = checkpointBlock(), start: Long = PACK1) = F2fsCheckpoint(s_[block.toSeries()], start)

    private fun refusal(sb: F2fsSuperblock, cp: F2fsCheckpoint): String = assertFailsWith<IllegalArgumentException> { cp.check(sb) }.message!!

    private fun volume(pack1: CpSpec = CpSpec(version = 7), pack2: CpSpec = CpSpec(version = 6)) = f2fsVolume(ImageSpec(pack1 = pack1, pack2 = pack2))

    @Test
    fun aCheckpointHeaderDecodesItsAddresses() {
        val cp = checkpoint()
        assertEquals(7L, cp.version)
        assertEquals(2800L, cp.userBlockCount); assertEquals(100L, cp.validBlockCount)
        assertEquals(1L, cp.rsvdSegmentCount); assertEquals(1L, cp.overprovSegmentCount); assertEquals(5L, cp.freeSegmentCount)
        assertEquals(CP_COMPACT_SUM_FLAG or CP_UMOUNT_FLAG, cp.ckptFlags)
        assertEquals(5L, cp.cpPackTotalBlockCount); assertEquals(1L, cp.cpPackStartSum)
        assertEquals(6L, cp.validNodeCount); assertEquals(2L, cp.validInodeCount); assertEquals(10L, cp.nextFreeNid)
        assertEquals(64L, cp.sitVerBitmapBytesize); assertEquals(64L, cp.natVerBitmapBytesize)
        assertEquals(4092L, cp.checksumOffset); assertEquals(1234L, cp.elapsedTime)
        assertEquals(PACK1, cp.packStart)
        cp.check(sb)
    }

    @Test
    fun theCurrentSegmentOfEachLogIsReadFromItsOwnArray() {
        val cp = checkpoint()
        assertEquals(3L, cp.curSegno(F2fsLog.CURSEG_HOT_DATA)); assertEquals(4L, cp.curSegno(F2fsLog.CURSEG_WARM_DATA)); assertEquals(5L, cp.curSegno(F2fsLog.CURSEG_COLD_DATA))
        assertEquals(0L, cp.curSegno(F2fsLog.CURSEG_HOT_NODE)); assertEquals(1L, cp.curSegno(F2fsLog.CURSEG_WARM_NODE)); assertEquals(2L, cp.curSegno(F2fsLog.CURSEG_COLD_NODE))
        assertEquals(20, cp.curBlkoff(F2fsLog.CURSEG_HOT_DATA)); assertEquals(22, cp.curBlkoff(F2fsLog.CURSEG_COLD_DATA))
        assertEquals(10, cp.curBlkoff(F2fsLog.CURSEG_HOT_NODE)); assertEquals(12, cp.curBlkoff(F2fsLog.CURSEG_COLD_NODE))
        assertEquals(0, cp.allocType(F2fsLog.CURSEG_HOT_DATA)); assertEquals(1, cp.allocType(F2fsLog.CURSEG_WARM_DATA)); assertEquals(1, cp.allocType(F2fsLog.CURSEG_HOT_NODE))
    }

    @Test
    fun theBitmapsAreWhereTheirLayoutPutsThem() {
        val sit = ByteArray(64) { (0xa0 + it).toByte() }
        val nat = ByteArray(64) { (0x50 + it).toByte() }
        // no payload, no large bitmap: SIT first, NAT after it
        val plain = checkpoint(checkpointBlock(CpSpec(sitBitmap = sit, natBitmap = nat)))
        assertEquals(0xa0, plain.sitBitmap.u8(0)); assertEquals(0xa0 + 63, plain.sitBitmap.u8(63)); assertEquals(64, plain.sitBitmap.size)
        assertEquals(0x50, plain.natBitmap.u8(0)); assertEquals(0x50 + 63, plain.natBitmap.u8(63)); assertEquals(64, plain.natBitmap.size)
        // a payload block: NAT at the head's bitmap, SIT at the start of the next block
        val head = checkpointBlock().also { nat.copyInto(it, CP_MIN_CHKSUM_OFFSET) }
        val payload = ByteArray(4096).also { sit.copyInto(it, 0) }
        val withPayload = F2fsCheckpoint(s_[head.toSeries(), payload.toSeries()], PACK1)
        assertEquals(0x50, withPayload.natBitmap.u8(0)); assertEquals(0xa0, withPayload.sitBitmap.u8(0)); assertEquals(0xa0 + 63, withPayload.sitBitmap.u8(63))
        // large_nat_bitmap: a checksum word first, NAT, then SIT
        val large = checkpointBlock(CpSpec(flags = CP_LARGE_NAT_BITMAP_FLAG)).also { nat.copyInto(it, CP_MIN_CHKSUM_OFFSET + 4); sit.copyInto(it, CP_MIN_CHKSUM_OFFSET + 4 + 64) }
        val largeCp = checkpoint(large)
        assertEquals(0x50, largeCp.natBitmap.u8(0)); assertEquals(0xa0, largeCp.sitBitmap.u8(0)); assertEquals(0xa0 + 63, largeCp.sitBitmap.u8(63))
    }

    @Test
    fun theChecksumGuardsTheWholeBlock() {
        assertEquals(7L, F2fsCheckpoint.blockVersion(checkpointBlock().toSeries()))
        val flipped = checkpointBlock().also { it[100] = (it[100].toInt() xor 1).toByte() }
        assertTrue("invalid checkpoint crc" in assertFailsWith<IllegalArgumentException> { F2fsCheckpoint.blockVersion(flipped.toSeries()) }.message!!)
        // a checksum word in the middle covers the bytes before it and the bytes after it
        val middle = CpSpec(checksumOffset = 400)
        assertEquals(7L, F2fsCheckpoint.blockVersion(checkpointBlock(middle).toSeries()))
        val after = checkpointBlock(middle).also { it[1000] = (it[1000].toInt() xor 1).toByte() }
        assertTrue("invalid checkpoint crc" in assertFailsWith<IllegalArgumentException> { F2fsCheckpoint.blockVersion(after.toSeries()) }.message!!)
        val before = checkpointBlock(middle).also { it[100] = (it[100].toInt() xor 1).toByte() }
        assertTrue("invalid checkpoint crc" in assertFailsWith<IllegalArgumentException> { F2fsCheckpoint.blockVersion(before.toSeries()) }.message!!)
    }

    @Test
    fun aChecksumOffsetOutsideTheBlockIsRefused() {
        for (offset in s_[191L, 4093L, 0L].view) {
            val block = checkpointBlock().patched(164, 4, offset)
            assertTrue("invalid checkpoint crc_offset" in assertFailsWith<IllegalArgumentException> { F2fsCheckpoint.blockVersion(block.toSeries()) }.message!!, "offset $offset")
        }
        assertEquals(7L, F2fsCheckpoint.blockVersion(checkpointBlock(CpSpec(checksumOffset = CP_MIN_CHKSUM_OFFSET)).toSeries()))
    }

    @Test
    fun theLaterPackWins() {
        assertEquals(PACK1, runBlocking { volume(CpSpec(version = 7), CpSpec(version = 6)).readCheckpoint(sb) }.packStart)
        assertEquals(PACK2, runBlocking { volume(CpSpec(version = 6), CpSpec(version = 7)).readCheckpoint(sb) }.packStart)
        assertEquals(PACK1, runBlocking { volume(CpSpec(version = 7), CpSpec(version = 7)).readCheckpoint(sb) }.packStart)
    }

    @Test
    fun theLaterVersionIsASignedDifference() {
        // ver_after: (a - b) > 0 as a signed 64-bit, so a version that wrapped past the top is still the later one
        val wrapped = runBlocking { volume(CpSpec(version = Long.MAX_VALUE), CpSpec(version = Long.MIN_VALUE)).readCheckpoint(sb) }
        assertEquals(PACK2, wrapped.packStart)
    }

    @Test
    fun aPackWhoseTailDisagreesIsNotAPack() {
        val torn = runBlocking { volume(CpSpec(version = 7, tailVersion = 8), CpSpec(version = 6)).readCheckpoint(sb) }
        assertEquals(PACK2, torn.packStart); assertEquals(6L, torn.version)
        val message = assertFailsWith<IllegalArgumentException> { runBlocking { volume(CpSpec(version = 7, tailVersion = 8), CpSpec(version = 6, tailVersion = 9)).readCheckpoint(sb) } }.message!!
        assertTrue("no valid checkpoint pack" in message)
    }

    @Test
    fun aPackLengthOutsideItsBoundsIsNotAPackEvenWithAGoodTail() {
        // pack 1 is torn; pack 2 is good at its head and at the block its length names, so only the length can refuse it
        for (blocks in s_[2L, 513L].view) {
            val pack2 = CpSpec(version = 6, totalBlocks = blocks)
            val v = volume(CpSpec(version = 7, tailVersion = 9), pack2)
            runBlocking { v.write(PACK2 + blocks - 1, ByteBuffer.wrap(checkpointBlock(pack2))) }
            assertTrue("no valid checkpoint pack" in assertFailsWith<IllegalArgumentException> { runBlocking { v.readCheckpoint(sb) } }.message!!, "blocks $blocks")
        }
        for (blocks in s_[3L, 512L].view) {
            val v = volume(CpSpec(version = 7, tailVersion = 9), CpSpec(version = 6, totalBlocks = blocks))
            assertEquals(PACK2, runBlocking { v.readCheckpoint(sb) }.packStart, "blocks $blocks")
        }
    }

    @Test
    fun theNodeSummariesFollowACleanUmountOrAFastboot() {
        assertTrue(checkpoint(checkpointBlock(CpSpec(flags = CP_UMOUNT_FLAG))).existNodeSummaries)
        assertTrue(checkpoint(checkpointBlock(CpSpec(flags = CP_FASTBOOT_FLAG))).existNodeSummaries)
        assertTrue(!checkpoint(checkpointBlock(CpSpec(flags = CP_COMPACT_SUM_FLAG))).existNodeSummaries)
    }

    @Test
    fun theSitBitmapMustHaveABitForEverySitBlock() {
        // 55 SIT entries to a block: 28160 main segments need 512 SIT blocks, which the 64-byte bitmap's 512 bits cover; one more needs 513
        val fits = F2fsSuperblock.parse(superRecord(SuperSpec(mainSegs = 28160)).toSeries())
        checkpoint(checkpointBlock(CpSpec(userBlocks = 2800))).check(fits)
        val over = F2fsSuperblock.parse(superRecord(SuperSpec(mainSegs = 28161)).toSeries())
        assertTrue("513 SIT blocks" in refusal(over, checkpoint()))
    }

    @Test
    fun theNatBitsBlocksAreCountedForTheDoubledBitmapAndItsTail() {
        // 128 NAT segments: 8192 bytes of bitmap, doubled and 8 more is 16392 bytes, 5 blocks; with cp_payload 499 and the 8 fixed blocks that is 512, a whole segment
        val flags = CP_COMPACT_SUM_FLAG or CP_UMOUNT_FLAG or CP_NAT_BITS_FLAG
        fun checkWith(payload: Long) = checkpoint(checkpointBlock(CpSpec(startSum = payload + 1, flags = flags)).patched(160, 4, 4096)).check(F2fsSuperblock.parse(superRecord(SuperSpec(natSegs = 128, cpPayload = payload)).toSeries()))
        checkWith(498)
        assertTrue("insane cp_payload" in assertFailsWith<IllegalArgumentException> { checkWith(499) }.message!!)
    }

    @Test
    fun theSanityCheckRefusesWhatTheCRefuses() {
        class Case(val name: String, val block: ByteArray, val expected: String)
        val base = checkpointBlock()
        val flags = CP_COMPACT_SUM_FLAG or CP_UMOUNT_FLAG
        val cases = s_[
            Case("user_block_count 0", base.patched(8, 8, 0), "wrong user_block_count"),
            Case("user_block_count at the ceiling", base.patched(8, 8, 3072), "wrong user_block_count"),
            Case("valid_block_count over user", base.patched(16, 8, 2801), "wrong valid_block_count"),
            Case("valid_node_count over avail", base.patched(144, 4, 232958), "wrong valid_node_count"),
            Case("rsvd_segment_count 0", base.patched(24, 4, 0), "wrong layout, check the mkfs version"),
            Case("overprov_segment_count 0", base.patched(28, 4, 0), "wrong layout, check the mkfs version"),
            Case("rsvd_segment_count huge", base.patched(24, 4, 100), "the metadata areas take"),
            Case("node segment past main", base.patched(36, 4, 6), "outside the main area"),
            Case("node blkoff past segment", base.patched(68, 2, 512), "outside the main area"),
            Case("data segment past main", base.patched(88, 4, 6), "outside the main area"),
            Case("data blkoff past segment", base.patched(120, 2, 512), "outside the main area"),
            Case("data and node share a segment", base.patched(84, 4, 0), "same current segment"),
            Case("two node logs share a segment", base.patched(40, 4, 0), "same current segment"),
            Case("two data logs share a segment", base.patched(88, 4, 3), "same current segment"),
            Case("sit bitmap size", base.patched(156, 4, 63), "wrong bitmap size"),
            Case("nat bitmap size", base.patched(160, 4, 63), "wrong bitmap size"),
            Case("cp_pack_start_sum 0", base.patched(140, 4, 0), "wrong cp_pack_start_sum"),
            Case("cp_pack_start_sum too late", base.patched(140, 4, 506), "wrong cp_pack_start_sum"),
            Case("CP_ERROR_FLAG", base.patched(132, 4, flags or CP_ERROR_FLAG), "CP_ERROR_FLAG"),
            Case("large_nat_bitmap with the old checksum offset", base.patched(132, 4, flags or CP_LARGE_NAT_BITMAP_FLAG), "deprecated layout"),
        ]
        for (c in cases.view) assertTrue(c.expected in refusal(sb, checkpoint(c.block)), "${c.name}: expected \"${c.expected}\", got \"${assertFailsWith<IllegalArgumentException> { checkpoint(c.block).check(sb) }.message}\"")
    }

    @Test
    fun bitmapsThatDoNotFitThePackAreRefused() {
        val big = F2fsSuperblock.parse(superRecord(SuperSpec(natSegs = 128)).toSeries())
        val block = checkpointBlock().patched(160, 4, 4096)         // ((128 / 2) << 9) / 8 bytes of NAT bitmap: 192 + 64 + 4096 is more than one block
        assertTrue("bitmaps do not fit" in refusal(big, checkpoint(block)))
    }

    @Test
    fun anInsanePayloadWithNatBitsIsRefused() {
        val payloaded = F2fsSuperblock.parse(superRecord(SuperSpec(cpPayload = 503)).toSeries())
        val block = checkpointBlock(CpSpec(startSum = 504, flags = CP_COMPACT_SUM_FLAG or CP_UMOUNT_FLAG or CP_NAT_BITS_FLAG))
        assertTrue("insane cp_payload" in refusal(payloaded, checkpoint(block)))
        checkpoint(checkpointBlock(CpSpec(startSum = 504))).check(payloaded)
    }

    @Test
    fun aReadOnlyImageNeedsNoReservedSegmentsAndMaySharePersistentSegments() {
        val readOnly = F2fsSuperblock.parse(superRecord(SuperSpec(feature = SuperSpec().feature or F2FS_FEATURE_RO)).toSeries())
        val block = checkpointBlock().patched(24, 4, 0).patched(28, 4, 0).patched(84, 4, 0).patched(8, 8, 3072)
        checkpoint(block).check(readOnly)
        assertTrue("wrong layout" in refusal(sb, checkpoint(block)))
    }
}
