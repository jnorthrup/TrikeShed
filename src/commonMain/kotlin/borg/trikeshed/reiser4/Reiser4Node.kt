package borg.trikeshed.reiser4

import borg.trikeshed.couch.isam.crc32c
import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * A tree node as slices of one block (plugin/node/node40.h, node41.h).
 *
 *   [ header | item 0 .. item N-1 | free space | item_header N-1 .. item_header 0 ]
 *
 * node40_header is 28 bytes packed: plugin_id d16, nr_items d16, free_space d16, free_space_start d16,
 * magic d32, mkfs_id d32, flush_id d64, flags d16, level d8, pad d8. node41_header is the same plus a d32
 * checksum. The item table is node40's in both: item_header40 (the key + 6 bytes: 30 with a small key, 38 with a
 * large one), at the end, item 0 last.
 * An item has no length field; it runs to the next item's offset, the last to free_space_start
 * (length_by_coord_node40). The offset is in bytes.
 */

/**
 * csum_node41: crc32c, seed ~0, over the node40 header and then the block from the end of the node41 header,
 * the csum field itself skipped. The kernel's crypto_shash_update leaves the raw register with no final
 * inversion; borg's crc32c finishes with one, so the value is its inverse. The two runs are joined in a copy
 * because borg's crc32c takes one run of bytes.
 */
fun Series<Byte>.node41Csum(): Long {
    val head = Reiser4NodeKind.NODE40.headerBytes
    val from = Reiser4NodeKind.NODE41.headerBytes
    val run = ByteArray(head + size - from)
    for (k in 0 until head) run[k] = this[k]
    for (k in from until size) run[head + k - from] = this[k]
    return crc32c(run, 0, run.size).inv().toLong() and 0xffffffffL
}

/** reiser4_node_id: the plugin id in the node's first two bytes, its magic, and the header size. */
enum class Reiser4NodeKind(val pluginId: Int, val magic: Long, val headerBytes: Int) {
    NODE40(0, 0x52344653L, 28),
    NODE41(1, 0x19051966L, 32),
    ;

    companion object {
        fun of(pluginId: Int, magic: Long): Reiser4NodeKind? = entries.firstOrNull { it.pluginId == pluginId && it.magic == magic }
    }
}

/** One item: its header's key, flags and plugin id, and its bytes as a slice of the node. */
class Reiser4Item(val key: Reiser4Key, val flags: Int, val pluginId: Int, val offset: Int, val body: Series<Byte>)

class Reiser4Node private constructor(val bytes: Series<Byte>, val kind: Reiser4NodeKind, val keyBytes: Int) {
    val itemCount: Int get() = bytes.u16le(2)
    val freeSpace: Int get() = bytes.u16le(4)
    val freeSpaceStart: Int get() = bytes.u16le(6)
    val mkfsId: Long get() = bytes.u32le(12)
    val flushId: Long get() = bytes.u64le(16)
    val flags: Int get() = bytes.u16le(24)

    /** 1 is the leaf level, 2 the twig; the root is the largest. */
    val level: Int get() = bytes.u8(26)

    /** node41's checksum as stored; null in a node40. */
    val csum: Long? get() = if (kind == Reiser4NodeKind.NODE41) bytes.u32le(28) else null

    /** [node41Csum] of this block. */
    val computedCsum: Long get() = bytes.node41Csum()

    private fun headerAt(pos: Int): Int = ih40At(bytes.size, pos, keyBytes)

    /** node40_ih_at + ih40_get_offset: where item [pos]'s bytes start in the block. */
    fun offsetOf(pos: Int): Int = bytes.ih40Offset(headerAt(pos), keyBytes)

    /** The key of item [pos], a slice of the item table. */
    fun keyAt(pos: Int): Reiser4Key = bytes.ih40Key(headerAt(pos), keyBytes)

    /** The item plugin id of item [pos], from the item table. */
    fun pluginIdAt(pos: Int): Int = bytes.ih40PluginId(headerAt(pos), keyBytes)

    /** The items in table order, each a slice; [parse] has already checked the table, so this does not throw. */
    val items: Series<Reiser4Item> get() = itemCount j { pos: Int ->
        val at = headerAt(pos)
        val start = offsetOf(pos)
        val end = if (pos == itemCount - 1) freeSpaceStart else offsetOf(pos + 1)
        Reiser4Item(bytes.ih40Key(at, keyBytes), bytes.ih40Flags(at, keyBytes), bytes.ih40PluginId(at, keyBytes), start, bytes[start until end])
    }

    companion object {
        /** [keyBytes]: [Reiser4Key.KEY_BYTES] or [Reiser4Key.LARGE_KEY_BYTES], by the format40 superblock's large-keys flag. */
        fun parse(bytes: Series<Byte>, keyBytes: Int): Reiser4Node {
            require(keyBytes == Reiser4Key.KEY_BYTES || keyBytes == Reiser4Key.LARGE_KEY_BYTES) { "bad key width $keyBytes" }
            require(bytes.size >= Reiser4NodeKind.NODE40.headerBytes) { "a reiser4 node is at least ${Reiser4NodeKind.NODE40.headerBytes} bytes, not ${bytes.size}" }
            val kind = requireNotNull(Reiser4NodeKind.of(bytes.u16le(0), bytes.u32le(8))) { "not a reiser4 node: wrong plugin id or magic" }
            require(bytes.size >= kind.headerBytes) { "a ${kind.name} node is at least ${kind.headerBytes} bytes, not ${bytes.size}" }
            val node = Reiser4Node(bytes, kind, keyBytes)
            if (kind == Reiser4NodeKind.NODE41) require(node.csum == node.computedCsum) { "node41 checksum ${node.csum} is not the computed ${node.computedCsum}" }
            val table = node.itemCount.toLong() * ih40Bytes(keyBytes)
            require(node.freeSpaceStart >= kind.headerBytes && node.freeSpaceStart <= bytes.size - table) {
                "${node.itemCount} items and free space start ${node.freeSpaceStart} do not fit a node of ${bytes.size} bytes"
            }
            var previous = kind.headerBytes
            for (pos in 0 until node.itemCount) {
                val offset = node.offsetOf(pos)
                require(offset >= previous) { "item $pos starts at $offset, before the item ahead of it at $previous" }
                previous = offset
            }
            require(previous <= node.freeSpaceStart) { "the last item starts at $previous, past the free space start ${node.freeSpaceStart}" }
            return node
        }
    }
}
