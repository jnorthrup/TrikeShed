package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * The stat-data item (plugin/item/static_stat.h, init_inode_static_sd): item plugin STATIC_STAT_DATA_ID under a
 * stat-data key. The body is a d16 extension mask, then the extensions its bits name, in bit order:
 *
 *   bit 0  LIGHT_WEIGHT_STAT  d16 mode, d32 nlink, d64 size                                  14 bytes
 *   bit 1  UNIX_STAT          d32 uid, gid, atime, mtime, ctime, then d64 bytes (rdev)       28 bytes
 *   bit 2  LARGE_TIMES_STAT   d32 atime, mtime, ctime                                        12 bytes, not read
 *   bit 3  SYMLINK_STAT       the link's target (its length the light-weight size) and a NUL     size + 1 bytes, not read
 *   bit 4  PLUGIN_STAT        d16 plugins_no, then plugins_no x { d16 pset member, d16 plugin id }
 *   bit 5+ FLAGS, CAPABILITIES, CRYPTO, HEIR: not read
 *
 * [rawExtensions] holds the extension bytes not read, in order: bits 2 and 3 (they sit before the plugin extension, which is
 * found by walking past them as init_inode_static_sd does), and bits 5 on. With no bit 4 that is everything after the unix stat.
 *
 * Bit 15 of a mask word says another mask word follows; that word sits inside [rawExtensions] too. The objectid is
 * the key's, the plugin id the item header's: neither is in the body.
 */
const val STATIC_STAT_DATA_ID = 0

const val S_IFMT = 0xf000
const val S_IFDIR = 0x4000
const val S_IFREG = 0x8000

const val LIGHT_WEIGHT_STAT_BIT = 1
const val UNIX_STAT_BIT = 2
const val LARGE_TIMES_STAT_BIT = 4
const val SYMLINK_STAT_BIT = 8
const val PLUGIN_STAT_BIT = 16

/** plugin.h pset_member: the slot of an object's plugin set that a plugin id fills. */
typealias PsetMember = Int
const val PSET_FILE: PsetMember = 0
const val PSET_DIR: PsetMember = 1
const val PSET_PERM: PsetMember = 2
const val PSET_FORMATTING: PsetMember = 3
const val PSET_HASH: PsetMember = 4
const val PSET_FIBRATION: PsetMember = 5
const val PSET_SD: PsetMember = 6
const val PSET_DIR_ITEM: PsetMember = 7
const val PSET_CIPHER: PsetMember = 8
const val PSET_DIGEST: PsetMember = 9
const val PSET_COMPRESSION: PsetMember = 10
const val PSET_COMPRESSION_MODE: PsetMember = 11
const val PSET_CLUSTER: PsetMember = 12
const val PSET_CREATE: PsetMember = 13
const val PSET_LAST: PsetMember = 14

/** reiser4_unix_stat: 28 bytes, a slice of the stat-data body. [bytes] is the `rdev` word for a block or character device. */
class Reiser4UnixStat(val record: Series<Byte>) {
    val uid: Long get() = record.u32le(0)
    val gid: Long get() = record.u32le(4)
    val atime: Long get() = record.u32le(8)
    val mtime: Long get() = record.u32le(12)
    val ctime: Long get() = record.u32le(16)
    val bytes: Long get() = record.u64le(20)

    companion object {
        const val BYTES = 28
    }
}

/** reiser4_plugin_slot: d16 pset member, d16 plugin id; 4 bytes, a slice of the stat-data body. No plugin of this tree has state to follow it. */
class Reiser4PluginSlot(val record: Series<Byte>) {
    val member: PsetMember get() = record.u16le(0)
    val id: Int get() = record.u16le(2)

    companion object {
        const val BYTES = 4
    }
}

/** reiser4_plugin_stat: d16 plugins_no, then that many [Reiser4PluginSlot]; a slice of the stat-data body, checked whole by [at]. */
class Reiser4PluginStat(val record: Series<Byte>) {
    val count: Int get() = record.u16le(0)

    /** The slots, each a slice of [record]; the record is held in a local because an α lambda cannot read a private field of its own class. */
    val slots: Series<Reiser4PluginSlot> get() {
        val body = record
        return (0 until count).toSeries() α { Reiser4PluginSlot(body.field(HEADER_BYTES + Reiser4PluginSlot.BYTES * it, Reiser4PluginSlot.BYTES)) }
    }

    /** The plugin id in the slot of [member], or null when the plugin set has none there. */
    fun id(member: PsetMember): Int? = slots.view.firstOrNull { it.member == member }?.id

    /** The file's compression plugin (cryptcompress.c inode_compression_plugin): the kind of its ctail clusters. */
    val compression: CompressionId? get() = id(PSET_COMPRESSION)

