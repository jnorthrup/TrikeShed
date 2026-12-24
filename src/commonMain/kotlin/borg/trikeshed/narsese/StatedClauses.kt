package borg.trikeshed.narsese

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*
import borg.trikeshed.nlp.NlpDependency
import borg.trikeshed.nlp.NlpDocument
import borg.trikeshed.nlp.NlpSentence
import borg.trikeshed.nlp.NlpToken
import borg.trikeshed.parse.confix.LogicTerms
import borg.trikeshed.parse.confix.TermCode
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month

/** A place in a document: [begin] of the text named [text]. */
data class ClauseSource(val text: String, val begin: Int = 0)

/**
 * A main clause a text states, or states not to be so ([denied]). [name] is its head's token in its sentence, the term its
 * [atoms] are about; [quote] is the sentence, at `[begin, end)` of the document [text]. Its [kinds] are of its words, not of what
 * it states: they hold of a phrase wherever it stands, so they are no evidence from this clause. The [readers] are the parsers
 * that read it so, where more than one was asked.
 */
class StatedClause(val name: String, val denied: Boolean, val text: String, val begin: Int, val end: Int, val quote: String, val atoms: Series<TermCode>, val kinds: Series<TermCode>,
                   val readers: Set<String> = emptySet()) {
    /** The one place in one document it is read from, whichever parser reads it and however often the place is inspected. */
    val sentence: ClauseSource get() = ClauseSource(text, begin)
    fun by(readers: Set<String>, kinds: Series<TermCode> = this.kinds): StatedClause = StatedClause(name, denied, text, begin, end, quote, atoms, kinds, readers)
}

/**
 * What a parsed text states as fact, as ground atoms in the parser's own terms, for a lexicon of CLIF axioms to read:
 *
 *  - `(clause e c)`: `e` is a clause of the cause `c`, and `(stated e)` or `(denied e)`; `(planned e)` where it only was to be (the
 *    brief was to be filed by July 17); or, where another clause `f` that is stated says it, `(said e f)` or `(saidNot e f)`: what a court found is not the text's own word, and whose word it is and
 *    whether that counts is for the lexicon;
 *  - `(head e 'serve')`: the lemma of its head, and `(case e 'in')` that of a preposition the head stands under;
 *  - `(nsubj:pass e defendant)`, `(obl:with e process)`: each dependent of the head by its enhanced relation, as the phrase it
 *    heads; a full date is the phrase '2026-03-03', and a sum of money the phrase '$58,000';
 *  - `(dated e order order 'nmod:of' '2024-05-30')`: a date that hangs, however deep, under a phrase of the clause: that phrase,
 *    the one the date hangs on, and by which relation;
 *  - `(hangs e p 'nmod:from' q)`: a phrase `q` that hangs on a phrase `p` of the clause, where the parser may as well have hung it
 *    on the head (embezzled $58,000 from Haskel);
 *  - `(cites e)`: the clause's own words name a case, Peeler v. Luther;
 *  - `(xcomp e f)`: a clause the head governs, and `(acl e f)`: one that says what its object is or is to do (an order denying the
 *    motion, a motion to dismiss), each with atoms of its own but neither stated nor denied;
 *  - `(mentioned m)`: not a clause but a phrase of the text with a day of its own, `(dated m p p r d)`, and every word it stands
 *    under, near or far, with the relation next below that word, `(under m 'pay' 'obl:in')`: our August 5, 1998 opinion, the
 *    hearing on January 26. A definite phrase takes the thing for granted wherever it stands, in a reported or a conditional
 *    clause too, but not in a citation;
 *  - of the phrases themselves, `(noun "decree of court" 'decree')` the head noun, whose kind the phrase is, `(nmod:for p q)` or
 *    `(nmod:poss p q)` the phrase that completes it, `(compound q 'summary')` or `(amod q 'new')` what qualifies it, and `(ner King 'PERSON')` where the
 *    parser tags it as a named entity.
 *
 * A clause has a subject: a citation (`See Smith v. Clay`) or a heading states nothing, but a sentence a heading has run into is
 * still read. The main clause of a sentence is stated, its `and`/`but` conjuncts and, in a narrative of the past, the clause it
 * came `after` or `when` and the relative clause that tells more of one thing in it (a motion which the court granted, an
 * affidavit filed April 30, whose noun is then what was filed). A condition or a reported clause is not the text's own assertion,
 * but a participle that tells which one is meant (the hearing held on April 29, a brief filed October 31, 2005) is, wherever its
 * noun stands.
 *
 * A run of conjoined clauses stands or falls on its own words and those of a condition on it, by
 * [NormClauses.maySupplyPositivePremise]; the words of a clause it merely holds, of a quoted title, and of a quotation that only
 * describes something in it, are not its own. Beyond
 * that filter these are read by their attachment: a negator on a stated clause's head, or a `no` on its subject or object,
 * denies that clause; a verb of [reporting] that governs no clause reports nothing, it is the act itself (a party appears, a
 * court denies a motion); an `or` below the clause's own subject and object leaves the act certain (a motion to alter or amend);
 * a relative pronoun and its preposition only open a clause; and the month of May is a date.
 */
