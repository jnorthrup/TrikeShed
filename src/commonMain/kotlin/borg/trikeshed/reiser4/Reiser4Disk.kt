package borg.trikeshed.reiser4

import borg.trikeshed.lib.*

/*
 * The on-disk readers (reiser4/dformat.h: "data on disk are stored in little-endian format").
 * Every reader is an offset into a Series<Byte>; a field is a slice of the buffer, never a copy.
 * u32le and u64le are borg.trikeshed.media's; reiser4 adds the 16-bit and 8-bit words.
 */

/** A little-endian unsigned 16-bit word (d16) at [at]. */
fun Series<Byte>.u16le(at: Int): Int = (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8)

/** An unsigned byte (d8) at [at]. */
fun Series<Byte>.u8(at: Int): Int = this[at].toInt() and 0xff

/** [n] bytes at [at] as a view of this buffer; the bound is checked here, the view itself does not. */
fun Series<Byte>.field(at: Int, n: Int): Series<Byte> {
    require(at >= 0 && n >= 0 && at + n <= size) { "field $at+$n is outside a buffer of $size bytes" }
    return this[at until at + n]
}

/** True when the bytes at [at] are [magic], every byte, a C string's terminating NUL included. */
fun Series<Byte>.hasMagic(at: Int, magic: ByteArray): Boolean {
    if (at < 0 || at + magic.size > size) return false
    for (k in magic.indices) if (this[at + k] != magic[k]) return false
    return true
}

/*
 * item_header40 (plugin/node/node40.h), 30 bytes: the key, then d16 offset, d16 flags, d16 plugin_id.
 * The table sits at the END of the node, item 0 last (node40_ih_at: header at node end - pos - 1).
 */
const val IH40_BYTES = 30
const val IH40_KEY = 0
const val IH40_OFFSET = Reiser4Key.KEY_BYTES
const val IH40_FLAGS = IH40_OFFSET + 2
const val IH40_PLUGIN_ID = IH40_FLAGS + 2

/** Where the header of item [pos] starts in a node of [nodeBytes] bytes. */
fun ih40At(nodeBytes: Int, pos: Int): Int = nodeBytes - (pos + 1) * IH40_BYTES

/** ih40_get_*: the item header starting at [at]. */
fun Series<Byte>.ih40Key(at: Int): Reiser4Key = Reiser4Key(field(at + IH40_KEY, Reiser4Key.KEY_BYTES))

fun Series<Byte>.ih40Offset(at: Int): Int = u16le(at + IH40_OFFSET)

fun Series<Byte>.ih40Flags(at: Int): Int = u16le(at + IH40_FLAGS)

fun Series<Byte>.ih40PluginId(at: Int): Int = u16le(at + IH40_PLUGIN_ID)
