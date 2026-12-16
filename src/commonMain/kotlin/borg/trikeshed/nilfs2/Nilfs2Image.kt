package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le
import borg.trikeshed.userspace.nio.Volume

/*
 * The Volume glue: a nilfs2 image as the blocks of a borg.trikeshed.userspace.nio.Volume. Opening reads both superblocks, takes
 * the one nilfs_load_super_block takes, reads the log s_last_pseg names (which carries a super root, recovery.c
 * nilfs_search_super_root: "a superblock always points to a pseg with a super root") and the super root at the log's last block.
 *
 * A file is read the way the kernel reads it: the super root gives the DAT's inode; the checkpoint file's inode gives checkpoint
 * [cno]'s entry, whose ifile inode gives the ifile; the ifile gives the file's inode; the inode's bmap gives its blocks. Every
 * pointer in a bmap but the DAT's own is a virtual block number the DAT turns into a disk block.
 */

/** One data block of a file: its block offset in the file, the disk block it is at, and its bytes as a slice of the volume. */
class NilfsFileBlock(val blkoff: Long, val blocknr: Blocknr, val bytes: Series<Byte>)

class NilfsImage(val volume: Volume, val sb: NilfsSuperBlock, val log: NilfsLog, val superRoot: NilfsSuperRoot) {
    val blockSize: Int get() = sb.blockSize
    val datPalloc: NilfsPalloc get() = NilfsPalloc(blockSize, sb.datEntrySize)
    val ifilePalloc: NilfsPalloc get() = NilfsPalloc(blockSize, sb.inodeSize)
    val cpfile: NilfsCpfile get() = NilfsCpfile(blockSize, sb.checkpointSize)

    /** Disk block [nr] as the bytes of the volume. */
    suspend fun block(nr: Blocknr): Series<Byte> = volume.readBlock(sb, nr)

    /** The bmap whose root is [root], of file [ino]: the DAT's pointers are disk blocks, every other file's go through [translate]. */
    fun bmap(ino: Ino, root: Series<Byte>): NilfsBmap = NilfsBmap(root) { ptr -> block(if (ino == NILFS_DAT_INO) ptr else translate(ptr)) }

    /** nilfs_dat_translate: the disk block that DAT entry [vblocknr] says holds virtual block [vblocknr]. */
    suspend fun translate(vblocknr: Vblocknr): Blocknr {
        val datBlock = bmap(NILFS_DAT_INO, superRoot.dat.bmap).lookup(datPalloc.entryBlkoff(vblocknr))
        require(datBlock != null) { "no DAT block holds the entry of virtual block $vblocknr" }
        val blocknr = block(datBlock).field(datPalloc.entryOffset(vblocknr), NILFS_MIN_DAT_ENTRY_SIZE).u64le(0)
        require(blocknr != 0L) { "the DAT has no disk block for virtual block $vblocknr" }
        return blocknr
    }

    /** The disk block of block [key] of the file [ino] whose bmap root is [root], or null for a hole. */
    suspend fun mapped(ino: Ino, root: Series<Byte>, key: Long): Blocknr? =
        bmap(ino, root).lookup(key)?.let { if (ino == NILFS_DAT_INO) it else translate(it) }

    /** Checkpoint [cno], from the checkpoint file the super root names; an invalid one or one past s_last_cno is refused. */
    suspend fun checkpoint(cno: Cno): NilfsCheckpoint {
        require(cno >= 1 && cno <= sb.lastCno) { "checkpoint $cno is not within 1..${sb.lastCno}" }
        val blocknr = mapped(NILFS_CPFILE_INO, superRoot.cpfile.bmap, cpfile.blkoff(cno))
        require(blocknr != null) { "no checkpoint file block holds checkpoint $cno" }
        return NilfsCheckpoint.parse(block(blocknr).field(cpfile.offset(cno), sb.checkpointSize), cno)
    }

    /** Inode [ino] as checkpoint [cno] knew it: an entry of that checkpoint's ifile (NILFS_VALID_INODE: s_first_ino on, or the root). */
    suspend fun inode(ino: Ino, cno: Cno = sb.lastCno): NilfsInode {
        require(ino >= sb.firstIno || ino == NILFS_ROOT_INO) { "inode $ino is not an ifile inode: user inodes start at ${sb.firstIno}" }
        val blocknr = mapped(NILFS_IFILE_INO, checkpoint(cno).ifileInode.bmap, ifilePalloc.entryBlkoff(ino))
        require(blocknr != null) { "the ifile of checkpoint $cno has no block for inode $ino" }
        val inode = NilfsInode.parse(block(blocknr).field(ifilePalloc.entryOffset(ino), sb.inodeSize))
        require(inode.linksCount != 0 || inode.mode != 0) { "inode $ino was never written or is deleted" }
        return inode
    }

