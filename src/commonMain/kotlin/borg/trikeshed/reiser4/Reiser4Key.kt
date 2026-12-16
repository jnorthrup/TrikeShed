package borg.trikeshed.reiser4

import borg.trikeshed.lib.Series
import borg.trikeshed.lib.size
import borg.trikeshed.lib.toSeries
import borg.trikeshed.media.u64le

/*
 * Reiser4's key as a value: little-endian 64-bit elements that pack locality, item type, objectid and offset
 * (reiser4/key.h). The key is the tree's order, so the comparison IS the format - the elements compared as
 * unsigned integers, in index order. Two widths, by format40's FORMAT40_LARGE_KEYS flag:
 *
 *   small, 24 bytes: el0 locality (60 bits) shl 4 | type (4 bits); el1 objectid (60 bits), band in the top 4; el2 offset
 *   large, 32 bytes: el0 locality | type; el1 ordering; el2 band | objectid; el3 offset
 *
 * A key is a slice of a node's bytes, never a copy.
 */

/** The item type in a key: reiser4's minor packing locality (key.h's key_minor_locality). */
enum class Reiser4ItemType(val bits: Long, val label: String) {
    FILE_NAME(0, "file name"),
    STAT_DATA(1, "stat-data"),
    ATTR_NAME(2, "attribute name"),
    ATTR_BODY(3, "attribute body"),
    BODY(4, "body"),
    ;

    companion object {
        fun of(bits: Long): Reiser4ItemType? = entries.firstOrNull { it.bits == bits }
    }
}

/** One key: exactly [KEY_BYTES] or [LARGE_KEY_BYTES] bytes of a larger buffer. */
data class Reiser4Key(val bytes: Series<Byte>) {
    init {
        require(bytes.size == KEY_BYTES || bytes.size == LARGE_KEY_BYTES) { "a reiser4 key is $KEY_BYTES or $LARGE_KEY_BYTES bytes, not ${bytes.size}" }
    }

    val large: Boolean get() = bytes.size == LARGE_KEY_BYTES

    private val elements: Int get() = bytes.size / 8

    private fun element(i: Int): Long = bytes.u64le(i * 8)

    /** Major packing locality: the directory id. */
    val locality: Long get() = element(0) ushr 4

    val typeBits: Long get() = element(0) and 0xf

    val type: Reiser4ItemType? get() = Reiser4ItemType.of(typeBits)

    /** The large key's second element; a small key has none. */
    val ordering: Long get() = if (large) element(1) else 0

    val objectId: Long get() = element(elements - 2) and 0x0fffffffffffffffL

    val offset: Long get() = element(elements - 1)

    /** The tree order: the elements one by one, unsigned. The bytes' own order would be wrong - they are little-endian. */
    operator fun compareTo(other: Reiser4Key): Int {
        require(elements == other.elements) { "keys of $elements and ${other.elements} elements are not comparable" }
        for (i in 0 until elements) {
            val c = unsigned(element(i)).compareTo(unsigned(other.element(i)))
            if (c != 0) return c
        }
        return 0
    }

    override fun toString(): String = "($locality:$typeBits:${objectId}:${offset})"

    companion object {
        const val KEY_BYTES = 24
        const val LARGE_KEY_BYTES = 32

        /** A signed long read as the unsigned one it is on disk. */
        fun unsigned(v: Long): Long = v xor Long.MIN_VALUE

        fun of(locality: Long, type: Reiser4ItemType, objectId: Long, offset: Long, large: Boolean = false, ordering: Long = 0): Reiser4Key {
            val words = if (large) longArrayOf(locality shl 4 or type.bits, ordering, objectId, offset) else longArrayOf(locality shl 4 or type.bits, objectId, offset)
            val b = ByteArray(words.size * 8)
            for ((i, w) in words.withIndex()) for (k in 0 until 8) b[i * 8 + k] = (w ushr (8 * k)).toByte()
            return Reiser4Key(b.toSeries())
        }
    }
}
