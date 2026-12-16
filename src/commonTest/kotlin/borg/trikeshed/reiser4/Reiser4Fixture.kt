package borg.trikeshed.reiser4

import borg.trikeshed.lib.*

/*
 * Records built by hand from the C struct layouts (dformat.h, disk_format40.h, node40.h, node41.h):
 * mkfs.reiser4 is Linux C and does not run here, so there is no real image to read.
 */

/** [n] little-endian bytes of [v] at [at]. */
fun ByteArray.putLe(at: Int, v: Long, n: Int) {
    for (k in 0 until n) this[at + k] = (v ushr (8 * k)).toByte()
}

fun ByteArray.putAscii(at: Int, s: String) {
    for ((k, c) in s.withIndex()) this[at + k] = c.code.toByte()
}

/** A master record in a block of [blockSize]: magic "ReIsEr4", format40, the block size, a uuid and a label. */
fun masterRecord(blockSize: Int = 4096, magic: String = "ReIsEr4", pluginId: Int = FORMAT40_ID): ByteArray =
    ByteArray(blockSize).also {
        it.putAscii(0, magic)
        it.putLe(16, pluginId.toLong(), 2)
        it.putLe(18, blockSize.toLong(), 2)
        for (k in 0 until 16) it[20 + k] = (0xa0 + k).toByte()
        it.putAscii(36, "lane")
        it.putLe(52, 77, 8)
    }

/** A format40 record in a block of 4096: root block 33, height 3, node41, the given version. */
fun format40Record(magic: String = "ReIsEr40FoRmAt", version: Long = 2, nodePluginId: Int = 1): ByteArray =
    ByteArray(4096).also {
        it.putLe(0, 100000, 8)
        it.putLe(8, 99000, 8)
        it.putLe(16, 33, 8)
        it.putLe(24, 4242, 8)
        it.putLe(32, 17, 8)
        it.putLe(40, 5, 8)
        it.putLe(48, 0xcafe, 4)
        it.putAscii(52, magic)
        it.putLe(68, 3, 2)
        it.putLe(72, 1, 8)
        it.putLe(80, version, 4)
        it.putLe(84, nodePluginId.toLong(), 4)
    }

/**
 * A node of [size] bytes holding [bodies] as items, key i = (locality i, BODY, objectid 100 + i, offset 0).
 * The header's fields are those of [kind]; the item table is written at the end, item 0 last.
 */
fun nodeRecord(kind: Reiser4NodeKind, bodies: List<String>, level: Int = 1, size: Int = 512): ByteArray {
    val b = ByteArray(size)
    b.putLe(0, kind.pluginId.toLong(), 2)
    b.putLe(2, bodies.size.toLong(), 2)
    b.putLe(8, kind.magic, 4)
    b.putLe(12, 0xbeef, 4)
    b.putLe(16, 9, 8)
    b[26] = level.toByte()
    if (kind == Reiser4NodeKind.NODE41) b.putLe(28, 0x1234abcd, 4)
    var at = kind.headerBytes
    for ((i, body) in bodies.withIndex()) {
        b.putAscii(at, body)
        val ih = ih40At(size, i)
        val key = Reiser4Key.of(i.toLong(), Reiser4ItemType.BODY, 100L + i, 0).bytes
        for (k in 0 until Reiser4Key.KEY_BYTES) b[ih + k] = key[k]
        b.putLe(ih + IH40_OFFSET, at.toLong(), 2)
        b.putLe(ih + IH40_FLAGS, 0, 2)
        b.putLe(ih + IH40_PLUGIN_ID, 7L + i, 2)
        at += body.length
    }
    b.putLe(6, at.toLong(), 2)
    b.putLe(4, (size - at - bodies.size * IH40_BYTES).toLong(), 2)
    return b
}

/** True when these bytes are exactly the ASCII of [s]. */
fun Series<Byte>.isAscii(s: String): Boolean = size == s.length && (0 until size).all { this[it] == s[it].code.toByte() }
