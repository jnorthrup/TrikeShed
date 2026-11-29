package borg.trikeshed.narsese

/**
 * A printed page read as separate streams from its word boxes (Tesseract TSV), never from a template:
 * the running head (first line, set apart from the body, a number at one end — recto and verso put
 * folio and section at opposite ends), the body, and the notes — the lines below the widest vertical
 * gap past which the type steps down. Notes are cut at their markers; lines above a page's first
 * marker continue the previous page's last note (the overflow of a long note into the next bottom
 * margin). Pixels that fail on a superscript are filled by sequence: an unread marker takes the ordinal
 * after the one before it. Across a book the heads teach the section sign, and a body line opening
 * with an OCR misreading of that sign (`$`, `§$`, `$8`) followed by the next numbers in sequence is
 * restored to the sign. A head's number that keeps its neighbours' offset is a folio, not a section, and a lost one
 * is read off them. The notes band takes in every small-set series above the widest gap — an author's lettered
 * notes (several to a column-set line) over a rule, an editor's numbered notes under it — and no note runs across the
 * rule. The margin number of an earlier edition's page break, in sequence, is lifted out of the body as a [Leaf].
 */
object PageStreams {
    class Line(val block: Int, val par: Int, val top: Int, val left: Int, val right: Int, val height: Int, val text: String) {
        val width get() = right - left
    }

    /** One page: its folio and head section as the head printed them, body and note lines in reading order. */
    class Page(val page: Int, val folio: String?, val headSection: String?, val head: String?, val body: List<Line>, val notes: List<Line>) {
        /** The text measure: the body's median line width. */
        val measure: Int get() = (body.ifEmpty { notes }).map { it.width }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
    }

    /**
     * A note fragment: [from] is the page the note began on; [continued] marks the overflow of a prior page's note.
     * [stream] is the measure the note is set to — a full-measure series and a column-set series (an author's
     * notes and an editor's) run side by side, and an overflow continues the open note of its own measure.
     */
    class Note(val page: Int, val folio: String?, val sections: String, val from: Int, val marker: String, val ordinal: Int, val continued: Boolean, val stream: Int, val text: String)

    /** The earlier edition's page [number] begins at body offset [at], on printed page [page]: its break stood mid-line, its number in the margin. */
    class Leaf(val number: Int, val at: Int, val page: Int)

    class Book(val body: String, val notes: List<Note>, val sign: String?, val anchors: List<DocumentAnchor> = emptyList(), val leaves: List<Leaf> = emptyList())

    /** The lines of a TSV page, in Tesseract's reading order; a line's height is its words' median. */
    fun lines(tsv: CharSequence): List<Line> {
        val out = ArrayList<Line>()
        var key = ""; var block = 0; var par = 0; var top = 0; var left = 0; var right = 0
        val words = StringBuilder(); val hs = ArrayList<Int>()
        fun flush() {
            if (words.isNotEmpty()) out.add(Line(block, par, top, left, right, hs.sorted()[hs.size / 2], words.toString()))
            words.setLength(0); hs.clear()
        }
        for (row in tsv.lineSequence()) {
            val c = row.split('\t')
            if (c.size < 12 || c[0] != "5") continue
            val text = c[11].trim()
            if (text.isEmpty()) continue
            val k = c[2] + "." + c[3] + "." + c[4]
            if (k != key) {
                flush(); key = k
                block = c[2].toInt(); par = c[3].toInt(); top = c[7].toInt(); left = c[6].toInt(); right = left + c[8].toInt()
            } else { top = minOf(top, c[7].toInt()); left = minOf(left, c[6].toInt()); right = maxOf(right, c[6].toInt() + c[8].toInt()) }
            if (words.isNotEmpty()) words.append(' ')
            words.append(text); hs.add(c[9].toInt())
        }
        flush()
        return out
    }

    private val sectionMark = Regex("^[^\\p{L}\\p{N}\\s]{1,3}$")
    /** A sign as a head prints it, or as OCR misreads it there (`§` → `8`, `S`, `$`). */
    private val headMark = Regex("^(?:[^\\p{L}\\p{N}\\s]{1,3}|[8S]{1,2})$")
    private fun median(xs: List<Int>) = if (xs.isEmpty()) 0 else xs.sorted()[xs.size / 2]

