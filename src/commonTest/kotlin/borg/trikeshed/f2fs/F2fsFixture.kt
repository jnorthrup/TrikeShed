package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking

/*
 * Records built by hand from the C struct layouts (include/linux/f2fs_fs.h), each written field by field in the
 * struct's declaration order, so a reader's offsets are checked against the layout the C declares and not against
 * the same literals. No real f2fs image exists on this host (mkfs.f2fs is a Linux tool); these are the proof the
 * code reads what was read in the C, and only a real image could say the C was read right.
 *
 * The geometry is the smallest the sanity checks allow with six distinct current segments, 4 KiB blocks:
 *
 *   block 0, 1        the superblock copies, F2FS_SUPER_OFFSET into each
 *   512  .. 1535      checkpoint area: pack 1 at 512, pack 2 at 1024
 *   1536 .. 2559      SIT, two copies of 512 blocks
 *   2560 .. 3583      NAT, two copies of 512 blocks
 *   3584 .. 4095      SSA, one summary block per segment
 *   4096 .. 7167      main area, six segments
 */

const val SEG0 = 512L
const val PACK1 = 512L
const val PACK2 = 1024L
const val SIT_AREA = 1536L
const val NAT_AREA = 2560L
const val SSA_AREA = 3584L
const val MAIN_AREA = 4096L
const val VOLUME_BLOCKS = 7168L

/** A record written field by field: the position advances by each field's width, little-endian. */
class RecordWriter(size: Int) {
    val bytes = ByteArray(size)
    var at = 0

    fun u8(v: Int) { bytes[at++] = v.toByte() }
    fun u16(v: Int) { repeat(2) { bytes[at++] = (v ushr (8 * it)).toByte() } }
    fun u32(v: Long) { repeat(4) { bytes[at++] = (v ushr (8 * it)).toByte() } }
    fun u64(v: Long) { repeat(8) { bytes[at++] = (v ushr (8 * it)).toByte() } }
    fun skip(n: Int) { at += n }
}

/** crc32_le as a bitwise loop over [bytes] [from] until [to], the raw register: independent of the code under test. */
fun crc32Raw(bytes: ByteArray, seed: Long, from: Int = 0, to: Int = bytes.size): Long {
    var c = seed
    for (k in from until to) {
        c = c xor (bytes[k].toLong() and 0xff)
        repeat(8) { c = if (c and 1L != 0L) (c ushr 1) xor 0xedb88320L else c ushr 1 }
    }
    return c
}

/** What a superblock fixture varies. The defaults are what mkfs.f2fs writes for a 4 KiB-block volume of this geometry. */
class SuperSpec(
    val magic: Long = F2FS_SUPER_MAGIC,
    val logBlockSize: Int = 12,
    val logSectorsPerBlock: Int = logBlockSize - 9,
    val logBlocksPerSeg: Int = 9,
    val natSegs: Long = 2,
    val feature: Long = F2FS_FEATURE_SB_CHKSUM or F2FS_FEATURE_EXTRA_ATTR or F2FS_FEATURE_FLEXIBLE_INLINE_XATTR,
    val cpPayload: Long = 0,
    val rootIno: Long = 3,
    val mainSegs: Long = 6,
    val corruptCrc: Boolean = false,
)

