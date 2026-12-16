package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The read path through a Volume: the hand-built image of F2fsFixture, an inode to its node blocks. */
class F2fsImageTest {
    private fun imageOf(spec: ImageSpec = ImageSpec(), edit: InMemoryVolume.() -> Unit = {}): F2fsImage = runBlocking { F2fsImage.open(f2fsVolume(spec).also(edit)) }

    private fun InMemoryVolume.put(lba: Long, bytes: ByteArray) = runBlocking { write(lba, ByteBuffer.wrap(bytes)) }

    private fun refusal(body: suspend () -> Unit): String = assertFailsWith<IllegalArgumentException> { runBlocking { body() } }.message!!

    @Test
    fun theImageOpensOnItsFirstSuperblockAndNewestCheckpoint() {
        val image = imageOf()
        assertEquals(0, image.read.copy); assertFalse(image.read.recovery)
        assertEquals(13L, image.sb.segmentCount)
        assertEquals(PACK1, image.checkpoint.packStart); assertEquals(7L, image.checkpoint.version)
        assertEquals(1, image.natJournal.count); assertEquals(0, image.sitJournal.count)
        assertEquals(VOLUME_BLOCKS, image.maxBlkaddr)
    }

    @Test
    fun aBadFirstSuperblockOpensOnTheSecondWithTheRecoveryFlag() {
        val image = imageOf(ImageSpec(super0 = superRecord(SuperSpec(magic = 0))))
        assertEquals(1, image.read.copy); assertTrue(image.read.recovery)
    }

    @Test
    fun aNatEntryResolvesOneNodeIdThroughTheVolume() {
        val image = imageOf()
        val five = runBlocking { image.natEntry(5) }                        // in the NAT block, copy 0
        assertEquals(5L, five.ino); assertEquals(MAIN_AREA + 6, five.blockAddr)
        val eight = runBlocking { image.natEntry(8) }
        assertEquals(MAIN_AREA + 9, eight.blockAddr)
    }

    @Test
    fun theJournalOutranksTheNatBlock() {
        val image = imageOf()
        // the NAT block still says node 3 is at MAIN + 1, a block of zeros; the journal in the checkpoint pack says MAIN + 4
        assertEquals(MAIN_AREA + 4, runBlocking { image.natEntry(3) }.blockAddr)
        assertEquals(3L, runBlocking { image.node(3) }.nid)
    }

    @Test
    fun theVersionBitmapPicksTheSecondCopyOfANatBlock() {
        val spec = ImageSpec(pack1 = CpSpec(version = 7, natBitmap = bitmapWith(64, 0)))
        val image = imageOf(spec) { put(NAT_AREA + 512, natBlock(Triple(5, 5L, MAIN_AREA + 99))) }
        assertEquals(MAIN_AREA + 99, runBlocking { image.natEntry(5) }.blockAddr)
        assertEquals(MAIN_AREA + 6, runBlocking { imageOf().natEntry(5) }.blockAddr)       // bit clear: the first copy
    }

    @Test
    fun aNodeWithNoBlockIsRefused() {
        val image = imageOf { put(NAT_AREA, natBlock(Triple(11, 5L, NEW_ADDR), Triple(13, 5L, COMPRESS_ADDR))) }
        assertTrue("node 4 has no block" in refusal { image.node(4) })
        assertTrue("node 11 has no block" in refusal { image.node(11) })
        assertEquals(COMPRESS_ADDR, runBlocking { image.natEntry(13) }.blockAddr)       // a NAT entry may hold it: it names no block to check
        assertTrue("node 13 has no block" in refusal { image.node(13) })
    }

