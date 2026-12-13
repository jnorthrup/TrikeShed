package borg.trikeshed.media

/**
 * Blender's .blend file as a key: a 12-byte header ("BLENDER", the pointer size `_` 4 or `-` 8,
 * the endianness `v` little or `V` big, a three-character version) and then blocks
 * `[code:4][size:int][old address:pointer][sdna index:int][count:int][data]`. The last block is
 * `DNA1`, the SDNA: the file's own struct catalog - names, type names, type lengths, and each
 * struct's fields as (type, name) - so a reader can name the bytes of every block. Sizes are the
 * header's endianness. A truncated block ends the walk and keeps what was seen.
 */
data class BlendHeader(val pointerSize: Int, val bigEndian: Boolean, val version: String)

data class BlendBlock(val code: String, val size: Int, val sdnaIndex: Int, val count: Int)

/** One SDNA struct: its name and its fields, each a (type name, field name). */
data class BlendStruct(val type: String, val fields: List<Pair<String, String>>)

data class BlendFile(
    val header: BlendHeader,
    val blocks: List<BlendBlock>,
    val names: List<String>,
    val types: List<String>,
    val structs: List<BlendStruct>,
)

private fun ByteArray.int(at: Int, bigEndian: Boolean): Int =
    if (bigEndian) ((this[at].toInt() and 0xff) shl 24) or ((this[at + 1].toInt() and 0xff) shl 16) or
        ((this[at + 2].toInt() and 0xff) shl 8) or (this[at + 3].toInt() and 0xff)
    else ((this[at + 3].toInt() and 0xff) shl 24) or ((this[at + 2].toInt() and 0xff) shl 16) or
        ((this[at + 1].toInt() and 0xff) shl 8) or (this[at].toInt() and 0xff)

private fun ByteArray.short(at: Int, bigEndian: Boolean): Int =
    if (bigEndian) ((this[at].toInt() and 0xff) shl 8) or (this[at + 1].toInt() and 0xff)
    else ((this[at + 1].toInt() and 0xff) shl 8) or (this[at].toInt() and 0xff)

private fun ByteArray.cstring(from: Int, limit: Int): Pair<String, Int> {
    var end = from
    while (end < limit && this[end] != 0.toByte()) end++
    return decodeToString(from, end) to (end + 1)
}

/** A .blend file's header, blocks and struct catalog, or null when the bytes are not one. */
fun ByteArray.blend(): BlendFile? {
    if (size < 12 || decodeToString(0, 7) != "BLENDER") return null
    val pointerSize = when (this[7].toInt().toChar()) {
        '_' -> 4
        '-' -> 8
        else -> return null
    }
    val bigEndian = when (this[8].toInt().toChar()) {
        'v' -> false
        'V' -> true
        else -> return null
    }
    val version = "${this[9].toInt().toChar()}.${this[10].toInt().toChar()}${this[11].toInt().toChar()}"
    val blocks = ArrayList<BlendBlock>()
    var sdnaAt = -1
    var at = 12
    val blockHeader = 4 + 4 + pointerSize + 4 + 4
    while (size - at >= blockHeader) {
        val code = decodeToString(at, at + 4).trimEnd('\u0000')
        val length = int(at + 4, bigEndian)
        val sdnaIndex = int(at + 8 + pointerSize, bigEndian)
        val count = int(at + 12 + pointerSize, bigEndian)
        if (length < 0 || size - at - blockHeader < length) break
        blocks += BlendBlock(code, length, sdnaIndex, count)
        if (code.startsWith("DNA1")) sdnaAt = at + blockHeader
        at += blockHeader + length
    }
    val names = ArrayList<String>()
    val types = ArrayList<String>()
    val structs = ArrayList<BlendStruct>()
    if (sdnaAt >= 0 && size - sdnaAt >= 4 && decodeToString(sdnaAt, sdnaAt + 4) == "SDNA") {
        var p = sdnaAt + 4
        fun expect(word: String): Boolean {
            if (size - p < 4 || decodeToString(p, p + 4) != word) return false
            p += 4
            return true
        }
        if (expect("NAME")) {
            val n = int(p, bigEndian); p += 4
            repeat(n) { val (s, next) = cstring(p, size); names += s; p = next }
        }
        if (expect("TYPE")) {
            val n = int(p, bigEndian); p += 4
            repeat(n) { val (s, next) = cstring(p, size); types += s; p = next }
        }
        if (expect("TLEN")) p += 2 * types.size
        if (expect("STRC")) {
            val n = int(p, bigEndian); p += 4
            repeat(n) {
                if (size - p < 4) return@repeat
                val type = short(p, bigEndian); val fields = short(p + 2, bigEndian); p += 4
                val f = ArrayList<Pair<String, String>>(fields)
                repeat(fields) {
                    if (size - p < 4) return@repeat
                    val ft = short(p, bigEndian); val fn = short(p + 2, bigEndian); p += 4
                    f += (types.getOrElse(ft) { "?" } to names.getOrElse(fn) { "?" })
                }
                structs += BlendStruct(types.getOrElse(type) { "?" }, f)
            }
        }
    }
    return BlendFile(BlendHeader(pointerSize, bigEndian, version), blocks, names, types, structs)
}
