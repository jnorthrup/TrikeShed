package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The superblock node: its geometry decoded from the hand-built LEB 0, and every refusal of ubifs_read_superblock and validate_sb. */
class UbifsSuperblockTest {
    fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    fun parse(edit: ByteArray.() -> Unit) = UbifsSuperblock.parse(sbWith(edit), LEB_BYTES, VOLUME_LEBS)
    fun refused(edit: ByteArray.() -> Unit) = refusal { parse(edit) }

    @Test
    fun theSuperblockDecodesItsGeometry() {
        val sb = UbifsSuperblock.parse(leb0(), LEB_BYTES, VOLUME_LEBS)
        println("sb: leb_size ${sb.lebSize}, ${sb.lebCnt} of ${sb.maxLebCnt} LEBs, log $UBIFS_LOG_LNUM..${sb.logLast} lpt ${sb.lptFirst}..${sb.lptLast} orph ${sb.orphFirst}..${sb.orphLast} main ${sb.mainFirst}..${sb.lebCnt - 1}")
        assertEquals(UBIFS_SB_NODE_SZ, sb.node.len); assertEquals(UbifsNodeType.UBIFS_SB_NODE, sb.node.kind)
        assertEquals(UbifsKeyHash.UBIFS_KEY_HASH_R5, UbifsKeyHash.of(sb.keyHash)); assertEquals(UBIFS_SIMPLE_KEY_FMT, sb.keyFmt)
        assertEquals(8, sb.minIoSize); assertEquals(15360, sb.lebSize); assertEquals(18, sb.lebCnt); assertEquals(20, sb.maxLebCnt)
        assertEquals(61440L, sb.maxBudBytes); assertEquals(2, sb.logLebs); assertEquals(2, sb.lptLebs); assertEquals(1, sb.orphLebs)
        assertEquals(3, sb.jheadCnt, "the superblock's one data head and the GC and base heads")
        assertEquals(8, sb.fanout); assertEquals(256, sb.lsaveCnt); assertEquals(5, sb.fmtVersion); assertEquals(0, sb.defaultCompr)
        assertEquals(0L, sb.rpSize); assertEquals(1000000000L, sb.timeGran); assertEquals(0, sb.roCompatVersion)
        assertTrue(sb.doubleHash); assertFalse(sb.bigLpt); assertFalse(sb.encrypted); assertFalse(sb.authenticated); assertFalse(sb.spaceFixup)
        assertContentEquals(hex("01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 10"), sb.uuid.toArray())
    }

    @Test
    fun theAreasFollowOneAnotherFromTheLogToTheMainArea() {
        val sb = UbifsSuperblock.parse(leb0(), LEB_BYTES, VOLUME_LEBS)
        assertEquals(UBIFS_LOG_LNUM, 3)
        assertEquals(4, sb.logLast); assertEquals(5, sb.lptFirst); assertEquals(6, sb.lptLast); assertEquals(7, sb.orphFirst); assertEquals(7, sb.orphLast)
        assertEquals(10, sb.mainLebs); assertEquals(8, sb.mainFirst)
        assertEquals(sb.lebCnt, UBIFS_SB_LEBS + UBIFS_MST_LEBS + sb.logLebs + sb.lptLebs + sb.orphLebs + sb.mainLebs)
        assertEquals(48..188, sb.lengths(UbifsNodeType.UBIFS_IDX_NODE), "an index node is 28 bytes and 20 a branch: one branch to a full fanout of 8")
    }

    @Test
    fun theNodeIsRefusedForItsMagicCrcTypeAndLength() {
        assertTrue("bad magic 0x6101830" in refusal { UbifsSuperblock.parse(sbWith { this[0] = 0x30 }, LEB_BYTES, VOLUME_LEBS) })
        assertTrue("bad CRC" in refusal { UbifsSuperblock.parse(SB_HEAD.copyOf().also { it[100] = 1 }.toSeries(), LEB_BYTES, VOLUME_LEBS) })
        assertTrue("bad node type (7 but expected 6 UBIFS_SB_NODE)" in refusal { UbifsSuperblock.parse(MST_1.toSeries(), LEB_BYTES, VOLUME_LEBS) })
        assertTrue("truncated: the buffer holds 4000" in refusal { UbifsSuperblock.parse(SB_HEAD.copyOf(4000).toSeries(), LEB_BYTES, VOLUME_LEBS) })
        assertTrue("bad node length 4088" in refusal { UbifsSuperblock.parse(sbWith { putLe32(16, 4088) }, LEB_BYTES, VOLUME_LEBS) })
    }