object StatedClauses {
    /**
     * What the [readings] of one text state, each a parser's name and its parse over the same tokens. A clause two of them state
     * alike is one clause; what the second states otherwise, or alone, is its own clause named under that parser, so no clause
     * is ever put together from the halves of two parses.
     */
    fun read(readings: Series<Join<String, NlpDocument>>, source: String, cause: String, terms: LogicTerms, at: ClauseSource = ClauseSource(source)): Series<StatedClause> {
        val out = LinkedHashMap<String, StatedClause>()
        for ((i, reading) in readings.view.withIndex()) {
            val (reader, doc) = reading
            val stated = read(doc, source, cause, terms, at)
            val apart = if (i == 0) stated else read(doc, "$source/$reader", cause, terms, at)
            for (k in 0 until stated.size) {
                val met = out[stated[k].name]
                val alike = met != null && met.denied == stated[k].denied && met.atoms.view.toSet() == stated[k].atoms.view.toSet()
                if (met != null && alike) out[met.name] = met.by(met.readers + reader, (met.kinds.view + stated[k].kinds.view).toSet().toList().toSeries())
                else out[apart[k].name] = apart[k].by(_s[reader])
            }
        }
        return out.values.toList().toSeries()
    }

    val negators = _s["not", "never", "no", "n't"]
    val conjoined = _s["conj:and", "conj:but"]
    val reporting = _s["say", "claim", "allege", "suggest", "report", "assert", "argue", "deny", "dispute", "appear"]
    /** The words that make what they open a condition or a time on the clause they stand under. */
    val conditions = _s["if", "unless", "until", "when", "whenever", "before", "after", "whether", "assuming", "provided"]
    /** The word between the parties of a case that is named. */
    val versus = _s["v.", "vs."]
    /** The words a citation opens with. */
    val signals = _s["see", "cf.", "accord", "compare", "e.g."]
    /** Determiners of no one thing: what is said of `any motion` tells of no motion. */
    val general = _s["any", "every", "each", "no", "either", "neither", "whatever", "whichever"]
    /** Relations that hold no phrase of the clause: its function words, and the attachments read on their own. */
    val closed = _s["punct", "det", "aux", "aux:pass", "cc", "cc:preconj", "mark", "advmod", "neg", "ref", "discourse", "expl", "root", "cop", "case"]

    /** The clauses [doc] states of [cause], named under [source]; [doc] is the text that stands [at] a place of its document. */
    fun read(doc: NlpDocument, source: String, cause: String, terms: LogicTerms, at: ClauseSource = ClauseSource(source)): Series<StatedClause> {
        val out = SeriesBuffer<StatedClause>()
        for (sentence in doc.sentences.view) for (clause in clauses(doc, sentence, source, cause, terms, at).view) out += clause
        return out.drain()
    }

