package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking

/*
 * Hand-built records, byte for byte from the C's layouts (drivers/mtd/ubi/ubi-media.h, fs/ubifs/ubifs-media.h). Every literal below was packed
 * outside this port, by Python's struct in the C's field order, and its checksum computed by zlib's crc32 with the register started at ~0 and
 * the result inverted back, which is the kernel's crc32(~0, ...) (crc32_le with the register never inverted); the LPT's crc16 by a bit-at-a-time
 * CRC-16/MODBUS, which is lib/crc16.c's with the register started at -1. A test that changes a field and re-seals the checksum does so with
 * this port's own crc32le, so those variants test the checks and the literals test the checksum.
 *
 * The volume: 20 LEBs of 15360 bytes (UBIFS_MIN_LEB_SZ), min. I/O unit 8, UBIFS's own geometry 18 LEBs of a possible 20:
 *   LEB 0 superblock | 1, 2 master | 3, 4 log | 5, 6 LPT | 7 orphans | 8..17 main area | 18, 19 beyond leb_cnt
 *   LEB 3: commit start node, one reference node (bud LEB 17, the data head)
 *   LEB 5: the LPT's root nnode, pnode 0 (LEBs 8..11), pnode 1 (LEBs 12..15); pnode 2 (LEBs 16..19) never written
 *   LEB 8: the index: root (level 1) at 0, leaf A at 72, leaf B at 160
 *   LEB 9: inode 70 (10000 bytes: block 0 "hello, ubifs", block 1 a hole, block 2 "tail") and inode 71 (5 bytes, "world")
 */

/** The bytes of a hex string, spaces ignored. */
fun hex(s: String): ByteArray = s.filter { !it.isWhitespace() }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

const val LEB_BYTES = 15360
const val VOLUME_LEBS = 20
const val MIN_IO = 8

/** The byte offset of LEB [lnum]:[offs] in the volume. */
fun at(lnum: Int, offs: Int = 0): Int = lnum * LEB_BYTES + offs

/** [n] erased bytes (0xff). */
fun erased(n: Int): ByteArray = ByteArray(n).also { it.fill(0xff.toByte()) }

fun ByteArray.putLe32(at: Int, v: Long): ByteArray = also { for (k in 0 until 4) this[at + k] = (v ushr (8 * k)).toByte() }
fun ByteArray.putLe16(at: Int, v: Int): ByteArray = also { for (k in 0 until 2) this[at + k] = (v ushr (8 * k)).toByte() }
fun ByteArray.putBe32(at: Int, v: Long): ByteArray = also { for (k in 0 until 4) this[at + k] = (v ushr (8 * (3 - k))).toByte() }

/** A UBIFS node with its crc recomputed over bytes 8 to its len: the way a test makes a node with one field changed that still passes its CRC. */
fun ByteArray.sealed(): ByteArray = also {
    val len = toSeries().le32int(16)
    putLe32(4, toSeries().crc32le(UBIFS_CRC32_INIT, 8, len - 8))
}

/** A UBI header or record with its trailing big-endian crc recomputed over all but its last 4 bytes. */
fun ByteArray.sealedUbi(): ByteArray = also { putBe32(size - 4, toSeries().crc32le(UBI_CRC32_INIT, 0, size - 4)) }

/** The volume's bytes: [VOLUME_LEBS] erased LEBs with the fixture's nodes placed in them, then [edit] over the whole. */
fun ubifsBytes(edit: ByteArray.() -> Unit = {}): ByteArray {
    val image = erased(VOLUME_LEBS * LEB_BYTES)
    fun put(lnum: Int, offs: Int, node: ByteArray) = node.copyInto(image, at(lnum, offs))
    put(0, 0, SB_HEAD)
    put(1, 0, MST_1)
    put(2, 0, MST_2)
    put(3, 0, CS_NODE)
    put(3, 32, REF_NODE)
    put(5, 0, LPT_NNODE)
    put(5, 11, LPT_PNODE_0)
    put(5, 25, LPT_PNODE_1)
    put(8, 0, IDX_ROOT)
    put(8, 72, IDX_LEAF_A)
    put(8, 160, IDX_LEAF_B)
    put(9, 0, INO_70)
    put(9, 160, DATA_70_0)
    put(9, 224, DATA_70_2)
    put(9, 280, INO_71)
    put(9, 440, DATA_71_0)
    image.edit()
    return image
}