    fun page(page: Int, tsv: CharSequence): Page {
        // A scanner's edge speck (`———— =` a few pixels wide) is not a line; a rule or a row of asterisks is wide and stays.
        val all = lines(tsv).filter { l -> l.text.any(Char::isLetterOrDigit) || l.width >= 4 * l.height }
        if (all.isEmpty()) return Page(page, null, null, null, emptyList(), emptyList())
        val byTop = all.sortedBy { it.top }
        val gaps = (1 until byTop.size).map { byTop[it].top - (byTop[it - 1].top + byTop[it - 1].height) }
        val leading = median(gaps.filter { it > 0 }).coerceAtLeast(1)
        // The head: the topmost line, set apart by more than the leading, a number at one end.
        // A speck before the line (`” 65 BARON AND FEMME.`) is not a word of it.
        val first = byTop[0]
        val toks = first.text.split(' ').filter { it.isNotEmpty() }.dropWhile { t -> t.none(Char::isLetterOrDigit) }
        // A folio read with a speck in it (`33-4`) is still a number.
        fun num(t: String) = t.filter(Char::isDigit).takeIf { it.isNotEmpty() && t.length - it.length <= 1 && (it.length >= 2 || t.length == 1) }
        val numberedEnd = toks.isNotEmpty() && (num(toks.first()) != null || num(toks.last()) != null)
        // Set apart by more than the leading, or set in capitals: a running head, recto or verso.
        val caps = first.text.count(Char::isUpperCase) * 2 > first.text.count(Char::isLetter)
        // A head in capitals whose folio the scan lost (`i)`, `%7`, `OB`) still ends in a short stray token.
        val lostEnd = caps && toks.size >= 3 && (toks.first().length <= 3 || toks.last().length <= 3)
        val isHead = byTop.size > 1 && (numberedEnd || lostEnd) && (gaps[0] * 2 > 3 * leading || caps)
        var folio: String? = null; var section: String? = null
        if (isHead) {
            for ((i, t) in toks.withIndex()) num(t)?.let { n ->
                if (i > 0 && headMark.matches(toks[i - 1])) section = n
                else if (i == 0 || i == toks.lastIndex) folio = n
            }
        }
        val rest = if (isHead) all.filter { it !== first } else all
        // The notes band: below the widest gap past which the type steps down (median height < 90% above it),
        // under a body of at least five lines — a heading's few lines over a page of text is not a body over notes.
        val sorted = rest.sortedBy { it.top }
        fun gapAt(i: Int) = sorted[i].top - (sorted[i - 1].top + sorted[i - 1].height)
        var at = -1; var widest = 2 * leading
        for (i in 5 until sorted.size) {
            val gap = gapAt(i)
            if (gap <= widest) continue
            val above = median(sorted.subList(0, i).map { it.height }); val below = median(sorted.subList(i, sorted.size).map { it.height })
            if (below * 100 < above * 90) { at = i; widest = gap }
        }
        // The widest gap may be a rule between two note series: the band reaches up past each earlier gap whose lines
        // down to it are set small, as the lettered notes of an author stand over the rule and the editor's notes under it.
        if (at >= 0) for (j in at - 1 downTo 5) {
            if (gapAt(j) > 2 * leading && median(sorted.subList(j, at).map { it.height }) * 100 < median(sorted.subList(0, j).map { it.height }) * 90) at = j
        }
        val cut = if (at < 0) -1 else sorted[at].top
        val notes = if (cut < 0) emptyList() else rest.filter { it.top >= cut }
        return Page(page, folio, section, if (isHead) first.text else null, rest.filter { cut < 0 || it.top < cut }, notes)
    }

    /** A lettered note opening inside a line, set in columns after another note. */
    private val lettered = Regex("\\s\\(([a-z])\\)\\s")
    private fun ord(letters: String) = letters.fold(0) { a, c -> a * 26 + (c - 'a' + 1) }

    /** A note opening: `(a)`, `1`, `12.`, `(1)`, or a marker glyph the scan read in place of a superscript. */
    private val opening = Regex("^(\\(([a-z]{1,2})\\)|\\(?(\\d{1,3})[.)]?|([*†‡¹²³⁴⁵⁶⁷⁸⁹°’'?]))\\s+(.*)$")

    /** Body heading misread: one to three sign-like glyphs, a number, a closing mark. */
    private val misread = Regex("^([§\$S8]{1,3})\\s*(\\d{1,5})(?=[.,-])")

