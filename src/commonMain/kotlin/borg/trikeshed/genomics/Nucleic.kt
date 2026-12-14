package borg.trikeshed.genomics

import borg.trikeshed.lib.*

/*
 * DNA's standard interchange formats as keys: FASTA (records of a `>` header and a sequence) and
 * FASTQ (four lines a record: `@` header, sequence, `+`, qualities).
 *
 * The text is a Series<Char> and every part of every result is a slice of it - headers, ids,
 * sequences and qualities are views, not copies. Lines come from the shared cursor helper
 * (SeriesCharExtensions.lines()), and the one place a sequence must be assembled (whitespace
 * dropped, lines joined) is drain-filled: room for the whole is reserved once and the written
 * count is adopted.
 *
 * Both parse without checking, as the confix scanner does: a sequence line holds whatever it
 * holds (DNA, RNA, protein, ambiguity codes), whitespace inside it is dropped, and a record that
 * starts before its predecessor ends ends it.
 */

/** The characters of [spans] with whitespace dropped, drained into room reserved for the whole. */
fun Chars.drainJoined(spans: Series<LineSpan>): Chars {
    var room = 0
    for (k in 0 until spans.size) room += spans[k].b - spans[k].a
    val into = CharArray(room)
    var written = 0
    for (span in spans.view) for (c in this[span.a until span.b].view) {
        if (c == ' ' || c == '\t' || c == '\r') continue
        into[written++] = c
    }
    return into.toSeries()[0 until written]
}

/** The first word of a header line (after its `>`/`@`) and the rest of it, both slices of [line]. */
fun Chars.headerWords(line: LineSpan): Join<Chars, Chars> {
    val body = this[(line.a + 1) until line.b].trim()
    var wordEnd = 0
    while (wordEnd < body.size && !body[wordEnd].isWhitespace()) wordEnd++
    return body[0 until wordEnd] j body[wordEnd until body.size].trim()
}

data class FastaRecord(val id: Chars, val description: Chars, val sequence: Chars) {
    val length: Int get() = sequence.size
    /** Guanine and cytosine, as a fraction of the sequence; 0 for an empty one. */
    val gc: Double
        get() = if (sequence.size == 0) 0.0
        else sequence.view.count { it == 'G' || it == 'C' || it == 'g' || it == 'c' }.toDouble() / sequence.size
}

data class FastqRecord(val id: Chars, val sequence: Chars, val quality: Chars) {
    /** The quality is one character a base; a record that is not has [wellFormed] false. */
    val wellFormed: Boolean get() = sequence.size == quality.size
}

/** FASTA records, in file order. */
fun Chars.fasta(): Series<FastaRecord> {
    val out = mutableListOf<FastaRecord>()
    val lines = lines()
    var head: Join<Chars, Chars>? = null
    val body = mutableListOf<LineSpan>()
    fun flush() {
        val h = head ?: return
        out += FastaRecord(h.a, h.b, drainJoined(body.toSeries()))
        body.clear()
    }
    for (line in lines.view) {
        if (line.b > line.a && this[line.a] == '>') {
            flush()
            head = headerWords(line)
        } else if (head != null && this[line.a until line.b].trim().size > 0) body += line
    }
    flush()
    return out.toSeries()
}

/** FASTQ records, in file order; a record cut short keeps what it has. */
fun Chars.fastq(): Series<FastqRecord> {
    val out = mutableListOf<FastqRecord>()
    val lines = lines().view.filter { it.b > it.a }.toList()
    var at = 0
    while (at + 1 < lines.size && lines[at].let { this[it.a] == '@' }) {
        val id = headerWords(lines[at]).a
        val sequence = this[lines[at + 1].a until lines[at + 1].b].trim()
        val quality = if (at + 3 < lines.size && lines[at + 2].let { this[it.a] == '+' })
            this[lines[at + 3].a until lines[at + 3].b].trim() else emptySeries()
        out += FastqRecord(id, sequence, quality)
        at += if (quality.size == 0) 2 else 4
    }
    return out.toSeries()
}

/** IUPAC complementation, the map as the `_m` literal of Joins. */
val COMPLEMENT = _m[
    'A' j 'T', 'T' j 'A', 'C' j 'G', 'G' j 'C', 'U' j 'A', 'N' j 'N',
    'R' j 'Y', 'Y' j 'R', 'K' j 'M', 'M' j 'K', 'S' j 'S', 'W' j 'W',
    'B' j 'V', 'V' j 'B', 'D' j 'H', 'H' j 'D',
]

/** The reverse complement of DNA: A<->T, C<->G, IUPAC codes kept paired, anything else reversed as is. */
fun Chars.reverseComplement(): Chars {
    val into = CharArray(size)
    var written = 0
    for (c in reversed().view) into[written++] = COMPLEMENT[c.uppercaseChar()] ?: c
    return into.toSeries()[0 until written]
}

/** The String bridges: the text as a char series, the result as a string at the stdlib boundary. */
fun String.fasta(): Series<FastaRecord> = toSeries().fasta()
fun String.fastq(): Series<FastqRecord> = toSeries().fastq()
fun String.reverseComplement(): String = toSeries().reverseComplement().view.joinToString("")
