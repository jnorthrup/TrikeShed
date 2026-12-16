package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le

/*
 * The ctail item (plugin/item/ctail.h): item plugin CTAIL_ID under a file-body key, the body of a cryptcompress file.
 * ctail_item_format is a d8 cluster_shift and then the item's units, a byte each, keyed as a tail's are: the key's offset
 * is the first unit's and each unit is one more. cluster_shift is the disk cluster's size as a power of two, or
 * UCTAIL_SHIFT for an "unprepped" cluster - one item of one unit that holds no data.
 *
 * A disk cluster is the units of the ctail items whose keys lie in [dc_key, dc_key + (1 << shift)), dc_key aligned to the
 * cluster (is_disk_cluster_key). The item says no more than that: there is no kind, digest or flags field in it. What the
 * units are is cryptcompress.c's ("the following is a format of the data stored in disk clusters"): the logical cluster
 * transformed by the file's compression plugin, and - only when that made it smaller - a d32 checksum as its last four bytes,
 * reiser4_adler32 of the transformed bytes. Whether it was made smaller is need_inflate: fewer bytes stored than the logical
 * cluster has (the file's size cuts the last logical cluster short). Which plugin it was is the file's plugin set, the
 * PSET_COMPRESSION slot of its stat-data (Reiser4PluginStat.compression), not anything in the cluster; the caller names it.
 * No cipher: REISER4_CRYPTO is 0 in this tree, so no control byte or cipher overhead precedes the checksum.
 *
 * Nothing here decompresses. [Reiser4DiskCluster.bytes] hands the transformed bytes and their kind to the caller's inflate, as
 * Office.zipEntry hands a deflated entry to its own.
 */
const val CTAIL_ID = 7

/** ctail.h: the magic cluster_shift of an unprepped cluster, and its one unit. */
const val UCTAIL_SHIFT = 0xff
const val UCTAIL_NR_UNITS = 1

/** cluster.c's cluster plugins: 4K (shift 12) to 64K (shift 16), the shifts a prepped ctail can carry. */
const val MIN_CLUSTER_SHIFT = 12
const val MAX_CLUSTER_SHIFT = 16

/** cryptcompress.h: the checksum closing a compressed disk cluster. */
const val DC_CHECKSUM_SIZE = 4

/** compress.h reiser4_compression_id: the file's compression plugin. Any other id is a plugin this code does not know, still answered. */
typealias CompressionId = Int
const val LZO1_COMPRESSION_ID: CompressionId = 0
const val GZIP1_COMPRESSION_ID: CompressionId = 1
const val ZSTD1_COMPRESSION_ID: CompressionId = 2

/** The caller's inflate: a compression plugin id and the transformed bytes of one disk cluster to the logical cluster's bytes. */
typealias InflateHook = suspend (CompressionId, ByteArray) -> ByteArray

const val ADLER_BASE = 65521L
const val ADLER_NMAX = 5552

/** reiser4_adler32 (bitmap.c, zlib's): s1 from 1, s2 from 0, both modulo [ADLER_BASE], reduced every [ADLER_NMAX] bytes. */
fun Series<Byte>.adler32(): Long {
    var s1 = 1L
    var s2 = 0L
    var at = 0
    while (at < size) {
        val to = minOf(at + ADLER_NMAX, size)
        for (k in at until to) {
            s1 += u8(k)
            s2 += s1
        }
        s1 %= ADLER_BASE
        s2 %= ADLER_BASE
        at = to
    }
    return (s2 shl 16) or s1
}

/** One ctail item: its [key], [shift] (the cluster's size is 1 shl shift, or [UCTAIL_SHIFT]) and its [units] as a slice of the item's body. */
class Reiser4Ctail(val key: Reiser4Key, val shift: Int, val units: Series<Byte>) {
    val unprepped: Boolean get() = shift == UCTAIL_SHIFT

    companion object {
        fun parse(item: Reiser4Item): Reiser4Ctail {
            require(item.key.type == Reiser4ItemType.BODY) { "key ${item.key} is not a file-body key" }
            require(item.pluginId == CTAIL_ID) { "item plugin ${item.pluginId} is not the ctail plugin" }
            val body = item.body
            require(body.size >= 2) { "a ctail item is its cluster_shift byte at 0 and at least one unit from 1: 2 bytes, not ${body.size}" }
            val shift = body.u8(0)
            val units = body[1 until body.size]
            if (shift == UCTAIL_SHIFT) require(units.size == UCTAIL_NR_UNITS) { "an unprepped ctail has $UCTAIL_NR_UNITS unit, not ${units.size}" }
            else require(shift in MIN_CLUSTER_SHIFT..MAX_CLUSTER_SHIFT) { "ctail cluster_shift $shift is outside $MIN_CLUSTER_SHIFT..$MAX_CLUSTER_SHIFT" }
            return Reiser4Ctail(item.key, shift, units)
        }
    }
}