    /**
     * A head's number is a folio when it keeps the offset (printed page less its number) of a neighbouring head — an
     * ornament before it (`— 28`) does not make it a section; a head whose number the scan lost takes the folio both
     * neighbours agree on. A duplicated or skipped folio moves the offset, so only the nearest readable heads speak.
     */
    private fun foliate(pages: List<Page>): List<Page> {
        val off = pages.map { p -> (p.folio ?: p.headSection)?.toIntOrNull()?.let { p.page - it } }
        fun near(i: Int, d: Int): Int? {
            var j = i + d
            while (j in pages.indices && kotlin.math.abs(j - i) <= 4) { off[j]?.let { return it }; j += d }
            return null
        }
        return pages.mapIndexed { i, p ->
            val before = near(i, -1); val after = near(i, 1)
            when {
                off[i] != null && (off[i] == before || off[i] == after) && p.folio == null ->
                    Page(p.page, p.headSection, null, p.head, p.body, p.notes)
                off[i] == null && p.head != null && before != null && before == after ->
                    Page(p.page, (p.page - before).toString(), null, p.head, p.body, p.notes)
                else -> p
            }
        }
    }

    /** A number in the margin of a body line — the earlier edition's page break, which the printer marked mid-line — and the line without it. */
    private fun margin(text: String): Pair<Int, String>? {
        val t = text.split(' ')
        fun bare(s: String) = s.length in 1..4 && s.all(Char::isDigit)
        return when {
            t.size >= 4 && bare(t.last()) -> t.last().toInt() to t.dropLast(1).joinToString(" ")
            t.size >= 4 && bare(t.first()) && !t[1].first().isUpperCase() -> t.first().toInt() to t.drop(1).joinToString(" ")
            else -> null
        }
    }

