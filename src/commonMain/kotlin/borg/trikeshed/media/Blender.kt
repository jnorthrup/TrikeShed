package borg.trikeshed.media

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * Blender's .blend file as a key: a 12-byte header ("BLENDER", the pointer size `_` 4 or `-` 8,
 * the endianness `v` little or `V` big, a three-character version) and then blocks
 * `[code:4][size:int][old address:pointer][sdna index:int][count:int][data]`. The last block is
 * `DNA1`, the SDNA: the file's own struct catalog - names, type names, type lengths, and each
 * struct's fields as (type, name) - so a reader can name the bytes of every block. Sizes are the
 * header's endianness. A truncated block ends the walk and keeps what was seen.
 *
 * The bytes are a Series<Byte>; the blocks and the catalog are drained from SeriesBuffers.
 */

/** The header's endianness letter: `v` little, `V` big. */
enum class BlendEndian(val letter: Char) {
    LITTLE('v'),
    BIG('V');

    companion object {
        fun of(letter: Char): BlendEndian? = entries.firstOrNull { it.letter == letter }
    }
}

/** The header's pointer size letter: `_` 4 bytes, `-` 8. */
enum class BlendPointer(val letter: Char, val size: Int) {
    FOUR('_', 4),
    EIGHT('-', 8);

    companion object {
        fun of(letter: Char): BlendPointer? = entries.firstOrNull { it.letter == letter }
    }
}

data class BlendHeader(val pointer: BlendPointer, val endian: BlendEndian, val version: String)

data class BlendBlock(val code: String, val size: Int, val sdnaIndex: Int, val count: Int)

/** One SDNA struct: its name and its fields, each a (type name, field name). */
data class BlendStruct(val type: String, val fields: Series<Join<String, String>>)

data class BlendFile(
    val header: BlendHeader,
    val blocks: Series<BlendBlock>,
    val names: Series<String>,
    val types: Series<String>,
    val structs: Series<BlendStruct>,
)

/** An [n]-byte unsigned integer at [at] in [endian] order: a shift loop, not a Series wrapper. */
fun Series<Byte>.uint(at: Int, n: Int, endian: BlendEndian): Int {
    var v = 0
    for (k in 0 until n) {
        val shift = 8 * (if (endian == BlendEndian.BIG) n - 1 - k else k)
        v = v or ((this[at + k].toInt() and 0xff) shl shift)
    }
    return v
}

/** The zero-terminated text at [from], and where the next one starts. */
fun Series<Byte>.cstring(from: Int, limit: Int): Join<String, Int> {
    var end = from
    while (end < limit && this[end] != 0.toByte()) end++
    return CharSeries((end - from).let { n -> (0 until n).toSeries() α { this[from + it].toInt().toChar() } }).asString() j (end + 1)
}

/** A .blend file's header, blocks and struct catalog, or null when the bytes are not one. */
fun Series<Byte>.blend(): BlendFile? {
    if (size < 12 || ascii(0, 7) != "BLENDER") return null
    val pointer = BlendPointer.of(this[7].toInt().toChar()) ?: return null
    val endian = BlendEndian.of(this[8].toInt().toChar()) ?: return null
    val version = "${this[9].toInt().toChar()}.${this[10].toInt().toChar()}${this[11].toInt().toChar()}"
    val blocks = SeriesBuffer<BlendBlock>()
    var sdnaAt = -1
    var at = 12
    val blockHeader = 4 + 4 + pointer.size + 4 + 4
    while (size - at >= blockHeader) {
        val code = ascii(at, 4).trimEnd('\u0000')
        val length = uint(at + 4, 4, endian)
        val sdnaIndex = uint(at + 8 + pointer.size, 4, endian)
        val count = uint(at + 12 + pointer.size, 4, endian)
        if (length < 0 || size - at - blockHeader < length) break
        blocks.append(BlendBlock(code, length, sdnaIndex, count))
        if (code.startsWith("DNA1")) sdnaAt = at + blockHeader
        at += blockHeader + length
    }
    val names = SeriesBuffer<String>()
    val types = SeriesBuffer<String>()
    val structs = SeriesBuffer<BlendStruct>()
    if (sdnaAt >= 0 && size - sdnaAt >= 4 && ascii(sdnaAt, 4) == "SDNA") {
        var p = sdnaAt + 4
        fun expect(word: String): Boolean {
            if (size - p < 4 || ascii(p, 4) != word) return false
            p += 4
            return true
        }
        if (expect("NAME")) {
            val n = uint(p, 4, endian); p += 4
            for (k in 0 until n) {
                val (s, next) = cstring(p, size)
                names.append(s); p = next
            }
        }
        if (expect("TYPE")) {
            val n = uint(p, 4, endian); p += 4
            for (k in 0 until n) {
                val (s, next) = cstring(p, size)
                types.append(s); p = next
            }
        }
        if (expect("TLEN")) p += 2 * types.size
        if (expect("STRC")) {
            val n = uint(p, 4, endian); p += 4
            for (k in 0 until n) {
                if (size - p < 4) continue
                val type = uint(p, 2, endian); val fields = uint(p + 2, 2, endian); p += 4
                val f = SeriesBuffer<Join<String, String>>()
                for (m in 0 until fields) {
                    if (size - p < 4) continue
                    val ft = uint(p, 2, endian); val fn = uint(p + 2, 2, endian); p += 4
                    f.append((if (ft < types.size) types[ft] else "?") j (if (fn < names.size) names[fn] else "?"))
                }
                structs.append(BlendStruct(if (type < types.size) types[type] else "?", f.drain()))
            }
        }
    }
    return BlendFile(BlendHeader(pointer, endian, version), blocks.drain(), names.drain(), types.drain(), structs.drain())
}

/** The ByteArray bridge. */
fun ByteArray.blend(): BlendFile? = toSeries().blend()
