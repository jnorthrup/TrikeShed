package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking

/*
 * Records built by hand from the C struct layouts (dformat.h, disk_format40.h, node40.h, node41.h), and bytes cut
 * from a real image made by mkfs.reiser4 (see the oracle below). The hand-built ones prove the code reads what I
 * read in the C; only the real bytes can say the C was read right.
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

/** A format40 record in a block of 4096: root block 33, height 3, the given version and node plugin, large keys. */
fun format40Record(magic: String = "ReIsEr40FoRmAt", version: Long = 2, nodePluginId: Int = 1, rootBlock: Long = 33, height: Int = 3, blockCount: Long = 100000): ByteArray =
    ByteArray(4096).also {
        it.putLe(0, blockCount, 8)
        it.putLe(8, 99000, 8)
        it.putLe(16, rootBlock, 8)
        it.putLe(24, 4242, 8)
        it.putLe(32, 17, 8)
        it.putLe(40, 5, 8)
        it.putLe(48, 0xcafe, 4)
        it.putAscii(52, magic)
        it.putLe(68, height.toLong(), 2)
        it.putLe(72, 1, 8)
        it.putLe(80, version, 4)
        it.putLe(84, nodePluginId.toLong(), 4)
    }

/** One item to lay into a node: its key, its item plugin id and its bytes. */
class NodeItem(val key: Reiser4Key, val pluginId: Int, val body: ByteArray)

/** crc32c as a bitwise loop, the raw register (seed ~0, no final inversion): independent of the code under test. */
fun crc32cRaw(bytes: ByteArray): Long {
    var c = 0xffffffffL
    for (b in bytes) {
        c = c xor (b.toLong() and 0xff)
        repeat(8) { c = if (c and 1L != 0L) (c ushr 1) xor 0x82F63B78L else c ushr 1 }
    }
    return c
}

/** A node of [size] bytes of [kind] holding [items], the item table at the end, item 0 last; a node41 carries its checksum. */
fun buildNode(kind: Reiser4NodeKind, items: List<NodeItem>, level: Int, size: Int, keyBytes: Int): ByteArray {
    val b = ByteArray(size)
    b.putLe(0, kind.pluginId.toLong(), 2)
    b.putLe(2, items.size.toLong(), 2)
    b.putLe(8, kind.magic, 4)
    b.putLe(12, 0xbeef, 4)
    b.putLe(16, 9, 8)
    b[26] = level.toByte()
    var at = kind.headerBytes
    for ((i, item) in items.withIndex()) {
        item.body.copyInto(b, at)
        val ih = ih40At(size, i, keyBytes)
        for (k in 0 until keyBytes) b[ih + k] = item.key.bytes[k]
        b.putLe(ih + keyBytes, at.toLong(), 2)
        b.putLe(ih + keyBytes + 2, 0, 2)
        b.putLe(ih + keyBytes + 4, item.pluginId.toLong(), 2)
        at += item.body.size
    }
    b.putLe(6, at.toLong(), 2)
    b.putLe(4, (size - at - items.size * ih40Bytes(keyBytes)).toLong(), 2)
    if (kind == Reiser4NodeKind.NODE41) {
        val head = Reiser4NodeKind.NODE40.headerBytes
        b.putLe(28, crc32cRaw(b.copyOfRange(0, head) + b.copyOfRange(kind.headerBytes, size)), 4)
    }
    return b
}

/** Items of ASCII [bodies], key i = (locality i, BODY, objectid 100 + i, offset 0), item plugin id 7 + i. */
fun nodeRecord(kind: Reiser4NodeKind, bodies: List<String>, level: Int = 1, size: Int = 512, keyBytes: Int = Reiser4Key.KEY_BYTES): ByteArray =
    buildNode(kind, bodies.mapIndexed { i, body ->
        NodeItem(Reiser4Key.of(i.toLong(), Reiser4ItemType.BODY, 100L + i, 0, large = keyBytes == Reiser4Key.LARGE_KEY_BYTES), 7 + i, body.encodeToByteArray())
    }, level, size, keyBytes)

/** True when these bytes are exactly the ASCII of [s]. */
fun Series<Byte>.isAscii(s: String): Boolean = size == s.length && (0 until size).all { this[it] == s[it].code.toByte() }

/*
 * The oracle: bytes of a real image, made by mkfs.reiser4 (reiser4progs on the Kali host), 32 MiB, block size 4096,
 * large keys (32-byte keys, 38-byte item headers). Only the non-zero heads and tails are kept here; the rest of each
 * block in the image is zero. Offsets in the image: master 65536, format40 69632 (block 17), root node block 23, a
 * level-2 node of one node pointer to block 24, the leaf: a stat-data item and a directory item.
 */
fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

private fun ByteArray.put(at: Int, s: String): ByteArray = also { hex(s).copyInto(it, at) }

const val REAL_MASTER = "5265497345723400000000000000000000000010163e93e1c56648ca867ac55ad5229e4100000000000000000000000000000000"

const val REAL_FORMAT40 = "0020000000000000e71f000000000000170000000000000000000100000000000100000000000000000000000000000046e5671b5265497345723430466f526d417400000200020001000000000000000200000000000000"

