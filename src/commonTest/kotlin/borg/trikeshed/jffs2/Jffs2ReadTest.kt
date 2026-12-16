package borg.trikeshed.jffs2

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The inode read: the inode nodes of one ino folded by version into the file's data (readinode.c, read.c), over a Volume.
 * ino 7's nodes, each "version, offset, isize: data": 1, 0, 8: "AAAAAAAA"; 2, 2, 8: "BBBB"; 3, 6, 10: "CCCC"; 4, 10, 14: a JFFS2_COMPR_ZERO hole
 * of 4; 5, 12, 14: "DD"; 6, 6, 6: no data; 7, 0, 20: "ZZZZ" with a data crc that does not match.
 */
class Jffs2ReadTest {
    private fun flash(vararg nodes: ByteArray) = flashOf(eraseBlock(512, *nodes)).toSeries()

    private fun data(flash: Series<Byte>, ino: Ino): ByteArray = flash.scanMedium(LE, 512).inodeData(ino).toArray()

    @Test
    fun theFragmentsFoldByVersionNotByPlaceInTheMedium() {
        // the medium holds version 2 before version 1, a gap, a node of another ino, and a version 7 whose data crc is wrong
        val image = flashOf(eraseBlock(512, V2, V1, V3, erased(8), V4_ZERO, V5), eraseBlock(512, INO9, V7_BAD_DATA)).toSeries()
        val nodes = image.scanMedium(LE, 512)
        val file = nodes.inodeData(7).toArray()
        println("ino 7 of ${nodes.size} nodes: ${file.size} bytes ${file.toList()} = '${file.decodeToString().replace('\u0000', '.')}'")
        assertEquals(7, nodes.size, "v2 v1 v3 v4 v5, ino 9's, v7")
        assertContentEquals(hex("41 41 42 42 42 42 43 43 43 43 00 00 44 44"), file)
    }

    @Test
    fun theFoldReadsThroughAVolume() = runBlocking {
        val volume = InMemoryVolume(512, 2)
        volume.write(0, ByteBuffer.wrap(flashOf(eraseBlock(512, V2, V1, V3, erased(8), V4_ZERO, V5), eraseBlock(512, INO9, V7_BAD_DATA))))
        assertEquals(1024, volume.flash().size)
        assertContentEquals(hex("41 41 42 42 42 42 43 43 43 43 00 00 44 44"), volume.readInode(7, LE, 512).toArray())
        assertContentEquals("xyz".encodeToByteArray(), volume.readInode(9, LE, 512).toArray())
    }

    @Test
    fun aHigherVersionOverwritesOnlyWhatItCovers() {
        assertContentEquals(hex("41 41 42 42 42 42 41 41"), data(flash(V1, V2), 7))
        assertContentEquals(hex("41 41 42 42 42 42 43 43 43 43"), data(flash(V3, V2, V1), 7))
    }

    @Test
    fun aHoleNodeReadsAsZerosWhereAnEarlierNodeWroteData() {
        // version 4 is a JFFS2_COMPR_ZERO node over [10, 14): past every earlier node, so the file grows by 4 zeros
        assertContentEquals(hex("41 41 42 42 42 42 43 43 43 43 00 00 00 00"), data(flash(V1, V2, V3, V4_ZERO), 7))
        // version 8 is one over [2, 4): the "AA" version 1 wrote there is read as zeros
        assertContentEquals(hex("41 41 00 00 41 41 41 41"), data(flash(V8_ZERO_INSIDE, V1), 7))
    }

    @Test
    fun aNodeWithNoDataSetsTheSizeAndNothingElse() {
        // version 6 has dsize 0 and isize 6: the file is cut to 6 bytes, the metadata node of readinode.c's jffs2_add_tn_to_tree
        assertContentEquals(hex("41 41 42 42 42 42"), data(flash(V1, V2, V3, V6_TRUNCATE), 7))
    }

    @Test
    fun theSizeIsNotMoreThanTheNodesReach() {
        // ino 14: isize 20 over 8 bytes of data: jffs2_truncate_fragtree answers with the fragtree's end, and read_inode takes that for the size
        assertContentEquals("AAAAAAAA".encodeToByteArray(), data(flash(INO14_SHORT), 14))
    }

    @Test
    fun aNodeOfAnotherInoIsNotThisOnes() {
        val flash = flash(INO9, V1)
        assertContentEquals("xyz".encodeToByteArray(), data(flash, 9))
        assertContentEquals("AAAAAAAA".encodeToByteArray(), data(flash, 7))
    }

    @Test
    fun aNodeWhoseDataCrcFailsIsDroppedAndTheOlderDataShows() {
        val bad = Jffs2RawInode.refusal(Jffs2Node.parse(V7_BAD_DATA.toSeries(), 0, LE))
        assertNotNull(bad)
        assertTrue(bad.contains("data CRC"), bad)
        // version 7 would have set the size to 20 and written "ZZZZ" at 0
        assertContentEquals("AAAAAAAA".encodeToByteArray(), data(flash(V1, V7_BAD_DATA), 7))
    }

    @Test
    fun anInoWithNoValidNodeIsRefused() {
        val e = assertFailsWith<IllegalArgumentException> { data(flash(V1, INO9), 99) }
        assertTrue(e.message!!.contains("no data nodes found for ino 99"), e.message)
        assertFailsWith<IllegalArgumentException> { data(flash(V7_BAD_DATA), 7) }
    }

    @Test
    fun aHoleNodeWrittenWithItsSizesSwappedIsRead() {
        // read_dnode: "There was a bug where we wrote hole nodes out with csize/dsize swapped": JFFS2_COMPR_ZERO, dsize 0, csize 3
        val raw = Jffs2RawInode.parse(Jffs2Node.parse(INO13_SWAPPED_HOLE.toSeries(), 0, LE))
        assertEquals(0L, raw.dsize)
        assertEquals(3L, raw.csize)
        assertEquals(3L, raw.length)
        assertContentEquals(hex("61 62 00 00 00"), data(flash(INO13_AB, INO13_SWAPPED_HOLE), 13))
    }

    @Test
    fun anUncompressedNodeHoldsItsDsizeBytes() {
        val e = assertFailsWith<IllegalArgumentException> { data(flash(INO15_NONE_SHORT), 15) }
        assertTrue(e.message!!.contains("csize 3, not its dsize 5"), e.message)
    }

    @Test
    fun aCompressedNodeIsAnOpenGapNotAnInvention() {
        // jffs2_decompress: NONE and ZERO are its own; ZLIB is compr_zlib.c's, and it is not ported
        val e = assertFailsWith<NotImplementedError> { data(flash(INO11_ZLIB), 11) }
        assertTrue(e.message!!.contains("JFFS2_COMPR_ZLIB"), e.message)
        val unknown = assertFailsWith<IllegalArgumentException> { data(flash(INO12_COMPR_42), 12) }
        assertTrue(unknown.message!!.contains("compression type 0x42 not available"), unknown.message)
    }
}