/** A Volume of 512-byte blocks over [bytes]. */
fun ubifsVolume(bytes: ByteArray = ubifsBytes()): InMemoryVolume {
    val volume = InMemoryVolume(512, bytes.size / 512L)
    runBlocking { volume.write(0, ByteBuffer.wrap(bytes)) }
    return volume
}

/** The superblock node's 4096 bytes with [edit] applied and its crc re-sealed. */
fun sbBytes(edit: ByteArray.() -> Unit): ByteArray = SB_HEAD.copyOf().also { it.edit() }.sealed()

/** [sbBytes] as a Series. */
fun sbWith(edit: ByteArray.() -> Unit): Series<Byte> = sbBytes(edit).toSeries()

/** LEB [lnum] of these volume bytes: [LEB_BYTES] bytes. */
fun ByteArray.leb(lnum: Int): Series<Byte> = copyOfRange(at(lnum), at(lnum + 1)).toSeries()

/** LEB 0 of the fixture, [LEB_BYTES] bytes. */
fun leb0(): Series<Byte> = ubifsBytes().leb(0)

// ubi_ec_hdr, 64 bytes: UBI# version 1, ec 7, vid_hdr_offset 64, data_offset 128, image_seq 0x1234, hdr_crc
val EC_HDR = hex(
        "55 42 49 23 01 00 00 00 00 00 00 00 00 00 00 07 00 00 00 40 00 00 00 80 00 00 12 34 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 ad 06 9c 36",
    )

// ubi_vid_hdr, 64 bytes: UBI! version 1, dynamic volume 3, lnum 5, not a copy, sqnum 0x99, hdr_crc
val VID_DYNAMIC = hex(
        "55 42 49 21 01 01 00 00 00 00 00 03 00 00 00 05 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 99 00 00 00 00 00 00 00 00 00 00 00 00 ea 8d d6 b9",
    )

// ubi_vid_hdr: a static volume 3, lnum 0 of 1 used_ebs, data_size 4096, data_crc 0xcafe
val VID_STATIC = hex(
        "55 42 49 21 01 02 00 00 00 00 00 03 00 00 00 00 00 00 00 00 00 00 10 00 00 00 00 01 00 00 00 00 " +
        "00 00 ca fe 00 00 00 00 00 00 00 00 00 00 00 99 00 00 00 00 00 00 00 00 00 00 00 00 20 06 16 b6",
    )

// ubi_vtbl_record, 172 bytes: reserved_pebs 100, alignment 1, data_pad 0, dynamic, upd_marker 0, "rootfs", flags 0, crc
val VTBL_REC = hex(
        "00 00 00 64 00 00 00 01 00 00 00 00 01 00 00 06 72 6f 6f 74 66 73 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 70 6d 9c 9f",
    )

// an empty ubi_vtbl_record: all zeros and the CRC of those zeros
val VTBL_EMPTY = hex(
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 f1 16 c3 6b",
    )

// ubifs_sb_node: the first 322 bytes (ch, then fields to hash_mst); the node's last 3774 bytes are zero and its crc covers them
val SB_HEAD = hex(
        "31 18 10 06 6e 2b b6 84 00 00 00 00 00 00 00 00 00 10 00 00 06 00 00 00 00 00 00 00 08 00 00 00 " +
        "08 00 00 00 00 3c 00 00 12 00 00 00 14 00 00 00 00 f0 00 00 00 00 00 00 02 00 00 00 02 00 00 00 " +
        "01 00 00 00 01 00 00 00 08 00 00 00 00 01 00 00 05 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 ca 9a 3b 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 10 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00",
    ) + ByteArray(3774)

// ubifs_mst_node, 512 bytes, sqnum 10: highest_inum 71, cmt_no 1, log_lnum 3, index root 8:0 length 68, lpt root 5:0
val MST_1 = hex(
        "31 18 10 06 9c fe b8 93 0a 00 00 00 00 00 00 00 00 02 00 00 07 00 00 00 47 00 00 00 00 00 00 00 " +
        "01 00 00 00 00 00 00 00 02 00 00 00 03 00 00 00 08 00 00 00 00 00 00 00 44 00 00 00 11 00 00 00 " +
        "08 00 00 00 e8 00 00 00 e8 00 00 00 00 00 00 00 40 51 02 00 00 00 00 00 e8 03 00 00 00 00 00 00 " +
        "d8 02 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 05 00 00 00 00 00 00 00 " +
        "05 00 00 00 38 00 00 00 05 00 00 00 28 00 00 00 00 00 00 00 00 00 00 00 08 00 00 00 07 00 00 00 " +
        "01 00 00 00 12 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00",
    )