/** struct f2fs_super_block, 3072 bytes, in declaration order. Areas follow each other from segment 0 as sanity_check_area_boundary demands. */
fun superRecord(s: SuperSpec = SuperSpec()): ByteArray {
    val ckptSegs = 2L
    val sitSegs = 2L
    val ssaSegs = 1L
    val segs = ckptSegs + sitSegs + s.natSegs + ssaSegs + s.mainSegs
    val sit = SEG0 + (ckptSegs shl s.logBlocksPerSeg)
    val nat = sit + (sitSegs shl s.logBlocksPerSeg)
    val ssa = nat + (s.natSegs shl s.logBlocksPerSeg)
    val main = ssa + (ssaSegs shl s.logBlocksPerSeg)
    val w = RecordWriter(3072)
    w.u32(s.magic)
    w.u16(1); w.u16(14)                         // major_ver, minor_ver
    w.u32(9)                                    // log_sectorsize: 512-byte sectors
    w.u32(s.logSectorsPerBlock.toLong())        // log_sectors_per_block: 8 sectors a 4 KiB block
    w.u32(s.logBlockSize.toLong())
    w.u32(s.logBlocksPerSeg.toLong())
    w.u32(1)                                    // segs_per_sec
    w.u32(1)                                    // secs_per_zone
    w.u32(3068)                                 // checksum_offset
    w.u64((SEG0 + (segs shl s.logBlocksPerSeg)))// block_count
    w.u32(s.mainSegs)                           // section_count
    w.u32(segs)                                 // segment_count
    w.u32(ckptSegs); w.u32(sitSegs); w.u32(s.natSegs); w.u32(ssaSegs); w.u32(s.mainSegs)
    w.u32(SEG0); w.u32(SEG0); w.u32(sit); w.u32(nat); w.u32(ssa); w.u32(main)   // segment0, cp, sit, nat, ssa, main
    w.u32(s.rootIno); w.u32(1); w.u32(2)        // root_ino, node_ino, meta_ino
    for (k in 0 until 16) w.u8(0xb0 + k)        // uuid
    for (c in "f2fs-lane") w.u16(c.code)        // volume_name, the rest of the 512 zero
    w.skip(512 * 2 - 2 * "f2fs-lane".length)
    w.u32(0)                                    // extension_count
    w.skip(F2FS_MAX_EXTENSION * 8)              // extension_list
    w.u32(s.cpPayload)                          // cp_payload
    w.skip(256); w.skip(256)                    // version, init_version
    w.u32(s.feature)
    w.u8(0)                                     // encryption_level
    w.skip(16)                                  // encrypt_pw_salt
    w.skip(MAX_DEVICES * (64 + 4))              // devs
    w.skip(3 * 4)                               // qf_ino
    w.u8(0)                                     // hot_ext_count
    w.u16(0); w.u16(0)                          // s_encoding, s_encoding_flags
    w.skip(32); w.skip(16)                      // s_stop_reason, s_errors
    w.skip(258)                                 // reserved
    check(w.at == F2fsSuperblock.CRC_OFFSET) { "the C's struct f2fs_super_block puts crc at ${w.at}" }
    val crc = crc32Raw(w.bytes, F2FS_SUPER_MAGIC, 0, w.at)
    w.u32(if (s.corruptCrc) crc xor 1 else crc)
    check(w.at == F2fsSuperblock.BYTES)
    return w.bytes
}

/** The superblock record at F2FS_SUPER_OFFSET of a block of [blockSize] bytes. */
fun superBlock(record: ByteArray, blockSize: Int = 4096): ByteArray = ByteArray(blockSize).also { record.copyInto(it, F2FS_SUPER_OFFSET) }

/** What a checkpoint fixture varies. */
class CpSpec(
    val version: Long = 7,
    val flags: Long = CP_COMPACT_SUM_FLAG or CP_UMOUNT_FLAG,
    val totalBlocks: Long = 5,
    val startSum: Long = 1,
    val checksumOffset: Int = 4092,
    val curNodeSegno: Series<Long> = s_[0L, 1L, 2L],
    val curDataSegno: Series<Long> = s_[3L, 4L, 5L],
    val natBitmap: ByteArray = ByteArray(64),
    val sitBitmap: ByteArray = ByteArray(64),
    val userBlocks: Long = 2800,
    val tailVersion: Long? = null,
)

