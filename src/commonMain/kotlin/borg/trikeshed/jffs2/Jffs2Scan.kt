package borg.trikeshed.jffs2

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteOrder

/*
 * jffs2_scan_medium / jffs2_scan_eraseblock (fs/jffs2/scan.c), the full scan with no summary: each erase block from its
 * start, ofs on a word boundary, one step at a time.
 *
 *   - fewer than a header (12 bytes) left in the block: the rest is dirt, on to the next block;
 *   - not a node (erased 0xffffffff, dirty 0x0000, the old magic 0x1984, any other magic, a bad hdr_crc, a node that would
 *     run over the end of the block): 4 bytes of dirt, `ofs += 4`. Erased flash is the first of these: a run of 0xffff magics;
 *   - a node whose nodetype lacks JFFS2_NODE_ACCURATE is obsolete: its PAD(totlen) is dirt;
 *   - any other node is a node, and the scan goes on at ofs + PAD(totlen).
 *
 * The scan also sorts the live nodes into the superblock's lists (inode, dirent, xattr, cleanmarker, padding); a node is
 * here a slice and the sort is the reader's. A nodetype with no JFFS2_NODETYPE_* name is answered as the C answers it, by
 * its JFFS2_COMPAT_MASK bits: INCOMPAT refuses the medium ("Incompatible feature node ... found"), RWCOMPAT_COPY keeps the
 * node, ROCOMPAT and RWCOMPAT_DELETE are dirt (a read-only reader has no mount to make read-only).
 *
 * Not modelled, the scan's accounting and the mount's configuration: free/dirty/used sizes and the block lists, the summary
 * at the end of a block (summary.c: a SUMMARY node is returned as a node, its entries are not read), the cleanmarker's
 * expected size (the superblock's cleanmarker_size), and a bad block (mtd_block_isbad).
 */

/**
 * The live nodes of this flash image in medium order, each a slice: the flash is [sectorSize]-byte erase blocks, a trailing
 * partial block is not scanned (the C's nr_blocks is flash_size / sector_size), and a node must end inside its block.
 * [order] is the medium's byte order, and [sectorSize] the superblock's sector_size: both are the caller's to know.
 */
fun Flash.scanMedium(order: ByteOrder, sectorSize: Int): Series<Jffs2Node> {
    require(sectorSize > 0 && sectorSize % 4 == 0) { "an erase block is a positive multiple of 4 bytes (the scan is word-aligned), not $sectorSize" }
    val out = SeriesBuffer<Jffs2Node>()
    for (block in 0 until size / sectorSize) {
        val end = (block + 1) * sectorSize
        var at = block * sectorSize // the stride is the node's totlen: the offset is state
        while (end - at >= JFFS2_UNKNOWN_NODE_BYTES) {
            if (Jffs2Node.refusal(this, at, order, end) != null) {
                at += 4
                continue
            }
            val node = Jffs2Node.cut(this, at, order)
            at += pad(node.totlen)
            if (node.obsolete) continue
            if (node.kind == null) {
                val compat = node.nodetype and JFFS2_COMPAT_MASK
                require(compat != JFFS2_FEATURE_INCOMPAT) { "incompatible feature node 0x${node.nodetype.toString(16)} found at offset ${node.at}" }
                if (compat != JFFS2_FEATURE_RWCOMPAT_COPY) continue
            }
            out.append(node)
        }
    }
    return out.drain()
}
