package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * Two records make the reiser4 superblock, and the brief's fields are split between them:
 *
 *   reiser4_master_sb (dformat.h), at REISER4_MASTER_OFFSET: the magic, the disk layout plugin id, the block size.
 *   format40_disk_super_block (plugin/disk_format/disk_format40.h), one block after: the root block, the tree
 *     height, the format version, the node plugin id. FORMAT40_OFFSET is master offset + PAGE_SIZE; the progs
 *     put it at the master's block + 1, which is the master offset + the master's block size.
 *
 * Each is a slice of the block it was read from.
 */

const val REISER4_MASTER_OFFSET = 65536

/** The master record's magic is the C string "ReIsEr4": the NUL is compared too (progs: strncmp over sizeof). */
private val MASTER_MAGIC = byteArrayOf(0x52, 0x65, 0x49, 0x73, 0x45, 0x72, 0x34, 0)

/** FORMAT40_MAGIC "ReIsEr40FoRmAt", NUL included (disk_format40.c: strncmp over sizeof). */
private val FORMAT40_MAGIC = byteArrayOf(
    0x52, 0x65, 0x49, 0x73, 0x45, 0x72, 0x34, 0x30, 0x46, 0x6f, 0x52, 0x6d, 0x41, 0x74, 0,
)

/** disk_format.h: the layout plugin ids. */
const val FORMAT40_ID = 0

/** plugin.h PLUGIN_LIBRARY_VERSION: the greatest format40 version this tree's kernel knows. */
const val FORMAT40_VERSION_MAX = 2

/** disk_format40.c: the top bit of the version word is the backup flag, not a version number. */
private const val FORMAT40_UPDATE_BACKUP = 1L shl 31

/** format40_flags: FORMAT40_LARGE_KEYS is bit 0 of the flags word. */
private const val FORMAT40_LARGE_KEYS = 1L

class Reiser4MasterSuper private constructor(val bytes: Series<Byte>) {
    val magic: Series<Byte> get() = bytes.field(0, 16)
    val diskPluginId: Int get() = bytes.u16le(16)
    val blockSize: Int get() = bytes.u16le(18)
    val uuid: Series<Byte> get() = bytes.field(20, 16)
    val label: Series<Byte> get() = bytes.field(36, 16)

    /** The diskmap's location; 0 when there is none. */
    val diskmap: Long get() = bytes.u64le(52)

    /** Where the format40 record starts on the volume: the block after the master's. */
    val format40Offset: Long get() = REISER4_MASTER_OFFSET.toLong() + blockSize

    companion object {
        const val BYTES = 60

        fun parse(bytes: Series<Byte>): Reiser4MasterSuper {
            require(bytes.size >= BYTES) { "a reiser4 master superblock is $BYTES bytes, not ${bytes.size}" }
            require(bytes.hasMagic(0, MASTER_MAGIC)) { "not a reiser4 master superblock: wrong magic" }
            val sb = Reiser4MasterSuper(bytes)
            require(sb.diskPluginId == FORMAT40_ID) { "unsupported reiser4 disk layout plugin ${sb.diskPluginId}" }
            require(sb.blockSize >= 512 && sb.blockSize.countOneBits() == 1) { "bad reiser4 block size ${sb.blockSize}" }
            return sb
        }
    }
}

class Reiser4Format40Super private constructor(val bytes: Series<Byte>) {
    val blockCount: Long get() = bytes.u64le(0)
    val freeBlocks: Long get() = bytes.u64le(8)
    val rootBlock: Long get() = bytes.u64le(16)
    val oid: Long get() = bytes.u64le(24)
    val fileCount: Long get() = bytes.u64le(32)
    val flushes: Long get() = bytes.u64le(40)
    val mkfsId: Long get() = bytes.u32le(48)
    val magic: Series<Byte> get() = bytes.field(52, 15)
    val treeHeight: Int get() = bytes.u16le(68)
    val flags: Long get() = bytes.u64le(72)

    /** The format version, less the backup flag (get_format40_version). */
    val version: Long get() = bytes.u32le(80) and FORMAT40_UPDATE_BACKUP.inv()

    /** Which node layout the tree's nodes use: NODE40_ID or NODE41_ID. */
    val nodePluginId: Int get() = bytes.u32le(84).toInt()

    /** Keys are four elements, 32 bytes, when set; three elements, 24 bytes, when clear (key.h). */
    val largeKeys: Boolean get() = flags and FORMAT40_LARGE_KEYS != 0L

    companion object {
        const val BYTES = 512

        fun parse(bytes: Series<Byte>): Reiser4Format40Super {
            require(bytes.size >= BYTES) { "a reiser4 format40 superblock is $BYTES bytes, not ${bytes.size}" }
            require(bytes.hasMagic(52, FORMAT40_MAGIC)) { "not a reiser4 format40 superblock: wrong magic" }
            val sb = Reiser4Format40Super(bytes)
            require(sb.version <= FORMAT40_VERSION_MAX) {
                "unsupported reiser4 format version 4.0.${sb.version}, this read path knows up to 4.0.$FORMAT40_VERSION_MAX"
            }
            return sb
        }
    }
}
