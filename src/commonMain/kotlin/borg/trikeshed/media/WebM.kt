package borg.trikeshed.media

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * WebM/Matroska's container as a key: EBML, a tree of `[id:vint][size:vint][payload]`, the id's
 * marker kept and the size's stripped (all-ones is "unknown": to the end of the parent), all
 * big-endian. [ebml] is the flat walk of one master's children; [webm] walks the EBML header and
 * the Segment into the Info and Tracks that name a file's timing and streams. A truncated file
 * ends the walk and keeps what was seen, as IsoBmff's box walk does.
 *
 * The bytes are a Series<Byte>, an element's payload is a slice of them, and every walk drains
 * from a SeriesBuffer into a Series.
 */

data class EbmlElement(val id: Long, val payload: Series<Byte>)

data class WebMTrack(val number: Long, val type: Long, val codecId: String, val codecName: String?)

data class WebMInfo(
    val docType: String?,
    /** TimecodeScale in nanoseconds; the default is a millisecond. */
    val timecodeScaleNs: Long,
    /** Duration in timecode units, as stored (multiply by the scale for nanoseconds). */
    val duration: Double?,
    val tracks: Series<WebMTrack>,
    /** The EBML header's and the Segment's elements, in file order. */
    val top: Series<EbmlElement>,
) {
    /** The duration in milliseconds, when the file gives one. */
    val durationMs: Double? get() = duration?.let { it * timecodeScaleNs / 1_000_000 }
}

// the ids this reads
val EBML_HEADER = 0x1A45DFA3L
val SEGMENT = 0x18538067L
val DOC_TYPE = 0x4282L
val INFO = 0x1549A966L
val TIMECODE_SCALE = 0x2AD7B1L
val DURATION = 0x4489L
val TRACKS = 0x1654AE6BL
val TRACK_ENTRY = 0xAEL
val TRACK_NUMBER = 0xD7L
val TRACK_TYPE = 0x83L
val CODEC_ID = 0x86L
val CODEC_NAME = 0x258688L

val MASTERS = _s[EBML_HEADER, SEGMENT, INFO, TRACKS, TRACK_ENTRY]

/** A vint: ([0] the value, [1] the length in bytes). [keepMarker] for ids, which keep their length bits. */
fun Series<Byte>.vint(at: Int, keepMarker: Boolean): Join<Long, Int>? {
    if (at >= size) return null
    val first = this[at].toInt() and 0xff
    if (first == 0) return null
    var length = 1
    while (length <= 8 && first and (0x80 ushr (length - 1)) == 0) length++
    if (length > 8 || at + length > size) return null
    var value = if (keepMarker) first.toLong() else (first and (0xff ushr length)).toLong()
    for (k in 1 until length) value = (value shl 8) or (this[at + k].toLong() and 0xff)
    return value j length
}

/** The all-ones size of a vint of [length] bytes: "unknown", to the end of the parent. */
fun unknownSize(length: Int): Long = (1L shl (7 * length)) - 1

/** The elements of the region [from, to), one level deep; a truncated element ends the walk. */
fun Series<Byte>.ebml(from: Int = 0, to: Int = size): Series<EbmlElement> {
    val out = SeriesBuffer<EbmlElement>()
    var at = from
    while (at < to) {
        val id = vint(at, keepMarker = true) ?: return out.drain()
        val sizeField = vint(at + id.b, keepMarker = false) ?: return out.drain()
        val payloadAt = at + id.b + sizeField.b
        val end = if (sizeField.a == unknownSize(sizeField.b)) to
        else minOf(to.toLong(), payloadAt + sizeField.a).toInt()
        if (end < payloadAt) return out.drain()
        out.append(EbmlElement(id.a, this[payloadAt until end]))
        at = end
    }
    return out.drain()
}

/** A big-endian unsigned integer of [length] bytes: a shift loop, not a Series wrapper. */
fun Series<Byte>.uint(from: Int, length: Int): Long {
    var v = 0L
    for (k in 0 until length) v = (v shl 8) or (this[from + k].toLong() and 0xff)
    return v
}

/** A big-endian IEEE float of 4 or 8 bytes, or null for any other length. */
fun Series<Byte>.float(from: Int, length: Int): Double? = when (length) {
    4 -> Float.fromBits(uint(from, 4).toInt()).toDouble()
    8 -> Double.fromBits(uint(from, 8))
    else -> null
}

/** The WebM/Matroska file's header, timing and tracks, or null when it does not start with the EBML header. */
fun Series<Byte>.webm(): WebMInfo? {
    val top = ebml()
    if (top.size == 0 || top[0].id != EBML_HEADER) return null
    val header = top[0].payload
    val docType = header.ebml().filter { it.id == DOC_TYPE }.firstOrNull()?.payload?.let { CharSeries(it.decodeUtf8()).asString() }
    var timecodeScaleNs = 1_000_000L
    var duration: Double? = null
    val tracks = SeriesBuffer<WebMTrack>()
    val segment = top.filter { it.id == SEGMENT }.firstOrNull()
    if (segment != null) {
        for (e in segment.payload.ebml()) {
            if (e.id == INFO) {
                for (i in e.payload.ebml()) {
                    if (i.id == TIMECODE_SCALE) timecodeScaleNs = i.payload.uint(0, i.payload.size)
                    if (i.id == DURATION) duration = i.payload.float(0, i.payload.size)
                }
            }
            if (e.id == TRACKS) {
                for (t in e.payload.ebml()) {
                    if (t.id != TRACK_ENTRY) continue
                    var number = 0L
                    var type = 0L
                    var codecId = ""
                    var codecName: String? = null
                    for (f in t.payload.ebml()) {
                        when (f.id) {
                            TRACK_NUMBER -> number = f.payload.uint(0, f.payload.size)
                            TRACK_TYPE -> type = f.payload.uint(0, f.payload.size)
                            CODEC_ID -> codecId = CharSeries(f.payload.decodeUtf8()).asString()
                            CODEC_NAME -> codecName = CharSeries(f.payload.decodeUtf8()).asString()
                        }
                    }
                    tracks.append(WebMTrack(number, type, codecId, codecName))
                }
            }
        }
    }
    return WebMInfo(docType, timecodeScaleNs, duration, tracks.drain(), top)
}

/** The ByteArray bridge. */
fun ByteArray.ebml(from: Int = 0, to: Int = size): Series<EbmlElement> = toSeries().ebml(from, to)
fun ByteArray.webm(): WebMInfo? = toSeries().webm()
