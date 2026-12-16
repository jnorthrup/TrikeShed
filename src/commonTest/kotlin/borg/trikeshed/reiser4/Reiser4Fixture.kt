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

/*
 * The oracle: bytes of a real image, made by mkfs.reiser4 (reiser4progs on the Kali host), 32 MiB, block size 4096.
 * Only the non-zero heads are kept here; the rest of each block in the image is zero. Offsets in the image:
 * master 65536, format40 69632 (block 17), root node block 23 (94208), a level-2 node of one node pointer.
 */
fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

private fun ByteArray.block(at: Int, s: String): ByteArray = also { hex(s).copyInto(it, at) }

const val REAL_MASTER = "5265497345723400000000000000000000000010163e93e1c56648ca867ac55ad5229e4100000000000000000000000000000000"

const val REAL_FORMAT40 = "0020000000000000e71f000000000000170000000000000000000100000000000100000000000000000000000000000046e5671b5265497345723430466f526d417400000200020001000000000000000200000000000000"

const val REAL_NODE_HEAD = "00000100b60f24005346345246e5671b0000000000000000000002001800000000000000"

const val REAL_NODE_ITEM_HEADER = "00000000000000002a0000000000000000000000000000001c0000000300"

fun realMaster(): ByteArray = ByteArray(4096).block(0, REAL_MASTER)

fun realFormat40(): ByteArray = ByteArray(4096).block(0, REAL_FORMAT40)

fun realRootNode(): ByteArray = ByteArray(4096).block(0, REAL_NODE_HEAD).block(4096 - IH40_BYTES, REAL_NODE_ITEM_HEADER)