    @Test
    fun aNatEntryOutsideTheMainAreaIsRefused() {
        val below = imageOf { put(NAT_AREA, natBlock(Triple(12, 5L, MAIN_AREA - 1))) }
        assertTrue("outside the main area" in refusal { below.natEntry(12) })
        val above = imageOf { put(NAT_AREA, natBlock(Triple(12, 5L, VOLUME_BLOCKS))) }
        assertTrue("outside the main area" in refusal { above.natEntry(12) })
        val last = imageOf { put(NAT_AREA, natBlock(Triple(12, 5L, VOLUME_BLOCKS - 1))) }
        assertEquals(VOLUME_BLOCKS - 1, runBlocking { last.natEntry(12) }.blockAddr)
        val first = imageOf { put(NAT_AREA, natBlock(Triple(12, 5L, MAIN_AREA))) }
        assertEquals(MAIN_AREA, runBlocking { first.natEntry(12) }.blockAddr)
    }

    @Test
    fun aNodeWhoseFooterNamesAnotherNodeIsRefused() {
        val image = imageOf { put(NAT_AREA, natBlock(Triple(4, 5L, MAIN_AREA + 7))) }       // node 4 is said to be node 6's block
        val message = refusal { image.node(4) }
        assertTrue("footer for node 6" in message, message)
    }

    @Test
    fun anInodeIsReadFromItsNodeBlock() {
        val image = imageOf()
        val root = runBlocking { image.inode(3) }
        assertEquals(0x41ed, root.mode); assertEquals(4096L, root.size)
        val file = runBlocking { image.inode(5) }
        assertEquals(0x81a4, file.mode); assertEquals(3 * 4096L + 100, file.size); assertEquals(1L, file.links); assertEquals(2L, file.blocks)
        assertEquals(3L, file.pino); assertEquals(4L, file.nameLen); assertEquals('f'.code, file.name.u8(0)); assertEquals('e'.code, file.name.u8(3))
        assertEquals(77L, file.xattrNid); assertEquals(0x1234L, file.flags)
        assertEquals(F2FS_EXTRA_ATTR, file.inline)
        assertEquals(36, file.extraIsize); assertEquals(0, file.inlineXattrSize)
        assertEquals(914, file.addrsPerInode)                              // 923 - 36 / 4
        assertEquals(MAIN_AREA + 100, file.addr(0))
        assertEquals(6L, file.nidAt(0)); assertEquals(0L, file.nidAt(1)); assertEquals(7L, file.nidAt(2)); assertEquals(0L, file.nidAt(3)); assertEquals(0L, file.nidAt(4))
    }

    @Test
    fun aNodeThatIsNotAnInodeIsRefusedAsOne() {
        val image = imageOf()
        assertTrue("not an inode" in refusal { image.inode(6) })
    }

    @Test
    fun anInodesNodeBlocksAreItsNodeTreeInTheCsOrder() {
        val image = imageOf()
        val tree = runBlocking { image.nodeBlocks(5) }
        // the inode, direct node 6 (i_nid[0]), then indirect node 7 (i_nid[2]) and the direct nodes 8 and 9 under it: node.c's noffset 0, 1, 3, 4, 5
        assertEquals(5, tree.size)
        assertEquals(5L, tree[0].nid); assertEquals(6L, tree[1].nid); assertEquals(7L, tree[2].nid); assertEquals(8L, tree[3].nid); assertEquals(9L, tree[4].nid)
        assertEquals(0, tree[0].offsetInTree); assertEquals(1, tree[1].offsetInTree); assertEquals(3, tree[2].offsetInTree)
        assertEquals(4, tree[3].offsetInTree); assertEquals(5, tree[4].offsetInTree)
        assertTrue(tree[0].isInode); assertFalse(tree[1].isInode)
        // each is a slice of its block: the data addresses of the direct nodes, the node ids of the indirect one
        assertEquals(1018, tree[1].pointersPerBlock)
        assertEquals(MAIN_AREA + 200, tree[1].addr(0)); assertEquals(MAIN_AREA + 201, tree[1].addr(1)); assertEquals(0L, tree[1].addr(2))
        assertEquals(8L, tree[2].nidAt(0)); assertEquals(9L, tree[2].nidAt(1)); assertEquals(0L, tree[2].nidAt(2))
        assertEquals(MAIN_AREA + 300, tree[3].addr(0)); assertEquals(MAIN_AREA + 400, tree[4].addr(5))
        assertEquals(4096, tree[1].block.size)
    }

