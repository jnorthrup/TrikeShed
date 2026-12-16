package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le
import borg.trikeshed.userspace.nio.Volume

/*
 * The log. The device is NSEGMENTS segments of s_blocks_per_segment blocks, segment 0 starting at s_first_data_block. A
 * segment holds partial segments ("logs") one after another; a log is
 *
 *   [summary block(s)] [payload blocks] [super root, when ss_flags has NILFS_SS_SR]
 *
 * The summary is a struct nilfs_segment_summary then ss_nfinfo records, each a struct nilfs_finfo followed by one binfo per
 * block of that file in the payload (segment.c nilfs_segctor_add_file_block, nilfs_segctor_update_payload_blocknr): the
 * file's fi_ndatablk data blocks first, then its node blocks. No record is split across two summary blocks (segment.c
 * nilfs_segctor_map_segsum_entry: one that does not fit starts the next block), and the reader mirrors that
 * (recovery.c nilfs_read_summary_info). The payload blocks run on from the last summary block in the same order.
 */

const val NILFS_SEGSUM_MAGIC = 0x1eaffa11L

/** sizeof(struct nilfs_segment_summary). */
const val NILFS_SEGSUM_BYTES = 64

/** sizeof(struct nilfs_finfo): fi_ino, fi_cno, fi_nblocks, fi_ndatablk. */
const val NILFS_FINFO_BYTES = 24

const val NILFS_SS_LOGBGN = 0x0001
const val NILFS_SS_LOGEND = 0x0002
const val NILFS_SS_SR = 0x0004
const val NILFS_SS_SYNDT = 0x0008
const val NILFS_SS_GC = 0x0010

class NilfsSegmentSummary(val bytes: Series<Byte>) {
    /** ss_datasum: the checksum of the whole log from byte 4. */
    val datasum: Int get() = bytes.u32le(0).toInt()
    val sumsum: Int get() = bytes.u32le(4).toInt()
    val magic: Long get() = bytes.u32le(8)

    /** ss_bytes: where the first finfo starts. */
    val headerBytes: Int get() = bytes.u16le(12)
    val flags: Int get() = bytes.u16le(14)

    /** ss_seq: the sequence number of the segment the log is in. */
    val seq: Long get() = bytes.u64le(16)
    val create: Long get() = bytes.u64le(24)

    /** ss_next: the disk block the next log starts at. */
    val next: Blocknr get() = bytes.u64le(32)

    /** ss_nblocks: every block of the log, the summary and the super root included. */
    val nblocks: Long get() = bytes.u32le(40)
    val nfinfo: Long get() = bytes.u32le(44)

    /** ss_sumbytes: the summary's length in bytes, across however many blocks it takes. */
    val sumbytes: Long get() = bytes.u32le(48)
    val cno: Cno get() = bytes.u64le(56)
    val logBegins: Boolean get() = flags and NILFS_SS_LOGBGN != 0
    val logEnds: Boolean get() = flags and NILFS_SS_LOGEND != 0
    val hasSuperRoot: Boolean get() = flags and NILFS_SS_SR != 0
    val dataSyncOnly: Boolean get() = flags and NILFS_SS_SYNDT != 0
    val cleaner: Boolean get() = flags and NILFS_SS_GC != 0

    /** nilfs_validate_log's last test: ss_datasum is crc32_le over the [log] from byte 4 for ss_nblocks blocks. */
    fun datasumHolds(log: Series<Byte>, crcSeed: Int): Boolean = crc32le(crcSeed, log.field(4, log.size - 4)) == datasum

    companion object {
        fun parse(bytes: Series<Byte>): NilfsSegmentSummary {
            require(bytes.size >= NILFS_SEGSUM_BYTES) { "a nilfs2 segment summary is $NILFS_SEGSUM_BYTES bytes, not ${bytes.size}" }
            val summary = NilfsSegmentSummary(bytes)
            require(summary.magic == NILFS_SEGSUM_MAGIC) { "not a nilfs2 segment summary: ss_magic is 0x${summary.magic.toString(16)}, not 0x${NILFS_SEGSUM_MAGIC.toString(16)}" }
            require(summary.headerBytes >= NILFS_SEGSUM_BYTES) { "ss_bytes is ${summary.headerBytes}: a summary header is at least $NILFS_SEGSUM_BYTES" }
            return summary
        }
    }
}

/**
 * What the summary says about one payload block: nilfs_binfo_v for a file's data block, a bare __le64 vblocknr for its
 * B-tree node blocks; the DAT, whose pointers are physical, writes a bare __le64 blkoff for its data blocks and a
 * struct nilfs_binfo_dat (blkoff, level) for its nodes (segment.c nilfs_sc_file_ops, nilfs_sc_dat_ops).
 */
sealed interface NilfsBinfo {
    val bytes: Int

    class FileData(val vblocknr: Vblocknr, val blkoff: Long) : NilfsBinfo {
        override val bytes: Int get() = 16
    }

    class FileNode(val vblocknr: Vblocknr) : NilfsBinfo {
        override val bytes: Int get() = 8
    }

    class DatData(val blkoff: Long) : NilfsBinfo {
        override val bytes: Int get() = 8
    }

    class DatNode(val blkoff: Long, val level: Int) : NilfsBinfo {
        override val bytes: Int get() = 16
    }

    companion object {
        /** The binfo of one block of file [ino]: [data] says which half of the finfo's run the block is in. */
        fun of(ino: Ino, data: Boolean, record: Series<Byte>): NilfsBinfo = when {
            ino == NILFS_DAT_INO && data -> DatData(record.u64le(0))
            ino == NILFS_DAT_INO -> DatNode(record.u64le(0), record.u8(8))
            data -> FileData(record.u64le(0), record.u64le(8))
            else -> FileNode(record.u64le(0))
        }

        /** How many summary bytes the binfo of such a block takes. */
        fun bytesOf(ino: Ino, data: Boolean): Int = if (ino == NILFS_DAT_INO) (if (data) 8 else 16) else (if (data) 16 else 8)
    }
}

