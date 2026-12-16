package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList

/*
 * The mountable face: what a VFS asks of a reiser4 volume, answered from the tree. An objectid alone does not name a
 * stat-data key - the key's locality is the parent directory's - so [Reiser4Vfs.stat] scans the items for it; a
 * [Reiser4DirEntry.target] is the whole key and goes to [Reiser4Vfs.lookup] directly.
 */
interface Reiser4Vfs {
    /** The leaf and the item (if any) at exactly [key]. */
    suspend fun lookup(key: Reiser4Key): Reiser4Lookup

    /** At most [count] items in key order from [from] (the first of all when null). */
    suspend fun items(from: Reiser4Key?, count: Int): Series<Reiser4Item>

    /** The entries of directory [dirObjectId], in key order; empty when no such directory has entries. */
    suspend fun entries(dirObjectId: Long): Series<Reiser4DirEntry>

    /** The stat-data of [objectId], or null when no stat-data names it. */
    suspend fun stat(objectId: Long): Reiser4StatData?

    /**
     * The bytes of regular file [objectId] from [offset], at most [count], cut short at the file's size. A ctail body
     * (a cryptcompress file) is answered through [inflate] and refused with its plugin id when none is given.
     */
    suspend fun read(objectId: Long, offset: Long, count: Int, inflate: InflateHook? = null): Series<Byte>
}

/**
 * The stat-data key [path] names, walked from [root] (a directory's stat-data key) one component
 * at a time; null when a component is not an entry. An empty path is [root] itself. "." and ".."
 * are ordinary entries, as the directory item holds them.
 */
suspend fun Reiser4Vfs.resolve(root: Reiser4Key, path: String): Reiser4Key? {
    var key = root
    for (part in path.split('/')) {
        if (part.isEmpty()) continue
        val entry = entries(key.objectId).view.firstOrNull { it.name.asString() == part } ?: return null
        key = entry.target
    }
    return key
}

/**
 * The target of symlink [objectId]: the bytes its stat-data's symlink extension holds. Refused when no stat-data names the
 * object, when its mode is not a symlink's, or when a symlink's stat-data has no symlink extension.
 */
suspend fun Reiser4Vfs.readlink(objectId: Long): Series<Byte> {
    val sd = requireNotNull(stat(objectId)) { "no stat-data for object $objectId" }
    require(sd.isSymlink) { "object $objectId is not a symlink: mode ${sd.mode.toString(8)}" }
    return requireNotNull(sd.symlinkTarget) { "object $objectId has a symlink mode but no symlink extension: extension mask 0x${sd.extmask.toString(16)}" }
}

/** forward.h item_id: the item plugins that hold a file's bytes; extent.h: what a unit's start says. */
const val EXTENT_POINTER_ID = 5
const val FORMATTING_ID = 6
const val EXTENT_UNIT_BYTES = 16
const val HOLE_EXTENT_START = 0L
const val UNALLOCATED_EXTENT_START = 1L
const val UNALLOCATED_EXTENT_START2 = 2L

/** File bytes [from, to) of an extent unit starting at block [start] (offsets inside the unit): zeros for a hole, slices of the unit's blocks otherwise. */
suspend fun Reiser4Image.extentBytes(start: Long, from: Long, to: Long): Series<Byte> {
    require(start != UNALLOCATED_EXTENT_START && start != UNALLOCATED_EXTENT_START2) { "an unallocated extent has no blocks on the disk" }
    if (start == HOLE_EXTENT_START) return (to - from).toInt() j { _: Int -> 0.toByte() }
    val pieces = mutableListOf<Series<Byte>>()
    var at = from
    while (at < to) {
        val index = at / blockSize
        val cut = (at - index * blockSize).toInt()
        val upto = minOf(to - index * blockSize, blockSize.toLong()).toInt()
        pieces.add(block(start + index)[cut until upto])
        at = (index + 1) * blockSize
    }
    return combine(pieces.toSeries())
}

class MountedReiser4(val image: Reiser4Image) : Reiser4Vfs {
    override suspend fun lookup(key: Reiser4Key): Reiser4Lookup = image.lookup(key)

    override suspend fun items(from: Reiser4Key?, count: Int): Series<Reiser4Item> = image.scan(from, count)

    fun key(locality: Long, type: Reiser4ItemType, objectId: Long, offset: Long) =
        Reiser4Key.of(locality, type, objectId, offset, large = image.keyBytes == Reiser4Key.LARGE_KEY_BYTES)

    override suspend fun entries(dirObjectId: Long): Series<Reiser4DirEntry> =
        combine(image.items(key(dirObjectId, Reiser4ItemType.FILE_NAME, 0, 0))
            .takeWhile { it.key.locality == dirObjectId && it.key.type == Reiser4ItemType.FILE_NAME }
            .toList().toSeries() α { Reiser4DirItem.parse(it) })

