package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The LEB properties tree: its geometry from the superblock, the bit-packed nnode and pnode, and the walk from the master's root nnode to the properties
 * of one LEB (free, dirty, and used as what is left). The fixture's LPT is one level of nnode over pnodes; a second fixture is two levels.
 */
class UbifsLptTest {
    val sb = UbifsSuperblock.parse(leb0(), LEB_BYTES, VOLUME_LEBS)
    val geometry = UbifsLptGeometry(sb)

    fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    /** An LPT node with its first 16 bits, the crc16 of the rest, recomputed: the crc16 is checked against the generated literals elsewhere. */
    fun ByteArray.sealedLpt(): ByteArray = also {
        val crc = toSeries().crc16(0xffff, UBIFS_LPT_CRC_BYTES, size - UBIFS_LPT_CRC_BYTES)
        this[0] = crc.toByte()
        this[1] = (crc ushr 8).toByte()
    }

    fun image(bytes: ByteArray = ubifsBytes()): UbifsImage = runBlocking { UbifsImage.open(ubifsVolume(bytes), LEB_BYTES) }

    fun props(image: UbifsImage, lnum: Int): UbifsLprops = runBlocking { image.lprops(lnum) }

    @Test
    fun bitsAreTakenLowBitFirstFromByteZero() {
        val bytes = hex("b3 1f").toSeries() // 0x1fb3 as a little-endian stream: 1011 0011, 0001 1111
        assertEquals(0x3L, bytes.unpackBits(0, 4)); assertEquals(0xfbL, bytes.unpackBits(4, 8)); assertEquals(0x1fb3L, bytes.unpackBits(0, 16))
        assertEquals(0x3f6L, bytes.unpackBits(3, 13), "a field that starts inside a byte and spans two")
    }

    @Test
    fun theCrc16IsTheKernelsWithItsRegisterStartedAtMinusOne() {
        assertEquals(0x4b37, "123456789".encodeToByteArray().toSeries().crc16(0xffff, 0, 9), "the published CRC-16/MODBUS check value")
    }

    @Test
    fun theGeometryIsDoCalcLptGeom() {
        println("lpt: height ${geometry.lptHght}, ${geometry.pnodeCnt} pnodes of ${geometry.pnodeSz} bytes, ${geometry.nnodeCnt} nnode of ${geometry.nnodeSz} bytes, ltab ${geometry.ltabSz}")
        assertEquals(1, geometry.lptHght); assertEquals(3, geometry.pnodeCnt); assertEquals(1, geometry.nnodeCnt)
        assertEquals(11, geometry.spaceBits, "fls(15360) - 3"); assertEquals(2, geometry.lptLnumBits); assertEquals(14, geometry.lptOffsBits)
        assertEquals(14, geometry.lptSpcBits); assertEquals(3, geometry.pcntBits); assertEquals(5, geometry.lnumBits)
        assertEquals(14, geometry.pnodeSz, "16 + 4 + 4 x (11 + 11 + 1) = 112 bits"); assertEquals(11, geometry.nnodeSz, "16 + 4 + 4 x (2 + 14) = 84 bits")
        assertEquals(10, geometry.ltabSz); assertEquals(163, geometry.lsaveSz)
    }

    @Test
    fun theBigModelAddsAPnodeNumberToEachNodeAndALargerMaxLebCntAddsLevels() {
        val big = UbifsLptGeometry(UbifsSuperblock.parse(sbWith { putLe32(28, 0x0A) }, LEB_BYTES, VOLUME_LEBS))
        assertEquals(15, big.pnodeSz, "112 + 3 pcnt bits, rounded up"); assertEquals(11, big.nnodeSz)
        assertEquals(2, UbifsLptGeometry(UbifsSuperblock.parse(sbWith { putLe32(44, 40) }, LEB_BYTES, VOLUME_LEBS)).lptHght)
        assertEquals(3, UbifsLptGeometry(UbifsSuperblock.parse(sbWith { putLe32(44, 200) }, LEB_BYTES, VOLUME_LEBS)).lptHght)
    }