    @Test
    fun aNodeFooterCarriesItsCheckpointVersionAndTheNextNodeBlock() {
        val tree = runBlocking { imageOf().nodeBlocks(5) }
        assertEquals(7L, tree[0].cpVer); assertEquals(4242L, tree[0].nextBlkaddr)
        assertEquals(7L, tree[3].cpVer); assertEquals(4242L, tree[3].nextBlkaddr)
        assertEquals(5L, tree[1].ino); assertEquals(1L shl OFFSET_BIT_SHIFT, tree[1].flag)
    }

    @Test
    fun theSecondIndirectAndTheDoubleIndirectNodesAreWalkedInTheCsOrder() {
        val tree = runBlocking { imageOf().nodeBlocks(12) }
        // i_nid[3] is indirect node 13 over direct node 15; i_nid[4] is double indirect node 14 over indirect node 16 over direct node 17
        assertEquals(6, tree.size)
        assertEquals(12L, tree[0].nid); assertEquals(13L, tree[1].nid); assertEquals(15L, tree[2].nid)
        assertEquals(14L, tree[3].nid); assertEquals(16L, tree[4].nid); assertEquals(17L, tree[5].nid)
        // node.c get_node_path's noffset for 1018 pointers a node
        assertEquals(0, tree[0].offsetInTree); assertEquals(1022, tree[1].offsetInTree); assertEquals(1023, tree[2].offsetInTree)
        assertEquals(2041, tree[3].offsetInTree); assertEquals(3061, tree[4].offsetInTree); assertEquals(3064, tree[5].offsetInTree)
        assertEquals(MAIN_AREA + 500, tree[2].addr(0)); assertEquals(MAIN_AREA + 600, tree[5].addr(0))
        assertEquals(15L, tree[1].nidAt(0)); assertEquals(16L, tree[3].nidAt(1)); assertEquals(0L, tree[3].nidAt(0)); assertEquals(17L, tree[4].nidAt(2))
    }

    @Test
    fun aDirectoryWithNoNodesBelowIsItsInodeAlone() {
        val tree = runBlocking { imageOf().nodeBlocks(3) }
        assertEquals(1, tree.size); assertEquals(3L, tree[0].nid)
    }

    @Test
    fun anInodeBeneathAnInodeIsRefused() {
        val image = imageOf { put(MAIN_AREA + 7, inodeBlock(6, 0x81a4, 0, emptySeriesOf(), emptySeriesOf())) }
        assertTrue("under inode 5 is an inode" in refusal { image.nodeBlocks(5) })
    }

    @Test
    fun aSitEntryIsReadFromTheCurrentCopyOfItsBlock() {
        val image = imageOf()
        val three = runBlocking { image.sitEntry(3) }
        assertEquals(3, three.validBlocks); assertEquals(1, three.type); assertEquals(12345L, three.mtime)
        assertEquals(0, runBlocking { image.sitEntry(4) }.validBlocks)
        val second = imageOf(ImageSpec(pack1 = CpSpec(version = 7, sitBitmap = bitmapWith(64, 0)))) { put(SIT_AREA + 512, ByteArray(4096).also { sitEntryBytes(1, 0b1).copyInto(it, 3 * SIT_ENTRY_BYTES) }) }
        assertEquals(1, runBlocking { second.sitEntry(3) }.validBlocks)
    }

    @Test
    fun theSitJournalOutranksTheSitBlock() {
        val image = imageOf(ImageSpec(sitJournalSegno = 2))
        assertEquals(1, image.sitJournal.count)
        assertEquals(2, runBlocking { image.sitEntry(2) }.validBlocks)      // the SIT block's entry for segment 2 is empty
        assertEquals(3, runBlocking { image.sitEntry(3) }.validBlocks)
    }

    @Test
    fun aSitEntryThatDisagreesWithItsMapIsRefused() {
        val image = imageOf { put(SIT_AREA, ByteArray(4096).also { sitEntryBytes(5, 0b11).copyInto(it, 1 * SIT_ENTRY_BYTES) }) }
        assertTrue("vblocks says 5" in refusal { image.sitEntry(1) })
    }