    fun book(source: List<Page>): Book {
        val pages = foliate(source)
        // The sign the heads print before a section number, when they print one.
        val sign = pages.mapNotNull { p -> p.head?.takeIf { p.headSection != null }?.split(' ')?.let { t -> t.indices.firstOrNull { i -> i + 1 < t.size && sectionMark.matches(t[i]) && t[i + 1].all(Char::isDigit) }?.let { t[it] } } }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= 3 }?.key
        val body = StringBuilder(); val notes = ArrayList<Note>(); val anchors = ArrayList<DocumentAnchor>(); val leaves = ArrayList<Leaf>()
        var last = 0; var leaf = -1
        val open = HashMap<Int, Note>()
        // Marker sequences run on across pages; a note series restarting at 1 is always believed.
        var digit = 0; var letter = 0
        for (p in pages) {
            val first = last
            var par = -1; var block = -1
            for (l in p.body) {
                var text = l.text
                var broke = -1
                if (sign != null) misread.find(text)?.let { m ->
                    val n = m.groupValues[2].toInt()
                    // The printed sign is believed as read; a misreading only when its number is next in sequence.
                    if (m.groupValues[1] == sign || n in (last + 1)..(last + 25)) {
                        last = n
                        if (m.groupValues[1] != sign) text = sign + " " + text.substring(m.groupValues[0].lastIndexOf(m.groupValues[2]) + m.range.first)
                    }
                }
                // The earlier edition's page break: its number stands in the margin, believed only as the next in sequence
                // (or, when the scan lost one, within two of this page's folio).
                margin(text)?.let { (n, rest) ->
                    val folio = p.folio?.toIntOrNull()
                    if (n == leaf + 1 && leaf >= 0 || folio != null && n > leaf && n in folio..folio + 2) { leaf = n; broke = n; text = rest }
                }
                body.append(if (body.isEmpty()) "" else if (l.block != block || l.par != par) "\n\n" else "\n")
                val begin = body.length
                if (broke >= 0) leaves.add(Leaf(broke, begin, p.page))
                body.append(text)
                anchors.add(DocumentAnchor(begin, body.length, p.page, p.folio, p.headSection,
                    coordinates = listOf(l.left, l.top, l.width, l.height),
                    unresolved = listOfNotNull("table", "diagram", "folio".takeIf { p.folio == null }, "section".takeIf { p.headSection == null })))
                block = l.block; par = l.par
            }
            if (body.isNotEmpty()) body.append('\n')
            p.headSection?.toIntOrNull()?.let { if (it > last) last = it }
            val sections = listOfNotNull(p.headSection, if (last > first) last.toString() else null).distinct().joinToString("-")
            var ordinal = 0
            var cur: StringBuilder? = null; var mark = ""; var from = p.page; var cont = false; var wide = 0; var rows = 0; var byAuthor = false; var lastByAuthor = false
            val measure = p.measure
            // A fragment's measure is its widest line: full measure (0) spans most of the body's width, else a column's (1).
            // A one-line note decides nothing, so it keeps the measure of the fragment before it.
            var lastStream = 0
            fun close() {
                val c = cur ?: return
                val stream = if (measure <= 0 || rows < 2) lastStream else if (wide * 10 >= measure * 7) 0 else if (wide * 10 >= measure * 4) 1 else lastStream
                // An author's lettered notes and an editor's numbered notes are two series: an overflow runs on in its own.
                val key = stream * 2 + if (byAuthor) 1 else 0
                if (cont) open[key]?.let { o -> mark = o.marker; ordinal = o.ordinal; from = o.from }
                notes.add(Note(p.page, p.folio, sections, from, mark, ordinal, cont, stream, c.toString()).also { n -> open[key] = n })
                lastStream = stream; lastByAuthor = byAuthor
                cur = null
            }
            // A marker is believed only in sequence: a number is the next after the last (or 1, a page's
            // numbering restarting); a letter likewise. Otherwise the line opens with a citation's volume.
            // A rule between two note series leaves a gap past twice the notes' own leading between two blocks: no note runs
            // across it. A column-set line holds several lettered notes: it is cut at each next letter, and its width shared out.
            val nl = median((1 until p.notes.size).map { p.notes[it].top - (p.notes[it - 1].top + p.notes[it - 1].height) }.filter { it > 0 })
            val set = ArrayList<Line>(); val ruled = HashSet<Line>()
            var lt = letter
            for ((i, l) in p.notes.withIndex()) {
                val prev = p.notes.getOrNull(i - 1)
                val head = opening.find(l.text)?.groupValues?.get(2).orEmpty()
                if (head.isNotEmpty()) ord(head).let { if (it == 1 || it in (lt + 1)..(lt + 2)) lt = it }
                val cuts = arrayListOf(0); var at = 0
                while (true) {
                    val m = lettered.find(l.text, at) ?: break
                    at = m.range.last
                    if (ord(m.groupValues[1]) == lt + 1) { lt++; cuts.add(m.range.first + 1) }
                }
                cuts.add(l.text.length)
                for (k in 0 until cuts.size - 1) {
                    val x = l.left + l.width * cuts[k] / l.text.length
                    val piece = Line(l.block, l.par, l.top, x, x + l.width * (cuts[k + 1] - cuts[k]) / l.text.length, l.height, l.text.substring(cuts[k], cuts[k + 1]).trim())
                    set.add(piece)
                    if (k == 0 && prev != null && nl > 0 && l.block != prev.block && l.top - (prev.top + prev.height) > 2 * nl) ruled.add(piece)
                }
            }
            for (l in set) {
                if (l in ruled) { close(); lastByAuthor = false }
                val m = opening.find(l.text)
                val ltr = m?.groupValues?.get(2).orEmpty(); val dig = m?.groupValues?.get(3).orEmpty()
                val lv = ord(ltr)
                val dv = dig.toIntOrNull() ?: -1
                val inSequence = m != null && when {
                    // A superscript merged with a speck reads with an extra leading digit (`12` for `2`).
                    dig.isNotEmpty() -> dv == 1 || dv in (digit + 1)..(digit + 2) || dv in 10..99 && dv % 10 == digit + 1 && m!!.groupValues[1] == dig
                    ltr.isNotEmpty() -> lv == 1 || lv in (letter + 1)..(letter + 2)
                    else -> true
                }
                if (m != null && inSequence) {
                    close()
                    ordinal = when {
                        dig.isNotEmpty() -> (if (dv in (digit + 1)..(digit + 2) || dv == 1) dv else dv % 10).also { digit = it }
                        ltr.isNotEmpty() -> lv.also { letter = it }
                        else -> (digit + 1).also { digit = it }   // the pixels failed the superscript: the next in sequence
                    }
                    mark = m.groupValues[1]; from = p.page; cont = false; wide = l.width; rows = 1; byAuthor = ltr.isNotEmpty()
                    cur = StringBuilder(m.groupValues[5])
                } else if (cur == null) {
                    // Above the page's first marker: a prior page's open note of this measure runs on.
                    mark = ""; ordinal = 0; from = p.page; cont = true; wide = l.width; rows = 1; byAuthor = lastByAuthor
                    cur = StringBuilder(l.text)
                } else { cur!!.append(' ').append(l.text); wide = maxOf(wide, l.width); rows++ }
            }
            close()
        }
        return Book(body.toString(), notes, sign, anchors, leaves)
    }

    /** The notes as TSV rows, one fragment a row: page, folio, sections, from, marker, ordinal, continued, text. */
    fun notesTsv(notes: List<Note>): String = buildString {
        append("page\tfolio\tsections\tfrom\tmarker\tordinal\tcontinued\tstream\ttext\n")
        for (n in notes) append(n.page).append('\t').append(n.folio.orEmpty()).append('\t').append(n.sections).append('\t')
            .append(n.from).append('\t').append(n.marker).append('\t').append(n.ordinal).append('\t').append(if (n.continued) 1 else 0)
            .append('\t').append(n.stream).append('\t').append(n.text.replace('\t', ' ')).append('\n')
    }
}