    @Test
    fun aPnodeUnpacksToFourLebPropertiesAndAnnodeToFourBranches() {
        val p0 = geometry.unpackPnode(LPT_PNODE_0.toSeries(), 0)
        assertEquals(_l[15128, 14864, 14360, 15360], p0.view.map { it.free })
        assertEquals(_l[0, 0, 1000, 0], p0.view.map { it.dirty })
        assertEquals(_l[true, false, false, false], p0.view.map { it.index })
        assertEquals(_l[232, 496, 0, 0], p0.view.map { it.used(LEB_BYTES) })
        val nn = geometry.unpackNnode(LPT_NNODE.toSeries(), 1, 1)
        assertEquals(_l[5, 5, 0, 0], nn.view.map { it.a }); assertEquals(_l[11, 25, 0, 0], nn.view.map { it.b })
        assertEquals(_l[15360, 15360, 15360, 15360], geometry.emptyPnode().view.map { it.free })
    }

    @Test
    fun anLptNodeIsRefusedForItsCrcTypeLengthAndBranches() {
        assertTrue("invalid crc in LPT node" in refusal { geometry.unpackPnode(LPT_PNODE_0.copyOf().also { it[5] = 1 }.toSeries(), 0) })
        assertTrue("invalid type (0) in LPT node type 1" in refusal { geometry.unpackNnode(LPT_NNODE.copyOf().also { it[2] = (it[2].toInt() and 0xf0).toByte() }.sealedLpt().toSeries(), 1, 1) })
        assertTrue("is 14 bytes, the buffer holds 10: truncated" in refusal { geometry.unpackPnode(LPT_PNODE_0.copyOf(10).toSeries(), 0) })
        // branch 0's lnum field 0 -> 3: LEB 8, not in the LPT area 5..6 and not lpt_last + 1
        assertTrue("outside the LPT area 5..6" in refusal { geometry.unpackNnode(LPT_NNODE.copyOf().also { it[2] = (it[2].toInt() or 0x30).toByte() }.sealedLpt().toSeries(), 1, 1) })
        // pnode 1's first LEB with a dirty of 8 over a free of 15360
        assertTrue("bad pnode 1: LEB property 0 has free 15360 and dirty 8" in refusal { geometry.unpackPnode(LPT_PNODE_1.copyOf().also { it[3] = (it[3].toInt() or 0x80).toByte() }.sealedLpt().toSeries(), 1) })
    }

    @Test
    fun theBigModelStoresEachNodesNumberAndHoldsItToItsPlaceInTheTree() {
        val big = UbifsLptGeometry(UbifsSuperblock.parse(sbWith { putLe32(28, 0x0A) }, LEB_BYTES, VOLUME_LEBS))
        assertEquals(_l[15360, 15360, 15360, 15360], big.unpackPnode(BIG_PNODE_1.toSeries(), 1).view.map { it.free })
        assertTrue("pnode number 1 is not the 2 its place in the tree gives" in refusal { big.unpackPnode(BIG_PNODE_1.toSeries(), 2) })
        val nn = big.unpackNnode(BIG_NNODE.toSeries(), 1, 1)
        assertEquals(_l[5, 5, 0, 0], nn.view.map { it.a }); assertEquals(_l[11, 26, 0, 0], nn.view.map { it.b })
        assertTrue("nnode number 1 is not the 5 its place in the tree gives" in refusal { big.unpackNnode(BIG_NNODE.toSeries(), 1, 5) })
    }

