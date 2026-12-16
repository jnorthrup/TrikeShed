package borg.trikeshed.jffs2

import borg.trikeshed.userspace.nio.ByteOrder

/*
 * Hand-built nodes, byte for byte from the C's layout (include/uapi/linux/jffs2.h). Every CRC in a literal below was computed
 * outside this port, by zlib's crc32 with its register started at ~0 and its result inverted, which is the kernel's
 * crc32(0, ...) (lib/crc32.c crc32_le: register started at 0, never inverted); the first literal is also the classic
 * mkfs.jffs2 cleanmarker, whose hdr_crc is 0xe41eb0b1. The little-endian words read as the bytes lie; the big-endian ones are the
 * same fields written by a big-endian machine (the C is JFFS2_NATIVE_ENDIAN).
 */

val LE: ByteOrder = ByteOrder.LITTLE_ENDIAN
val BE: ByteOrder = ByteOrder.BIG_ENDIAN

/** The bytes of a hex string, spaces ignored. */
fun hex(s: String): ByteArray = s.filter { !it.isWhitespace() }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/** One erase block of [size] bytes: the [pieces] end to end, each followed by erased bytes to the next word, then erased flash. */
fun eraseBlock(size: Int, vararg pieces: ByteArray): ByteArray {
    val out = ByteArray(size).also { it.fill(0xff.toByte()) }
    var at = 0
    for (piece in pieces) {
        piece.copyInto(out, at)
        at += (piece.size + 3) and 3.inv()
    }
    return out
}

/** [n] erased bytes (0xff), to place a gap between nodes. */
fun erased(n: Int): ByteArray = ByteArray(n).also { it.fill(0xff.toByte()) }

/** [n] dirty bytes (0x00): JFFS2_DIRTY_BITMASK words. */
fun dirty(n: Int): ByteArray = ByteArray(n)

/** The erase blocks end to end: a flash image. */
fun flashOf(vararg blocks: ByteArray): ByteArray = blocks.fold(ByteArray(0)) { all, block -> all + block }

// jffs2_unknown_node, 12 bytes: magic 0x1985, nodetype 0x2003 JFFS2_NODETYPE_CLEANMARKER, totlen 12, hdr_crc
val CLEAN_LE = hex("85 19 03 20 0c 00 00 00 b1 b0 1e e4")
val CLEAN_BE = hex("19 85 20 03 00 00 00 0c f0 60 dc 98")

// a header whose totlen 8 is under its own 12 bytes, hdr_crc valid
val HDR_TOTLEN_8 = hex("85 19 03 20 08 00 00 00 e6 27 7c 6b")

// a header of nodetype 0xe002 with totlen 50: valid, and shorter than a jffs2_raw_inode's 68 bytes
val HDR_INODE_50 = hex("85 19 02 e0 32 00 00 00 5d 04 a3 d6") + ByteArray(38)

// nodetypes with no JFFS2_NODETYPE_* name, one per JFFS2_COMPAT_MASK answer: INCOMPAT, RWCOMPAT_COPY, RWCOMPAT_DELETE, ROCOMPAT
val HDR_INCOMPAT = hex("85 19 ff e0 0c 00 00 00 08 81 5b 6f")
val HDR_RWCOMPAT_COPY = hex("85 19 ff 60 0c 00 00 00 9a 31 bd de")
val HDR_RWCOMPAT_DELETE = hex("85 19 ff 20 0c 00 00 00 d3 69 4e 86")
val HDR_ROCOMPAT = hex("85 19 ff a0 0c 00 00 00 41 d9 a8 37")

// JFFS2_NODETYPE_PADDING, totlen 16, and the same node made obsolete in place: JFFS2_NODE_ACCURATE cleared, hdr_crc untouched
val PADDING_16 = hex("85 19 04 20 10 00 00 00 2e 68 d4 e3 00 00 00 00")
val PADDING_16_OBSOLETE = hex("85 19 04 00 10 00 00 00 2e 68 d4 e3 00 00 00 00")

// jffs2_raw_dirent: pino 1, version 1, ino 7, mctime 0, nsize 5, type 8 (DT_REG), node_crc, name_crc, "a.txt"; totlen 45
val DIRENT = hex("85 19 01 e0 2d 00 00 00 3a 31 4d 58 01 00 00 00 01 00 00 00 07 00 00 00 00 00 00 00 05 08 00 00 d2 e2 5a 86 a7 00 c9 07 61 2e 74 78 74")

