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
 *   bit 2+ LARGE_TIMES, SYMLINK, PLUGIN, FLAGS, CAPABILITIES, CRYPTO, HEIR: not read, they stay in [rawExtensions]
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

    val unix: Reiser4UnixStat? get() = if (hasUnix) Reiser4UnixStat(body.field(LIGHT_WEIGHT_END, Reiser4UnixStat.BYTES)) else null

    /** Everything after the extensions read above: the extensions of bit 2 on, as bytes of the body. */
    val rawExtensions: Series<Byte> get() = body[(if (hasUnix) LIGHT_WEIGHT_END + Reiser4UnixStat.BYTES else LIGHT_WEIGHT_END) until body.size]

    companion object {
        const val MASK_BYTES = 2
        const val LIGHT_WEIGHT_BYTES = 14
        const val LIGHT_WEIGHT_END = MASK_BYTES + LIGHT_WEIGHT_BYTES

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
            return Reiser4StatData(item.key, item.pluginId, body)
        }
    }
}