    /** Every mapped data block of file [ino] whose inode is [inode], in block-offset order; a hole is a block offset that is absent. */
    suspend fun blocks(ino: Ino, inode: NilfsInode): Series<NilfsFileBlock> {
        val out = mutableListOf<NilfsFileBlock>()
        for ((blkoff, ptr) in bmap(ino, inode.bmap).entries().view) {
            val blocknr = if (ino == NILFS_DAT_INO) ptr else translate(ptr)
            out += NilfsFileBlock(blkoff, blocknr, block(blocknr))
        }
        return out.toSeries()
    }

    /** inode number -> data blocks as slices: file [ino] as checkpoint [cno] knew it. */
    suspend fun fileBlocks(ino: Ino, cno: Cno = sb.lastCno): Series<NilfsFileBlock> = blocks(ino, inode(ino, cno))

    companion object {
        /**
         * The image on [volume]. Refused: a device too small for a segment or for the segments the superblock counts, neither superblock standing, an s_last_pseg that does
         * not name a log with a super root, a super root whose checksum fails, and DAT, checkpoint or segment-usage entry sizes
         * outside what nilfs_dat_read, nilfs_cpfile_read and nilfs_sufile_read accept.
         */
        suspend fun open(volume: Volume): NilfsImage {
            val deviceBytes = volume.blockSize.toLong() * volume.capacity
            require(deviceBytes >= NILFS_SEG_MIN_BLOCKS * NILFS_MIN_BLOCK_SIZE + 4096) { "device size $deviceBytes is too small for nilfs2" }
            val secondaryOffset = nilfsSecondaryOffset(deviceBytes)
            val primary = superBlockAt(volume, NILFS_SB_OFFSET_BYTES)
            val secondary = superBlockAt(volume, secondaryOffset)
            val sb = nilfsChooseSuperBlock(primary.a, secondary.a, secondaryOffset)
            require(sb != null) { "couldn't find nilfs2 on the device: primary: ${primary.b}; secondary: ${secondary.b}" }
            val deviceBlocks = deviceBytes / sb.blockSize
            require(deviceBlocks >= sb.nsegments * sb.blocksPerSegment) {
                "the ${sb.nsegments} segments of ${sb.blocksPerSegment} blocks need ${sb.nsegments * sb.blocksPerSegment} blocks, the device has $deviceBlocks"
            }
            require(sb.datEntrySize >= NILFS_MIN_DAT_ENTRY_SIZE && sb.datEntrySize <= sb.blockSize) { "nilfs2 DAT entry size ${sb.datEntrySize} is not within $NILFS_MIN_DAT_ENTRY_SIZE..${sb.blockSize}" }
            require(sb.checkpointSize >= NILFS_MIN_CHECKPOINT_SIZE && sb.checkpointSize <= sb.blockSize) { "nilfs2 checkpoint size ${sb.checkpointSize} is not within $NILFS_MIN_CHECKPOINT_SIZE..${sb.blockSize}" }
            require(sb.segmentUsageSize >= NILFS_MIN_SEGMENT_USAGE_SIZE && sb.segmentUsageSize <= sb.blockSize) { "nilfs2 segment usage size ${sb.segmentUsageSize} is not within $NILFS_MIN_SEGMENT_USAGE_SIZE..${sb.blockSize}" }
            require(sb.segnumOf(sb.lastPseg) < sb.nsegments) { "s_last_pseg ${sb.lastPseg} is in segment ${sb.segnumOf(sb.lastPseg)}, past the ${sb.nsegments} segments" }
            val log = volume.readLog(sb, sb.lastPseg, sb.lastSeq)
            require(log != null) { "s_last_pseg ${sb.lastPseg} is not a log of sequence ${sb.lastSeq}" }
            val superRootBlock = log.superRoot
            require(superRootBlock != null) { "the log at s_last_pseg ${sb.lastPseg} has no super root (ss_flags 0x${log.summary.flags.toString(16)})" }
            return NilfsImage(volume, sb, log, NilfsSuperRoot.parse(volume.readBlock(sb, superRootBlock), sb.inodeSize, sb.crcSeed))
        }

        /** The superblock at byte [at], or the reason it was refused: a copy that is not valid is not an error while the other one stands. */
        suspend fun superBlockAt(volume: Volume, at: Long): Join<NilfsSuperBlock?, String?> =
            try {
                NilfsSuperBlock.parse(volume.readSeries(at, NILFS_SUPER_BLOCK_BYTES)) j null
            } catch (refused: IllegalArgumentException) {
                null j refused.message
            }
    }
}
