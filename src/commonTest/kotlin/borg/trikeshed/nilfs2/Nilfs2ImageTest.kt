package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The hand-built image of Nilfs2Fixture read the way the kernel reads a file: superblock, log, super root, DAT, checkpoint, ifile, bmap. */
class Nilfs2ImageTest {
    private fun image(img: ByteArray = fixtureImage()) = runBlocking { NilfsImage.open(volumeOf(img)) }

    private fun refused(message: String, body: suspend () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { runBlocking { body() } }
        assertTrue(message in (e.message ?: ""), "expected \"$message\" in \"${e.message}\"")
    }

    private fun broken(img: ByteArray, at: Int) {
        img[at] = (img[at] + 1).toByte()
    }

    @Test
    fun theImageOpensOnTheSuperBlockLogAndSuperRoot() {
        val i = image()
        assertEquals(1024, i.blockSize)
        assertEquals(1000L, i.sb.wtime, "both copies stand and agree on s_last_cno: the primary")
        assertEquals(FX_LOG.toLong(), i.log.start)
        assertEquals(FX_SUPER_ROOT.toLong(), i.log.superRoot)
        assertEquals(400, i.superRoot.sumBytes)
    }

    @Test
    fun theSecondarySuperBlockStandsWhenThePrimaryIsBroken() {
        val img = fixtureImage()
        broken(img, 1024 + 100)
        assertEquals(2000L, image(img).sb.wtime)
        val newer = fixtureImage()
        superBlockRecord(lastCno = 2, wtime = 2000).copyInto(newer, 126976)
        assertEquals(1000L, image(newer).sb.wtime, "equal s_last_cno: the primary")
    }

    @Test
    fun noSuperBlockMeansNoImage() {
        val img = fixtureImage()
        broken(img, 1024 + 100)
        broken(img, 126976 + 100)
        refused("couldn't find nilfs2 on the device: primary: nilfs2 superblock checksum") { NilfsImage.open(volumeOf(img)) }
        refused("couldn't find nilfs2 on the device") { NilfsImage.open(volumeOf(ByteArray(FX_BLOCK * FX_BLOCKS))) }
        refused("is too small for nilfs2") { NilfsImage.open(volumeOf(ByteArray(16384))) }
    }

    @Test
    fun theSegmentsMustFitTheDevice() {
        // 9 segments of 16 blocks need 144 one-KiB blocks; the device has 128 (and puts the secondary inside the segments, so the primary stands)
        refused("the 9 segments of 16 blocks need 144 blocks, the device has 128") { NilfsImage.open(volumeOf(fixtureImage(primary = superBlockRecord(nsegments = 9)))) }
        assertEquals(1000L, image(fixtureImage(primary = superBlockRecord(nsegments = 8))).sb.wtime)
    }

    @Test
    fun aBlockIsWithinTheDevice() = runBlocking {
        val i = image()
        assertEquals(FX_BLOCK, i.block(127).size)
        assertEquals(FX_BLOCK, i.block(0).size)
        refused("block 128 is outside the device's 128 blocks") { image().block(128) }
        refused("block -1 is outside the device's 128 blocks") { image().block(-1) }
        Unit
    }

    @Test
    fun aMappedBlockOfTheDatIsPhysical() = runBlocking {
        val i = image()
        assertEquals(30L, i.mapped(NILFS_DAT_INO, i.superRoot.dat.bmap, 2))
        assertEquals(null, i.mapped(NILFS_DAT_INO, i.superRoot.dat.bmap, 3))
        Unit
    }

    @Test
    fun theLogTheSuperBlockNamesMustHaveASuperRoot() {
        refused("has no super root") { NilfsImage.open(volumeOf(fixtureImage(logFlags = 3))) }
        refused("is not a log of sequence 5") { NilfsImage.open(volumeOf(fixtureImage(logSeq = 4))) }
        refused("s_last_pseg 480 is in segment 30, past the 7 segments") { NilfsImage.open(volumeOf(fixtureImage(primary = superBlockRecord(lastPseg = 480)))) }
        val sr = fixtureImage()
        broken(sr, FX_SUPER_ROOT * FX_BLOCK + 20)
        refused("is not a log of sequence 5") { NilfsImage.open(volumeOf(sr)) }
        refused("nilfs2 super root checksum") { NilfsImage.open(volumeOf(sr.sealedLog(FX_LOG, 16))) }
    }

    @Test
    fun theMetadataEntrySizesAreBounded() {
        refused("DAT entry size 16") { NilfsImage.open(volumeOf(fixtureImage(primary = superBlockRecord(datEntrySize = 16)))) }
        refused("checkpoint size 191") { NilfsImage.open(volumeOf(fixtureImage(primary = superBlockRecord(checkpointSize = 191)))) }
        refused("segment usage size 15") { NilfsImage.open(volumeOf(fixtureImage(primary = superBlockRecord(segmentUsageSize = 15)))) }
        refused("checkpoint size 1025") { NilfsImage.open(volumeOf(fixtureImage(primary = superBlockRecord(checkpointSize = 1025)))) }
    }

    @Test
    fun theDatTurnsVirtualBlocksIntoDiskBlocks() = runBlocking {
        val i = image()
        for (v in 1L..13L) assertEquals(16L + v, i.translate(v), "virtual block $v")
        refused("the DAT has no disk block for virtual block 14") { image().translate(14) }
        refused("the DAT has no disk block for virtual block 0") { image().translate(0) }
        refused("no DAT block holds the entry of virtual block 32") { image().translate(32) }
        Unit
    }

