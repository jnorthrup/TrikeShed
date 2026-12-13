package borg.trikeshed.genomics

/**
 * DNA's standard interchange formats as keys: FASTA (records of a `>` header and a sequence) and
 * FASTQ (four lines a record: `@` header, sequence, `+`, qualities).
 *
 * Both parse without checking, as the confix scanner does: a sequence line holds whatever it
 * holds (DNA, RNA, protein, ambiguity codes), whitespace inside it is dropped, and a record that
 * starts before its predecessor ends ends it. The header's first word is [id]; the rest is the
 * description.
 */
data class FastaRecord(val id: String, val description: String, val sequence: String) {
    val length: Int get() = sequence.length
    /** Guanine and cytosine, as a fraction of the sequence; 0 for an empty one. */
    val gc: Double
        get() = if (sequence.isEmpty()) 0.0
        else sequence.count { it == 'G' || it == 'C' || it == 'g' || it == 'c' }.toDouble() / sequence.length
}

data class FastqRecord(val id: String, val sequence: String, val quality: String) {
    /** The quality string is one character a base; a record that is not is [wellFormed] false. */
    val wellFormed: Boolean get() = sequence.length == quality.length
}

private fun header(line: String): Pair<String, String> {
    val body = line.drop(1).trim()
    val id = body.substringBefore(' ')
    return id to body.removePrefix(id).trim()
}

private fun sequenceOf(lines: List<String>): String =
    lines.joinToString("").filterNot { it == ' ' || it == '\t' || it == '\r' || it == '\n' }

/** FASTA records, in file order. */
fun String.fasta(): List<FastaRecord> {
    val out = ArrayList<FastaRecord>()
    var head: Pair<String, String>? = null
    val body = ArrayList<String>()
    fun flush() {
        val h = head ?: return
        out += FastaRecord(h.first, h.second, sequenceOf(body))
        body.clear()
    }
    for (line in lineSequence()) {
        if (line.startsWith(">")) { flush(); head = header(line) }
        else if (head != null && line.isNotBlank()) body += line
    }
    flush()
    return out
}

/** FASTQ records, in file order; a record cut short keeps what it has. */
fun String.fastq(): List<FastqRecord> {
    val out = ArrayList<FastqRecord>()
    val lines = lineSequence().filter { it.isNotEmpty() }.toList()
    var at = 0
    while (at + 1 < lines.size && lines[at].startsWith("@")) {
        val id = header(lines[at]).first
        val sequence = lines[at + 1].trim()
        val quality = if (at + 3 < lines.size && lines[at + 2].startsWith("+")) lines[at + 3].trim() else ""
        out += FastqRecord(id, sequence, quality)
        at += if (quality.isEmpty()) 2 else 4
    }
    return out
}

/** The reverse complement of DNA: A<->T, C<->G, IUPAC codes kept paired, anything else reversed as is. */
fun String.reverseComplement(): String = buildString(length) {
    val pairs = mapOf(
        'A' to 'T', 'T' to 'A', 'C' to 'G', 'G' to 'C', 'U' to 'A', 'N' to 'N',
        'R' to 'Y', 'Y' to 'R', 'K' to 'M', 'M' to 'K', 'S' to 'S', 'W' to 'W', 'B' to 'V', 'V' to 'B', 'D' to 'H', 'H' to 'D',
    )
    for (c in this@reverseComplement.reversed()) append(pairs[c.uppercaseChar()] ?: c)
}