const val REAL_ROOT_HEAD = "00000100b60f24005346345246e5671b0000000000000000000002001800000000000000"

const val REAL_ROOT_TAIL = "910200000000000000000000000000002a0000000000000000000000000000001c0000000300"

const val REAL_LEAF_HEAD = "00000200d40ee0005346345246e5671b0000000000000000000001001300ed41030000000200000000000000e8030000e80300004c26226b4c26226b4c26226b64000000000000000c0002000000030002000400010005000200060000000700020008000000090000000a0000000b0004000c0000000d0004000200000000000000000000000000000000000000000000000000360000000000002e2e00000000000000000000000000000000004e00910200000000000000000000000000002a00000000000000910200000000000000000000000000002a00000000000000"

const val REAL_LEAF_TAIL = "a0020000000000000000000000000000000000000000000000000000000000007a0000000200910200000000000000000000000000002a0000000000000000000000000000001c0000000000"

/**
 * The real image's bitmap block (block 18, master + 2): checksum a8f35c45, then the bits of blocks 0..24 set (ff ff ff 01), zeros, and
 * from block byte 1028 (bit 8192, the first past block_count) on every bit set - the 0xff padding the progs write. 25 used, 8167 free.
 */
const val REAL_BITMAP_HEAD = "a8f35c45ffffff01"

fun realBitmap(): ByteArray = ByteArray(4096).put(0, REAL_BITMAP_HEAD).also { it.fill(0xff.toByte(), 1028, 4096) }

/** adler32 as zlib's published loop, independent of the code under test (reduced every byte). */
fun adler32Naive(bytes: ByteArray): Long {
    var s1 = 1L
    var s2 = 0L
    for (b in bytes) {
        s1 = (s1 + (b.toLong() and 0xff)) % 65521
        s2 = (s2 + s1) % 65521
    }
    return (s2 shl 16) or s1
}

/**
 * A bitmap block of [blockSize] built from the C's layout (bitmap.c): the bits of the [used] blocks set from byte 4, every bit from
 * [padFrom] on set, and the d32 checksum of the bits in front.
 */
fun bitmapRecord(blockSize: Int, used: List<Int>, padFrom: Int = Int.MAX_VALUE): ByteArray = ByteArray(blockSize).also { b ->
    for (n in 0 until (blockSize - 4) * 8) if (n in used || n >= padFrom) b[4 + n / 8] = (b[4 + n / 8].toInt() or (1 shl (n % 8))).toByte()
    b.putLe(0, adler32Naive(b.copyOfRange(4, blockSize)), 4)
}

/**
 * The real image's status block (block 21, master + 5): the magic "ReiSeR4StATusBl" and its NUL, 16 bytes, and 4080 zero bytes -
 * status 0 (OK), extended_status 0, the ten stacktrace words 0, texterror empty. mkfs wrote exactly this.
 */
const val REAL_STATUS_HEAD = "52656953655234537441547573426c00"

fun realStatus(): ByteArray = ByteArray(4096).put(0, REAL_STATUS_HEAD)

fun realMaster(): ByteArray = ByteArray(4096).put(0, REAL_MASTER)

fun realFormat40(): ByteArray = ByteArray(4096).put(0, REAL_FORMAT40)

fun realRootNode(): ByteArray = ByteArray(4096).put(0, REAL_ROOT_HEAD).put(4096 - REAL_ROOT_TAIL.length / 2, REAL_ROOT_TAIL)

fun realLeaf(): ByteArray = ByteArray(4096).put(0, REAL_LEAF_HEAD).put(4096 - REAL_LEAF_TAIL.length / 2, REAL_LEAF_TAIL)

/** A 64-byte node41 with no items, its checksum computed by an independent crc32c in Python (0xe8bd7815). */
const val NODE41_EMPTY = "010000002000200066190519efbe00000900000000000000000001001578bde80000000000000000000000000000000000000000000000000000000000000000"

/**
 * The real image's 8192 blocks as a Volume with only the blocks kept here written: master (16), format40 (17), bitmap (18), status (21),
 * root (23), leaf (24). The journal header and footer (19, 20) are all zero in the image and stay unwritten.
 */
fun realVolume(): InMemoryVolume = InMemoryVolume(4096, 8192).also { v ->
    runBlocking {
        for ((lba, bytes) in _l[16L j realMaster(), 17L j realFormat40(), 18L j realBitmap(), 21L j realStatus(), 23L j realRootNode(), 24L j realLeaf()]) v.write(lba, ByteBuffer.wrap(bytes))
    }
}

/** A volume of [blocks] blocks with a master record at block 16 and a format40 record at block 17. */
fun superVolume(master: ByteArray, format: ByteArray, blocks: Long): InMemoryVolume = InMemoryVolume(4096, blocks).also { v ->
    runBlocking {
        v.write(16, ByteBuffer.wrap(master))
        v.write(17, ByteBuffer.wrap(format))
    }
}

/** A volume of [blocks] 4096-byte blocks holding [bytes] from byte 0. */
fun volumeOf(bytes: ByteArray, blocks: Long = bytes.size / 4096L): InMemoryVolume =
    InMemoryVolume(4096, blocks).also { v -> runBlocking { v.write(0, ByteBuffer.wrap(bytes)) } }
