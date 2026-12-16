package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The master area: two LEBs each ending in the current master node (scan_for_master), and validate_master's 23 numbered checks. */
class UbifsMasterTest {
    val sb = UbifsSuperblock.parse(leb0(), LEB_BYTES, VOLUME_LEBS)
    val lpt = UbifsLptGeometry(sb)

    fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    fun read(sb: UbifsSuperblock = this.sb, edit: ByteArray.() -> Unit = {}): UbifsMaster {
        val bytes = ubifsBytes(edit)
        return UbifsMaster.read(bytes.leb(1), bytes.leb(2), sb, UbifsLptGeometry(sb))
    }

    /** Both master nodes with [edit] applied and re-sealed. */
    fun both(edit: ByteArray.() -> Unit): ByteArray.() -> Unit = {
        MST_1.copyOf().also { it.edit() }.sealed().copyInto(this, at(1))
        MST_2.copyOf().also { it.edit() }.sealed().copyInto(this, at(2))
    }

    fun failsWith(err: Int, sb: UbifsSuperblock = this.sb, edit: ByteArray.() -> Unit) {
        val message = refusal { read(sb, both(edit)) }
        assertTrue("error $err:" in message, "expected error $err in: $message")
    }

    @Test
    fun theMasterNodeDecodesAndTheTwoCopiesAgree() {
        val m = read()
        println("master: cmt_no ${m.cmtNo}, index root LEB ${m.rootLnum}:${m.rootOffs} len ${m.rootLen}, log LEB ${m.logLnum}, lpt root LEB ${m.lptLnum}:${m.lptOffs}")
        assertEquals(10L, m.node.sqnum, "the node scan chose is the last of LEB 1, not LEB 2's copy of sqnum 11")
        assertEquals(71L, m.highestInum); assertEquals(1L, m.cmtNo); assertEquals(2L, m.flags); assertTrue(m.noOrphs); assertFalse(m.dirty)
        assertEquals(3, m.logLnum); assertEquals(8, m.rootLnum); assertEquals(0, m.rootOffs); assertEquals(68, m.rootLen)
        assertEquals(17, m.gcLnum); assertEquals(8, m.iheadLnum); assertEquals(232, m.iheadOffs); assertEquals(232L, m.indexSize)
        assertEquals(151872L, m.totalFree); assertEquals(1000L, m.totalDirty); assertEquals(728L, m.totalUsed); assertEquals(0L, m.totalDead); assertEquals(0L, m.totalDark)
        assertEquals(5, m.lptLnum); assertEquals(0, m.lptOffs); assertEquals(5, m.nheadLnum); assertEquals(56, m.nheadOffs)
        assertEquals(5, m.ltabLnum); assertEquals(40, m.ltabOffs); assertEquals(8, m.lscanLnum)
        assertEquals(7, m.emptyLebs); assertEquals(1, m.idxLebs); assertEquals(18, m.lebCnt); assertEquals(0, m.growth)
        assertEquals(m.totalFree + m.totalDirty + m.totalUsed, sb.mainLebs.toLong() * sb.lebSize, "the totals account for every byte of the main area")
    }

    @Test
    fun theRecoveryFlagIsClearedAsUbifsReadMasterLeavesIt() {
        assertEquals(2L, read(edit = both { putLe32(40, 2L or UBIFS_MST_RCVRY) }).flags)
    }

    @Test
    fun aVolumeThatGrewPastTheMastersLebCountGrowsTheTotalsToo() {
        val grown = UbifsSuperblock.parse(sbWith { putLe32(40, 19) }, LEB_BYTES, VOLUME_LEBS)
        val m = read(grown)
        assertEquals(1, m.growth); assertEquals(8, m.emptyLebs, "7 and the new LEB")
        assertEquals(151872L + 15360, m.totalFree); assertEquals(4256L, m.totalDark, "the new LEB's dark_wm: UBIFS_MAX_NODE_SZ aligned to the min. I/O unit")
    }

