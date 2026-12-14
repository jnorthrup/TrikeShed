package borg.trikeshed.media

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * WebP's container as a key: a RIFF file ("RIFF", a little-endian size, "WEBP") of chunks
 * `[FourCC:4][size:u32le][payload, padded to even]`. The image's own size sits in the bitstream
 * of its first image chunk - 24-bit canvas fields in VP8X (extended), 14-bit fields packed in
 * VP8L (lossless) and VP8 (lossy) - so [WebPInfo.width]/[WebPInfo.height] read whichever came
 * first. A truncated file ends the walk and keeps what was seen, as IsoBmff's box walk does.
 *
 * The bytes are a Series<Byte>, a chunk's payload is a slice of them, and the chunks are drained
 * from a SeriesBuffer.
 */

/** The four-character codes WebP's container uses, the ones this key reads named. */
enum class WebPChunkKind(val code: String) {
    RIFF("RIFF"),
    WEBP("WEBP"),
    VP8X("VP8X"),
    VP8L("VP8L"),
    VP8("VP8 "),
    ANIM("ANIM"),
    ALPH("ALPH");

    companion object {
        fun of(code: String): WebPChunkKind? = entries.firstOrNull { it.code == code }
    }
}

/** VP8X's flag bits: alpha and animation. */
val WEBP_ALPHA_FLAG = 0x10
val WEBP_ANIMATION_FLAG = 0x02

data class WebPChunk(val fourCC: String, val payload: Series<Byte>) {
    val kind: WebPChunkKind? get() = WebPChunkKind.of(fourCC)
}

data class WebPInfo(
    val width: Int,
    val height: Int,
    val alpha: Boolean,
    val animated: Boolean,
    val chunks: Series<WebPChunk>,
)

/** A little-endian unsigned 24-bit field at [at]. */
fun Series<Byte>.u24le(at: Int): Int {
    var v = 0
    for (k in 0 until 3) v = v or ((this[at + k].toInt() and 0xff) shl (8 * k))
    return v
}

/** The four ASCII bytes at [at] as a String. */
fun Series<Byte>.fourCC(at: Int): String = CharSeries((0 until 4).toSeries() α { this[at + it].toInt().toChar() }).asString()

/** The WebP container, or null when the bytes are not one. */
fun Series<Byte>.webp(): WebPInfo? {
    if (size < 12 || fourCC(0) != WebPChunkKind.RIFF.code || fourCC(8) != WebPChunkKind.WEBP.code) return null
    val end = minOf(size.toLong(), 8 + u32le(4)).toInt()
    val chunks = SeriesBuffer<WebPChunk>()
    var width = 0
    var height = 0
    var alpha = false
    var animated = false
    var at = 12
    while (end - at >= 8) {
        val code = fourCC(at)
        val chunkSize = u32le(at + 4)
        if (chunkSize > Int.MAX_VALUE) break
        val payloadAt = at + 8
        if (payloadAt + chunkSize > end) break
        val payload = this[payloadAt until payloadAt + chunkSize.toInt()]
        chunks.append(WebPChunk(code, payload))
        when (WebPChunkKind.of(code)) {
            // extended format: flags (ICC, alpha, EXIF, XMP, animation), 3 reserved, canvas w-1, h-1
            WebPChunkKind.VP8X -> if (chunkSize >= 10) {
                val flags = payload[0].toInt() and 0xff
                alpha = flags and WEBP_ALPHA_FLAG != 0
                animated = flags and WEBP_ANIMATION_FLAG != 0
                width = payload.u24le(4) + 1
                height = payload.u24le(7) + 1
            }
            // lossless: 0x2f, then 14 bits width-1, 14 bits height-1, 1 bit alpha, 3 bits version
            WebPChunkKind.VP8L -> if (chunkSize >= 5 && payload[0].toInt() and 0xff == 0x2f) {
                val bits = payload.u32le(1)
                width = (bits and 0x3fff).toInt() + 1
                height = ((bits shr 14) and 0x3fff).toInt() + 1
                alpha = (bits shr 28) and 1 == 1L
            }
            // lossy: a 3-byte frame tag, the start code 9d 01 2a, then 14-bit width and height
            WebPChunkKind.VP8 -> if (chunkSize >= 10 && payload[3].toInt() and 0xff == 0x9d &&
                payload[4].toInt() and 0xff == 0x01 && payload[5].toInt() and 0xff == 0x2a
            ) {
                width = (payload[6].toInt() and 0xff) or ((payload[7].toInt() and 0x3f) shl 8)
                height = (payload[8].toInt() and 0xff) or ((payload[9].toInt() and 0x3f) shl 8)
            }
            WebPChunkKind.ANIM -> animated = true
            WebPChunkKind.ALPH -> alpha = true
            else -> {}
        }
        at = payloadAt + chunkSize.toInt() + (chunkSize.toInt() and 1)
    }
    return WebPInfo(width, height, alpha, animated, chunks.drain())
}

/** The ByteArray bridge. */
fun ByteArray.webp(): WebPInfo? = toSeries().webp()
