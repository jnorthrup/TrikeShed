package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * The stat-data item (plugin/item/static_stat.h, init_inode_static_sd): item plugin STATIC_STAT_DATA_ID under a
 * stat-data key. The body is a d16 extension mask, then the extensions its bits name, in bit order (sd_ext_bits):
 *
 *   bit 0  LIGHT_WEIGHT_STAT  d16 mode, d32 nlink, d64 size                                  14 bytes
 *   bit 1  UNIX_STAT          d32 uid, gid, atime, mtime, ctime, then d64 bytes (rdev)       28 bytes
 *   bit 2  LARGE_TIMES_STAT   d32 atime, mtime, ctime: the nanosecond parts of the unix times  12 bytes
 *   bit 3  SYMLINK_STAT       the link's target (its length the light-weight size) and a NUL     size + 1 bytes
 *   bit 4  PLUGIN_STAT        d16 plugins_no, then plugins_no x { d16 pset member, d16 plugin id }
 *   bit 5  FLAGS_STAT         d32 flags (the inode's i_flags)                                4 bytes
 *   bit 6  CAPABILITIES_STAT  refused: the C's present method for it is eio
 *   bit 7  CRYPTO_STAT        d16 keysize (bits), then the key id: as many bytes as the digest plugin's fipsize
 *   bit 8  HEIR_STAT          as bit 4: the plugin set the object's children inherit
 *   bit 9+                    no extension (LAST_SD_EXTENSION); the C refuses them, here they stay in [Reiser4StatData.rawExtensions]
 *
 * Each extension begins where the last present one ended ([Reiser4StatData.starts]); parse walks them in that order and
 * refuses a body that cannot hold one. The objectid is the key's, the plugin id the item header's: neither is in the body.
 */
const val STATIC_STAT_DATA_ID = 0

const val S_IFMT = 0xf000
const val S_IFDIR = 0x4000
const val S_IFREG = 0x8000
const val S_IFLNK = 0xa000

/** static_stat.h sd_ext_bits: the number of an extension's bit in the mask. */
typealias SdExtension = Int
const val LIGHT_WEIGHT_STAT: SdExtension = 0
const val UNIX_STAT: SdExtension = 1
const val LARGE_TIMES_STAT: SdExtension = 2
const val SYMLINK_STAT: SdExtension = 3
const val PLUGIN_STAT: SdExtension = 4
const val FLAGS_STAT: SdExtension = 5
const val CAPABILITIES_STAT: SdExtension = 6
const val CRYPTO_STAT: SdExtension = 7
const val HEIR_STAT: SdExtension = 8
const val LAST_SD_EXTENSION: SdExtension = 9

const val LIGHT_WEIGHT_STAT_BIT = 1 shl LIGHT_WEIGHT_STAT
const val UNIX_STAT_BIT = 1 shl UNIX_STAT
const val LARGE_TIMES_STAT_BIT = 1 shl LARGE_TIMES_STAT
const val SYMLINK_STAT_BIT = 1 shl SYMLINK_STAT
const val PLUGIN_STAT_BIT = 1 shl PLUGIN_STAT
const val FLAGS_STAT_BIT = 1 shl FLAGS_STAT
const val CAPABILITIES_STAT_BIT = 1 shl CAPABILITIES_STAT
const val CRYPTO_STAT_BIT = 1 shl CRYPTO_STAT
const val HEIR_STAT_BIT = 1 shl HEIR_STAT

/** plugin.h reiser4_digest_id; digest.c: sha256_32 is the only digest plugin, its fipsize sizeof(__u32). */
typealias DigestId = Int
const val SHA256_32_DIGEST_ID: DigestId = 0
const val SHA256_32_FIPSIZE = 4

/** The bytes of a digest plugin's key id (its fipsize), or null for a digest plugin this tree has no table entry for. */
fun digestFipsize(id: DigestId): Int? = if (id == SHA256_32_DIGEST_ID) SHA256_32_FIPSIZE else null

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

/** reiser4_large_times_stat: 12 bytes, a slice of the stat-data body. Each is the nanosecond part (tv_nsec) of the unix stat's time of that name. */
class Reiser4LargeTimesStat(val record: Series<Byte>) {
    val atime: Long get() = record.u32le(0)
    val mtime: Long get() = record.u32le(4)
    val ctime: Long get() = record.u32le(8)

    companion object {
        const val BYTES = 12
    }
}

/** reiser4_crypto_stat: d16 keysize in bits, then the key id; a slice of the stat-data body, as long as the header and the digest plugin's fipsize. */
class Reiser4CryptoStat(val record: Series<Byte>) {
    val keysize: Int get() = record.u16le(0)
    val keyid: Series<Byte> get() = record[HEADER_BYTES until record.size]

    companion object {
        const val HEADER_BYTES = 2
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

        /** The [what] ("plugin" or "heir") extension starting at [at] of [body]: refused when its count's slots do not fit, or a slot names a member outside 0 until [PSET_LAST]. */
        fun at(body: Series<Byte>, at: Int, what: String = "plugin"): Reiser4PluginStat {
            require(at + HEADER_BYTES <= body.size) { "the $what extension's plugins_no at $at..${at + HEADER_BYTES} is outside a stat-data body of ${body.size} bytes" }
            val count = body.u16le(at)
            val end = at + HEADER_BYTES + Reiser4PluginSlot.BYTES * count
            require(end <= body.size) { "the $what extension at $at holds $count slots of ${Reiser4PluginSlot.BYTES} bytes, to $end; the stat-data body has ${body.size}" }
            val stat = Reiser4PluginStat(body[at until end])
            for (slot in stat.slots.view) require(slot.member in 0 until PSET_LAST) { "a plugin slot names pset member ${slot.member}, outside 0..${PSET_LAST - 1}" }
            return stat
        }
    }
}

/** A stat-data body walked once by [parse]: [starts] says where each extension begins, and each accessor is a slice from there. */
class Reiser4StatData private constructor(val key: Reiser4Key, val pluginId: Int, val body: Series<Byte>, val starts: Series<Int>) {
    val objectId: Long get() = key.objectId

    /** The extension mask's first word. */
    val extmask: Int get() = body.u16le(0)

    val mode: Int get() = body.u16le(2)
    val nlink: Long get() = body.u32le(4)
    val size: Long get() = body.u64le(8)

    val isDirectory: Boolean get() = mode and S_IFMT == S_IFDIR
    val isRegular: Boolean get() = mode and S_IFMT == S_IFREG
    val isSymlink: Boolean get() = mode and S_IFMT == S_IFLNK

    val hasUnix: Boolean get() = has(UNIX_STAT)

    val hasPlugin: Boolean get() = has(PLUGIN_STAT)

    fun has(extension: SdExtension): Boolean = extmask and (1 shl extension) != 0

    /** The bytes of [extension], a slice of the body; null when the mask has not its bit. */
    fun extension(extension: SdExtension): Series<Byte>? = if (has(extension)) body[starts[extension] until starts[extension + 1]] else null

    val unix: Reiser4UnixStat? get() = extension(UNIX_STAT)?.let { Reiser4UnixStat(it) }

    val largeTimes: Reiser4LargeTimesStat? get() = extension(LARGE_TIMES_STAT)?.let { Reiser4LargeTimesStat(it) }

    /** A symlink's target (bit 3): the bytes before the NUL, [size] of them. */
    val symlinkTarget: Series<Byte>? get() = extension(SYMLINK_STAT)?.let { it[0 until it.size - 1] }

    /** The plugin extension (bit 4): the slots of the object's plugin set that are not the defaults; null when the mask has no bit 4. */
    val plugins: Reiser4PluginStat? get() = extension(PLUGIN_STAT)?.let { Reiser4PluginStat(it) }

    /** The inode's flags (bit 5, i_flags). */
    val flags: Long? get() = extension(FLAGS_STAT)?.u32le(0)

    val crypto: Reiser4CryptoStat? get() = extension(CRYPTO_STAT)?.let { Reiser4CryptoStat(it) }

    /** The plugin set the object's children inherit (bit 8, the hset): the same shape as [plugins]. */
    val heir: Reiser4PluginStat? get() = extension(HEIR_STAT)?.let { Reiser4PluginStat(it) }

    /** What follows the last extension this tree knows: the data of the mask's bits from [LAST_SD_EXTENSION] up, and whatever else is left. */
    val rawExtensions: Series<Byte> get() = body[starts[LAST_SD_EXTENSION] until body.size]

    companion object {
        const val MASK_BYTES = 2
        const val LIGHT_WEIGHT_BYTES = 14
        const val LIGHT_WEIGHT_END = MASK_BYTES + LIGHT_WEIGHT_BYTES

        /** [bytes] at [at] of [body]: refused, naming the [what] extension and its bounds, when the body ends before them. */
        fun fits(body: Series<Byte>, what: String, at: Int, bytes: Int): Int {
            require(at + bytes <= body.size) { "the $what extension at $at..${at + bytes} is outside a stat-data body of ${body.size} bytes" }
            return bytes
        }

        /** [item] must be a STATIC_STAT_DATA_ID item under a stat-data key, carrying the light-weight extension; every extension its mask names must lie in the body. */
        fun parse(item: Reiser4Item): Reiser4StatData {
            require(item.key.type == Reiser4ItemType.STAT_DATA) { "key ${item.key} is not a stat-data key" }
            require(item.pluginId == STATIC_STAT_DATA_ID) { "item plugin ${item.pluginId} is not the static stat-data plugin" }
            val body = item.body
            require(body.size >= LIGHT_WEIGHT_END) { "a stat-data body is at least $LIGHT_WEIGHT_END bytes, not ${body.size}" }
            val mask = body.u16le(0)
            require(mask and LIGHT_WEIGHT_STAT_BIT != 0) { "stat-data extension mask $mask has no light-weight extension: no mode, nlink or size" }
            val size = body.u64le(8)
            val starts = mutableListOf(MASK_BYTES)
            var plugins: Reiser4PluginStat? = null
            for (extension in LIGHT_WEIGHT_STAT until LAST_SD_EXTENSION) {
                val at = starts[extension]
                starts.add(at + if (mask and (1 shl extension) == 0) 0 else when (extension) {
                    LIGHT_WEIGHT_STAT -> fits(body, "light-weight", at, LIGHT_WEIGHT_BYTES)
                    UNIX_STAT -> fits(body, "unix stat", at, Reiser4UnixStat.BYTES)
                    LARGE_TIMES_STAT -> fits(body, "large times", at, Reiser4LargeTimesStat.BYTES)
                    SYMLINK_STAT -> { // present_symlink_sd: the target is the light-weight size long, then a NUL
                        require(size in 0 until body.size - at) { "the symlink's size $size puts its NUL at ${at + size}, outside a stat-data body of ${body.size} bytes" }
                        require(body.u8(at + size.toInt()) == 0) { "the symlink at $at..${at + size} is not zero terminated: byte ${at + size} is ${body.u8(at + size.toInt())}" }
                        size.toInt() + 1
                    }
                    PLUGIN_STAT -> Reiser4PluginStat.at(body, at).also { plugins = it }.record.size
                    FLAGS_STAT -> fits(body, "flags", at, Int.SIZE_BYTES)
                    CAPABILITIES_STAT -> throw IllegalArgumentException("the capabilities extension at $at is refused: its present method is eio (static_stat.c), so the C cannot load a stat-data that names it")
                    CRYPTO_STAT -> { // present_crypto_sd: the key id is the digest plugin's fipsize, and the digest plugin is the plugin extension's
                        val digest = requireNotNull(plugins?.id(PSET_DIGEST)) { "the crypto extension at $at has no digest plugin in the plugin extension, so no key id size" }
                        val fipsize = requireNotNull(digestFipsize(digest)) { "the crypto extension at $at names digest plugin $digest, which has no fipsize in this tree" }
                        fits(body, "crypto", at, Reiser4CryptoStat.HEADER_BYTES + fipsize)
                    }
                    else -> Reiser4PluginStat.at(body, at, "heir").record.size // HEIR_STAT
                })
            }
            return Reiser4StatData(item.key, item.pluginId, body, starts.toSeries())
        }
    }
}