    @Test
    fun aCheckpointIsFoundInTheCheckpointFile() = runBlocking {
        val i = image()
        val cp = i.checkpoint(2)
        assertEquals(2L, cp.cno)
        assertEquals(28L, i.mapped(NILFS_IFILE_INO, cp.ifileInode.bmap, 3), "ifile block 3 is virtual block 12, at disk block 28")
        assertEquals(null, i.mapped(NILFS_IFILE_INO, cp.ifileInode.bmap, 4), "a hole")
        refused("checkpoint 1 is marked invalid") { image().checkpoint(1) }
        refused("checkpoint 0 is not within 1..2") { image().checkpoint(0) }
        refused("checkpoint 3 is not within 1..2") { image().checkpoint(3) }
        Unit
    }

    @Test
    fun anInodeIsFoundInTheIfile() = runBlocking {
        val i = image()
        val a = i.inode(12)
        assertEquals(3072L, a.size)
        assertEquals(3L, a.blocks)
        assertEquals(0x81a4, a.mode)
        assertEquals(1, a.linksCount)
        val b = i.inode(13)
        assertEquals(7168L, b.size)
        assertEquals(8L, b.blocks)
        assertTrue(NilfsBmap(b.bmap) { error("no read") }.large)
        refused("inode 14 was never written or is deleted") { image().inode(14) }
        refused("the ifile of checkpoint 2 has no block for inode 20") { image().inode(20) }
        refused("the ifile of checkpoint 2 has no block for inode 2") { image().inode(2) }
        refused("inode 5 is not an ifile inode") { image().inode(5) }
        refused("checkpoint 1 is marked invalid") { image().inode(12, 1) }
        Unit
    }

    @Test
    fun aDirectFilesBlocksAreReadAsSlices() = runBlocking {
        val blocks = image().fileBlocks(12)
        assertEquals(3, blocks.size)
        assertSeriesEquals(s_[0L, 1L, 2L], blocks α { it.blkoff }, "block offsets")
        assertSeriesEquals(s_[17L, 18L, 19L], blocks α { it.blocknr }, "disk blocks")
        for (k in 0 until 3) {
            val bytes = blocks[k].bytes
            assertEquals(FX_BLOCK, bytes.size)
            assertEquals((0xa0 + k).toByte(), bytes[0])
            assertEquals((0xa0 + k).toByte(), bytes[FX_BLOCK / 2])
            assertEquals((0xa0 + k).toByte(), bytes[FX_BLOCK - 1])
        }
        Unit
    }

    @Test
    fun aTreeFilesBlocksAreReadThroughItsBmapAndTheDat() = runBlocking {
        val blocks = image().fileBlocks(13)
        assertEquals(7, blocks.size)
        assertSeriesEquals((0 until 7).toSeries() α { it.toLong() }, blocks α { it.blkoff }, "block offsets")
        assertSeriesEquals((0 until 7).toSeries() α { 20L + it }, blocks α { it.blocknr }, "disk blocks")
        for (k in 0 until 7) {
            assertEquals(FX_BLOCK, blocks[k].bytes.size)
            assertEquals((0xb0 + k).toByte(), blocks[k].bytes[0])
            assertEquals((0xb0 + k).toByte(), blocks[k].bytes[FX_BLOCK - 1])
        }
        Unit
    }

    @Test
    fun theDatFileIsReadWithoutTheDat() = runBlocking {
        val i = image()
        val blocks = i.blocks(NILFS_DAT_INO, i.superRoot.dat)
        assertEquals(1, blocks.size)
        assertEquals(2L, blocks[0].blkoff)
        assertEquals(30L, blocks[0].blocknr)
    }

    @Test
    fun theLogsBlockMapAgreesWithTheDatAndTheBmaps() = runBlocking {
        val i = image()
        val files = s_[12L, 13L]
        for (f in files.view) {
            val read = i.fileBlocks(f)
            val mapped = i.log.blocks.view.filter { it.ino == f && it.data }
            assertEquals(read.size, mapped.size, "inode $f")
            for (k in 0 until read.size) {
                val info = mapped[k].binfo as NilfsBinfo.FileData
                assertEquals(read[k].blkoff, info.blkoff, "inode $f block $k offset")
                assertEquals(read[k].blocknr, mapped[k].blocknr, "inode $f block $k disk block")
                assertEquals(i.translate(info.vblocknr), mapped[k].blocknr, "inode $f block $k through the DAT")
            }
        }
        Unit
    }

    @Test
    fun aBadNodeOrDatEntryRefusesTheRead() {
        val badLeaf = fixtureImage()
        badLeaf[27 * FX_BLOCK + 1] = 5 // ino 13's leaf says level 5, its parent said 1
        refused("btree level mismatch: the node is at level 5, its parent said 1") { image(badLeaf.sealedLog(FX_LOG, 16)).fileBlocks(13) }

        val noEntry = fixtureImage()
        noEntry.putLe(30 * FX_BLOCK + 5 * 32, 0, 8) // the DAT entry of virtual block 5: ino 13's block 1
        refused("the DAT has no disk block for virtual block 5") { image(noEntry.sealedLog(FX_LOG, 16)).fileBlocks(13) }
    }
}