    @Test
    fun aMasterThatSaysMoreLebsThanTheSuperblockIsRefused() {
        assertTrue("bad leb_cnt on master node: 19 against the superblock's 18" in refusal { read(edit = both { putLe32(164, 19) }) })
    }

    @Test
    fun validateMasterRefusesEachCheckWithTheCsNumber() {
        failsWith(1) { putLe32(8, 0xFF000000L); putLe32(12, 0xFFFFFFFFL) }
        failsWith(2) { putLe32(32, 10) }
        failsWith(3) { putLe32(24, 0xFFFFFF00L) }
        failsWith(4) { putLe32(44, 1) }
        failsWith(5) { putLe32(48, 7) }
        failsWith(5) { putLe32(52, 4) }
        failsWith(6) { putLe32(56, 8) }
        failsWith(7) { putLe32(60, 18) }
        failsWith(8) { putLe32(68, 100) }
        failsWith(9) { putLe32(72, 233) }
        failsWith(10) { putLe32(120, 4) }
        failsWith(11) { putLe32(132, 4) }
        failsWith(12) { putLe32(140, 15360) }
        failsWith(14) { putLe32(152, 7) }
        failsWith(15) { putLe32(156, 9) }
        failsWith(16) { putLe32(160, 10) }
        failsWith(17) { putLe32(80, 151873) }
        failsWith(18) { putLe32(88, 1001) }
        failsWith(19) { putLe32(96, 729) }
        failsWith(20) { putLe32(80, 153600) }
        failsWith(21) { putLe32(112, 153000) }
        failsWith(22) { putLe32(104, 5) }
        failsWith(23) { putLe32(112, 5) }
    }

    @Test
    fun theBigModelsLsaveTableIsHeldToItsOwnCheck() {
        val big = UbifsSuperblock.parse(sbWith { putLe32(28, 0x0A) }, LEB_BYTES, VOLUME_LEBS)
        assertTrue(big.bigLpt)
        failsWith(13, big) { }
        // pointing lsave at the LPT area, as a big-model master does, passes it
        assertEquals(6, read(big, both { putLe32(144, 6); putLe32(148, 0) }).lsaveLnum)
    }

    @Test
    fun theTwoMasterLebsMustHoldTheSameLastNodeOrTheAreaNeedsRecovery() {
        assertTrue("the master nodes of its two LEBs differ" in refusal { read { MST_2.copyOf().also { it.putLe32(24, 99) }.sealed().copyInto(this, at(2)) } })
        assertTrue("2 nodes in LEB 1, 1 in LEB 2" in refusal { read { MST_1.copyInto(this, at(1, 512)) } })
        assertTrue("0 in LEB 2" in refusal { read { erased(LEB_BYTES).copyInto(this, at(2)) } })
        assertTrue("at offset 0 of one LEB and 8 of the other" in refusal {
            read {
                erased(LEB_BYTES).also { leb -> ByteArray(8).also { it.fill(UBIFS_PADDING_BYTE.toByte()) }.copyInto(leb); MST_2.copyInto(leb, 8) }.copyInto(this, at(2))
            }
        })
    }

    @Test
    fun aNodeThatIsNotAMasterNodeIsNotParsedAsOne() {
        val cs = UbifsNode.cut(erased(LEB_BYTES).also { CS_NODE.copyInto(it) }.toSeries(), 1, 0)
        assertTrue("is not a 512-byte master node" in refusal { UbifsMaster.parse(cs, sb, lpt) })
    }

    @Test
    fun aMasterAreaThatIsNotMasterNodesIsRefused() {
        assertTrue("unexpected node type 10 master LEB 1:0" in refusal { read { erased(LEB_BYTES).also { CS_NODE.copyInto(it) }.copyInto(this, at(1)) } })
        assertTrue("garbage at LEB 1:0" in refusal { read { MST_1.copyOf().also { it[0] = 0 }.copyInto(this, at(1)) } })
        assertTrue("bad node at LEB 2:0: bad CRC" in refusal { read { MST_2.copyOf().also { it[100] = 7 }.copyInto(this, at(2)) } })
    }
}
