package borg.trikeshed.jffs2

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The raw node at offset 0 of a medium (jffs2_unknown_node, then jffs2_raw_inode): a hand-built node parses, and a bad magic, a bad
 * crc and a truncation are each refused with a message that names the field and the bounds.
 */
class Jffs2NodeTest {
    private fun refused(vararg parts: String, block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { block() }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
    }

    @Test
    fun theCrcIsTheKernelsNotZlibs() {
        // 0xe41eb0b1 is the hdr_crc of mkfs.jffs2's cleanmarker: crc32(0) over 85 19 03 20 0c 00 00 00, the register started at 0 and not inverted
        assertEquals(0xe41eb0b1L, CLEAN_LE.toSeries().crc32le(0, 8))
        assertEquals(0xe41eb0b1L, CLEAN_LE.toSeries().hdrCrc(0, LE))
        assertEquals(0L, CLEAN_LE.toSeries().crc32le(0, 0), "an empty run is the register's start")
    }

    @Test
    fun aHeaderParsesAtOffsetZero() {
        val node = Jffs2Node.parse(CLEAN_LE.toSeries(), 0, LE)
        println("cleanmarker: magic 0x${node.magic.toString(16)}, nodetype 0x${node.nodetype.toString(16)} ${node.kind}, totlen ${node.totlen}, hdr_crc 0x${node.hdrCrc.toString(16)}")
        assertEquals(JFFS2_MAGIC_BITMASK, node.magic)
        assertEquals(0x2003, node.nodetype)
        assertEquals(Jffs2NodeType.JFFS2_NODETYPE_CLEANMARKER, node.kind)
        assertEquals(12, node.totlen)
        assertEquals(0xe41eb0b1L, node.hdrCrc)
        assertFalse(node.obsolete)
        assertEquals(12, node.bytes.size)
    }

    @Test
    fun theSameHeaderWrittenBigEndianParsesInBigEndianAndIsBackwardsInLittle() {
        val node = Jffs2Node.parse(CLEAN_BE.toSeries(), 0, BE)
        assertEquals(Jffs2NodeType.JFFS2_NODETYPE_CLEANMARKER, node.kind)
        assertEquals(12, node.totlen)
        // scan.c: KSAMTIB_CIGAM_2SFFJ, "Magic bitmask is backwards ... Wrong endian filesystem?"
        refused("backwards", "0x8519") { Jffs2Node.parse(CLEAN_BE.toSeries(), 0, LE) }
    }

    @Test
    fun theNodeTypesCarryTheCsNames() {
        assertEquals(0xe001, Jffs2NodeType.JFFS2_NODETYPE_DIRENT.nodetype)
        assertEquals(0xe002, Jffs2NodeType.JFFS2_NODETYPE_INODE.nodetype)
        assertEquals(0x2003, Jffs2NodeType.JFFS2_NODETYPE_CLEANMARKER.nodetype)
        assertEquals(0x2004, Jffs2NodeType.JFFS2_NODETYPE_PADDING.nodetype)
        assertEquals(0x2006, Jffs2NodeType.JFFS2_NODETYPE_SUMMARY.nodetype)
        assertEquals(0xe008, Jffs2NodeType.JFFS2_NODETYPE_XATTR.nodetype)
        assertEquals(0xe009, Jffs2NodeType.JFFS2_NODETYPE_XREF.nodetype)
        assertEquals(Jffs2NodeType.JFFS2_NODETYPE_DIRENT, Jffs2Node.parse(DIRENT.toSeries(), 0, LE).kind)
        assertNull(Jffs2NodeType.of(0xe0ff))
    }

    @Test
    fun aBadMagicIsRefused() {
        val other = INODE_LE.copyOf().also { it[0] = 0x86.toByte() } // 0x1986
        refused("magic bitmask 0x1985 not found at 0", "0x1986") { Jffs2Node.parse(other.toSeries(), 0, LE) }
        val old = INODE_LE.copyOf().also { it[0] = 0x84.toByte() } // JFFS2_OLD_MAGIC_BITMASK 0x1984
        refused("not found", "0x1984") { Jffs2Node.parse(old.toSeries(), 0, LE) }
    }