    @Test
    fun aSegmentsSummaryIsReadFromTheSsa() {
        val summary = runBlocking { imageOf().summary(2) }
        assertEquals(5L, summary.entry(0).nid); assertEquals(6L, summary.entry(1).nid); assertEquals(7, summary.entry(1).ofsInNode)
        assertEquals(SUM_TYPE_DATA, summary.entryType); assertEquals(0xdeadbeefL, summary.checkSum)
        assertEquals(0L, runBlocking { imageOf().summary(3) }.entry(0).nid)
    }

    @Test
    fun theDataLogsOwnSummaryBlocksCarryTheJournalsWithoutTheCompactFlag() {
        // CP_UMOUNT_FLAG: the node logs' summaries follow the data logs', six summary blocks from the pack's end; without it, three
        for (flags in s_[CP_UMOUNT_FLAG, CP_FASTBOOT_FLAG, 0L].view) {
            val pack = CpSpec(version = 7, flags = flags, totalBlocks = 12)
            val image = imageOf(ImageSpec(pack1 = pack, pack2 = CpSpec(version = 6, flags = flags, totalBlocks = 12), compact = false, sitJournalSegno = 2))
            assertEquals(MAIN_AREA + 4, runBlocking { image.natEntry(3) }.blockAddr, "flags $flags")
            assertEquals(2, runBlocking { image.sitEntry(2) }.validBlocks, "flags $flags")
        }
    }

    @Test
    fun aJournalWithMoreEntriesThanItsSlotHoldsIsRefused() {
        for ((nats, sits, what) in s_[Triple(39, 0, "nats 39"), Triple(0, 7, "sits 7")].view) {
            val v = f2fsVolume().also { v -> for (start in s_[PACK1, PACK2].view) v.put(start + 1, ByteArray(4096).also { it[0] = nats.toByte(); it[507] = sits.toByte() }) }
            assertTrue("invalid journal entries" in refusal { F2fsImage.open(v) }, what)
        }
        val full = f2fsVolume().also { v -> for (start in s_[PACK1, PACK2].view) v.put(start + 1, ByteArray(4096).also { it[0] = 38; it[507] = 6 }) }
        val image = runBlocking { F2fsImage.open(full) }
        assertEquals(38, image.natJournal.count); assertEquals(6, image.sitJournal.count)
    }

    @Test
    fun anImageWithNoValidSuperblockOrCheckpointIsRefused() {
        assertTrue("no valid f2fs superblock" in refusal { F2fsImage.open(f2fsVolume(ImageSpec(super0 = ByteArray(3072), super1 = ByteArray(3072)))) })
        assertTrue("no valid checkpoint pack" in refusal { F2fsImage.open(f2fsVolume(ImageSpec(pack1 = CpSpec(tailVersion = 9), pack2 = CpSpec(version = 6, tailVersion = 9)))) })
    }

    @Test
    fun aVolumeSmallerThanTheSuperblocksIsRefused() {
        assertTrue("no valid f2fs superblock" in refusal { F2fsImage.open(InMemoryVolume(4096, 1)) })
    }

    @Test
    fun theMountsSegmentCountEndsTheFilesystemWhereTheMainAreaEnds() {
        // the record says 14 segments; the main area ends after 13 (sanity_check_area_boundary's "Fix alignment"), and MAX_BLKADDR is there
        val image = imageOf(ImageSpec(super0 = superRecord().patched(48, 4, 14).sealed(), super1 = superRecord().patched(48, 4, 14).sealed()))
        assertEquals(14L, image.sb.segmentCount); assertEquals(VOLUME_BLOCKS, image.maxBlkaddr)
        assertTrue("outside the filesystem" in refusal { image.block(VOLUME_BLOCKS) })
    }

    @Test
    fun aBlockOutsideTheFilesystemIsRefused() {
        val image = imageOf()
        assertTrue("outside the filesystem" in refusal { image.block(VOLUME_BLOCKS) })
        assertTrue("outside the filesystem" in refusal { image.block(SEG0 - 1) })
        assertEquals(4096, runBlocking { image.block(SEG0) }.size)
    }