// jffs2_raw_inode, ino 5, version 1, mode 0100644, uid 1000, gid 100, isize 5, atime/mtime/ctime 0x5f5e1000/1/2, offset 0, csize 5, dsize 5,
// compr NONE, data "hello"; totlen 73
val INODE_LE = hex(
    "85 19 02 e0 49 00 00 00 c0 23 9d 6a 05 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 05 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f " +
        "00 00 00 00 05 00 00 00 05 00 00 00 00 00 00 00 9b 51 32 f0 c0 cc eb 30 68 65 6c 6c 6f",
)
val INODE_BE = hex(
    "19 85 e0 02 00 00 00 49 da 5e 5e 83 00 00 00 05 00 00 00 01 00 00 81 a4 03 e8 00 64 00 00 00 05 5f 5e 10 00 5f 5e 10 01 5f 5e 10 02 " +
        "00 00 00 00 00 00 00 05 00 00 00 05 00 00 00 00 f0 32 51 9b 96 7d aa f6 68 65 6c 6c 6f",
)

// the same node with offset 9, past its isize 5: every CRC valid, the C's "inode node header CRC is corrupted"
val INODE_OFFSET_PAST_ISIZE = hex(
    "85 19 02 e0 49 00 00 00 c0 23 9d 6a 05 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 05 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f " +
        "09 00 00 00 05 00 00 00 05 00 00 00 00 00 00 00 9b 51 32 f0 1e c2 90 ed 68 65 6c 6c 6f",
)

// the same node with totlen 80 in its header (hdr_crc valid) and csize 5: PAD(5 + 68) = 76, PAD(80) = 80
val INODE_TOTLEN_80 = hex(
    "85 19 02 e0 50 00 00 00 d5 3b 8c 47 05 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 05 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f " +
        "00 00 00 00 05 00 00 00 05 00 00 00 00 00 00 00 9b 51 32 f0 c0 cc eb 30 68 65 6c 6c 6f",
) + ByteArray(7)

// the same node with totlen 74: PAD(5 + 68) = 76 = PAD(74), one byte of slack after the data, which the C accepts
val INODE_TOTLEN_74 = hex(
    "85 19 02 e0 4a 00 00 00 2e 8c 28 78 05 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 05 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f " +
        "00 00 00 00 05 00 00 00 05 00 00 00 00 00 00 00 9b 51 32 f0 c0 cc eb 30 68 65 6c 6c 6f 00",
)

// totlen 73 and csize 6: PAD(6 + 68) = 76 = PAD(73), every CRC valid, but the sixth data byte lies past the node's own 73 bytes
val INODE_CSIZE_PAST_TOTLEN = hex(
    "85 19 02 e0 49 00 00 00 c0 23 9d 6a 05 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 06 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f " +
        "00 00 00 00 06 00 00 00 06 00 00 00 00 00 00 00 1b 58 21 ae 6c 11 e5 00 68 65 6c 6c 6f 73",
)

// ino 15: JFFS2_COMPR_NONE with csize 3 and dsize 5, every CRC valid: an uncompressed node's data is its dsize bytes, and it holds three
val INO15_NONE_SHORT = hex("85 19 02 e0 47 00 00 00 f3 54 42 8a 0f 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 05 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 00 00 00 00 03 00 00 00 05 00 00 00 00 00 00 00 d0 98 65 ca 39 d0 4b 92 61 62 63")

