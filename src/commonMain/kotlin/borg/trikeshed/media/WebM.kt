package borg.trikeshed.media

/**
 * WebM/Matroska's container as a key: EBML, a tree of `[id:vint][size:vint][payload]`, the id's
 * marker kept and the size's stripped (all-ones is "unknown": to the end of the parent), all
 * big-endian. [ebml] is the flat walk of one master's children; [webm] walks the EBML header and
 * the Segment into the Info and Tracks that name a file's timing and streams. A truncated file
 * ends the walk and keeps what was seen, as IsoBmff's box walk does.
 */
data class EbmlElement(val id: Long, val payload: Int, val size: Int)

data class WebMTrack(val number: Long, val type: Long, val codecId: String, val codecName: String?)

data class WebMInfo(
    val docType: String?,
    /** TimecodeScale in nanoseconds; the default is a millisecond. */
    val timecodeScaleNs: Long,
    /** Duration in timecode units, as stored (multiply by the scale for nanoseconds). */
    val duration: Double?,
    val tracks: List<WebMTrack>,
    /** The EBML header's and the Segment's elements, in file order. */
    val top: List<EbmlElement>,
) {
    /** The duration in milliseconds, when the file gives one. */
    val durationMs: Double? get() = duration?.let { it * timecodeScaleNs / 1_000_000 }
}

// the ids this reads
private const val EBML_HEADER = 0x1A45DFA3L
private const val SEGMENT = 0x18538067L
private const val DOC_TYPE = 0x4282L
private const val INFO = 0x1549A966L
private const val TIMECODE_SCALE = 0x2AD7B1L
private const val DURATION = 0x4489L
private const val TRACKS = 0x1654AE6BL
private const val TRACK_ENTRY = 0xAEL
private const val TRACK_NUMBER = 0xD7L
private const val TRACK_TYPE = 0x83L
private const val CODEC_ID = 0x86L
private const val CODEC_NAME = 0x258688L

private val MASTERS = setOf(EBML_HEADER, SEGMENT, INFO, TRACKS, TRACK_ENTRY)

/** A vint: (value, length in bytes). [keepMarker] for ids, which keep their length bits. */
private fun ByteArray.vint(at: Int, keepMarker: Boolean): Pair<Long, Int>? {
    if (at >= size) return null
    val first = this[at].toInt() and 0xff
    if (first == 0) return null
    var length = 1
    while (length <= 8 && first and (0x80 ushr (length - 1)) == 0) length++
    if (length > 8 || at + length > size) return null
    var value = if (keepMarker) first.toLong() else (first and (0xff ushr length)).toLong()
    for (k in 1 until length) value = (value shl 8) or (this[at + k].toLong() and 0xff)
    return value to length
}

private fun unknownSize(length: Int): Long = (1L shl (7 * length)) - 1

/** The elements of the region [from, to), one level deep; a truncated element ends the walk. */
fun ByteArray.ebml(from: Int = 0, to: Int = size): List<EbmlElement> {
    val out = ArrayList<EbmlElement>()
    var at = from
    while (at < to) {
        val id = vint(at, keepMarker = true) ?: return out
        val sizeField = vint(at + id.second, keepMarker = false) ?: return out
        val payload = at + id.second + sizeField.second
        val end = if (sizeField.first == unknownSize(sizeField.second)) to
        else minOf(to.toLong(), payload + sizeField.first).toInt()
        if (end < payload) return out
        out += EbmlElement(id.first, payload, end - payload)
        at = end
    }
    return out
}

private fun ByteArray.uint(from: Int, length: Int): Long =
    (0 until length).fold(0L) { a, k -> (a shl 8) or (this[from + k].toLong() and 0xff) }

private fun ByteArray.float(from: Int, length: Int): Double? = when (length) {
    4 -> Float.fromBits(uint(from, 4).toInt()).toDouble()
    8 -> Double.fromBits(uint(from, 8))
    else -> null
}

private fun ByteArray.text(from: Int, length: Int): String = decodeToString(from, from + length)

/** The WebM/Matroska file's header, timing and tracks, or null when it does not start with the EBML header. */
fun ByteArray.webm(): WebMInfo? {
    val top = ebml()
    if (top.isEmpty() || top.first().id != EBML_HEADER) return null
    var docType: String? = null
    for (e in ebml(top.first().payload, top.first().payload + top.first().size)) {
        if (e.id == DOC_TYPE) docType = text(e.payload, e.size)
    }
    var timecodeScaleNs = 1_000_000L
    var duration: Double? = null
    val tracks = ArrayList<WebMTrack>()
    val segment = top.firstOrNull { it.id == SEGMENT }
    if (segment != null) {
        for (e in ebml(segment.payload, segment.payload + segment.size)) {
            if (e.id == INFO) {
                for (i in ebml(e.payload, e.payload + e.size)) {
                    if (i.id == TIMECODE_SCALE) timecodeScaleNs = uint(i.payload, i.size)
                    if (i.id == DURATION) duration = float(i.payload, i.size)
                }
            }
            if (e.id == TRACKS) {
                for (t in ebml(e.payload, e.payload + e.size)) {
                    if (t.id != TRACK_ENTRY) continue
                    var number = 0L
                    var type = 0L
                    var codecId = ""
                    var codecName: String? = null
                    for (f in ebml(t.payload, t.payload + t.size)) {
                        when (f.id) {
                            TRACK_NUMBER -> number = uint(f.payload, f.size)
                            TRACK_TYPE -> type = uint(f.payload, f.size)
                            CODEC_ID -> codecId = text(f.payload, f.size)
                            CODEC_NAME -> codecName = text(f.payload, f.size)
                        }
                    }
                    tracks += WebMTrack(number, type, codecId, codecName)
                }
            }
        }
    }
    return WebMInfo(docType, timecodeScaleNs, duration, tracks, top)
}
