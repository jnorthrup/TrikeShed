package borg.trikeshed.media

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * Opus as a key: Ogg's pages ("OggS", a header type, an 8-byte granule position, a stream serial,
 * a segment table whose lacing values sum to the payload) and the two headers of an Opus stream
 * in them - OpusHead (channels, pre-skip, input rate, gain, mapping family) and OpusTags. The
 * stream's length is its last granule position less the pre-skip, in 48 kHz samples. A truncated
 * page ends the walk and keeps what was seen, as IsoBmff's box walk does.
 *
 * The bytes are a Series<Byte>, a page's payload is a slice of them, and the pages are drained
 * from a SeriesBuffer.
 */

/** The Ogg page header's fixed part: "OggS", version, type, granule, serial, sequence, checksum, the segment count. */
val OGG_PAGE_BYTES = 27

data class OggPage(
    val headerType: Int,
    val granule: Long,
    val serial: Long,
    val sequence: Long,
    val segments: Int,
    /** The page's payload, the lacing values' sum, a slice of the stream. */
    val payload: Series<Byte>,
)

data class OpusInfo(
    val channels: Int,
    val preSkip: Int,
    val inputSampleRate: Long,
    val outputGain: Int,
    val mappingFamily: Int,
    /** The audio stream's serial: the OpusHead page's. */
    val serial: Long?,
    val pages: Int,
    /** The last granule position seen on the stream, in 48 kHz samples. */
    val lastGranule: Long,
) {
    /** The stream's length in 48 kHz samples: the last granule less the pre-skip. */
    val samples: Long get() = (lastGranule - preSkip).coerceAtLeast(0)
}

/** A little-endian unsigned 32-bit word at [at]: a shift loop, not a Series wrapper (the wrapper costs a lambda an element). */
fun Series<Byte>.u32le(at: Int): Long {
    var v = 0L
    for (k in 0 until 4) v = v or ((this[at + k].toLong() and 0xff) shl (8 * k))
    return v
}

/** A little-endian unsigned 64-bit word at [at]. */
fun Series<Byte>.u64le(at: Int): Long {
    var v = 0L
    for (k in 0 until 8) v = v or ((this[at + k].toLong() and 0xff) shl (8 * k))
    return v
}

/** [n] ASCII bytes at [at] as a String, the magic checks' reader. */
fun Series<Byte>.ascii(at: Int, n: Int): String = CharSeries((0 until n).toSeries() α { this[at + it].toInt().toChar() }).asString()

/** Every Ogg page, stops at the first truncated or non-Ogg bytes. */
fun Series<Byte>.oggPages(): Series<OggPage> {
    val out = SeriesBuffer<OggPage>()
    var at = 0
    while (size - at >= OGG_PAGE_BYTES && ascii(at, 4) == "OggS") {
        val segments = this[at + 26].toInt() and 0xff
        if (size - at < OGG_PAGE_BYTES + segments) break
        val payloadSize = (0 until segments).toSeries().fold(0) { acc, k -> acc + (this[at + OGG_PAGE_BYTES + k].toInt() and 0xff) }
        if (size - at < OGG_PAGE_BYTES + segments + payloadSize) break
        val payloadAt = at + OGG_PAGE_BYTES + segments
        out.append(
            OggPage(
                headerType = this[at + 5].toInt() and 0xff,
                granule = u64le(at + 6),
                serial = u32le(at + 14),
                sequence = u32le(at + 18),
                segments = segments,
                payload = this[payloadAt until payloadAt + payloadSize],
            ),
        )
        at = payloadAt + payloadSize
    }
    return out.drain()
}

/** The Opus stream's headers and length, or null when the bytes are not an Ogg Opus stream. */
fun Series<Byte>.opus(): OpusInfo? {
    val pages = oggPages()
    if (pages.size == 0) return null
    val first = pages[0]
    val head = first.payload
    if (head.size < 19 || head.ascii(0, 8) != "OpusHead") return null
    val channels = head[9].toInt() and 0xff
    val preSkip = (head[10].toInt() and 0xff) or ((head[11].toInt() and 0xff) shl 8)
    val rate = head.u32le(12)
    val gain = ((head[16].toInt() and 0xff) or ((head[17].toInt() and 0xff) shl 8)).toShort().toInt()
    val family = head[18].toInt() and 0xff
    val audio = pages.filter { it.serial == first.serial }
    return OpusInfo(channels, preSkip, rate, gain, family, first.serial, pages.size, audio.fold(Long.MIN_VALUE) { m, p -> maxOf(m, p.granule) })
}

/** The ByteArray bridge. */
fun ByteArray.oggPages(): Series<OggPage> = toSeries().oggPages()
fun ByteArray.opus(): OpusInfo? = toSeries().opus()