    @Test
    fun aBadCrcIsRefused() {
        val crc = INODE_LE.copyOf().also { it[8] = (it[8] + 1).toByte() }
        refused("invalid hdr_crc", "0x6a9d23c1", "calculated 0x6a9d23c0") { Jffs2Node.parse(crc.toSeries(), 0, LE) }
        val totlen = INODE_LE.copyOf().also { it[4] = 0x4a } // the crc covers totlen
        refused("invalid hdr_crc") { Jffs2Node.parse(totlen.toSeries(), 0, LE) }
        val type = INODE_LE.copyOf().also { it[2] = 0x01 } // and nodetype
        refused("invalid hdr_crc") { Jffs2Node.parse(type.toSeries(), 0, LE) }
    }

    @Test
    fun aTruncationIsRefused() {
        refused("12 bytes at 0", "0 remain before 0") { Jffs2Node.parse(emptySeriesOf<Byte>(), 0, LE) }
        refused("12 bytes at 0", "11 remain") { Jffs2Node.parse(INODE_LE.copyOf(11).toSeries(), 0, LE) }
        // the header is whole and its crc right, the node is not: totlen 73 against 60 bytes of medium
        refused("totlen 73", "only 60 bytes remain", "truncated") { Jffs2Node.parse(INODE_LE.copyOf(60).toSeries(), 0, LE) }
        // or against the end of its erase block
        refused("totlen 73", "only 64 bytes remain before 64") { Jffs2Node.parse(INODE_LE.toSeries(), 0, LE, limit = 64) }
        refused("12 bytes at 70") { Jffs2Node.parse(INODE_LE.toSeries(), 70, LE) }
        refused("12 bytes at -4") { Jffs2Node.parse(INODE_LE.toSeries(), -4, LE) }
        refused("less than its own 12-byte header") { Jffs2Node.parse(HDR_TOTLEN_8.toSeries(), 0, LE) }
    }

    @Test
    fun aNodeAtANonzeroOffsetIsASliceNotACopy() {
        val medium = (erased(8) + INODE_LE).toSeries()
        val node = Jffs2Node.parse(medium, 8, LE)
        assertEquals(8, node.at)
        assertEquals(73, node.bytes.size)
        assertContentEquals(INODE_LE, node.bytes.toArray())
    }

    @Test
    fun anObsoleteNodeKeepsItsHeaderCrc() {
        val node = Jffs2Node.parse(PADDING_16_OBSOLETE.toSeries(), 0, LE)
        assertTrue(node.obsolete)
        assertNull(node.kind, "nodetype 0x0004 has lost JFFS2_NODE_ACCURATE: it is no JFFS2_NODETYPE_PADDING")
        assertFalse(Jffs2Node.parse(PADDING_16.toSeries(), 0, LE).obsolete)
        assertEquals(Jffs2Node.parse(PADDING_16.toSeries(), 0, LE).hdrCrc, node.hdrCrc)
    }

    @Test
    fun anInodeNodeParsesWithItsFields() {
        val raw = Jffs2RawInode.parse(Jffs2Node.parse(INODE_LE.toSeries(), 0, LE))
        println("inode node: ino ${raw.ino} version ${raw.version} mode 0${raw.mode.toString(8)} isize ${raw.isize} offset ${raw.offset} csize ${raw.csize} dsize ${raw.dsize} compr ${Jffs2Compr.of(raw.compr)} data '${raw.data.toArray().decodeToString()}'")
        assertEquals(5L, raw.ino)
        assertEquals(1L, raw.version)
        assertEquals(0x81a4L, raw.mode, "mode 0100644")
        assertEquals(1000, raw.uid)
        assertEquals(100, raw.gid)
        assertEquals(5L, raw.isize)
        assertEquals(0x5f5e1000L, raw.atime)
        assertEquals(0x5f5e1001L, raw.mtime)
        assertEquals(0x5f5e1002L, raw.ctime)
        assertEquals(0L, raw.offset)
        assertEquals(5L, raw.csize)
        assertEquals(5L, raw.dsize)
        assertEquals(Jffs2Compr.JFFS2_COMPR_NONE, Jffs2Compr.of(raw.compr))
        assertEquals(0, raw.usercompr)
        assertEquals(0, raw.flags)
        assertEquals(0xf032519bL, raw.dataCrc)
        assertEquals(0x30ebccc0L, raw.nodeCrc)
        assertEquals(0x6a9d23c0L, raw.node.hdrCrc)
        assertEquals("hello", raw.data.toArray().decodeToString())
        assertEquals(5L, raw.length)
    }