/** struct f2fs_checkpoint in declaration order, 4096 bytes with the crc at checksum_offset; [CpSpec.tailVersion] stamps a different version into the copy at the pack's last block. */
fun checkpointBlock(c: CpSpec = CpSpec(), version: Long = c.version): ByteArray {
    val w = RecordWriter(4096)
    w.u64(version)
    w.u64(c.userBlocks)                         // user_block_count
    w.u64(100)                                  // valid_block_count
    w.u32(1); w.u32(1); w.u32(5)                // rsvd_segment_count, overprov_segment_count, free_segment_count
    for (k in 0 until 8) w.u32(if (k < c.curNodeSegno.size) c.curNodeSegno[k] else 0L)
    for (k in 0 until 8) w.u16(if (k < 3) 10 + k else 0)        // cur_node_blkoff
    for (k in 0 until 8) w.u32(if (k < c.curDataSegno.size) c.curDataSegno[k] else 0L)
    for (k in 0 until 8) w.u16(if (k < 3) 20 + k else 0)        // cur_data_blkoff
    w.u32(c.flags)
    w.u32(c.totalBlocks)                        // cp_pack_total_block_count
    w.u32(c.startSum)                           // cp_pack_start_sum
    w.u32(6); w.u32(2)                          // valid_node_count, valid_inode_count
    w.u32(10)                                   // next_free_nid
    w.u32(64); w.u32(64)                        // sit_ver_bitmap_bytesize, nat_ver_bitmap_bytesize
    w.u32(c.checksumOffset.toLong())
    w.u64(1234)                                 // elapsed_time
    for (k in 0 until 16) w.u8(if (k < 6) k % 2 else 0)         // alloc_type
    check(w.at == CP_MIN_CHKSUM_OFFSET) { "the C's struct f2fs_checkpoint puts sit_nat_version_bitmap at ${w.at}" }
    c.sitBitmap.copyInto(w.bytes, w.at); w.skip(64)             // no cp_payload, no large nat bitmap: SIT first, then NAT
    c.natBitmap.copyInto(w.bytes, w.at); w.skip(64)
    val before = crc32Raw(w.bytes, F2FS_SUPER_MAGIC, 0, c.checksumOffset)
    val crc = if (c.checksumOffset < 4092) crc32Raw(w.bytes, before, c.checksumOffset + 4, 4096) else before
    RecordWriter(4).also { it.u32(crc); it.bytes.copyInto(w.bytes, c.checksumOffset) }
    return w.bytes
}

/** struct f2fs_nat_entry: u8 version, u32 ino, u32 block_addr. */
fun RecordWriter.natEntry(version: Int, ino: Long, blockAddr: Long) { u8(version); u32(ino); u32(blockAddr) }

/** A NAT block: the entries given by their index in the block, the rest zero. */
fun natBlock(vararg entries: Triple<Int, Long, Long>): ByteArray {
    val block = ByteArray(4096)
    for ((index, ino, addr) in entries) RecordWriter(NAT_ENTRY_BYTES).also { it.natEntry(0, ino, addr); it.bytes.copyInto(block, index * NAT_ENTRY_BYTES) }
    return block
}

/** The NAT journal slot of a summary block, sumJournalSize (507) bytes: n_nats, then struct nat_journal_entry (u32 nid, f2fs_nat_entry) each. */
fun natJournal(nats: Series<Triple<Long, Long, Long>>): ByteArray {
    val w = RecordWriter(507)
    w.u16(nats.size)
    for ((nid, ino, addr) in nats.view) { w.u32(nid); w.natEntry(0, ino, addr) }
    return w.bytes
}

/** The SIT journal slot: n_sits, then struct sit_journal_entry (u32 segno, f2fs_sit_entry) for [segno] when given. */
fun sitJournal(segno: Long?, validCount: Int = 0): ByteArray {
    val w = RecordWriter(507)
    w.u16(if (segno == null) 0 else 1)
    if (segno != null) { w.u32(segno); sitEntryBytes(validCount, 0b11).copyInto(w.bytes, w.at) }
    return w.bytes
}

/** The compact summary block of a checkpoint pack: the NAT journal slot first, the SIT journal slot after it. */
fun compactSummary(nat: ByteArray, sit: ByteArray): ByteArray = ByteArray(4096).also { nat.copyInto(it, 0); sit.copyInto(it, 507) }

