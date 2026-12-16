package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le

/*
 * The directory items (plugin/item/cde.h, sde.h; kassign.c). Under a file-name key whose locality is the directory's
 * objectid; two item plugins:
 *
 *   COMPOUND_DIR_ID  d16 count, count x { de_id, d16 offset }, then the entry bodies
 *   SIMPLE_DIR_ENTRY_ID  one entry body; its unit key is the item's own key
 *
 * de_id is a key without its locality element: (ordering,) objectid, offset - 24 bytes with a large key, 16 with a
 * small one. An entry body is an obj_key_id - the stat-data key of the object without its offset element, which is
 * always zero - and, for a long name only, the NUL-terminated name. A short name is inside the unit key: up to 7
 * characters in the ordering (large) or objectid (small), then 8 in each word after it, big-endian, the top byte of
 * the first word belonging to the fibration plugin. "." is the all-zero key. A set LONGNAME_MARK in the first word
 * says the name is in the body.
 */
const val SIMPLE_DIR_ENTRY_ID = 1
const val COMPOUND_DIR_ID = 2

/** kassign.c longname_mark: the key's name is not all in the key. */
const val LONGNAME_MARK = 0x0100000000000000L

/** kassign.c fibration_mask: the top byte of the key's first name word, the fibration plugin's. */
const val FIBRATION_MASK = -0x100000000000000L

/** key.h: a key is 64-bit elements; KEY_OBJECTID_MASK takes the objectid out of its element (the top 4 bits are the band). */
const val KEY_ELEMENT_BYTES = 8
const val KEY_OBJECTID_MASK = 0x0fffffffffffffffL

/** An entry: its [name] (bytes, no encoding is assumed) and the stat-data key of the object it names. */
class Reiser4DirEntry(val name: Series<Byte>, val target: Reiser4Key)

object Reiser4DirItem {
    val zeroOffset: Series<Byte> = KEY_ELEMENT_BYTES j { _: Int -> 0.toByte() }

    /** The entries of [item], in item order: the whole item is checked before any entry is answered. */
    fun parse(item: Reiser4Item): Series<Reiser4DirEntry> {
        require(item.key.type == Reiser4ItemType.FILE_NAME) { "key ${item.key} is not a file-name key" }
        return when (item.pluginId) {
            COMPOUND_DIR_ID -> compound(item)
            SIMPLE_DIR_ENTRY_ID -> s_[entry(item.body, 0, item.body.size, item.key.bytes, KEY_ELEMENT_BYTES, item.key.bytes.size)]
            else -> throw IllegalArgumentException("item plugin ${item.pluginId} is not a directory item plugin")
        }
    }

    fun compound(item: Reiser4Item): Series<Reiser4DirEntry> {
        val body = item.body
        val keyBytes = item.key.bytes.size
        val idBytes = keyBytes - KEY_ELEMENT_BYTES
        val unitBytes = idBytes + 2
        require(body.size >= 2) { "a compound directory item is at least 2 bytes, not ${body.size}" }
        val count = body.u16le(0)
        val table = 2 + count * unitBytes
        require(table <= body.size) { "$count entry headers need $table bytes, the item has ${body.size}" }
        val entries = mutableListOf<Reiser4DirEntry>()
        for (i in 0 until count) {
            val unit = 2 + i * unitBytes
            val start = body.u16le(unit + idBytes)
            val end = if (i + 1 < count) body.u16le(unit + unitBytes + idBytes) else body.size
            require(start >= table && end <= body.size) { "entry $i spans $start..$end of an item of ${body.size} bytes with headers to $table" }
            entries.add(entry(body, start, end, body, unit, keyBytes))
        }
        return entries.toSeries()
    }

    /** One entry body [start]..[end] of [body]; its unit key's words (ordering, objectid, offset) are in [words] from [at]. */
    fun entry(body: Series<Byte>, start: Int, end: Int, words: Series<Byte>, at: Int, keyBytes: Int): Reiser4DirEntry {
        val idBytes = keyBytes - KEY_ELEMENT_BYTES
        require(end - start >= idBytes) { "an entry body is at least $idBytes bytes, not ${end - start}" }
        val target = Reiser4Key(body[start until start + idBytes] + zeroOffset)
        val word = (0 until idBytes / KEY_ELEMENT_BYTES).toSeries() α { words.u64le(at + KEY_ELEMENT_BYTES * it) }
        val first = word[0]
        val dot = if (keyBytes == Reiser4Key.LARGE_KEY_BYTES) first == 0L && word[1] and KEY_OBJECTID_MASK == 0L && word[2] == 0L else first and KEY_OBJECTID_MASK == 0L && word[1] == 0L
        val name = when {
            first and LONGNAME_MARK != 0L -> {
                var stop = start + idBytes
                while (stop < end && body[stop] != 0.toByte()) stop++
                require(stop < end) { "the long name at $start has no terminating NUL before $end" }
                body[start + idBytes until stop]
            }
            dot -> s_['.'.code.toByte()]
            else -> {
                val room = ByteArray(KEY_ELEMENT_BYTES * word.size)
                var written = 0
                for (k in 0 until word.size) {
                    val w = if (k == 0) first and FIBRATION_MASK.inv() else word[k]
                    for (shift in 56 downTo 0 step 8) {
                        val b = (w ushr shift).toInt() and 0xff
                        if (b != 0) room[written++] = b.toByte()
                    }
                }
                room.copyOf(written).toSeries()
            }
        }
        return Reiser4DirEntry(name, target)
    }

}