    override suspend fun stat(objectId: Long): Reiser4StatData? =
        image.items(null).firstOrNull { it.key.type == Reiser4ItemType.STAT_DATA && it.key.objectId == objectId }?.let { Reiser4StatData.parse(it) }

    override suspend fun read(objectId: Long, offset: Long, count: Int, inflate: InflateHook?): Series<Byte> {
        require(offset >= 0 && count >= 0) { "a read of $count bytes at $offset" }
        val sd = requireNotNull(stat(objectId)) { "no stat-data for object $objectId" }
        require(sd.isRegular) { "object $objectId is not a regular file: mode ${sd.mode.toString(8)}" }
        val end = minOf(offset + count, sd.size)
        if (end <= offset) return emptySeriesOf()
        val locality = sd.key.locality
        val pieces = mutableListOf<Series<Byte>>()
        var next = offset
        var bound = end // a ctail's cluster is read whole: the keys of its items run on to the cluster's end
        var cluster = mutableListOf<Reiser4Item>() // the ctail items of the disk cluster being gathered, from the boundary clusterAt
        var clusterAt = 0L
        var clusterShift = 0
        suspend fun inflateCluster() {
            if (cluster.isEmpty()) return
            val logical = minOf(1L shl clusterShift, sd.size - clusterAt).toInt() // the file's size cuts the last logical cluster
            val lo = maxOf(next, clusterAt)
            val hi = minOf(end, clusterAt + logical)
            if (lo < hi) { // a cluster wholly before the read is not inflated
                require(lo == next) { "object $objectId has no bytes from $next to $lo" }
                val bytes = Reiser4DiskCluster.of(cluster.toSeries(), sd.plugins?.compression, logical).bytes(requireNotNull(inflate))
                pieces.add(bytes[(lo - clusterAt).toInt() until (hi - clusterAt).toInt()])
                next = hi
            }
            cluster = mutableListOf() // the cluster's series hold the old list
        }
        image.items(key(locality, Reiser4ItemType.BODY, objectId, 0))
            .takeWhile { it.key.locality == locality && it.key.type == Reiser4ItemType.BODY && it.key.objectId == objectId && it.key.offset < bound }
            .collect { item ->
                val at = item.key.offset
                when {
                    item.pluginId == CTAIL_ID && inflate != null -> { // a cryptcompress cluster: the units of the items from its boundary
                        val ctail = Reiser4Ctail.parse(item)
                        require(!ctail.unprepped) { "object $objectId has an unprepped ctail at $at: the C reads one as an I/O error (ctail.c, UNPR_DISK_CLUSTER)" }
                        val start = (at shr ctail.shift) shl ctail.shift
                        if (start != clusterAt) inflateCluster()
                        clusterAt = start
                        clusterShift = ctail.shift
                        cluster.add(item)
                        bound = maxOf(bound, (((end - 1) shr ctail.shift) + 1) shl ctail.shift)
                    }
                    item.pluginId == FORMATTING_ID -> { // a tail: one byte a unit, at the key's offset
                        val lo = maxOf(next, at)
                        val hi = minOf(end, at + item.body.size)
                        if (lo < hi) {
                            require(lo == next) { "object $objectId has no bytes from $next to $lo" }
                            pieces.add(item.body[(lo - at).toInt() until (hi - at).toInt()])
                            next = hi
                        }
                    }
                    item.pluginId == EXTENT_POINTER_ID -> { // units of whole blocks, one after another from the key's offset
                        require(item.body.size % EXTENT_UNIT_BYTES == 0) { "an extent item of ${item.body.size} bytes is not whole units" }
                        var unitAt = at
                        for (unit in 0 until item.body.size / EXTENT_UNIT_BYTES) {
                            val span = item.body.u64le(unit * EXTENT_UNIT_BYTES + 8) * image.blockSize
                            val lo = maxOf(next, unitAt)
                            val hi = minOf(end, unitAt + span)
                            if (lo < hi) {
                                require(lo == next) { "object $objectId has no bytes from $next to $lo" }
                                pieces.add(image.extentBytes(item.body.u64le(unit * EXTENT_UNIT_BYTES), lo - unitAt, hi - unitAt))
                                next = hi
                            }
                            unitAt += span
                        }
                    }
                    else -> throw IllegalArgumentException("object $objectId has a body item of plugin ${item.pluginId}: neither a tail nor an extent")
                }
            }
        inflateCluster()
        require(next == end) { "object $objectId ends at $next of the $end bytes asked" }
        return combine(pieces.toSeries())
    }
}
