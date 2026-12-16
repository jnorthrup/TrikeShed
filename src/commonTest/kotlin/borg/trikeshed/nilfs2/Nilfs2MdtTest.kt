package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Nilfs2MdtTest {
    private fun refused(message: String, body: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { body() }
        assertTrue(message in (e.message ?: ""), "expected \"$message\" in \"${e.message}\"")
    }

    private fun superRoot(img: ByteArray = fixtureImage()) = NilfsSuperRoot.parse(img.toSeries().field(FX_SUPER_ROOT * FX_BLOCK, FX_BLOCK), 128, FX_SEED)

    @Test
    fun theDiskReadersAreLittleEndianAndBounded() {
        val b = hex("0102030405060708").toSeries()
        assertEquals(0x01, b.u8(0))
        assertEquals(0xff, hex("ff").toSeries().u8(0))
        assertEquals(0x0201, b.u16le(0))
        assertEquals(0x0807, b.u16le(6))
        assertEquals(8, b.field(0, 8).size)
        assertEquals(0x05, b.field(4, 4)[0].toInt())
        refused("field 5+4 is outside a buffer of 8 bytes") { b.field(5, 4) }
        refused("field -1+2") { b.field(-1, 2) }
        assertEquals(0, b.field(8, 0).size)
    }

    @Test
    fun aVolumeReadIsASliceOfWholeVolumeBlocks() = runBlocking {
        val v = InMemoryVolume(512, 8)
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        v.write(0, borg.trikeshed.userspace.nio.ByteBuffer.wrap(bytes))
        val s = v.readSeries(1000, 100) // two volume blocks, 488 bytes into the first
        assertEquals(100, s.size)
        for (k in 0 until 100) assertEquals(bytes[1000 + k], s[k], "byte $k")
        assertEquals(bytes[4095], v.readSeries(4095, 1)[0])
        assertFailsWith<IllegalArgumentException> { v.readSeries(4095, 2) }
        assertFailsWith<IllegalArgumentException> { v.readSeries(-1, 2) }
        assertFailsWith<IllegalArgumentException> { v.readSeries(0, 0) }
        Unit
    }

    @Test
    fun theAllocatorPlacesEntriesInGroups() {
        val dat = NilfsPalloc(1024, 32)
        assertEquals(32, dat.entriesPerBlock)
        assertEquals(8192L, dat.entriesPerGroup)
        assertEquals(256, dat.groupsPerDescBlock)
        assertEquals(257L, dat.blocksPerGroup)
        assertEquals(65793L, dat.blocksPerDescBlock)
        // block 0 is the descriptor block, 1 the first group's bitmap, the entries from 2
        for ((nr, blkoff) in s_[0L j 2L, 31L j 2L, 32L j 3L, 8191L j 257L, 8192L j 259L, 8192L * 256 j 65795L].view) assertEquals(blkoff, dat.entryBlkoff(nr), "entry $nr")
        for ((nr, at) in s_[0L j 0, 1L j 32, 33L j 32, 31L j 992, 8192L j 0].view) assertEquals(at, dat.entryOffset(nr), "entry $nr")
    }

    /** An entry size that does not divide a group (8192 entries of 48 bytes make 21 to a block): the offset is within the group. */
    @Test
    fun anEntrySizeThatDoesNotDivideTheGroupStillPlacesEntries() {
        val p = NilfsPalloc(1024, 48)
        assertEquals(21, p.entriesPerBlock)
        assertEquals(392L, p.blocksPerGroup)
        assertEquals(394L, p.entryBlkoff(8197))
        assertEquals(240, p.entryOffset(8197))
        assertEquals(2L + 8191 / 21, p.entryBlkoff(8191))
        assertEquals(10 * 48, p.entryOffset(8192L * 3 + 10))
    }

    @Test
    fun theIfileHoldsEightInodesToAKiBlock() {
        val ifile = NilfsPalloc(1024, 128)
        assertEquals(8, ifile.entriesPerBlock)
        assertEquals(2L, ifile.entryBlkoff(2))
        assertEquals(2L, ifile.entryBlkoff(7))
        assertEquals(3L, ifile.entryBlkoff(12))
        assertEquals(512, ifile.entryOffset(12))
        assertEquals(256, ifile.entryOffset(2))
        assertEquals(2L, NilfsPalloc(4096, 32).entryBlkoff(127))
        assertEquals(3L, NilfsPalloc(4096, 32).entryBlkoff(128))
    }

    @Test
    fun theCheckpointFilePutsTheHeaderBeforeCheckpointOne() {
        val cp = NilfsCpfile(1024, 192)
        assertEquals(5, cp.entriesPerBlock)
        assertEquals(1, cp.firstEntryOffset)
        for ((cno, at) in s_[1L j (0L j 192), 2L j (0L j 384), 4L j (0L j 768), 5L j (1L j 0), 9L j (1L j 768), 10L j (2L j 0)].view) {
            assertEquals(at.a, cp.blkoff(cno), "block of $cno")
            assertEquals(at.b, cp.offset(cno), "offset of $cno")
        }
        assertEquals(1, NilfsCpfile(4096, 64).firstEntryOffset)
        assertEquals(2, NilfsCpfile(4096, 16).firstEntryOffset)
    }

    @Test
    fun aCheckpointEntryDecodes() {
        val img = fixtureImage()
        val cp = NilfsCheckpoint.parse(img.toSeries().field(29 * FX_BLOCK + 384, 192), 2)
        assertEquals(2L, cp.cno)
        assertEquals(13L, cp.inodesCount)
        assertEquals(0L, cp.flags)
        assertTrue(!cp.invalid && !cp.snapshot && !cp.minor)
        assertEquals(1, cp.ifileInode.linksCount)
        assertEquals(12L, cp.ifileInode.bmap.u64le(8 + 8 * 3), "the ifile inode's direct slot 3, a slice of the entry")
        refused("checkpoint 1 is marked invalid") { NilfsCheckpoint.parse(img.toSeries().field(29 * FX_BLOCK + 192, 192), 1) }
        refused("a nilfs2 checkpoint is at least 192 bytes, not 191") { NilfsCheckpoint.parse(img.toSeries().field(29 * FX_BLOCK + 384, 191), 2) }
    }

    @Test
    fun theCheckpointFlagsAreBitsNotValues() {
        fun flagged(flags: Long): NilfsCheckpoint {
            val img = fixtureImage()
            img.putLe(29 * FX_BLOCK + 384, flags, 4)
            return NilfsCheckpoint.parse(img.toSeries().field(29 * FX_BLOCK + 384, 192), 2)
        }
        assertTrue(flagged(1).snapshot && !flagged(1).minor)
        assertTrue(flagged(8).minor && !flagged(8).snapshot)
        assertTrue(!flagged(4).snapshot && !flagged(4).minor && !flagged(4).invalid)
        refused("checkpoint 2 is marked invalid") { flagged(2) }
        refused("checkpoint 2 is marked invalid") { flagged(3) }
    }

    @Test
    fun aSuperRootDecodesItsInodes() {
        val sr = superRoot()
        assertEquals(400, sr.sumBytes)
        assertEquals(30L, sr.dat.bmap.u64le(8 + 8 * 2), "the DAT's direct slot 2")
        assertEquals(13L, sr.cpfile.bmap.u64le(8), "the checkpoint file's direct slot 0")
        assertEquals(1, sr.dat.linksCount)
        assertEquals(0L, sr.sufile.blocks)
    }

    @Test
    fun aSuperRootThatDoesNotSumIsRefused() {
        val img = fixtureImage()
        img[FX_SUPER_ROOT * FX_BLOCK + 100] = 9
        refused("super root checksum") { superRoot(img) }
        val sumField = fixtureImage()
        sumField[FX_SUPER_ROOT * FX_BLOCK] = (sumField[FX_SUPER_ROOT * FX_BLOCK] + 1).toByte()
        refused("super root checksum") { superRoot(sumField) }
        val outside = fixtureImage()
        outside[FX_SUPER_ROOT * FX_BLOCK + 500] = 9 // past sr_bytes 400: not summed
        assertEquals(400, superRoot(outside).sumBytes)
        val none = fixtureImage()
        none.putLe(FX_SUPER_ROOT * FX_BLOCK + 4, 0, 2)
        refused("sr_bytes is 0") { superRoot(none) }
        val huge = fixtureImage()
        huge.putLe(FX_SUPER_ROOT * FX_BLOCK + 4, 1025, 2)
        refused("sr_bytes is 1025") { superRoot(huge) }
        refused("a nilfs2 super root is 400 bytes, not 399") { NilfsSuperRoot.parse(fixtureImage().toSeries().field(FX_SUPER_ROOT * FX_BLOCK, 399), 128, FX_SEED) }
    }

    @Test
    fun anInodeIsAtLeast128Bytes() {
        val i = NilfsInode.parse(fixtureImage().toSeries().field(28 * FX_BLOCK + 4 * 128, 128))
        assertEquals(3072L, i.size)
        assertEquals(3L, i.blocks)
        assertEquals(0x81a4, i.mode)
        assertEquals(1, i.linksCount)
        assertEquals(56, i.bmap.size)
        refused("a nilfs2 inode is at least 128 bytes, not 127") { NilfsInode.parse(ByteArray(127).toSeries()) }
    }
}