    // inodes by themselves: the layouts of f2fs_inode that depend on the superblock's features and the inode's flags

    private val plain = F2fsSuperblock.parse(superRecord(SuperSpec(feature = F2FS_FEATURE_SB_CHKSUM)).toSeries())

    private fun inode(sb: F2fsSuperblock, block: ByteArray) = F2fsInode.of(F2fsNode(block.toSeries()), sb)

    @Test
    fun anInodeWithoutExtraAttributesKeepsItsAddressesAtTheEndOfTheOldLayout() {
        val i = inode(plain, inodeBlock(5, 0x81a4, 10, s_[777L, 888L], s_[6L], extraIsize = 0))
        assertEquals(0, i.extraIsize); assertEquals(0, i.inlineXattrSize)
        assertEquals(923, i.addrsPerInode)                                 // (4096 - 360 - 20 - 24) / 4
        assertEquals(777L, i.addr(0)); assertEquals(888L, i.addr(1)); assertEquals(0L, i.addr(2))
        assertEquals(6L, i.nidAt(0))
    }

    @Test
    fun anInlineXattrTakesItsAddressWordsFromTheEnd() {
        val flexible = F2fsSuperblock.parse(superRecord().toSeries())
        val i = inode(flexible, inodeBlock(5, 0x81a4, 10, s_[777L], emptySeriesOf(), extraIsize = 36, inlineXattrSize = 20, inline = F2FS_EXTRA_ATTR or F2FS_INLINE_XATTR))
        assertEquals(36, i.extraIsize); assertEquals(20, i.inlineXattrSize)    // with flexible_inline_xattr the size is the inode's own field
        assertEquals(923 - 9 - 20, i.addrsPerInode)
        assertEquals(777L, i.addr(0))                                      // after the 36 bytes of extra attributes, at 396
        assertTrue("outside the inode's 894 addresses" in assertFailsWith<IllegalArgumentException> { i.addr(894) }.message!!)
        assertEquals(20, inode(flexible, inodeBlock(5, 0x81a4, 10, emptySeriesOf(), emptySeriesOf(), extraIsize = 36, inlineXattrSize = 20)).inlineXattrSize)   // whatever the inline flags say
        // without the flexible feature the size is a default whenever the inode says it has an inline xattr or dentry
        val withXattr = inode(plain, inodeBlock(5, 0x81a4, 10, emptySeriesOf(), emptySeriesOf(), extraIsize = 0, inline = F2FS_INLINE_XATTR))
        val withDentry = inode(plain, inodeBlock(5, 0x41ed, 10, emptySeriesOf(), emptySeriesOf(), extraIsize = 0, inline = F2FS_INLINE_DENTRY))
        val withData = inode(plain, inodeBlock(5, 0x81a4, 10, emptySeriesOf(), emptySeriesOf(), extraIsize = 0, inline = F2FS_INLINE_DATA))
        assertEquals(50, withXattr.inlineXattrSize); assertEquals(50, withDentry.inlineXattrSize); assertEquals(0, withData.inlineXattrSize)
        assertEquals(873, withXattr.addrsPerInode)
    }

    @Test
    fun theFiveNodeIdsOfAnInodeAreRangeChecked() {
        val i = inode(plain, inodeBlock(5, 0x81a4, 10, emptySeriesOf(), s_[1L, 2L, 3L, 4L, 5L], extraIsize = 0))
        assertEquals(5L, i.nidAt(4))
        assertTrue("outside the inode's 5 ids" in assertFailsWith<IllegalArgumentException> { i.nidAt(5) }.message!!)
        assertTrue("outside a direct node's 1018" in assertFailsWith<IllegalArgumentException> { F2fsNode(pointerBlock(6, 5, 1).toSeries()).addr(1018) }.message!!)
        assertTrue("outside an indirect node's 1018" in assertFailsWith<IllegalArgumentException> { F2fsNode(pointerBlock(6, 5, 1).toSeries()).nidAt(1018) }.message!!)
    }
}
