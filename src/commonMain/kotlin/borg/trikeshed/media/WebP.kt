package borg.trikeshed.media

/**
 * WebP's container as a key: a RIFF file ("RIFF", a little-endian size, "WEBP") of chunks
 * `[FourCC:4][size:u32le][payload, padded to even]`. The image's own size sits in the bitstream
 * of its first image chunk - 24-bit canvas fields in VP8X (extended), 14-bit fields packed in
 * VP8L (lossless) and VP8 (lossy) - so [width]/[height] read whichever came first. A truncated
 * file ends the walk and keeps what was seen, as IsoBmff's box walk does.
 */
data class WebPChunk(val fourCC: String, val offset: Int, val size: Int)

data class WebPInfo(
    val width: Int,
    val height: Int,
    val alpha: Boolean,
    val animated: Boolean,
    val chunks: List<WebPChunk>,
)

private fun ByteArray.u32le(i: Int): Long = (0 until 4).fold(0L) { a, k -> a or ((this[i + k].toLong() and 0xff) shl (8 * k)) }
private fun ByteArray.u24le(i: Int): Int = (this[i].toInt() and 0xff) or ((this[i + 1].toInt() and 0xff) shl 8) or ((this[i + 2].toInt() and 0xff) shl 16)
private fun ByteArray.ascii(i: Int): String = decodeToString(i, i + 4)

/** The WebP container, or null when the bytes are not one. */
fun ByteArray.webp(): WebPInfo? {
    if (size < 12 || ascii(0) != "RIFF" || ascii(8) != "WEBP") return null
    val end = minOf(size.toLong(), 8 + u32le(4)).toInt()
    val chunks = ArrayList<WebPChunk>()
    var width = 0
    var height = 0
    var alpha = false
    var animated = false
    var at = 12
    while (end - at >= 8) {
        val fourCC = ascii(at)
        val chunkSize = u32le(at + 4)
        if (chunkSize > Int.MAX_VALUE) break
        val payload = at + 8
        if (payload + chunkSize > end) break
        chunks += WebPChunk(fourCC, payload, chunkSize.toInt())
        when (fourCC) {
            // extended format: flags (ICC, alpha, EXIF, XMP, animation), 3 reserved, canvas w-1, h-1
            "VP8X" -> if (chunkSize >= 10) {
                val flags = this[payload].toInt() and 0xff
                alpha = flags and 0x10 != 0
                animated = flags and 0x02 != 0
                width = u24le(payload + 4) + 1
                height = u24le(payload + 7) + 1
            }
            // lossless: 0x2f, then 14 bits width-1, 14 bits height-1, 1 bit alpha, 3 bits version
            "VP8L" -> if (chunkSize >= 5 && this[payload].toInt() and 0xff == 0x2f) {
                val bits = u32le(payload + 1)
                width = (bits and 0x3fff).toInt() + 1
                height = ((bits shr 14) and 0x3fff).toInt() + 1
                alpha = (bits shr 28) and 1 == 1L
            }
            // lossy: a 3-byte frame tag, the start code 9d 01 2a, then 14-bit width and height
            "VP8 " -> if (chunkSize >= 10 && this[payload + 3].toInt() and 0xff == 0x9d &&
                this[payload + 4].toInt() and 0xff == 0x01 && this[payload + 5].toInt() and 0xff == 0x2a
            ) {
                width = ((this[payload + 6].toInt() and 0xff) or ((this[payload + 7].toInt() and 0x3f) shl 8))
                height = ((this[payload + 8].toInt() and 0xff) or ((this[payload + 9].toInt() and 0x3f) shl 8))
            }
            "ANIM" -> animated = true
            "ALPH" -> alpha = true
        }
        at = payload + chunkSize.toInt() + (chunkSize.toInt() and 1)
    }
    return WebPInfo(width, height, alpha, animated, chunks)
}