    @Test
    fun anNnodeBelowLevelOneAndAnUnwrittenBranchWithAnOffsetAreRefused() {
        assertTrue("an nnode at level 0" in refusal { geometry.unpackNnode(LPT_NNODE.toSeries(), 0, 1) })
        // branch 2's lnum field is 2 (lpt_last + 1: unwritten); its offs bits start at bit 54, the low bit of which is bit 6 of byte 6
        assertTrue("bad nnode branch 2: an unwritten branch has offs 1, not 0" in refusal {
            geometry.unpackNnode(LPT_NNODE.copyOf().also { it[6] = (it[6].toInt() or 0x40).toByte() }.sealedLpt().toSeries(), 1, 1)
        })
    }

    @Test
    fun theWalkFromTheMastersRootFindsEachLebsProperties() {
        val image = image()
        val p8 = props(image, 8)
        println("LEB 8: free ${p8.free}, dirty ${p8.dirty}, used ${p8.used(LEB_BYTES)}, index ${p8.index}")
        assertEquals(15128, p8.free); assertEquals(0, p8.dirty); assertEquals(232, p8.used(LEB_BYTES)); assertTrue(p8.index, "LEB 8 holds the index")
        val p9 = props(image, 9)
        assertEquals(14864, p9.free); assertEquals(0, p9.dirty); assertEquals(496, p9.used(LEB_BYTES)); assertFalse(p9.index)
        val p10 = props(image, 10)
        assertEquals(14360, p10.free); assertEquals(1000, p10.dirty); assertEquals(0, p10.used(LEB_BYTES))
        assertEquals(15360, props(image, 11).free)
        assertEquals(15360, props(image, 13).free, "pnode 1, written")
        assertEquals(15360, props(image, 16).free, "pnode 2, never written: empty LEBs"); assertEquals(0, props(image, 17).dirty)
    }

    @Test
    fun theTotalsOfTheMainAreaAreTheSumOfItsLebs() {
        val image = image()
        val all = (image.sb.mainFirst until image.sb.lebCnt).toSeries() α { props(image, it) }
        assertEquals(image.master.totalFree, all.view.sumOf { it.free.toLong() })
        assertEquals(image.master.totalDirty, all.view.sumOf { it.dirty.toLong() })
        assertEquals(image.master.totalUsed, all.view.sumOf { it.used(LEB_BYTES).toLong() })
        assertEquals(image.master.emptyLebs, all.view.count { it.free == LEB_BYTES }, "the master's empty LEB count is the LEBs with all their bytes free")
    }

    @Test
    fun aLebOutsideTheMainAreaHasNoProperties() {
        val image = image()
        assertTrue("LEB 7 is not in the main area 8..17" in refusal { props(image, 7) })
        assertTrue("LEB 18 is not in the main area 8..17" in refusal { props(image, 18) })
    }

    @Test
    fun aTornPnodeIsRefusedByItsCrcAtTheWalk() {
        val image = image(ubifsBytes { this[at(5, 11 + 3)] = (this[at(5, 11 + 3)].toInt() xor 0x55).toByte() })
        assertTrue("invalid crc in LPT node" in refusal { props(image, 9) })
        assertEquals(15360, props(image, 13).free, "the other pnode is unharmed")
    }

    @Test
    fun aTwoLevelTreeIsWalkedThroughItsLevel1Nnode() {
        val bytes = ubifsBytes {
            sbBytes { putLe32(44, 40) }.copyInto(this, at(0))
            erased(LEB_BYTES).copyInto(this, at(5))
            LPT2_ROOT.copyInto(this, at(5, 0)); LPT2_LEVEL1.copyInto(this, at(5, 11)); LPT_PNODE_0.copyInto(this, at(5, 22)); LPT_PNODE_1.copyInto(this, at(5, 36))
        }
        val image = image(bytes)
        assertEquals(2, image.lpt.lptHght)
        assertEquals(15128, props(image, 8).free); assertTrue(props(image, 8).index)
        assertEquals(14360, props(image, 10).free); assertEquals(1000, props(image, 10).dirty)
        assertEquals(15360, props(image, 12).free, "pnode 1, in the level-1 nnode's second branch")
        assertEquals(15360, props(image, 17).free, "pnode 2, unwritten in the level-1 nnode")
    }
}