    @Test
    fun theVolumeBelowIsHeldToUbifsMinimums() {
        assertTrue("too small LEBs (8192 bytes), min. is 15360" in refusal { UbifsSuperblock.parse(sbWith {}, 8192, VOLUME_LEBS) })
        assertTrue("too few LEBs (16), min. is 17" in refusal { UbifsSuperblock.parse(sbWith {}, LEB_BYTES, 16) })
        assertTrue("LEB size mismatch: 15360 in superblock, 16384 real" in refusal { UbifsSuperblock.parse(sbWith {}, 16384, VOLUME_LEBS) })
    }

    @Test
    fun aFormatThatCannotBeReadIsRefusedBeforeItsGeometryIsLooked() {
        assertTrue("w6/r1, but software only supports up to version w5/r0" in refused { putLe32(80, 6); putLe32(124, 1) })
        assertEquals(6, parse { putLe32(80, 6) }.fmtVersion, "a newer format whose read-only compat version is 0 reads, as a read-only mount")
        assertTrue("on-flash format version 2 is not supported" in refused { putLe32(80, 2) })
        assertTrue("unsupported key format 1" in refused { this[27] = 1 })
        assertTrue("authenticated FS found, but no key given" in refused { putLe32(28, 0x28) })
        assertTrue("Unknown feature flags found: 0x40" in refused { putLe32(28, 0x48) })
    }

    @Test
    fun validateSbRefusesEachGeometryItChecks() {
        assertTrue("error 2" in refused { this[26] = 2 })
        assertTrue("bad min. I/O size 6" in refused { putLe32(32, 6) })
        assertTrue("error 4" in refused { putLe32(56, 1) }, "one log LEB")
        assertTrue("error 4" in refused { putLe32(40, 16) }, "16 LEBs leave a main area of 8")
        assertTrue("bad LEB count: 25 in superblock, 20 on UBI volume, 17 minimum required" in refused { putLe32(40, 25) })
        assertTrue("max. LEB count 17 less than LEB count 18" in refused { putLe32(44, 17) })
        assertTrue("too small journal (40000 bytes), must be at least 46080 bytes" in refused { putLe32(48, 40000) })
        assertTrue("too large journal size (200000 bytes), only 153600 bytes available" in refused { putLe32(48, 200000) })
        assertTrue("error 9" in refused { putLe32(68, 3); putLe32(40, 20) }, "three data heads, on a volume with the LEBs for five journal heads")
        assertTrue("error 9" in refused { putLe32(68, 0) }, "no data head")
        assertTrue("19 minimum required" in refused { putLe32(68, 3) }, "three data heads need 19 LEBs, the C's order: the LEB count is checked first")
        assertTrue("error 10" in refused { putLe32(72, 2) }, "a fanout under UBIFS_MIN_FANOUT")
        assertTrue("error 10" in refused { putLe32(72, 800) }, "an index node of 800 branches is 16028 bytes in a LEB of 15360")
        assertTrue("error 11" in refused { putLe32(76, 0x80000000L) }, "a negative lsave_cnt")
        assertTrue("error 11" in refused { putLe32(76, 1000) }, "more than the default and than the LEBs outside the other areas, 12")
        assertTrue("error 13" in refused { putLe16(84, 4) })
        assertTrue("error 14" in refused { putLe32(96, 200000) })
        assertTrue("error 15" in refused { putLe32(104, 0) })
        assertTrue("error 15" in refused { putLe32(104, 1000000001) })
        assertTrue("error 16" in refused { putLe32(28, 0) }, "format 5 without double hash")
        assertTrue("error 17" in refused { putLe32(80, 4); putLe32(28, 0x10) }, "encryption needs format 5")
    }
}