    /**
     * The full dates of [sentence], each under the token of it that the others hang on: the month in one parser, the day in
     * another. One that closes a parenthesis with no verb in it, or after a case is named, dates a citation: (Tenn. Ct. App. May 19,
     * 1987), (appeal denied March 15, 2010).
     */
    fun dates(sentence: NlpSentence): Map<Int, LocalDate> {
        val out = HashMap<Int, LocalDate>()
        val tokens = sentence.tokens
        for (i in 0 until tokens.size) {
            val month = Month.entries.firstOrNull { it.name.equals(tokens[i].word, ignoreCase = true) } ?: continue
            val rest = (i + 1 until minOf(i + 4, tokens.size)).filter { tokens[it].word != "," }
            // "August 7,1989" is one token after the month, and "May 2, 1990.2" has a footnote's number run into the year.
            val written = rest.joinToString(" ") { tokens[it].word }.let { DAY_YEAR.find(it) } ?: continue
            val (day, year) = written.destructured
            val first = LocalDate(year.toInt(), month, 1)
            val date = LocalDate.fromEpochDays(first.toEpochDays() + day.toInt() - 1).takeIf { it.month == month } ?: continue
            val weekday = _l[1, 2].firstOrNull { back -> i >= back && DayOfWeek.entries.any { it.name.equals(tokens[i - back].word, ignoreCase = true) } } ?: 0
            val last = rest[if (' ' in written.value) 1 else 0]
            if (last + 1 < tokens.size && tokens[last + 1].word == ")" && ((i - 1 downTo 0).takeWhile { tokens[it].word != "(" }.none { tokens[it].tag.startsWith("VB") } ||
                (0 until i).none { tokens[it].word == "(" } || (0 until i).any { tokens[it].word in versus })) continue
            val span = tokens[i - weekday].index..tokens[last].index
            out[span.firstOrNull { at -> sentence.dependencies.view.any { it.dependent == at && it.governor !in span } } ?: tokens[i].index] = date
        }
        return out
    }

    /** The sums of money of [sentence], as written, each under the token of it that the others hang on. */
    fun sums(sentence: NlpSentence): Map<Int, String> {
        val out = HashMap<Int, String>()
        val tokens = sentence.tokens
        for (i in 0 until tokens.size - 1) if (tokens[i].word == "$" && tokens[i + 1].word[0].isDigit()) {
            val last = if (i + 2 < tokens.size && tokens[i + 2].lemma.lowercase() in _s["thousand", "million", "billion"]) i + 2 else i + 1
            val span = tokens[i].index..tokens[last].index
            out[span.firstOrNull { at -> sentence.dependencies.view.any { it.dependent == at && it.governor !in span } } ?: tokens[i].index] =
                "$" + (i + 1..last).joinToString(" ") { tokens[it].word }
        }
        return out
    }

