package borg.trikeshed.cli.htx

/** aria2's `--file-allocation`: how the output file gets its length before the first range lands in it. */
enum class Aria2FileAllocation(val switch: String) {
    /** Nothing: ranges land at their offsets and the file grows with holes. */
    NONE("none"),
    /** posix_fallocate where the file system takes it, else zeros written through (aria2's prealloc does the same). */
    PREALLOC("prealloc"),
    /** ftruncate to the length: a sparse file. */
    TRUNC("trunc"),
    /** posix_fallocate only. */
    FALLOC("falloc");

    companion object {
        fun of(switch: String): Aria2FileAllocation =
            entries.firstOrNull { it.switch == switch } ?: throw IllegalArgumentException("Invalid value for --file-allocation: $switch")
    }
}

/**
 * aria2's `.aria2` control file, version 1, big-endian: version (2 bytes, 1), extension (4, 0), info hash length
 * (4, 0 for HTTP), piece length (4), total length (8), upload length (8), bitfield length (4), the bitfield (a
 * piece's bit set, most significant bit first, once all its bytes are written), in-flight pieces (4, 0). aria2 reads
 * this file to resume `out` and removes it once the download completes; so does [HtxAria2Engine].
 */
class Aria2Control(val pieceLength: Int, val totalLength: Long, val bitfield: ByteArray) {
    val pieces: Int = ((totalLength + pieceLength - 1) / pieceLength).toInt()
    /** Bytes written so far into each piece; a piece's bit is set when this reaches its length. */
    val filled = IntArray(pieces)
    var have: Int = (0 until pieces).count { has(it) }

    init {
        require(pieceLength > 0 && totalLength >= 0) { "piece length $pieceLength, total length $totalLength" }
        require(bitfield.size == (pieces + 7) / 8) { "bitfield of ${bitfield.size} bytes for $pieces pieces" }
    }

    fun has(piece: Int): Boolean = bitfield[piece ushr 3].toInt() and (0x80 ushr (piece and 7)) != 0

    fun length(piece: Int): Int = minOf(pieceLength.toLong(), totalLength - piece.toLong() * pieceLength).toInt()

    /** [count] bytes written from [offset]: pieces they complete get their bit. */
    fun wrote(offset: Long, count: Int) {
        var at = offset
        val end = offset + count
        while (at < end) {
            val piece = (at / pieceLength).toInt()
            val pieceEnd = minOf(end, (piece + 1L) * pieceLength)
            if (!has(piece)) {
                filled[piece] += (pieceEnd - at).toInt()
                if (filled[piece] >= length(piece)) {
                    bitfield[piece ushr 3] = (bitfield[piece ushr 3].toInt() or (0x80 ushr (piece and 7))).toByte()
                    have++
                }
            }
            at = pieceEnd
        }
    }

    /** Runs of pieces not yet held, as byte ranges [from, until). */
    fun missing(): List<LongRange> {
        val runs = ArrayList<LongRange>()
        var piece = 0
        while (piece < pieces) {
            if (has(piece)) { piece++; continue }
            val first = piece
            while (piece < pieces && !has(piece)) piece++
            runs += first.toLong() * pieceLength until minOf(totalLength, piece.toLong() * pieceLength)
        }
        return runs
    }

    fun encode(): ByteArray {
        val out = ByteArray(2 + 4 + 4 + 4 + 8 + 8 + 4 + bitfield.size + 4)
        var at = 0
        fun put(value: Long, bytes: Int) { for (i in bytes - 1 downTo 0) out[at++] = (value ushr (8 * i)).toByte() }
        put(1, 2); put(0, 4); put(0, 4)
        put(pieceLength.toLong(), 4); put(totalLength, 8); put(0, 8)
        put(bitfield.size.toLong(), 4)
        bitfield.copyInto(out, at); at += bitfield.size
        put(0, 4)
        return out
    }

    companion object {
        /** aria2's default `--piece-length`. */
        const val PIECE_LENGTH = 1024 * 1024

        fun of(pieceLength: Int, totalLength: Long) =
            Aria2Control(pieceLength, totalLength, ByteArray(((totalLength + pieceLength - 1) / pieceLength + 7).toInt() / 8))

        /** A version 1 control file for an HTTP download; null for anything else (a torrent's, version 0, cut short). */
        fun decode(bytes: ByteArray): Aria2Control? {
            var at = 0
            fun take(count: Int): Long? {
                if (at + count > bytes.size) return null
                var value = 0L
                repeat(count) { value = (value shl 8) or (bytes[at++].toLong() and 0xFF) }
                return value
            }
            if (take(2) != 1L) return null
            take(4) ?: return null
            if (take(4) != 0L) return null
            val pieceLength = take(4)?.toInt() ?: return null
            val totalLength = take(8) ?: return null
            take(8) ?: return null
            val bitfieldLength = take(4)?.toInt() ?: return null
            if (pieceLength <= 0 || totalLength < 0 || at + bitfieldLength > bytes.size) return null
            if (bitfieldLength.toLong() != ((totalLength + pieceLength - 1) / pieceLength + 7) / 8) return null
            return Aria2Control(pieceLength, totalLength, bytes.copyOfRange(at, at + bitfieldLength))
        }
    }
}
