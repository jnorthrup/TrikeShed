package borg.trikeshed.jffs2

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteOrder
import borg.trikeshed.userspace.nio.Volume

/*
 * The inode read: jffs2_do_read_inode (readinode.c) builds, from the inode nodes of one ino, the fragtree that
 * jffs2_read_inode_range (read.c) then reads. The tree's rule is one rule: where nodes overlap the one with the higher
 * version wins, each byte of the file is the byte of the highest-version node that covers it (jffs2_add_tn_to_tree kills a
 * node that a higher-version one overlaps entirely and keeps the overlapped part of one it overlaps in part), and a byte no
 * node covers is a hole, read as zeros (read.c: `memset(buf, 0, len)` for a fragment with no node). Laying the nodes down
 * in ascending version, each over the last, is that rule with no tree.
 *
 * The size is the highest-version node's isize ("If it was a regular file, truncate it to the latest node's isize"),
 * and not more than the nodes reach: jffs2_truncate_fragtree answers with the end of the last fragment when the tree is shorter
 * than isize, and read_inode then takes that for the size ("Truncating ... failed because it only had %d bytes to start with!").
 * A node with no data (dsize 0) writes nothing; it still counts for the version and the size, as the C's metadata node.
 *
 * The data is JFFS2_COMPR_NONE (copied) or JFFS2_COMPR_ZERO (zeros), jffs2_decompress's own two cases; the other algorithms are
 * registered compressors (compr_rtime.c, compr_rubin.c, compr_zlib.c, compr_lzo.c), not ported.
 *
 * Where the port parts from the C: a node is used only when every check of [Jffs2RawInode.refusal] passes, data_crc included,
 * so the size comes from the highest-version node that passes it all, where the C's latest node needs only its node_crc; and
 * the mode is not read, so a symlink's "isize 0" hack (isize taken from dsize) is not applied.
 */

/**
 * The data of inode [ino] among these [nodes][Jffs2Node]: its inode nodes that pass [Jffs2RawInode.refusal], laid down in ascending
 * version, a slice per node and one buffer for the file. Refused when no node passes: the C's "no data nodes found for ino".
 */
fun Series<Jffs2Node>.inodeData(ino: Ino): Series<Byte> {
    val mine = mutableListOf<Jffs2RawInode>()
    for (node in view) {
        if (node.kind != Jffs2NodeType.JFFS2_NODETYPE_INODE || node.bytes.size < JFFS2_RAW_INODE_BYTES || node.bytes.je32(12, node.order) != ino) continue
        if (Jffs2RawInode.refusal(node) == null) mine += Jffs2RawInode(node)
    }
    require(mine.isNotEmpty()) { "no data nodes found for ino $ino among $size nodes: no inode node of it passes its CRCs" }
    val byVersion = mine.sortedBy { it.version }
    var extent = 0L
    for (raw in byVersion) if (raw.length > 0) extent = maxOf(extent, raw.offset + raw.length)
    val size = minOf(byVersion.last().isize, extent)
    require(size <= Int.MAX_VALUE) { "ino $ino is $size bytes: more than a buffer holds" }
    val file = ByteArray(size.toInt())
    for (raw in byVersion) {
        if (raw.length == 0L || raw.offset >= size) continue
        val from = raw.offset.toInt()
        val to = minOf(raw.offset + raw.length, size).toInt()
        when (Jffs2Compr.of(raw.compr)) {
            Jffs2Compr.JFFS2_COMPR_NONE -> {
                require(raw.csize == raw.dsize) { "the uncompressed inode node at ${raw.node.at} has csize ${raw.csize}, not its dsize ${raw.dsize}" }
                val data = raw.data
                for (k in from until to) file[k] = data[k - from]
            }
            Jffs2Compr.JFFS2_COMPR_ZERO -> for (k in from until to) file[k] = 0
            null -> throw IllegalArgumentException("compression type 0x${raw.compr.toString(16)} not available (the inode node at ${raw.node.at}; jffs2_decompress returns -EIO)")
            else -> TODO("${Jffs2Compr.of(raw.compr)} data is decompressed by its registered compressor, not ported: the inode node at ${raw.node.at} of ino $ino")
        }
    }
    return file.toSeries()
}

/** The whole flash of this volume, read in one request: the bytes [scanMedium] walks. */
suspend fun Volume.flash(): Flash {
    val bytes = blockSize.toLong() * capacity
    require(bytes in 1..Int.MAX_VALUE) { "a volume of $capacity blocks of $blockSize bytes is $bytes bytes: not a flash image one buffer holds" }
    val buffer = read(0, capacity.toInt())
    val all = ByteArray(bytes.toInt())
    require(buffer.remaining() == all.size) { "short volume read: ${buffer.remaining()} of ${all.size} bytes" }
    buffer.get(all)
    return all.toSeries()
}

/** The data of inode [ino] of the jffs2 medium on this volume: its nodes scanned in [order] and [sectorSize] erase blocks, then folded by version. */
suspend fun Volume.readInode(ino: Ino, order: ByteOrder, sectorSize: Int): Series<Byte> = flash().scanMedium(order, sectorSize).inodeData(ino)