/** One payload block of a log: where it is, whose it is, and what the summary recorded for it. */
class NilfsLogBlock(val blocknr: Blocknr, val ino: Ino, val cno: Cno, val binfo: NilfsBinfo) {
    val data: Boolean get() = binfo is NilfsBinfo.FileData || binfo is NilfsBinfo.DatData
}

/** A log read at disk block [start]: its summary and the block map the summary describes. */
class NilfsLog(val start: Blocknr, val summary: NilfsSegmentSummary, val blocks: Series<NilfsLogBlock>) {
    /** The super root is the last block of a log that has one (recovery.c: ri_super_root = pseg_end). */
    val superRoot: Blocknr? get() = if (summary.hasSuperRoot) start + summary.nblocks - 1 else null

    companion object {
        /**
         * The log whose bytes are [log] (at least the summary blocks), starting at disk block [start], with [blockSize]-byte
         * blocks. Every finfo and binfo is a slice of [log]; the payload blocks are numbered on from the last summary block.
         */
        fun parse(start: Blocknr, log: Series<Byte>, blockSize: Int): NilfsLog {
            val summary = NilfsSegmentSummary.parse(log)
            require(summary.headerBytes <= blockSize) { "ss_bytes is ${summary.headerBytes}, beyond a $blockSize-byte block" }
            val sumblocks = ceilDiv(summary.sumbytes, blockSize.toLong())
            require(sumblocks >= 1 && sumblocks <= summary.nblocks && sumblocks * blockSize <= log.size) {
                "ss_sumbytes ${summary.sumbytes} makes $sumblocks summary blocks of a ${summary.nblocks}-block log of ${log.size} bytes"
            }
            val end = summary.sumbytes.toInt()
            val out = mutableListOf<NilfsLogBlock>()
            var at = summary.headerBytes
            var blocknr = start + sumblocks

            /* nilfs_read_summary_info: a record that does not fit the rest of its block starts the next one. */
            fun fit(n: Int): Int {
                if (at % blockSize + n > blockSize) at = (at / blockSize + 1) * blockSize
                require(at + n <= end) { "a summary record of $n bytes at $at runs past the summary's ss_sumbytes $end" }
                return at.also { at += n }
            }
            for (i in 0 until summary.nfinfo) {
                val finfo = log.field(fit(NILFS_FINFO_BYTES), NILFS_FINFO_BYTES)
                val ino = finfo.u64le(0)
                val cno = finfo.u64le(8)
                val nblocks = finfo.u32le(16)
                val ndatablk = finfo.u32le(20)
                require(ndatablk <= nblocks) { "finfo $i of inode $ino: fi_ndatablk $ndatablk exceeds fi_nblocks $nblocks" }
                for (k in 0 until nblocks) {
                    val data = k < ndatablk
                    val n = NilfsBinfo.bytesOf(ino, data)
                    out += NilfsLogBlock(blocknr++, ino, cno, NilfsBinfo.of(ino, data, log.field(fit(n), n)))
                }
            }
            val payloadEnd = start + summary.nblocks - if (summary.hasSuperRoot) 1 else 0
            require(blocknr <= payloadEnd) { "the summary maps blocks up to ${blocknr - 1}, past the log's payload end ${payloadEnd - 1}" }
            return NilfsLog(start, summary, out.toSeries())
        }
    }
}

/** Filesystem block [nr] of this volume, [sb]'s block size: one slice of the volume's bytes. */
suspend fun Volume.readBlock(sb: NilfsSuperBlock, nr: Blocknr): Series<Byte> {
    val deviceBlocks = blockSize.toLong() * capacity / sb.blockSize
    require(nr >= 0 && nr < deviceBlocks) { "block $nr is outside the device's $deviceBlocks blocks" }
    return readSeries(nr * sb.blockSize, sb.blockSize)
}

/**
 * The log at disk block [start] in a segment of sequence [seq], or null where nilfs_validate_log and nilfs_search_super_root
 * say the trail ends: no summary magic, another sequence number, a block count of 0 or beyond the segment, a log that runs past
 * its segment's last block, or a data checksum that fails. A summary that is shorter than its own header is refused.
 */
suspend fun Volume.readLog(sb: NilfsSuperBlock, start: Blocknr, seq: Long): NilfsLog? {
    val head = readBlock(sb, start)
    if (head.u32le(8) != NILFS_SEGSUM_MAGIC) return null
    val summary = NilfsSegmentSummary.parse(head)
    if (summary.seq != seq) return null
    if (summary.nblocks == 0L || summary.nblocks > sb.blocksPerSegment) return null
    if (start + summary.nblocks - 1 > sb.segmentEnd(sb.segnumOf(start))) return null
    val log = readSeries(start * sb.blockSize, (summary.nblocks * sb.blockSize).toInt())
    if (!summary.datasumHolds(log, sb.crcSeed)) return null
    return NilfsLog.parse(start, log, sb.blockSize)
}

/** The block map of segment [segnum]: every log from its first block on, in order, while they read (nilfs_search_super_root's walk). */
suspend fun Volume.segmentLogs(sb: NilfsSuperBlock, segnum: Segnum, seq: Long): Series<NilfsLog> {
    val out = mutableListOf<NilfsLog>()
    var start = sb.segmentStart(segnum)
    val end = sb.segmentEnd(segnum)
    while (start < end) {
        val log = readLog(sb, start, seq) ?: break
        out += log
        start += log.summary.nblocks
    }
    return out.toSeries()
}