    fun clauses(doc: NlpDocument, sentence: NlpSentence, source: String, cause: String, terms: LogicTerms, at: ClauseSource = ClauseSource(source)): Series<StatedClause> {
        val tokens = sentence.tokens.view.associateBy { it.index }
        val edges = sentence.dependencies.view.toList().filter { it.governorCopy == 0 && it.dependentCopy == 0 }
        val dates = dates(sentence)
        val sums = sums(sentence)
        /** "on or before July 17", "on or after": a bound and not the day, whichever of the two words the parser hangs. */
        val bounds = dates.keys.mapNotNull { head ->
            var at = head
            while (tokens[at]?.word?.let { w -> w == "," || w[0].isDigit() || Month.entries.any { it.name.equals(w, ignoreCase = true) } || DayOfWeek.entries.any { it.name.equals(w, ignoreCase = true) } } == true) at--
            tokens[at]?.lemma?.lowercase()?.takeIf { it in _s["before", "after"] && tokens[at - 1]?.lemma?.lowercase() == "or" }?.let { head to it }
        }.toMap()
        fun relation(edge: NlpDependency) = edge.relation.lowercase().let { r -> bounds[edge.dependent]?.let { "${r.substringBefore(':')}:$it" } ?: r }
        fun under(head: Int) = edges.filter { it.governor == head }
        fun lemma(index: Int): String? = tokens[index]?.lemma?.lowercase()
        fun predicate(t: NlpToken) = t.tag.startsWith("VB") || under(t.index).any { relation(it) == "cop" }
        /** The noun a bare participle tells of: an affidavit filed April 30. */
        val told = edges.filter { edge -> relation(edge) == "acl" && tokens[edge.dependent]?.tag == "VBN" && under(edge.dependent).none { relation(it) in _s["aux", "aux:pass", "mark"] || relation(it).startsWith("nsubj") } }
            .associate { it.dependent to it.governor }
        fun clausal(index: Int) = index in told || tokens[index]?.let { predicate(it) && under(index).any { edge -> relation(edge).startsWith("nsubj") } } == true

        /** The tense is on the auxiliary or copula where there is one: "was served", "did not answer". */
        fun past(index: Int) = index in told || (under(index).firstOrNull { relation(it) in _s["aux", "aux:pass", "cop"] }?.dependent ?: index).let { tokens[it]?.tag == "VBD" }

        val read = HashSet<Int>()
        /** [index] and what is stated with it: its conjuncts and, of the past, what it came after. */
        fun heads(index: Int, into: LinkedHashSet<Int> = LinkedHashSet()): LinkedHashSet<Int> {
            if (!clausal(index) || !into.add(index)) return into
            for (edge in under(index)) when {
                relation(edge) in conjoined -> heads(edge.dependent, into)
                relation(edge).startsWith("advcl") && past(index) && past(edge.dependent) -> {
                    val mark = under(edge.dependent).firstOrNull { relation(it) in _s["mark", "advmod"] && lemma(it.dependent) in _s["after", "when"] }
                    if (mark != null) { read.add(mark.dependent); heads(edge.dependent, into) }
                }
                // "after the hearing", "before trial": a time, not a condition.
                relation(edge).startsWith("obl") && past(index) -> for (case in under(edge.dependent))
                    if (relation(case) == "case" && lemma(case.dependent) in _s["after", "before"]) read.add(case.dependent)
            }
            return into
        }

        /** Whether the clause under [edge] is only held by the one above it, so that its words say nothing of that one. */
        fun held(edge: NlpDependency): Boolean = relation(edge).let { r ->
            r.startsWith("acl") || r == "ccomp" ||
                r.startsWith("advcl") && under(edge.dependent).filter { relation(it) in _s["mark", "advmod", "case"] }.mapNotNull { lemma(it.dependent) }.filter { it in conditions }.let { marks ->
                    // "after hearing testimony", "two days after TRW filed its answer": a time, not a condition.
                    marks.all { it == "after" && past(edge.dependent) || it in _s["after", "before"] && tokens[edge.dependent]?.tag == "VBG" } } ||
                // "filed a motion to alter or amend", "ordered him to pay or leave": what the object is to do; "failed to answer" is the subject's own.
                // Its conjunct is held with it, though the parser gives that one no subject.
                r == "xcomp" && under(edge.governor).filter { relation(it).startsWith("nsubj") }.map { it.dependent }.let { own ->
                    fun others(index: Int) = under(index).any { relation(it) == "nsubj:xsubj" && it.dependent !in own }
                    others(edge.dependent) || under(edge.dependent).none { relation(it) == "nsubj:xsubj" } &&
                        edges.any { it.dependent == edge.dependent && relation(it).startsWith("conj") && others(it.governor) } }
        }

        /** The words of a run of clauses: its own, and those of a condition on it. */
        fun words(run: Set<Int>): Set<Int> {
            val out = HashSet<Int>()
            val open = ArrayDeque(run)
            while (open.isNotEmpty()) {
                val at = open.removeLast()
                if (out.add(at)) for (edge in under(at)) if (!held(edge)) open.add(edge.dependent)
            }
            return out
        }

        // A quoted title or phrase, which holds no finite verb, is one of the text's own words.
        val marks = tokens.values.filter { it.word in _s["\"", "“", "”", "``", "''"] }.sortedBy { it.index }
        for (pair in marks.chunked(2)) if (pair.size == 2) (pair[0].index..pair[1].index).let { inside ->
            if (inside.none { tokens[it]?.tag in _s["VBD", "VBZ", "VBP", "MD"] }) read.addAll(inside)
        }
        // "May 1", without a year, is no date to count from, but the month is no modal either.
        for (t in tokens.values) if (t.index in dates || t.ner == "DATE" && t.tag == "NNP") read.add(t.index)
        // "on or before July 17", "on or about June 15": one preposition of a time.
        for (t in tokens.values) if (t.lemma == "or" && tokens[t.index - 1]?.tag == "IN" && tokens[t.index + 1]?.tag in _s["IN", "RB"]) read.addAll(t.index - 1..t.index + 1)
        for (edge in edges) if (relation(edge) == "ref") { read.add(edge.dependent); if (edges.any { it.dependent == edge.dependent - 1 && relation(it) == "case" }) read.add(edge.dependent - 1) }

        val denied = HashSet<Int>()
        val stated = LinkedHashSet<Int>()
        /** "was to be filed": what was to be is not told to have been. */
        fun planned(index: Int) = index !in told && under(index).any { relation(it) == "mark" && lemma(it.dependent) == "to" }
        /** The clause that says each clause the text only passes on. */
        val sayers = HashMap<Int, Int>()
        /** State the run of clauses that [index] opens, if its words let it, what its relative clauses tell, and what it says; on the word of [sayer], where that is not the text itself. */
        fun state(index: Int, sayer: Int? = null) {
            val run = heads(index)
            if (run.isEmpty() || run.any { it in stated }) return
            val own = HashSet<Int>()
            // A negator belongs to the clause it denies: on its head, or as the determiner of its subject or object.
            // "answered “No”" denies nothing of the answering: the word is what was answered.
            for (edge in edges) if (lemma(edge.dependent) in negators && relation(edge) !in _s["obj", "ccomp", "discourse", "dep"]) {
                val at = if (relation(edge) != "det") edge.governor
                    else edges.firstOrNull { it.dependent == edge.governor && it.governor in run && relation(it) in _s["nsubj", "nsubj:pass", "obj"] }?.governor
                if (at != null && at in run) { denied.add(at); own.add(edge.dependent) }
            }
            // "could not find" did not find: inability denies the act as plainly as a past tense does.
            for (edge in edges) if (edge.governor in denied && relation(edge) == "aux" && lemma(edge.dependent) in _s["can", "could"]) own.add(edge.dependent)
            val governed = run + run.flatMap { h -> under(h).filter { relation(it) == "xcomp" }.map { it.dependent } }
            for (t in tokens.values) if (t.lemma.lowercase() in reporting && (t.tag.startsWith("NN") || t.index in governed && under(t.index).let { its ->
                    its.none { relation(it) in _s["ccomp", "parataxis"] } && (its.none { relation(it) == "xcomp" } || its.any { relation(it) == "obj" }) })) own.add(t.index)
            // "a motion to alter or amend": what the clause's own subject or object may be is open, what stands below them is not.
            val core = run + run.flatMap { h -> under(h).filter { relation(it) in _s["nsubj", "nsubj:pass", "obj"] }.map { it.dependent } }
            // "a class action on behalf of “residents who have been misled”": quoted words that only describe are not the clause's own.
            for (pair in marks.chunked(2)) if (pair.size == 2) (pair[0].index..pair[1].index).let { inside -> if (core.none { it in inside }) own.addAll(inside) }
            for (edge in edges) if (relation(edge) == "cc" && lemma(edge.dependent) == "or" &&
                edges.none { it.dependent == edge.governor && relation(it).startsWith("conj") && it.governor in core }) own.add(edge.dependent)
            val words = words(run)
            // "According to the complaint, Dexter had a vicious nature": the complaint's word, not the text's.
            if (words.any { tokens[it]?.word.equals("according", ignoreCase = true) && tokens[it + 1]?.word == "to" }) return
            if (!NormClauses.maySupplyPositivePremise(doc, sentence, pastTense = true, read = read + own + (tokens.keys - words))) return
            stated.addAll(run)
            if (sayer != null) { run.associateWithTo(sayers) { sayer }; return }
            for (head in run) if (head !in denied) for (edge in under(head)) if (relation(edge) == "ccomp" && past(edge.dependent)) state(edge.dependent, head)
            // "The matter was tried in May, closing arguments were heard in June": a main clause beside the first.
            for (head in run) for (edge in under(head)) if (relation(edge) == "parataxis" && past(edge.dependent) && lemma(edge.dependent) !in reporting) state(edge.dependent)
            for (edge in edges) if ((relation(edge) == "acl:relcl" || edge.dependent in told) && edge.governor in words && past(edge.dependent) && run.all { past(it) && it !in denied } &&
                under(edge.governor).none { relation(it) == "det" && lemma(it.dependent) in general }) state(edge.dependent)
        }
        for (edge in edges) if (edge.governor == 0) {
            if (tokens[edge.dependent]?.let(::predicate) == true) state(edge.dependent)
            // A heading or a page number run into the sentence leaves its clause under the heading's own noun.
            else for (run in under(edge.dependent)) if (relation(run) in _s["dep", "parataxis"]) state(run.dependent)
        }
        /** Whether a case is named here: what the sentence speaks of may be that one's. */
        val caseNamed = tokens.values.any { it.word in versus }
        /** Whether the noun at [index] is a definite one, whose being the text takes for granted: the hearing, this order, our opinion. */
        fun definite(index: Int): Boolean = under(index).any { relation(it) == "det" && lemma(it.dependent) in _s["the", "this", "that"] || relation(it) == "nmod:poss" } ||
            under(index).none { relation(it) in _s["det", "nummod"] } && tokens[index]?.tag == "NN"
        /** Whether the text speaks of one thing at [index], though it says a: a full date, before it or on what befell it, picks it out. */
        fun dated(index: Int): Boolean = !caseNamed && under(index).none { relation(it) == "det" && lemma(it.dependent) in general }
        for ((participle, noun) in told) if (participle !in stated && (definite(noun) || under(participle).any { it.dependent in dates } && dated(noun))) state(participle)

        /** A named entity keeps its own spelling: the party King is not the king. */
        fun word(t: NlpToken): String = sums[t.index] ?: if (t.ner in entities) t.word else t.lemma.lowercase()
        fun phrase(t: NlpToken, complement: Boolean = true): String? {
            val (of, `for`) = _l["of", "for"].map { by -> if (!complement) null else under(t.index).firstOrNull { relation(it) == "nmod:$by" && it.dependent !in dates }
                ?.let { tokens[it.dependent] }?.let { phrase(it, false) }?.let { "$by $it" } }
            if (!t.tag.startsWith("NN")) return of?.removePrefix("of ")
            val before = under(t.index).filter { it.dependent < t.index && it.dependent !in dates && relation(it) in _s["compound", "amod", "nmod:poss"] }.mapNotNull { tokens[it.dependent] }
                .filter { !it.tag.startsWith("PRP") && it.lemma.lowercase() !in _s["such", "said", "same", "mr.", "mrs.", "ms.", "dr."] }.sortedBy { it.index }
            val name = under(t.index).filter { it.dependent > t.index && it.dependent !in dates && relation(it) == "flat" }.mapNotNull { tokens[it.dependent] }.sortedBy { it.index }
            return (before.map(::word) + word(t) + name.map(::word) + listOfNotNull(of, `for`)).joinToString(" ")
        }
        fun named(index: Int): TermCode? = (dates[index]?.toString() ?: sums[index])?.let(terms::literal) ?: tokens[index]?.let { phrase(it) }?.let(terms::name)
        fun kinds(index: Int, into: SeriesBuffer<TermCode>) {
            val t = tokens.getValue(index); val p = named(index) ?: return
            if (index in dates || index in sums) { into += terms.list(_a[terms.name("ner"), p, terms.literal(if (index in dates) "DATE" else "MONEY")]); return }
            if (t.tag.startsWith("NN")) into += terms.list(_a[terms.name("noun"), p, terms.literal(t.lemma.lowercase())])
            if (t.ner in entities) into += terms.list(_a[terms.name("ner"), p, terms.literal(t.ner)])
            for (edge in under(index)) if (edge.dependent !in dates) when (val r = relation(edge)) {
                "compound", "amod", "nmod:desc" -> into += terms.list(_a[terms.name(r), p, terms.literal(tokens.getValue(edge.dependent).lemma.lowercase())])
                "nmod:of", "nmod:for", "nmod:poss" -> tokens[edge.dependent]?.let { phrase(it, false) }?.let(terms::name)?.takeIf { it != p }?.let { q ->
                    into += terms.list(_a[terms.name(r), p, q])
                    into += terms.list(_a[terms.name("noun"), q, terms.literal(lemma(edge.dependent)!!)])
                    tokens[edge.dependent]?.ner?.takeIf { it in entities }?.let { into += terms.list(_a[terms.name("ner"), q, terms.literal(it)]) }
                    for (own in under(edge.dependent)) if (relation(own) in _s["compound", "amod"] && own.dependent !in dates)
                        into += terms.list(_a[terms.name(relation(own)), q, terms.literal(lemma(own.dependent)!!)])
                }
            }
        }
        fun name(head: Int) = "$source#${sentence.index}.$head"
        fun date(e: TermCode, of: TermCode, index: Int, relation: String, date: Int, into: SeriesBuffer<TermCode>, kinds: SeriesBuffer<TermCode>) {
            into += terms.list(_a[terms.name("dated"), e, of, named(index) ?: return, terms.literal(relation), named(date)!!])
            kinds(index, kinds); kinds(date, kinds)
        }
        /** The dates under the phrase at [index] of the argument [of], however deep, each with the phrase it hangs on. */
        fun dated(e: TermCode, of: TermCode, index: Int, into: SeriesBuffer<TermCode>, kinds: SeriesBuffer<TermCode>, seen: MutableSet<Int> = HashSet()) {
            if (seen.add(index)) for (edge in under(index)) relation(edge).let { r ->
                if (r.startsWith("nmod") || r == "compound" || r == "appos") {
                    if (edge.dependent in dates) date(e, of, index, r, edge.dependent, into, kinds) else dated(e, of, edge.dependent, into, kinds, seen)
                // "a hearing on the motion to alter on August 19": nobody moves to alter on a day; it is the phrase's own.
                } else if (r == "acl:to") for (at in under(edge.dependent)) if (at.dependent in dates) date(e, of, index, relation(at), at.dependent, into, kinds)
            }
        }
        fun atoms(head: Int, seen: MutableSet<Int>, into: SeriesBuffer<TermCode>, kinds: SeriesBuffer<TermCode>) {
            if (!seen.add(head)) return
            val e = terms.name(name(head))
            into += terms.list(_a[terms.name("clause"), e, terms.name(cause)])
            into += terms.list(_a[terms.name("head"), e, terms.literal(lemma(head)!!)])
            if (words(setOf(head)).any { tokens[it]?.word in versus }) into += terms.list(_a[terms.name("cites"), e])
            told[head]?.let { noun -> named(noun)?.let { into += terms.list(_a[terms.name("nsubj:pass"), e, it]); kinds(noun, kinds) } }
            for (edge in under(head)) {
                val dependent = tokens[edge.dependent] ?: continue
                val relation = relation(edge)
                when {
                    relation == "case" -> into += terms.list(_a[terms.name(relation), e, terms.literal(dependent.lemma.lowercase())])
                    relation in closed || relation.startsWith("conj") || relation.startsWith("advcl") || relation.startsWith("acl") -> Unit
                    relation == "xcomp" && predicate(dependent) -> {
                        into += terms.list(_a[terms.name(relation), e, terms.name(name(dependent.index))])
                        atoms(dependent.index, seen, into, kinds)
                    }
                    else -> named(dependent.index)?.let {
                        into += terms.list(_a[terms.name(relation), e, it])
                        kinds(dependent.index, kinds)
                        if (dependent.index !in dates) dated(e, it, dependent.index, into, kinds)
                        for (of in under(dependent.index)) if (relation(of).startsWith("nmod:") && (relation(of) !in _s["nmod:of", "nmod:for", "nmod:poss"] || of.dependent in sums) && of.dependent !in dates)
                            named(of.dependent)?.let { q -> into += terms.list(_a[terms.name("hangs"), e, it, terms.literal(relation(of)), q]); kinds(of.dependent, kinds) }
                        if (relation == "obj" || relation == "nsubj:pass") for (of in under(dependent.index)) if (relation(of) in _s["acl", "acl:to"] && of.dependent !in told && tokens[of.dependent]?.let(::predicate) == true) {
                            into += terms.list(_a[terms.name("acl"), e, terms.name(name(of.dependent))])
                            atoms(of.dependent, seen, into, kinds)
                        }
                    }
                }
            }
        }
        val quote = doc.text.substring(sentence.begin, sentence.end)
        val all = stated.toList()
        val mentions = SeriesBuffer<StatedClause>()
        val cited = tokens.values.minByOrNull { it.index }?.word?.lowercase() in signals
        for ((date, _) in dates) for (edge in edges) if (edge.dependent == date && !cited) {
            val r = relation(edge)
            if (tokens[edge.governor]?.tag?.startsWith("NN") != true || edge.governor in dates || !(r.startsWith("nmod") || r == "compound") || !definite(edge.governor) && !(r == "compound" && dated(edge.governor))) continue
            val e = terms.name(name(edge.governor)); val p = named(edge.governor) ?: continue
            val into = SeriesBuffer<TermCode>(); val kinds = SeriesBuffer<TermCode>()
            into += terms.list(_a[terms.name("mentioned"), e]); into += terms.list(_a[terms.name("clause"), e, terms.name(cause)])
            into += terms.list(_a[terms.name("dated"), e, p, p, terms.literal(r), named(date)!!])
            val above = HashSet<Int>(); val climb = ArrayDeque(_l[edge.governor])
            while (climb.isNotEmpty()) { val at = climb.removeLast(); for (over in edges) if (over.dependent == at && over.governor != 0) {
                into += terms.list(_a[terms.name("under"), e, terms.literal(lemma(over.governor)!!), terms.literal(relation(over))])
                if (above.add(over.governor)) climb.add(over.governor)
            } }
            kinds(edge.governor, kinds); kinds(date, kinds)
            mentions += StatedClause(name(edge.governor), false, at.text, at.begin + sentence.begin, at.begin + sentence.end, quote, into.drain(), kinds.drain())
        }
        val named = mentions.drain()
        return (all.size + named.size) j { i: Int -> if (i >= all.size) named[i - all.size] else {
            val into = SeriesBuffer<TermCode>()
            val kinds = SeriesBuffer<TermCode>()
            val sayer = sayers[all[i]]
            into += if (sayer == null) terms.list(_a[terms.name(if (planned(all[i])) "planned" else if (all[i] in denied) "denied" else "stated"), terms.name(name(all[i]))])
                else terms.list(_a[terms.name(if (all[i] in denied) "saidNot" else "said"), terms.name(name(all[i])), terms.name(name(sayer))])
            atoms(all[i], HashSet(), into, kinds)
            StatedClause(name(all[i]), all[i] in denied, at.text, at.begin + sentence.begin, at.begin + sentence.end, quote, into.drain(), kinds.drain())
        } }
    }

    private val DAY_YEAR = Regex("^(\\d{1,2})[ ,](\\d{4})(?!\\d)")

    /** Entity tags of things that go by a name of their own. */
    val entities = _s["PERSON", "ORGANIZATION", "LOCATION", "CITY", "STATE_OR_PROVINCE", "COUNTRY", "MISC"]
}