    companion object {
        const val HEADER_BYTES = 2

        /** The plugin extension starting at [at] of [body]: refused when its count's slots do not fit, or a slot names a member outside 0 until [PSET_LAST]. */
        fun at(body: Series<Byte>, at: Int): Reiser4PluginStat {
            require(at + HEADER_BYTES <= body.size) { "the plugin extension's plugins_no at $at..${at + HEADER_BYTES} is outside a stat-data body of ${body.size} bytes" }
            val count = body.u16le(at)
            val end = at + HEADER_BYTES + Reiser4PluginSlot.BYTES * count
            require(end <= body.size) { "the plugin extension at $at holds $count slots of ${Reiser4PluginSlot.BYTES} bytes, to $end; the stat-data body has ${body.size}" }
            val stat = Reiser4PluginStat(body[at until end])
            for (slot in stat.slots.view) require(slot.member in 0 until PSET_LAST) { "a plugin slot names pset member ${slot.member}, outside 0..${PSET_LAST - 1}" }
            return stat
        }
    }
}

class Reiser4StatData private constructor(val key: Reiser4Key, val pluginId: Int, val body: Series<Byte>) {
    val objectId: Long get() = key.objectId

    /** The extension mask's first word. */
    val extmask: Int get() = body.u16le(0)

    val mode: Int get() = body.u16le(2)
    val nlink: Long get() = body.u32le(4)
    val size: Long get() = body.u64le(8)

    val isDirectory: Boolean get() = mode and S_IFMT == S_IFDIR
    val isRegular: Boolean get() = mode and S_IFMT == S_IFREG

    val hasUnix: Boolean get() = extmask and UNIX_STAT_BIT != 0

    val hasPlugin: Boolean get() = extmask and PLUGIN_STAT_BIT != 0

    /** The plugin extension (bit 4): the slots of the object's plugin set that are not the defaults; null when the mask has no bit 4. */
    val plugins: Reiser4PluginStat? get() = if (hasPlugin) Reiser4PluginStat.at(body, pluginAt(extmask, size)) else null

    val unix: Reiser4UnixStat? get() = if (hasUnix) Reiser4UnixStat(body.field(LIGHT_WEIGHT_END, Reiser4UnixStat.BYTES)) else null

    /** The extension bytes not read, in order: the large times and symlink extensions (bits 2, 3) and what follows the plugin extension; with no bit 4, everything after the unix stat. */
    val rawExtensions: Series<Byte> get() {
        val from = unixEnd(extmask)
        val plugin = plugins ?: return body[from until body.size]
        val at = pluginAt(extmask, size)
        return body[from until at] + body[at + plugin.record.size until body.size]
    }

    companion object {
        const val MASK_BYTES = 2
        const val LIGHT_WEIGHT_BYTES = 14
        const val LIGHT_WEIGHT_END = MASK_BYTES + LIGHT_WEIGHT_BYTES
        const val LARGE_TIMES_BYTES = 12

        /** Where the extensions after the unix stat begin. */
        fun unixEnd(mask: Int): Int = if (mask and UNIX_STAT_BIT != 0) LIGHT_WEIGHT_END + Reiser4UnixStat.BYTES else LIGHT_WEIGHT_END

        /** Where the plugin extension begins: past the extensions of bits 0..3 the [mask] names; a symlink's target is [size] bytes and a NUL. */
        fun pluginAt(mask: Int, size: Long): Int =
            unixEnd(mask) + (if (mask and LARGE_TIMES_STAT_BIT != 0) LARGE_TIMES_BYTES else 0) + (if (mask and SYMLINK_STAT_BIT != 0) size.toInt() + 1 else 0)

        /** [item] must be a STATIC_STAT_DATA_ID item under a stat-data key, carrying the light-weight extension. */
        fun parse(item: Reiser4Item): Reiser4StatData {
            require(item.key.type == Reiser4ItemType.STAT_DATA) { "key ${item.key} is not a stat-data key" }
            require(item.pluginId == STATIC_STAT_DATA_ID) { "item plugin ${item.pluginId} is not the static stat-data plugin" }
            val body = item.body
            require(body.size >= LIGHT_WEIGHT_END) { "a stat-data body is at least $LIGHT_WEIGHT_END bytes, not ${body.size}" }
            val mask = body.u16le(0)
            require(mask and LIGHT_WEIGHT_STAT_BIT != 0) { "stat-data extension mask $mask has no light-weight extension: no mode, nlink or size" }
            if (mask and UNIX_STAT_BIT != 0) require(body.size >= LIGHT_WEIGHT_END + Reiser4UnixStat.BYTES) {
                "the unix stat extension needs ${LIGHT_WEIGHT_END + Reiser4UnixStat.BYTES} bytes of body, not ${body.size}"
            }
            if (mask and PLUGIN_STAT_BIT != 0) {
                val size = body.u64le(8)
                if (mask and SYMLINK_STAT_BIT != 0) require(size in 0 until body.size) { "the symlink's size $size puts the plugin extension past a stat-data body of ${body.size} bytes" }
                Reiser4PluginStat.at(body, pluginAt(mask, size))
            }
            return Reiser4StatData(item.key, item.pluginId, body)
        }
    }
}