// the second master LEB's copy, sqnum 11: the same but for the header (sqnum, crc)
val MST_2 = hex(
        "31 18 10 06 81 0b 88 9f 0b 00 00 00 00 00 00 00 00 02 00 00 07 00 00 00 47 00 00 00 00 00 00 00 " +
        "01 00 00 00 00 00 00 00 02 00 00 00 03 00 00 00 08 00 00 00 00 00 00 00 44 00 00 00 11 00 00 00 " +
        "08 00 00 00 e8 00 00 00 e8 00 00 00 00 00 00 00 40 51 02 00 00 00 00 00 e8 03 00 00 00 00 00 00 " +
        "d8 02 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 05 00 00 00 00 00 00 00 " +
        "05 00 00 00 38 00 00 00 05 00 00 00 28 00 00 00 00 00 00 00 00 00 00 00 08 00 00 00 07 00 00 00 " +
        "01 00 00 00 12 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00",
    )

// ubifs_cs_node, 32 bytes, sqnum 2: cmt_no 1
val CS_NODE = hex(
        "31 18 10 06 52 6a a7 b4 02 00 00 00 00 00 00 00 20 00 00 00 0a 00 00 00 01 00 00 00 00 00 00 00",
    )

// ubifs_ref_node, 64 bytes, sqnum 3: bud LEB 17 offs 0 of journal head 2 (the data head)
val REF_NODE = hex(
        "31 18 10 06 7b 34 5c 8f 03 00 00 00 00 00 00 00 40 00 00 00 08 00 00 00 11 00 00 00 00 00 00 00 " +
        "02 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00",
    )

// ubifs_idx_node, 68 bytes, level 1: two branches, (70, ino) to 8:72 length 88 and (71, ino) to 8:160 length 68
val IDX_ROOT = hex(
        "31 18 10 06 c4 24 e6 9b 05 00 00 00 00 00 00 00 44 00 00 00 09 00 00 00 02 00 01 00 08 00 00 00 " +
        "48 00 00 00 58 00 00 00 46 00 00 00 00 00 00 00 08 00 00 00 a0 00 00 00 44 00 00 00 47 00 00 00 " +
        "00 00 00 00",
    )

// ubifs_idx_node, 88 bytes, level 0: inode 70's ino node 9:0 (160), data block 0 at 9:160 (60), data block 2 at 9:224 (52)
val IDX_LEAF_A = hex(
        "31 18 10 06 16 9d a1 09 05 00 00 00 00 00 00 00 58 00 00 00 09 00 00 00 03 00 00 00 09 00 00 00 " +
        "00 00 00 00 a0 00 00 00 46 00 00 00 00 00 00 00 09 00 00 00 a0 00 00 00 3c 00 00 00 46 00 00 00 " +
        "00 00 00 20 09 00 00 00 e0 00 00 00 34 00 00 00 46 00 00 00 02 00 00 20",
    )

// ubifs_idx_node, 68 bytes, level 0: inode 71's ino node 9:280 (160), data block 0 at 9:440 (53)
val IDX_LEAF_B = hex(
        "31 18 10 06 b9 d8 6e 1f 05 00 00 00 00 00 00 00 44 00 00 00 09 00 00 00 02 00 00 00 09 00 00 00 " +
        "18 01 00 00 a0 00 00 00 47 00 00 00 00 00 00 00 09 00 00 00 b8 01 00 00 35 00 00 00 47 00 00 00 " +
        "00 00 00 20",
    )

// ubifs_ino_node, 160 bytes: inode 70, regular file mode 0100644, size 10000 (three blocks), nlink 1, uid 1000, gid 100
val INO_70 = hex(
        "31 18 10 06 7e d7 6a f7 05 00 00 00 00 00 00 00 a0 00 00 00 00 00 00 00 46 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 05 00 00 00 00 00 00 00 10 27 00 00 00 00 00 00 00 f1 53 65 00 00 00 00 " +
        "01 f1 53 65 00 00 00 00 02 f1 53 65 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 01 00 00 00 " +
        "e8 03 00 00 64 00 00 00 a4 81 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00",
    )