/** A data log's own summary block: seven bytes of summary entries a block's worth (3584), then the journal slot, then the footer. */
fun normalSummary(journal: ByteArray): ByteArray = ByteArray(4096).also { journal.copyInto(it, 512 * SUMMARY_SIZE) }

/** struct sit_journal: n_sits then a struct sit_journal_entry for each (segno, valid blocks) given, the map's low [valid] bits set. */
fun sitJournalOf(vararg entries: Pair<Long, Int>): ByteArray {
    val w = RecordWriter(507)
    w.u16(entries.size)
    for ((segno, valid) in entries) { w.u32(segno); sitEntryBytes(valid, (1 shl valid) - 1).copyInto(w.bytes, w.at); w.skip(SIT_ENTRY_BYTES) }
    return w.bytes
}

/** A bitmap of [bytes] bytes with the given bits set, most significant bit of each byte first (f2fs_test_bit). */
fun bitmapWith(bytes: Int, vararg bits: Int): ByteArray = ByteArray(bytes).also { for (b in bits) it[b shr 3] = (it[b shr 3].toInt() or (0x80 shr (b and 7))).toByte() }

/** The record with its crc made good again after a field was patched: crc32_le over everything before the last word. */
fun ByteArray.sealed(): ByteArray = also { RecordWriter(4).also { w -> w.u32(crc32Raw(this, F2FS_SUPER_MAGIC, 0, size - 4)); w.bytes.copyInto(this, size - 4) } }

/** A copy with the [width] little-endian bytes at [at] set to [v]. */
fun ByteArray.patched(at: Int, width: Int, v: Long): ByteArray = copyOf().also { for (k in 0 until width) it[at + k] = (v ushr (8 * k)).toByte() }

/** struct f2fs_sit_entry: u16 vblocks (type in [15:10], count in [9:0]), u8 valid_map[64], u64 mtime. The map's low byte is [mapLow] and bit 9 is set when [mapBit9]. */
fun sitEntryBytes(validCount: Int, mapLow: Int, type: Int = 1, mapBit9: Boolean = false, mtime: Long = 12345): ByteArray {
    val w = RecordWriter(SIT_ENTRY_BYTES)
    w.u16((type shl 10) or validCount)
    w.u8(mapLow); w.u8(if (mapBit9) 0x02 else 0); w.skip(62)
    w.u64(mtime)
    check(w.at == SIT_ENTRY_BYTES)
    return w.bytes
}

/** struct node_footer, the last 24 bytes of a node block. */
fun RecordWriter.nodeFooter(nid: Long, ino: Long, offsetInTree: Int, cpVer: Long = 7, next: Long = 4242) {
    u32(nid); u32(ino); u32((offsetInTree shl OFFSET_BIT_SHIFT).toLong()); u64(cpVer); u32(next)
}

