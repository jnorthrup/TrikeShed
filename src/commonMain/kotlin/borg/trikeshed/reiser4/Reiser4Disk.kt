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
 * item_header40 (plugin/node/node40.h): the key, then d16 offset, d16 flags, d16 plugin_id - 30 bytes with a
 * small key, 38 with a large one (format40's FORMAT40_LARGE_KEYS). The table sits at the END of the node, item 0
 * last (node40_ih_at: header at node end - pos - 1). Every accessor takes the key's width.
 */
const val IH40_TAIL_BYTES = 6

fun ih40Bytes(keyBytes: Int): Int = keyBytes + IH40_TAIL_BYTES

/** Where the header of item [pos] starts in a node of [nodeBytes] bytes. */
fun ih40At(nodeBytes: Int, pos: Int, keyBytes: Int): Int = nodeBytes - (pos + 1) * ih40Bytes(keyBytes)

/** ih40_get_*: the item header starting at [at]. */
fun Series<Byte>.ih40Key(at: Int, keyBytes: Int): Reiser4Key = Reiser4Key(field(at, keyBytes))

fun Series<Byte>.ih40Offset(at: Int, keyBytes: Int): Int = u16le(at + keyBytes)

fun Series<Byte>.ih40Flags(at: Int, keyBytes: Int): Int = u16le(at + keyBytes + 2)

fun Series<Byte>.ih40PluginId(at: Int, keyBytes: Int): Int = u16le(at + keyBytes + 4)