// ubifs_data_node, 60 bytes: (70, block 0), size 12, UBIFS_COMPR_NONE, "hello, ubifs"
val DATA_70_0 = hex(
        "31 18 10 06 40 96 f1 01 06 00 00 00 00 00 00 00 3c 00 00 00 01 00 00 00 46 00 00 00 00 00 00 20 " +
        "00 00 00 00 00 00 00 00 0c 00 00 00 00 00 00 00 68 65 6c 6c 6f 2c 20 75 62 69 66 73",
    )

// ubifs_data_node, 52 bytes: (70, block 2), size 4, UBIFS_COMPR_NONE, "tail"
val DATA_70_2 = hex(
        "31 18 10 06 d0 05 56 c9 06 00 00 00 00 00 00 00 34 00 00 00 01 00 00 00 46 00 00 00 02 00 00 20 " +
        "00 00 00 00 00 00 00 00 04 00 00 00 00 00 00 00 74 61 69 6c",
    )

// ubifs_ino_node, 160 bytes: inode 71, regular file mode 0100644, size 5
val INO_71 = hex(
        "31 18 10 06 e4 7a bb a0 05 00 00 00 00 00 00 00 a0 00 00 00 00 00 00 00 47 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 05 00 00 00 00 00 00 00 05 00 00 00 00 00 00 00 00 f1 53 65 00 00 00 00 " +
        "01 f1 53 65 00 00 00 00 02 f1 53 65 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 01 00 00 00 " +
        "e8 03 00 00 64 00 00 00 a4 81 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
        "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00",
    )

// ubifs_data_node, 53 bytes: (71, block 0), size 5, UBIFS_COMPR_NONE, "world"
val DATA_71_0 = hex(
        "31 18 10 06 01 51 ce d5 06 00 00 00 00 00 00 00 35 00 00 00 01 00 00 00 47 00 00 00 00 00 00 20 " +
        "00 00 00 00 00 00 00 00 05 00 00 00 00 00 00 00 77 6f 72 6c 64",
    )

// the LPT root nnode, 11 bytes: branches to pnode 0 at 5:11, pnode 1 at 5:25, two unwritten (lnum field 2 = lpt_last + 1 - lpt_first)
val LPT_NNODE = hex(
        "17 13 c1 02 40 06 20 00 20 00 00",
    )

// an LPT pnode, 14 bytes, LEBs 8..11: (free 15128, dirty 0, index), (14864, 0), (14360, 1000), (15360, 0)
val LPT_PNODE_0 = hex(
        "bb 93 30 76 00 14 3a 00 0c bc 0f 00 0f 00",
    )

// an LPT pnode, 14 bytes, LEBs 12..15: four empty LEBs
val LPT_PNODE_1 = hex(
        "4a 10 00 78 00 00 3c 00 00 1e 00 00 0f 00",
    )

// ubifs_pad_node, 28 bytes, sqnum 4: pad_len 12, so the node and its padding take 28 + 12 = 40 bytes
val PAD_NODE = hex(
        "31 18 10 06 8a 9e e3 b5 04 00 00 00 00 00 00 00 1c 00 00 00 05 00 00 00 0c 00 00 00",
    )

// a two-level LPT's root nnode (level 2), 11 bytes: its first branch an nnode at 5:11, three unwritten
val LPT2_ROOT = hex(
        "77 73 c1 02 20 00 20 00 20 00 00",
    )

// a two-level LPT's nnode of level 1, 11 bytes: pnode 0 at 5:22, pnode 1 at 5:36, two unwritten
val LPT2_LEVEL1 = hex(
        "26 0d 81 05 00 09 20 00 20 00 00",
    )

// a big-model LPT pnode, 15 bytes: pnode number 1 (3 bits after the type), LEBs 12..15 empty
val BIG_PNODE_1 = hex(
        "ad 9f 10 c0 03 00 e0 01 00 f0 00 00 78 00 00",
    )

// a big-model LPT root nnode, 11 bytes: number 1, branches 5:11 and 5:26, two unwritten
val BIG_NNODE = hex(
        "4f 9e 11 16 00 34 00 01 00 01 00",
    )