/** An inode node block: struct f2fs_inode in declaration order, the extra attributes when [extraIsize] > 0, i_addr, i_nid[5], then the footer. */
fun inodeBlock(nid: Long, mode: Int, size: Long, addrs: Series<Long>, nids: Series<Long>, extraIsize: Int = 36, inlineXattrSize: Int = 0, inline: Int = if (extraIsize > 0) F2FS_EXTRA_ATTR else 0): ByteArray {
    val w = RecordWriter(4096)
    w.u16(mode); w.u8(0); w.u8(inline)          // i_mode, i_advise, i_inline
    w.u32(1000); w.u32(1000); w.u32(1)          // i_uid, i_gid, i_links
    w.u64(size); w.u64(1L + addrs.size)          // i_size, i_blocks
    w.u64(1); w.u64(2); w.u64(3)                // i_atime, i_ctime, i_mtime
    w.u32(0); w.u32(0); w.u32(0)                // *_nsec
    w.u32(9)                                    // i_generation
    w.u32(0)                                    // i_current_depth
    w.u32(77)                                   // i_xattr_nid
    w.u32(0x1234)                               // i_flags
    w.u32(3)                                    // i_pino
    w.u32(4)                                    // i_namelen
    for (c in "file") w.u8(c.code); w.skip(255 - 4)  // i_name
    w.u8(0)                                     // i_dir_level
    w.u32(0); w.u32(0); w.u32(0)                // i_ext
    check(w.at == OFFSET_OF_END_OF_I_EXT) { "the C's struct f2fs_inode puts the extra attributes at ${w.at}" }
    if (extraIsize > 0) {
        w.u16(extraIsize); w.u16(inlineXattrSize)   // i_extra_isize, i_inline_xattr_size
        w.u32(0); w.u32(0)                          // i_projid, i_inode_checksum
        w.u64(0); w.u32(0)                          // i_crtime, i_crtime_nsec
        w.u64(0); w.u8(0); w.u8(0); w.u16(0)        // i_compr_blocks, i_compress_algorithm, i_log_cluster_size, i_compress_flag
        check(w.at == OFFSET_OF_END_OF_I_EXT + extraIsize) { "the C's extra attributes end at ${w.at}" }
    }
    for (a in addrs.view) w.u32(a)
    w.at = 4096 - NODE_FOOTER_BYTES - SIZE_OF_I_NID
    for (k in 0 until DEF_NIDS_PER_INODE) w.u32(if (k < nids.size) nids[k] else 0L)
    w.nodeFooter(nid, nid, 0)
    check(w.at == 4096)
    return w.bytes
}

/** A direct node: addr[] by index, then the footer; or an indirect node: nid[] by index. */
fun pointerBlock(nid: Long, ino: Long, offsetInTree: Int, vararg slots: Pair<Int, Long>): ByteArray {
    val w = RecordWriter(4096)
    for ((k, v) in slots) { w.at = k * 4; w.u32(v) }
    w.at = 4096 - NODE_FOOTER_BYTES
    w.nodeFooter(nid, ino, offsetInTree)
    return w.bytes
}

/** What the image fixture varies. */
class ImageSpec(
    val super0: ByteArray = superRecord(),
    val super1: ByteArray = superRecord(),
    val pack1: CpSpec = CpSpec(version = 7),
    val pack2: CpSpec = CpSpec(version = 6),
    val rootAddr: Long = MAIN_AREA + 4,
    val sitJournalSegno: Long? = null,
    /** CP_COMPACT_SUM_FLAG's layout when true; the data logs' own summary blocks when false. */
    val compact: Boolean = true,
)

/**
 * A volume of the layout above. Nodes: the root inode 3 at 4100 (named by the NAT journal; the NAT block holds a stale entry for it),
 * and the file inode 5 at 4102 with i_nid = [6, 0, 7, 0, 0]: direct node 6 at 4103, indirect node 7 at 4104 over direct nodes 8 at
 * 4105 and 9 at 4106. Segment 3's SIT entry and segment 2's summary block are in their areas.
 */