// the inode nodes of ino 7 (mode 0100644, uid 1000, gid 100, times 0x5f5e1000..2), each "version, offset, isize: data"
val V1 = hex("85 19 02 e0 4c 00 00 00 f2 d3 43 5d 07 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 08 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 00 00 00 00 08 00 00 00 08 00 00 00 00 00 00 00 63 c3 95 1c 93 2a 66 2d 41 41 41 41 41 41 41 41") // 1, 0, 8: "AAAAAAAA"
val V2 = hex("85 19 02 e0 48 00 00 00 a5 44 21 d2 07 00 00 00 02 00 00 00 a4 81 00 00 e8 03 64 00 08 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 02 00 00 00 04 00 00 00 04 00 00 00 00 00 00 00 23 c4 9e 18 98 1f 1b 86 42 42 42 42") // 2, 2, 8: "BBBB"
val V3 = hex("85 19 02 e0 48 00 00 00 a5 44 21 d2 07 00 00 00 03 00 00 00 a4 81 00 00 e8 03 64 00 0a 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 06 00 00 00 04 00 00 00 04 00 00 00 00 00 00 00 a6 c8 fc cf 68 66 c7 40 43 43 43 43") // 3, 6, 10: "CCCC"
val V4_ZERO = hex("85 19 02 e0 44 00 00 00 1d fb f7 98 07 00 00 00 04 00 00 00 a4 81 00 00 e8 03 64 00 0e 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 0a 00 00 00 00 00 00 00 04 00 00 00 01 00 00 00 00 00 00 00 be 5a 0d fb") // 4, 10, 14: JFFS2_COMPR_ZERO, dsize 4, no data
val V5 = hex("85 19 02 e0 46 00 00 00 96 33 fe 32 07 00 00 00 05 00 00 00 a4 81 00 00 e8 03 64 00 0e 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 0c 00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 88 0f a4 e5 45 fb 5c 10 44 44") // 5, 12, 14: "DD"
val V6_TRUNCATE = hex("85 19 02 e0 44 00 00 00 1d fb f7 98 07 00 00 00 06 00 00 00 a4 81 00 00 e8 03 64 00 06 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 06 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 79 a4 9d d7") // 6, 6, 6: no data
val V7_BAD_DATA = hex("85 19 02 e0 48 00 00 00 a5 44 21 d2 07 00 00 00 07 00 00 00 a4 81 00 00 e8 03 64 00 14 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 00 00 00 00 04 00 00 00 04 00 00 00 00 00 00 00 94 49 71 0e 86 a3 f4 0c 59 5a 5a 5a") // 7, 0, 20: "ZZZZ" with its data_crc taken over "YZZZ"

val V8_ZERO_INSIDE = hex("85 19 02 e0 44 00 00 00 1d fb f7 98 07 00 00 00 08 00 00 00 a4 81 00 00 e8 03 64 00 08 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 02 00 00 00 00 00 00 00 02 00 00 00 01 00 00 00 00 00 00 00 90 ff ae 25") // 8, 2, 8: JFFS2_COMPR_ZERO, dsize 2, no data

// other inodes: ino 9 "xyz"; ino 11 JFFS2_COMPR_ZLIB (csize 3, dsize 10); ino 12 compr 0x42; ino 13 "ab" and a hole node with csize/dsize swapped; ino 14 isize 20 over 8 bytes
val INO9 = hex("85 19 02 e0 47 00 00 00 f3 54 42 8a 09 00 00 00 0a 00 00 00 a4 81 00 00 e8 03 64 00 03 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 00 00 00 00 03 00 00 00 03 00 00 00 00 00 00 00 75 63 cf 14 be 29 87 64 78 79 7a")
val INO11_ZLIB = hex("85 19 02 e0 47 00 00 00 f3 54 42 8a 0b 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 0a 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 00 00 00 00 03 00 00 00 0a 00 00 00 06 00 00 00 75 63 cf 14 f8 08 46 c3 78 79 7a")
val INO12_COMPR_42 = hex("85 19 02 e0 47 00 00 00 f3 54 42 8a 0c 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 03 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 00 00 00 00 03 00 00 00 03 00 00 00 42 00 00 00 75 63 cf 14 53 6b a4 6a 78 79 7a")
val INO13_AB = hex("85 19 02 e0 46 00 00 00 96 33 fe 32 0d 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 02 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 00 00 00 00 02 00 00 00 02 00 00 00 00 00 00 00 92 5a 5a df 62 5e dd c0 61 62")
val INO13_SWAPPED_HOLE = hex("85 19 02 e0 47 00 00 00 f3 54 42 8a 0d 00 00 00 02 00 00 00 a4 81 00 00 e8 03 64 00 05 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 02 00 00 00 03 00 00 00 00 00 00 00 01 00 00 00 00 00 00 00 45 0d ac e0 00 00 00")
val INO14_SHORT = hex("85 19 02 e0 4c 00 00 00 f2 d3 43 5d 0e 00 00 00 01 00 00 00 a4 81 00 00 e8 03 64 00 14 00 00 00 00 10 5e 5f 01 10 5e 5f 02 10 5e 5f 00 00 00 00 08 00 00 00 08 00 00 00 00 00 00 00 63 c3 95 1c 79 e6 ee a9 41 41 41 41 41 41 41 41")
