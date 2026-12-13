package borg.trikeshed.media

/**
 * Opus as a key: Ogg's pages ("OggS", a header type, an 8-byte granule position, a stream serial,
 * a segment table whose lacing values sum to the payload) and the two headers of an Opus stream
 * in them - OpusHead (channels, pre-skip, input rate, gain, mapping family) and OpusTags. The
 * stream's length is its last granule position less the pre-skip, in 48 kHz samples. A truncated
 * page ends the walk and keeps what was seen, as IsoBmff's box walk does.
 */
data class OggPage(
    val offset: Int,
    val headerType: Int,
    val granule: Long,
    val serial: Long,
    val sequence: Long,
    val segments: Int,
    val payload: Int,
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

private fun ByteArray.u32le(i: Int): Long = (0 until 4).fold(0L) { a, k -> a or ((this[i + k].toLong() and 0xff) shl (8 * k)) }
private fun ByteArray.u64le(i: Int): Long = (0 until 8).fold(0L) { a, k -> a or ((this[i + k].toLong() and 0xff) shl (8 * k)) }

/** Every Ogg page, stops at the first truncated or non-Ogg bytes. */
fun ByteArray.oggPages(): List<OggPage> {
    val out = ArrayList<OggPage>()
    var at = 0
    while (size - at >= 27 && decodeToString(at, at + 4) == "OggS") {
        val segments = this[at + 26].toInt() and 0xff
        if (size - at < 27 + segments) break
        var payload = 0
        for (k in 0 until segments) payload += this[at + 27 + k].toInt() and 0xff
        if (size - at < 27 + segments + payload) break
        out += OggPage(
            offset = at,
            headerType = this[at + 5].toInt() and 0xff,
            granule = u64le(at + 6),
            serial = u32le(at + 14),
            sequence = u32le(at + 18),
            segments = segments,
            payload = payload,
        )
        at += 27 + segments + payload
    }
    return out
}

/** The Opus stream's headers and length, or null when the bytes are not an Ogg Opus stream. */
fun ByteArray.opus(): OpusInfo? {
    val pages = oggPages()
    if (pages.isEmpty()) return null
    val first = pages.first()
    val head = first.offset + 27 + first.segments
    if (first.payload < 19 || decodeToString(head, head + 8) != "OpusHead") return null
    val channels = this[head + 9].toInt() and 0xff
    val preSkip = (this[head + 10].toInt() and 0xff) or ((this[head + 11].toInt() and 0xff) shl 8)
    val rate = u32le(head + 12)
    val gain = ((this[head + 16].toInt() and 0xff) or ((this[head + 17].toInt() and 0xff) shl 8)).toShort().toInt()
    val family = this[head + 18].toInt() and 0xff
    val audio = pages.filter { it.serial == first.serial }
    return OpusInfo(channels, preSkip, rate, gain, family, first.serial, pages.size, audio.maxOf { it.granule })
}