    @Test
    fun aNodeWithPaddingSlackAfterItsDataIsAccepted() {
        // PAD(csize + 68) must equal PAD(totlen), not csize + 68 totlen: 73 and 74 are both padded to 76
        val raw = Jffs2RawInode.parse(Jffs2Node.parse(INODE_TOTLEN_74.toSeries(), 0, LE))
        assertEquals(74, raw.node.bytes.size)
        assertEquals("hello", raw.data.toArray().decodeToString())
    }

    @Test
    fun theSameInodeWrittenBigEndianReadsTheSame() {
        val raw = Jffs2RawInode.parse(Jffs2Node.parse(INODE_BE.toSeries(), 0, BE))
        assertEquals(5L, raw.ino)
        assertEquals(1L, raw.version)
        assertEquals(1000, raw.uid)
        assertEquals(0x5f5e1002L, raw.ctime)
        assertEquals(5L, raw.dsize)
        assertEquals(0xf032519bL, raw.dataCrc, "the data crc is over the same bytes, its word in the other order")
        assertEquals("hello", raw.data.toArray().decodeToString())
    }

    @Test
    fun anInodeNodeThatIsNotOneIsRefused() {
        refused("not JFFS2_NODETYPE_INODE 0xe002") { Jffs2RawInode.parse(Jffs2Node.parse(CLEAN_LE.toSeries(), 0, LE)) }
        refused("totlen 50", "truncated") { Jffs2RawInode.parse(Jffs2Node.parse(HDR_INODE_50.toSeries(), 0, LE)) }
        val node = INODE_LE.copyOf().also { it[36] = 0x77 } // mtime: inside the 60 bytes node_crc covers
        refused("node CRC failed", "read 0x30ebccc0") { Jffs2RawInode.parse(Jffs2Node.parse(node.toSeries(), 0, LE)) }
        val data = INODE_LE.copyOf().also { it[72] = 'p'.code.toByte() } // "hellp"
        refused("data CRC 0xf032519b") { Jffs2RawInode.parse(Jffs2Node.parse(data.toSeries(), 0, LE)) }
        refused("header at 0 is corrupted", "offset 9 against isize 5") { Jffs2RawInode.parse(Jffs2Node.parse(INODE_OFFSET_PAST_ISIZE.toSeries(), 0, LE)) }
        refused("header at 0 is corrupted", "csize 5 against totlen 80") { Jffs2RawInode.parse(Jffs2Node.parse(INODE_TOTLEN_80.toSeries(), 0, LE)) }
        // PAD agrees (76 and 76) and the CRCs are right, but csize 6 wants a data byte past the node's 73
        refused("csize 6", "totlen 73 leaves 5 data bytes", "truncated") { Jffs2RawInode.parse(Jffs2Node.parse(INODE_CSIZE_PAST_TOTLEN.toSeries(), 0, LE)) }
    }

    @Test
    fun anEraseBlockEndPastTheMediumIsRefused() {
        // a header and a node whole in 60 bytes of medium would cut 73 from it; the block's end (100) is past the medium's (60)
        refused("medium 60") { Jffs2Node.parse(INODE_LE.copyOf(60).toSeries(), 0, LE, limit = 100) }
    }
}