fun f2fsVolume(spec: ImageSpec = ImageSpec()): InMemoryVolume = InMemoryVolume(4096, VOLUME_BLOCKS).also { v ->
    fun put(lba: Long, bytes: ByteArray) = runBlocking { v.write(lba, ByteBuffer.wrap(bytes)) }
    put(0, superBlock(spec.super0)); put(1, superBlock(spec.super1))
    for ((start, cp) in s_[PACK1 to spec.pack1, PACK2 to spec.pack2].view) {
        put(start, checkpointBlock(cp))
        put(start + cp.totalBlocks - 1, checkpointBlock(cp, cp.tailVersion ?: cp.version))
        val nat = natJournal(s_[Triple(3L, 3L, spec.rootAddr)])
        val sit = sitJournal(spec.sitJournalSegno, 2)
        if (spec.compact) put(start + cp.startSum, compactSummary(nat, sit)) else {
            val base = if (cp.flags and (CP_UMOUNT_FLAG or CP_FASTBOOT_FLAG) != 0L) NR_CURSEG_PERSIST_TYPE else NR_CURSEG_DATA_TYPE
            put(start + cp.totalBlocks - (base + 1) + F2fsLog.CURSEG_HOT_DATA.ordinal, normalSummary(nat))
            put(start + cp.totalBlocks - (base + 1) + F2fsLog.CURSEG_COLD_DATA.ordinal, normalSummary(sit))
        }
    }
    put(NAT_AREA, natBlock(Triple(3, 3L, MAIN_AREA + 1), Triple(5, 5L, MAIN_AREA + 6), Triple(6, 5L, MAIN_AREA + 7), Triple(7, 5L, MAIN_AREA + 8), Triple(8, 5L, MAIN_AREA + 9), Triple(9, 5L, MAIN_AREA + 10),
        Triple(12, 12L, MAIN_AREA + 11), Triple(13, 12L, MAIN_AREA + 12), Triple(14, 12L, MAIN_AREA + 13), Triple(15, 12L, MAIN_AREA + 14), Triple(16, 12L, MAIN_AREA + 15), Triple(17, 12L, MAIN_AREA + 16)))
    put(MAIN_AREA + 1, ByteArray(4096))
    put(MAIN_AREA + 4, inodeBlock(3, 0x41ed, 4096, emptySeriesOf(), emptySeriesOf()))
    put(MAIN_AREA + 6, inodeBlock(5, 0x81a4, 3 * 4096 + 100, s_[MAIN_AREA + 100], s_[6L, 0L, 7L, 0L, 0L]))
    put(MAIN_AREA + 7, pointerBlock(6, 5, 1, 0 to MAIN_AREA + 200, 1 to MAIN_AREA + 201))
    put(MAIN_AREA + 8, pointerBlock(7, 5, 3, 0 to 8L, 1 to 9L))
    put(MAIN_AREA + 9, pointerBlock(8, 5, 4, 0 to MAIN_AREA + 300))
    put(MAIN_AREA + 10, pointerBlock(9, 5, 5, 5 to MAIN_AREA + 400))
    // inode 12: i_nid = [0, 0, 0, 13, 14]. 13 is the second indirect node over direct node 15; 14 is the double indirect node, its entry 1 the
    // indirect node 16 and 16's entry 2 the direct node 17. The offsets in the footers are get_node_path's noffset with 1018 pointers a node:
    // 4 + 1018 = 1022, 5 + 1018 = 1023, 5 + 2 * 1018 = 2041, 6 + 2 * 1018 + 1 * 1019 = 3061, 7 + 2 * 1018 + 1 * 1019 + 2 = 3064.
    put(MAIN_AREA + 11, inodeBlock(12, 0x81a4, 1L shl 33, emptySeriesOf(), s_[0L, 0L, 0L, 13L, 14L]))
    put(MAIN_AREA + 12, pointerBlock(13, 12, 1022, 0 to 15L))
    put(MAIN_AREA + 13, pointerBlock(14, 12, 2041, 1 to 16L))
    put(MAIN_AREA + 14, pointerBlock(15, 12, 1023, 0 to MAIN_AREA + 500))
    put(MAIN_AREA + 15, pointerBlock(16, 12, 3061, 2 to 17L))
    put(MAIN_AREA + 16, pointerBlock(17, 12, 3064, 0 to MAIN_AREA + 600))
    put(SIT_AREA, ByteArray(4096).also { sitEntryBytes(3, 0b11, mapBit9 = true).let { e -> e.copyInto(it, 3 * SIT_ENTRY_BYTES) } })
    put(SSA_AREA + 2, ByteArray(4096).also {
        val w = RecordWriter(4096)
        w.u32(5); w.u8(0); w.u16(0)             // entry 0: nid 5, version 0, ofs_in_node 0
        w.u32(6); w.u8(1); w.u16(7)             // entry 1: nid 6, version 1, ofs_in_node 7
        w.at = 4096 - SUM_FOOTER_SIZE
        w.u8(SUM_TYPE_DATA); w.u32(0xdeadbeefL)
        w.bytes.copyInto(it)
    })
}