/**
 * One disk cluster: the [units] of its ctail items in key order (a slice of each item's body), the compression [kind] the
 * caller read from the file's plugin set (null when the set has no slot), and the [logicalBytes] the cluster inflates to.
 */
class Reiser4DiskCluster(val shift: Int, val kind: CompressionId?, val logicalBytes: Int, val units: Series<Series<Byte>>) {
    /** The cluster as stored: the units of its items, one after another. */
    val stored: Series<Byte> get() = combine(units)

    /** need_inflate: fewer bytes stored than the logical cluster has. */
    val compressed: Boolean get() = stored.size < logicalBytes

    /** What the compression plugin made: the stored bytes less the checksum, or all of them for a cluster stored whole. */
    val transformed: Series<Byte> get() = stored.let { if (compressed) it[0 until it.size - DC_CHECKSUM_SIZE] else it }

    /** The checksum's four bytes, a d32 little-endian; null for a cluster stored whole. */
    val checksum: Series<Byte>? get() = stored.let { if (compressed) it[it.size - DC_CHECKSUM_SIZE until it.size] else null }

    /**
     * The logical cluster's bytes: the stored ones for a cluster stored whole, else [inflate] of the transformed ones, called
     * once, after the checksum (inflate_cluster checks it first). [inflate] gets the [kind] as it is, known or not; a cluster
     * stored short of its logical size with no [kind] is refused, there being no plugin to inflate it.
     */
    suspend fun bytes(inflate: InflateHook): Series<Byte> {
        val sum = checksum?.u32le(0) ?: return stored
        val made = transformed
        val actual = made.adler32()
        require(sum == actual) { "the disk cluster's checksum 0x${sum.toString(16)} is not the adler32 0x${actual.toString(16)} of its ${made.size} transformed bytes" }
        val out = inflate(requireNotNull(kind) { "the file's plugin set names no compression plugin, and its disk cluster of ${stored.size} bytes is short of the logical $logicalBytes" }, made.toArray())
        require(out.size == logicalBytes) { "inflate of kind $kind answered ${out.size} bytes for a logical cluster of $logicalBytes" }
        return out.toSeries()
    }

    companion object {
        /** The cluster the [items] hold: ctail items of one object, the first at a cluster boundary, each continuing the last, all of one prepped shift. */
        fun of(items: Series<Reiser4Item>, kind: CompressionId?, logicalBytes: Int): Reiser4DiskCluster {
            require(items.size > 0) { "a disk cluster is at least one ctail item" }
            val ctails = items α { Reiser4Ctail.parse(it) }
            val first = ctails[0]
            require(!first.unprepped) { "the ctail at ${first.key} is unprepped: it holds no disk cluster" }
            val clusterBytes = 1 shl first.shift
            require(first.key.offset and (clusterBytes - 1).toLong() == 0L) { "the first ctail at offset ${first.key.offset} is not on a boundary of the $clusterBytes-byte cluster" }
            var next = first.key.offset
            for (c in ctails.view) {
                require(c.key.locality == first.key.locality && c.key.objectId == first.key.objectId) { "the ctail at ${c.key} is not of the cluster's object ${first.key}" }
                require(c.shift == first.shift) { "the ctail at ${c.key} has cluster_shift ${c.shift}, the cluster's is ${first.shift}" }
                require(c.key.offset == next) { "the ctail at offset ${c.key.offset} does not continue the cluster at $next" }
                next += c.units.size
            }
            val stored = (next - first.key.offset).toInt()
            require(logicalBytes in 1..clusterBytes) { "a logical cluster of $logicalBytes bytes is outside 1..$clusterBytes" }
            require(stored <= logicalBytes) { "a disk cluster stores $stored bytes, more than its logical cluster's $logicalBytes" }
            require(stored > DC_CHECKSUM_SIZE || stored == logicalBytes) { "a compressed disk cluster of $stored bytes has no room for its $DC_CHECKSUM_SIZE-byte checksum and a transformed byte" }
            return Reiser4DiskCluster(first.shift, kind, logicalBytes, ctails α { it.units })
        }
    }
}
