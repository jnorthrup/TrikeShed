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

/** Where a phrase stands in its sentence: the token at its [head], the [words] of its name, and whether it is a [proper] name. */
class PhrasePlace(val head: Int, val words: Set<Int>, val proper: Boolean) {
    /** Whether two parsers mean one phrase: the head of each is a word of the other. */
    fun same(other: PhrasePlace): Boolean = head == other.head || head in other.words && other.head in words
}

/**
 * A main clause a text states, or states not to be so ([denied]). [name] is its head's token in its sentence, the term its
 * [atoms] are about; [quote] is the sentence, at `[begin, end)` of the document [text]. Its [kinds] are of its words, not of what
 * it states: they hold of a phrase wherever it stands, so they are no evidence from this clause. The [readers] are the parsers
 * that read it so, where more than one was asked, and [places] is where in its sentence each phrase it names stands.
 */
class StatedClause(val name: String, val denied: Boolean, val text: String, val begin: Int, val end: Int, val quote: String, val atoms: Series<TermCode>, val kinds: Series<TermCode>,
                   val readers: Set<String> = emptySet(), val places: Map<TermCode, PhrasePlace> = emptyMap()) {
    /** The one place in one document it is read from, whichever parser reads it and however often the place is inspected. */
    val sentence: ClauseSource get() = ClauseSource(text, begin)
    fun by(readers: Set<String>, kinds: Series<TermCode> = this.kinds): StatedClause = StatedClause(name, denied, text, begin, end, quote, atoms, kinds, readers, places)
    /** With each clause or phrase its atoms name put by the name it is [joined] under. */
    fun told(joined: Map<TermCode, TermCode>, terms: LogicTerms): StatedClause = if (joined.isEmpty()) this else StatedClause(name, denied, text, begin, end, quote,
        (atoms α { atom -> terms.elements(atom)!!.let { e -> if (e.none { it in joined }) atom else terms.list(IntArray(e.size) { joined[e[it]] ?: e[it] }) } }).toList().toSeries(), kinds, readers, places)
    fun with(more: List<TermCode>): StatedClause = StatedClause(name, denied, text, begin, end, quote, (atoms.view + more).toList().toSeries(), kinds, readers, places)

    /**
     * The one name of each phrase that this and [other], another parser's reading of the same words, call by two: of a proper
     * name the shorter, for a heading or a title run into it is no part of it; of a thing the longer, which tells it from others
     * of its kind.
     */
    fun names(other: StatedClause, terms: LogicTerms): Map<TermCode, TermCode> {
        val out = HashMap<TermCode, TermCode>()
        for ((p, here) in places) for ((q, there) in other.places) if (p != q && p !in out && q !in out && here.same(there)) {
            val (short, long) = if (terms.lexical(p).length <= terms.lexical(q).length) p to q else q to p
            val one = if (here.proper || there.proper) short else long
            out[p] = one; out[q] = one
        }
        return out
    }
}

/**
 * The one name each noun of [docs], the papers of a record, goes by. A named entity keeps its own spelling, the party King is not the king, and keeps it where
 * the parser misses that it is one: AllStates in one sentence and allstates in the next paper would be two parties to the law. A word
 * the record also uses as a common noun is one however it is capitalized: the Defendants are the defendants. A capital within a word
 * makes a name of it, whatever the parser takes it for.
 */
class NounNames(docs: Series<NlpDocument>) {
    constructor(doc: NlpDocument) : this(s_[doc])

    private val common = HashSet<String>()
    private val spelled = HashMap<String, String>()

    init {
        for (doc in docs.view) for (sentence in doc.sentences.view) for (t in sentence.tokens.view)
            if (t.tag in _s["NN", "NNS"] && t.word[0].isLowerCase()) common += t.lemma.lowercase()
            else if (t.ner in StatedClauses.entities && t.tag.startsWith("NNP") && t.word.lowercase() !in spelled) spelled[t.word.lowercase()] = t.word
    }

    fun of(t: NlpToken): String = t.lemma.lowercase().let { lemma -> when {
        t.ner != "PERSON" && lemma in common -> lemma
        t.ner in StatedClauses.entities || t.word.drop(1).any { it.isUpperCase() } -> t.word
        t.word[0].isUpperCase() -> spelled[t.word.lowercase()] ?: lemma
        else -> lemma
    } }
}

/**
 * What a parsed text states as fact, as ground atoms in the parser's own terms, for a lexicon of CLIF axioms to read:
 *
 *  - `(clause e c)`: `e` is a clause of the cause `c`, and `(stated e)` or `(denied e)`; `(planned e)` where it only was to be (the
 *    brief was to be filed by July 17); or, where another clause `f` that is stated says it, `(said e f)` or `(saidNot e f)`: what a court found is not the text's own word, and whose word it is and
 *    whether that counts is for the lexicon;
 *  - `(head e 'serve')`: the lemma of its head, or the day where that is what something is (the deadline was May 1), and `(case e 'in')` that of a preposition the head stands under;
 *  - `(nsubj:pass e defendant)`, `(obl:with e process)`: each dependent of the head by its enhanced relation, as the phrase it
 *    heads; a full date is the phrase '2026-03-03', and a sum of money the phrase '$58,000';
 *  - `(dated e order order 'nmod:of' '2024-05-30')`: a date that hangs, however deep, under a phrase of the clause: that phrase,
 *    the one the date hangs on, and by which relation;
 *  - `(hangs e p 'nmod:from' q)`: a phrase `q` that hangs on a phrase `p` of the clause, where the parser may as well have hung it
 *    on the head (embezzled $58,000 from Haskel);
 *  - `(cites e)`: the clause's own words name a case, Peeler v. Luther; `(afterCase e)`: one is named before it in the sentence;
 *    `(elsewhere e)`: the sentence tells of another case than the text's own; `(conditional e)`: it was to be so only if, or once,
 *    another thing was;
 *  - of a text that more than one parser read, `(alone e)`: one of them reads the clause so and no other; `(twin e f)`: `f` is what
 *    another makes of the same words; `(ours e)`: the text says it as we, and now: we hold that;
 *    `(purposed e)`: it tells what for, hired him to survey the land;
 *  - `(xcomp e f)`: a clause the head governs, or what it makes of someone (found him guilty of theft), and `(acl e f)`: one that says what its object is or is to do (an order denying the
 *    motion, a motion to dismiss, the time for filing it), and `(advcl:to e f)`: what for, where the head has a day it runs to, each with atoms of its own but neither stated nor denied;
 *  - `(fronted f e)`: `f` is joined to the clause `e`, which a day was put before; `(wherein f e)`: `f` was done at the session that
 *    `e` tells of; `(cop e 'be')`: the head of `e` is what something is, and no act; `(compound:prt e 'aside')`: the particle of
 *    its verb, to set aside; `(advmod e 'negligently')`: the manner of it;
 *  - `(mentioned m)`: not a clause but a phrase of the text with a day of its own, `(dated m p p r d)`, and every word it stands
 *    under, near or far, with the relation next below that word, `(under m 'pay' 'obl:in')`: our August 5, 1998 opinion, the
 *    hearing on January 26, the denial of the motion of May 5. A definite phrase takes the thing for granted wherever it stands, in a reported or a conditional
 *    clause too, but not in a citation;
 *  - of the phrases themselves, `(noun "decree of court" 'decree')` the head noun, whose kind the phrase is, `(nmod:for p q)` or
 *    `(nmod:poss p q)` the phrase that completes it, `(compound q 'summary')` or `(amod q 'new')` what qualifies it, and `(ner King 'PERSON')` where the
 *    parser tags it as a named entity, `(proper p)` where it has it for a name and does not know whose.
 *
 * A clause has a subject: a citation (`See Smith v. Clay`) or a heading states nothing, but a sentence a heading has run into is
 * still read. Each clause stands or falls by how its own verb stands, and not by the words of its other phrases: a modal, a
 * question, a condition, a doubt, an alternative, what only seems, a practice in the present and quoted speech leave it open; a negator on
 * the verb, or a `no` on its subject or object, denies it. A conjunct that shares an auxiliary shares its fate.
 *
 * With the main clause of a sentence are told its `and`/`but` conjuncts, the one beside it, and those that tell when, why or how
 * it was done (after the court ruled, by filing a motion), which take the thing for done even where the main clause is denied or
 * open. What another says is passed on with who says it. A clause that tells which thing is meant (a motion which the court
 * granted, the hearing held on April 29, an affidavit filed April 30, whose noun is then what was filed) is told of a definite
 * thing, of a thing of its own day, or of one in a clause that is itself told; of `any motion` nothing is told.
 */
object StatedClauses {
    /**
     * What the [readings] of one text state, each a parser's name and its parse over the same tokens. A clause two of them state
     * alike is one clause; what the second states otherwise, or alone, is its own clause named under that parser, so no clause
     * is ever put together from the halves of two parses. A noun goes by the first parser's lemma in all of them, and a phrase by
     * one name in both ([StatedClause.names]): one party under two names would be two parties to the law.
     */
    fun read(readings: Series<Join<String, NlpDocument>>, source: String, cause: String, terms: LogicTerms, at: ClauseSource = ClauseSource(source),
             names: NounNames = NounNames(readings[0].b)): Series<StatedClause> {
        val out = LinkedHashMap<String, StatedClause>()
        /** What a later reader's clause goes by where it is the first's too: a finding that one reader has is still the finding of the court both read. */
        val joined = HashMap<TermCode, TermCode>()
        for ((i, reading) in readings.view.withIndex()) {
            val reader = reading.a
            val doc = if (i == 0) reading.b else reading.b.let { doc -> doc.copy(sentences = doc.sentences.view.mapIndexed { n, s ->
                val base = readings[0].b.sentences.let { if (n < it.size) it[n] else null }?.tokens?.takeIf { it.size == s.tokens.size } ?: return@mapIndexed s
                s.copy(tokens = s.tokens.view.mapIndexed { k, t -> base[k].let { if (it.begin == t.begin && it.tag.startsWith("NN") && t.tag.startsWith("NN")) t.copy(lemma = it.lemma) else t } }.toList().toSeries())
            }.toList().toSeries()) }
            val stated = read(doc, source, cause, terms, at, names)
            val apart = if (i == 0) stated else read(doc, "$source/$reader", cause, terms, at, names)
            for (k in 0 until stated.size) {
                val named = out[stated[k].name]?.names(stated[k], terms) ?: emptyMap()
                val met = out[stated[k].name]?.told(named, terms)
                if (met != null) out[met.name] = met
                val alike = met != null && met.denied == stated[k].denied && met.atoms.view.toSet() == stated[k].told(named, terms).atoms.view.toSet()
                if (met != null && alike) joined[terms.name(apart[k].name)] = terms.name(met.name)
                if (met != null && alike) out[met.name] = met.by(met.readers + reader, (met.kinds.view + stated[k].kinds.view).toSet().toList().toSeries())
                else out[apart[k].name] = apart[k].told(named, terms).by(_s[reader])
            }
        }
        if (readings.size < 2) return out.values.toList().toSeries()
        /** The clauses at each word, by the sentence and the token their names end with. */
        val beside = out.values.groupBy { it.name.substringAfterLast('#') }
        return out.values.map { clause ->
            val alone = clause.readers.size == 1
            val others = if (alone) beside.getValue(clause.name.substringAfterLast('#')).filter { it.readers.size == 1 && it.readers != clause.readers } else emptyList()
            if (!alone) clause else terms.name(clause.name).let { e -> clause.told(joined, terms).with(_l[terms.list(_a[terms.name("alone"), e])] + others.map { terms.list(_a[terms.name("twin"), e, terms.name(it.name)]) }) }
        }.toSeries()
    }

    val negators = _s["not", "never", "no", "n't"]
    val conjoined = _s["conj:and", "conj:but"]
    val reporting = _s["say", "claim", "allege", "suggest", "report", "assert", "argue", "deny", "dispute", "appear"]
    /** Verbs that, set beside a clause with no object of their own, have it for their object. */
    val saying = reporting + _s["contend", "testify", "maintain", "insist", "state", "explain", "note", "find", "conclude", "hold", "observe", "believe", "aver"]
    /** Relations that put an act before or after a thing. */
    val around = _s["obl:after", "obl:before", "obl:following", "obl:since", "obl:prior_to", "obl:until", "obl:upon"]
    val ordinals = _s["first", "second", "third", "fourth"]
    /** What one has to do a thing. */
    val owed = _s["duty", "obligation", "responsibility", "right", "power", "authority"]
    /** The words the headings of an opinion end with, and how far into a sentence one can run. */
    val headings = _s["opinion", "background", "facts", "fact", "history", "analysis", "discussion", "conclusion", "introduction", "proceedings", "proceeding", "overview", "summary"]
    private const val HEADING = 7
    /** Verbs that take of what: convicted the defendant of theft, defrauded the bank of its money. A parser may hang it on the one it was done to. */
    val ofWhat = _s["convict", "acquit", "accuse", "rob", "defraud", "cheat", "deprive", "strip", "divest", "dispossess", "relieve", "notify", "inform", "advise"]
    /** The words that make what they open a condition, and those that open a time or a reason and so take the thing for done. */
    val conditions = _s["if", "unless", "until", "whenever", "whether", "assuming", "provided", "lest"]
    val times = _s["when", "after", "before", "once", "while"]
    /** Of the degree or the extent to which a thing was so, it is not told that it was. */
    val measures = _s["degree", "extent", "likelihood", "possibility", "chance", "risk"]
    /** What a paper in which someone claims tells of a thing it names is its word: the complaint named two employees of the defendant who caused the death. */
    val claims = _s["complaint", "petition", "counterclaim", "answer", "pleading", "indictment", "suit", "lawsuit", "brief", "affidavit", "motion"]
    /** What hangs under an allegation is its word. */
    val accounts = _s["allegation", "claim", "accusation", "contention", "assertion", "theory"]
    /** In no way, at no time: no such thing. */
    val occasions = _s["way", "time", "event", "circumstance", "manner", "respect", "sense", "point"]
    val factive = _s["after", "when", "since", "because", "once", "as", "while", "although", "though", "upon", "wherein"]
    /** Adverbs that put an act at another time than the one told before it. */
    val later = _s["later", "subsequently", "thereafter", "afterward", "afterwards", "then", "soon", "eventually", "ultimately", "finally", "since", "still", "again", "meanwhile", "previously", "earlier", "already", "once",
        "subsequent", "following", "next", "prior", "previous"]
    /** The same of an act without a subject of its own: by filing a motion, erred in granting it. */
    val means = _s["by", "in"]
    val doubts = _s["allegedly", "purportedly", "supposedly", "apparently", "reportedly", "possibly", "probably", "perhaps", "likely", "seemingly", "presumably", "potentially", "hardly", "scarcely", "barely", "nearly", "almost"]
    val doubted = _s["alleged", "purported", "supposed", "putative", "possible", "potential", "hypothetical"]
    val seeming = _s["appear", "seem", "purport", "claim", "tend"]
    /** The word between the parties of a case that is named. */
    val versus = _s["v.", "vs."]
    /** The words a citation opens with. */
    val signals = _s["see", "cf.", "accord", "compare", "e.g."]
    /** Determiners of no one thing: what is said of `any motion` tells of no motion. */
    val general = _s["any", "every", "each", "no", "either", "neither", "whatever", "whichever"]
    /** Relations that hold no phrase of the clause: its function words, and the attachments read on their own. */
    val closed = _s["punct", "det", "aux", "aux:pass", "cc", "cc:preconj", "mark", "advmod", "neg", "ref", "discourse", "expl", "root", "cop", "case"]

    /** The clauses [doc] states of [cause], named under [source]; [doc] is the text that stands [at] a place of its document. */
    fun read(doc: NlpDocument, source: String, cause: String, terms: LogicTerms, at: ClauseSource = ClauseSource(source), names: NounNames = NounNames(doc)): Series<StatedClause> {
        val out = SeriesBuffer<StatedClause>()
        val elsewhere = elsewhere(doc)
        for (sentence in doc.sentences.view) for (clause in clauses(doc, sentence, source, cause, terms, at, names, sentence.index in elsewhere).view) out += clause
        return out.drain()
    }

    /** No line of a printed page is longer. */
    private const val PAGE_LINE = 200
    /** Nor any one paragraph: a longer line is a text that has lost its paragraphs. */
    private const val LONGEST_PARAGRAPH = 8000
    /** The sentences such a text gives to another case, which is the median of those that have their paragraphs. */
    private const val STORY = 5
    /** What brings a text back to its own case: this case, the case at hand, the present case; and here. */
    val ownCase = _s["this", "present", "instant", "our"]
    /**
     * The sentences of [doc] that tell of another case than its own. One opens with that case, by its name (In State v. Smith,), by
     * the short name of one the text cites (In Smith,) or by that case; or has it for its subject; or speaks of what was so in it
     * (the analysis in Smith). Those after an opening go on in it to the end of the paragraph, or for [STORY] sentences where the text
     * has lost its paragraphs, or until it comes back to its own.
     */
    fun elsewhere(doc: NlpDocument): Set<Int> {
        fun name(t: NlpToken) = t.tag.startsWith("NNP") && t.word[0].isUpperCase() && t.ner != "STATE_OR_PROVINCE" && t.ner != "DATE"
        val cases = HashSet<String>()
        for (s in doc.sentences.view) for (i in 1 until s.tokens.size - 1) if (s.tokens[i].word in versus) {
            if (name(s.tokens[i - 1])) cases += s.tokens[i - 1].word
            if (name(s.tokens[i + 1])) cases += s.tokens[i + 1].word
        }
        // A text of long lines has a paragraph to a line; one broken into lines of a page has a blank line between two.
        val paragraph = if (doc.text.lineSequence().any { it.length > PAGE_LINE }) Regex("\\n") else Regex("\\n\\s*\\n")
        val out = HashSet<Int>()
        var within = false
        var left = 0
        var end = 0
        fun line(at: Int): Int = (doc.text.indexOf('\n', at).takeIf { it >= 0 } ?: doc.text.length) - doc.text.lastIndexOf('\n', at)
        for (s in doc.sentences.view) {
            if (paragraph.containsMatchIn(doc.text.substring(end, s.begin))) within = false
            end = s.end
            val t = s.tokens
            if (t.size == 0) continue
            val opening = (0 until t.size).firstOrNull { it > 1 && t[it].word == "," } ?: 0
            val named = t[0].word == "In" && (1 until opening).any { t[it].word in versus || it == 1 && t[it].word in cases } ||
                (1 until minOf(8, t.size)).any { v -> t[v].word in versus && (0 until v).none { t[it].word == "(" || t[it].word.lowercase() in signals } && (v until t.size).any { t[it].tag in _s["VBD", "VBZ", "VBP"] } && t[0].tag.startsWith("NNP") }
            val that = t[0].word == "In" && t.size > 2 && (1 until minOf(4, t.size)).any { t[it].lemma.lowercase() == "case" && t[it - 1].word.lowercase() in _s["that", "those", "another", "former", "latter"] }
            val back = (1 until t.size).any { t[it].lemma.lowercase() == "case" && (t[it - 1].word.lowercase() in ownCase || it + 2 < t.size && t[it + 1].word == "at" && t[it + 2].word in _s["hand", "bar"]) } || t.view.any { it.word.lowercase() == "here" }
            if (named || that) { within = true; left = if (line(s.begin) > LONGEST_PARAGRAPH) STORY else Int.MAX_VALUE } else if (back || --left <= 0) within = false
            if (within || s.dependencies.view.any { edge -> edge.relation.lowercase() in _s["nmod:in", "obl:in"] && edge.dependent > 1 && t[edge.dependent - 1].let { it.word in cases && it.ner == "PERSON" } }) out += s.index
        }
        return out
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
                (0 until i).none { tokens[it].word == "(" } || (0 until i).any { tokens[it].word in versus || REPORTER.matches(tokens[it].word) })) continue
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

    fun clauses(doc: NlpDocument, sentence: NlpSentence, source: String, cause: String, terms: LogicTerms, at: ClauseSource = ClauseSource(source), names: NounNames = NounNames(doc),
                thatCase: Boolean = sentence.index in elsewhere(doc)): Series<StatedClause> {
        val tokens = sentence.tokens.view.associateBy { it.index }
        val dates = dates(sentence)
        // The clerk and master is one officer, whom both parsers read as two.
        val offices = tokens.values.filter { it.lemma.lowercase() == "clerk" && tokens[it.index + 1]?.word?.lowercase() in _s["and", "&"] && tokens[it.index + 2]?.lemma?.lowercase() == "master" }.map { it.index }.toSet()
        fun office(index: Int) = if (index - 2 in offices) index - 2 else index
        val whole = sentence.dependencies.view.toList().filter { it.governorCopy == 0 && it.dependentCopy == 0 }.let { all -> if (offices.isEmpty()) all else
            all.map { it.copy(governor = office(it.governor), dependent = office(it.dependent)) }.filter { it.governor != it.dependent }.distinct() }
        // "The clerk's duty to issue the summons is ministerial", "had a duty to file it": a verb with to after a noun is what that is to do, though a parser makes a clause of the two.
        fun to(verb: Int) = whole.any { it.governor == verb && it.relation.lowercase() == "mark" && tokens[it.dependent]?.lemma?.lowercase() == "to" }
        val given = whole.map { edge -> val verb = edge.dependent
            when (edge.relation.lowercase()) {
                "csubj" -> whole.firstOrNull { it.governor == verb && it.relation.lowercase() == "nsubj" && to(verb) }?.let { edge.copy(dependent = it.dependent, relation = "nsubj") } ?: edge
                "nsubj" -> if (to(edge.governor) && whole.any { it.dependent == edge.governor && it.relation.lowercase() == "csubj" }) edge.copy(governor = verb, dependent = edge.governor, relation = "acl:to") else edge
                "ccomp" -> whole.firstOrNull { it.governor == edge.governor && it.relation.lowercase() == "obj" && tokens[it.dependent]?.lemma?.lowercase() in owed && to(verb) && whole.none { of -> of.governor == verb && of.relation.lowercase().startsWith("nsubj") } }
                    ?.let { edge.copy(governor = it.dependent, relation = "acl:to") } ?: edge
                else -> edge
            }
        }
        // "First degree murder": the noun is murder, though a parser may hang it on the degree, and what qualifies the one qualifies the other.
        val ofDegree = given.mapNotNull { edge -> val r = edge.relation.lowercase()
            if (r == "compound" && tokens[edge.dependent]?.lemma == "degree") edge.dependent to edge.governor
            else if (r in _s["dep", "nmod", "appos"] && tokens[edge.governor]?.lemma == "degree" && edge.dependent > edge.governor && tokens[edge.dependent]?.tag?.startsWith("NN") == true) edge.governor to edge.dependent
            else null }.toMap()
        val drawn = if (ofDegree.isEmpty()) given else given.map { edge ->
            val noun = ofDegree[edge.governor]; val own = ofDegree[edge.dependent]
            if (noun == edge.dependent) edge.copy(governor = noun, dependent = edge.governor, relation = "compound")
            else if (noun != null && tokens[edge.dependent]?.lemma?.lowercase() !in ordinals) edge.copy(governor = noun)
            else if (own != null && own != edge.governor) edge.copy(dependent = own) else edge
        }
        /** The word before the day at [index]: its preposition, where it has one. */
        fun opener(index: Int): Int {
            var at = index
            while (tokens[at]?.word?.let { w -> w == "," || w[0].isDigit() || Month.entries.any { it.name.equals(w, ignoreCase = true) } || DayOfWeek.entries.any { it.name.equals(w, ignoreCase = true) } } == true) at--
            return at
        }
        /** Whether a comma stands before the preposition of the day at [index]. */
        fun setOff(index: Int): Boolean = opener(index).let { tokens[it]?.tag == "IN" && tokens[it - 1]?.word == "," }
        val edges = drawn.map { edge ->
            val r = edge.relation.lowercase()
            val whose = if (r == "nmod:of" && tokens[edge.governor]?.let { it.ner in entities && it.ner == tokens[edge.dependent]?.ner } != true)
                drawn.firstOrNull { it.dependent == edge.governor && it.relation.lowercase() in _s["obj", "nsubj:pass"] && tokens[it.governor]?.lemma?.lowercase() in ofWhat } else null
            val above = if (edge.dependent in dates && r.startsWith("obl") && setOff(edge.dependent)) drawn.firstOrNull { it.dependent == edge.governor && it.relation.lowercase().startsWith("advcl") } else null
            val beside = if (edge.dependent in dates) (opener(edge.dependent) - 1).let { noun -> drawn.firstOrNull { it.dependent == noun && it.governor == edge.governor && it.relation.lowercase() in around } } else null
            when {
                whose != null -> edge.copy(governor = whose.governor, relation = "obl:of")
                // "to file it no later than July 2": the day bounds the filing, though the parser hangs it on the word later.
                edge.dependent in dates && r == "obl:than" && tokens[edge.governor]?.word == "later" -> drawn.firstOrNull { it.dependent == edge.governor }?.let { edge.copy(governor = it.governor, relation = "obl:by") } ?: edge
                // "twelve days after the meeting on June 28": the day is of the meeting it stands beside, and not of what came after.
                beside != null && r == "obl:on" -> edge.copy(governor = beside.dependent, relation = "nmod:on")
                // "three years after the suit settled, on May 2, the board filed", "a year after filing her answer, on April 25": set off by a comma, the day is the main clause's.
                above != null -> edge.copy(governor = above.governor)
                // "in striking the March 10 notice": a day with an article before it is of the noun that comes after.
                edge.dependent in dates && r in _s["obl", "obl:unmarked", "obl:tmod", "obj", "xcomp"] && tokens[opener(edge.dependent)]?.tag in _s["DT", "PRP$", "POS"] ->
                    drawn.filter { it.governor == edge.governor && it.dependent > edge.dependent && tokens[it.dependent]?.tag?.startsWith("NN") == true }.minByOrNull { it.dependent }
                        ?.let { edge.copy(governor = it.dependent, relation = "compound") } ?: edge
                else -> edge
            }
        }
        val sums = sums(sentence)
        fun lemma(index: Int): String? = tokens[index]?.lemma?.lowercase()
        /** "on or before July 17", "on or after": a bound and not the day, whichever of the two words the parser hangs. */
        val bounds = dates.keys.mapNotNull { head ->
            val at = opener(head)
            tokens[at]?.lemma?.lowercase()?.takeIf { it in _s["before", "after"] && tokens[at - 1]?.lemma?.lowercase() == "or" }?.let { head to it }
        }.toMap()
        fun relation(edge: NlpDependency) = edge.relation.lowercase().let { r -> bounds[edge.dependent]?.let { "${r.substringBefore(':')}:$it" } ?: when {
            edge.dependent !in dates -> r
            // "was to be filed by July 2": a day files nothing.
            r == "obl:agent" -> "obl:by"
            r == "obl:until" && edges.any { it.governor == edge.governor && lemma(it.dependent) in negators } -> "obl:on"
            // "an answer filed September 4": without a preposition the parsers hang the day as they can; it is no object and no complement.
            r in _s["obl", "obj", "xcomp"] && tokens[edge.governor]?.tag?.startsWith("VB") == true -> "obl:unmarked"
            else -> r
        } }
        fun under(head: Int) = edges.filter { it.governor == head }
        /** The adjective joined to one that something is said to be: clear and unambiguous. */
        fun alike(index: Int) = tokens[index]?.tag?.startsWith("JJ") == true && edges.any { it.dependent == index && relation(it) in conjoined && under(it.governor).any { own -> relation(own) == "cop" } }
        fun predicate(t: NlpToken) = t.tag.startsWith("VB") || under(t.index).any { relation(it) == "cop" } || alike(t.index)
        /** The noun a bare participle tells of: an affidavit filed April 30. */
        val told = edges.filter { edge -> relation(edge) == "acl" && tokens[edge.dependent]?.tag in _s["VBN", "VBD"] && under(edge.dependent).none { relation(it) in _s["aux", "aux:pass", "mark"] || relation(it).startsWith("nsubj") } }
            .associate { it.dependent to it.governor }
        /** The clause above an adverbial one that has no subject of its own: "after conducting a hearing, the court ruled". */
        val adjuncts = edges.filter { edge -> relation(edge).startsWith("advcl") && tokens[edge.dependent]?.tag == "VBG" && under(edge.dependent).none { relation(it).startsWith("nsubj") } }
            .associate { it.dependent to it.governor }
        fun clausal(index: Int) = index in told || index in adjuncts || tokens[index]?.let { predicate(it) && under(index).any { edge -> relation(edge).startsWith("nsubj") } } == true

        val auxiliary = _s["aux", "aux:pass", "cop"]
        fun modal(index: Int) = under(index).any { relation(it) == "aux" && tokens[it.dependent]?.tag == "MD" }
        /** The clause whose auxiliary a conjunct shares: "was arrested and charged", "may file and serve", and "may have filed and served", where the tagger takes the second for a past. */
        fun shared(index: Int): Int? = if (under(index).any { relation(it) in auxiliary }) null
            else edges.firstOrNull { it.dependent == index && relation(it).startsWith("conj") && it.governor != index }?.governor?.takeIf { above ->
                tokens[index]?.tag in _s["VB", "VBN", "VBG"] || modal(above) && under(index).none { relation(it).startsWith("nsubj") && it.dependent > above } }
        /** The tense is on the auxiliary or copula where there is one: "was served", "did not answer". A participle with a subject and no auxiliary is a past the tagger missed. */
        fun tense(index: Int): String? = under(index).filter { relation(it) in auxiliary }.minByOrNull { it.dependent }.let { aux -> tokens[aux?.dependent ?: index]?.tag }
            .let { if (it == "VBN" && index !in told && shared(index) == null && under(index).any { edge -> relation(edge) == "nsubj" }) "VBD" else it }
        fun past(index: Int, seen: MutableSet<Int> = HashSet()): Boolean = seen.add(index) &&
            (index in told || adjuncts[index]?.let { past(it, seen) } ?: shared(index)?.let { past(it, seen) } ?: (tense(index) == "VBD"))

        // The words the text quotes, from one mark to the other, or to the end of the sentence where it is not closed in it. A mark
        // that only closes ends a speech the sentence began in, if it is the first one; after others it is a stray.
        val quoted = ArrayList<IntRange>()
        var opened: Int? = null
        for (t in sentence.tokens.view) when (t.word) {
            "“", "``" -> if (opened == null) opened = t.index
            "”", "''", "\"" -> if (opened == null && t.word == "\"") opened = t.index
                else { (opened ?: sentence.tokens[0].index.takeIf { quoted.isEmpty() })?.let { quoted += it..t.index }; opened = null }
        }
        opened?.let { quoted += it..sentence.tokens[sentence.tokens.size - 1].index }
        /** Quoted words with a finite verb are another's speech; without one, a title or a phrase of the text's own. */
        val speech = quoted.filter { span -> span.any { tokens[it]?.tag in _s["VBD", "VBZ", "VBP", "MD"] } }

        val asked = tokens.values.any { it.word == "?" }
        /** The clauses taken for granted even in a question: when it was done, and which thing is meant. */
        val granted = HashSet<Int>()

        /** The words of the clause at [index]: its phrases, and none of the clauses that hang in it. */
        fun words(index: Int): Set<Int> {
            val out = HashSet<Int>()
            val open = ArrayDeque(_l[index])
            while (open.isNotEmpty()) {
                val at = open.removeLast()
                if (out.add(at)) for (edge in under(at)) relation(edge).let { r ->
                    if (!r.startsWith("acl") && !r.startsWith("advcl") && r !in _s["ccomp", "csubj", "parataxis"] && !(r.startsWith("conj") && tokens[edge.dependent]?.let(::predicate) == true)) open.add(edge.dependent)
                }
            }
            return out
        }
        fun arguments(index: Int): List<Int> = under(index).filter { relation(it) in _s["nsubj", "nsubj:pass", "obj"] }.map { it.dependent }
        /** "did not file it until June 2", "until a year later": it was filed, and then. */
        fun awaited(index: Int): Boolean = under(index).any { it.relation.lowercase() == "obl:until" }
        /** The auxiliary that stands before the subject: "nor did he answer", "at no time did it fall", "had he not been there". */
        fun inverted(index: Int): Int? {
            val subject = under(index).filter { relation(it).startsWith("nsubj") }.minOfOrNull { it.dependent } ?: return null
            return under(index).firstOrNull { relation(it) in auxiliary && it.dependent < subject }?.dependent
        }
        /** A negative that is no negator on the verb: put first, with the auxiliary after it, or in no way. "With no objection" is none. */
        fun apart(index: Int): Boolean = under(index).any { edge ->
            val first = inverted(index) != null && edge.dependent < index
            first && lemma(edge.dependent) in _s["nor", "neither"] || relation(edge).startsWith("obl") && (first || lemma(edge.dependent) in occasions) &&
                under(edge.dependent).any { relation(it) == "det" && lemma(it.dependent) == "no" }
        }
        /** A negator denies the clause it stands in: on its head, as the determiner of its subject or object, or [apart]. "answered “No”" denies no answer, and "not only" denies nothing. */
        fun denies(index: Int): Boolean = !awaited(index) && (apart(index) ||
            under(index).any { lemma(it.dependent) in negators && relation(it) !in _s["obj", "ccomp", "discourse", "dep"] && lemma(it.dependent + 1) !in _s["only", "later"] } ||
            arguments(index).any { argument -> under(argument).any { relation(it) == "det" && (lemma(it.dependent) in negators || lemma(it.dependent) == "neither") } })
        /** "was to be filed": what was to be is not told to have been. */
        fun planned(index: Int) = index !in told && under(index).any { relation(it) == "mark" && lemma(it.dependent) == "to" }
        /** Whether the clause at [index] has a day of its own, anywhere in its phrases. */
        fun ofADay(index: Int): Boolean = words(index).any { it in dates }
        /** The words that open the clause at [index], but for an until with its day: "until the petition was filed on January 12" it was not, and then it was. */
        fun marks(index: Int) = under(index).filter { relation(it) in _s["mark", "advmod", "case"] }.mapNotNull { lemma(it.dependent) }.filter { it != "until" || !past(index) || !ofADay(index) }

        /**
         * Whether the clause at [index] is left open by its own words: a question, a modal, a condition, a doubt, an alternative,
         * what only seems, a practice, or the speech of another, unless it is told as that one's word ([attributed]). What the words of its
         * other phrases say leaves it as it is.
         */
        fun open(index: Int, attributed: Boolean = false): Boolean {
            val own = under(index)
            val arguments = arguments(index)
            fun other(edge: NlpDependency, words: Set<String>) = relation(edge) == "cc" && lemma(edge.dependent) in words
            fun joined(edge: NlpDependency, to: Collection<Int>) = edges.any { it.dependent == edge.governor && relation(it).startsWith("conj") && it.governor in to }
            val tense = tense(index)
            return asked && index !in granted ||
                // "had he not been there", "were it to fail": what was not so.
                !asked && !apart(index) && inverted(index)?.let { tokens[it]?.word?.lowercase() } in _s["had", "were"] ||
                !past(index) && index !in adjuncts && marks(index).any { it in times } && !ofADay(index) ||
                modal(index) && !(denies(index) && own.any { relation(it) == "aux" && lemma(it.dependent) in _s["can", "could"] }) ||
                marks(index).any { it in conditions || it in doubts } ||
                arguments.any { argument -> lemma(argument) in _s["none", "nothing", "nobody"] || under(argument).any { relation(it) == "amod" && lemma(it.dependent) in doubted } } ||
                lemma(index) in seeming && own.any { relation(it) == "xcomp" } ||
                edges.any { other(it, _s["or"]) && joined(it, arguments + index) || other(it, _s["nor"]) && joined(it, arguments) } ||
                !attributed && speech.any { span -> (arguments + index).any { it in span } } ||
                words(index).any { tokens[it]?.word.equals("according", ignoreCase = true) && tokens[it + 1]?.word == "to" } ||
                // "A clerk files the papers", "the judge signs after the clerk files": what is done, not what was. A day makes it one event.
                tense in _s["VBZ", "VBP"] && !ofADay(index) && own.none { relation(it) == "aux" && lemma(it.dependent) == "have" } &&
                (arguments.any { argument -> own.any { it.dependent == argument && relation(it).startsWith("nsubj") } && under(argument).any { relation(it) == "det" && lemma(it.dependent) in general + _s["a", "an"] } } ||
                    own.any { edge -> relation(edge).startsWith("advcl") && !past(edge.dependent) && marks(edge.dependent).any { it in times } })
        }
        /** Whether the adverbial clause at [index] tells when, why or how, and so takes it that the thing was done: after the court ruled, by filing a motion. What came before may never have come, unless it has its day. */
        fun done(index: Int): Boolean = marks(index).let { marks -> past(index) && marks.none { it in conditions } && adjuncts[index]?.let { open(it) } != true &&
            (marks.any { it in factive } || index in adjuncts && marks.any { it in means } || ofADay(index) && under(index).any { relation(it) == "mark" && lemma(it.dependent) in _s["before", "until"] }) }

        val denied = HashSet<Int>()
        val stated = LinkedHashSet<Int>()
        val seen = HashSet<Int>()
        /** The clause that says each clause the text only passes on. */
        val sayers = HashMap<Int, Int>()
        /** Tell the clause at [index], on the word of [sayer] where that is not the text itself, and the clauses that hang on it. What only tells which thing is [meant] is taken for granted in quoted words too. */
        fun tell(index: Int, sayer: Int? = null, meant: Boolean = false) {
            if (!clausal(index) || !seen.add(index)) return
            // "The notice, the plaintiff argued, was filed in June": the main clause is what the other one says, whether it is drawn beside it or on the notice.
            val aside = (under(index).filter { relation(it) == "parataxis" } + arguments(index).flatMap { noun -> under(noun).filter { relation(it) == "acl:relcl" && tokens[noun + 1]?.word == "," && under(noun).none { of -> relation(of) == "ref" } } })
                .firstOrNull { said -> lemma(said.dependent) in saying && clausal(said.dependent) && under(said.dependent).all { of -> relation(of) in _s["nsubj", "aux", "advmod", "punct"] } &&
                    tokens[words(said.dependent).filter { tokens[it]?.word != "," }.min() - 1]?.word == "," }?.dependent
            val by = sayer ?: aside
            val open = open(index, by != null || meant)
            if (!open) { stated += index; if (denies(index)) denied += index; if (by != null) sayers[index] = by }
            if (aside != null) tell(aside)
            for (edge in under(index)) {
                val at = edge.dependent
                val r = relation(edge)
                when {
                    r in conjoined -> if (shared(at) == null && !alike(at) || !open && index !in denied) tell(at, by)
                    // "liable if the agent acted within his duties when the injury occurred": in a rule, when it was is no more told than the rest, unless it has its day.
                    r.startsWith("advcl") -> if (done(at) && (!open || asked || ofADay(at))) { granted += at; tell(at, by) }
                    r == "conj:nor" -> if (inverted(at) != null) tell(at, by)
                    r == "ccomp" -> if (!open && index !in denied && by == null && (past(at) || tense(at) in _s["VBZ", "VBP"])) tell(at, index)
                    // "The matter was tried in May, closing arguments were heard in June": a main clause beside the first.
                    r == "parataxis" -> if (past(at) && lemma(at) !in reporting) tell(at)
                }
            }
        }
        for (edge in edges) if (edge.governor == 0) {
            if (tokens[edge.dependent]?.let(::predicate) == true) tell(edge.dependent)
            // A heading or a page number run into the sentence leaves its clause under the heading's own noun.
            else for (run in under(edge.dependent)) if (relation(run) in _s["dep", "parataxis"]) tell(run.dependent)
        }
        /** Whether a case is named here: what the sentence speaks of may be that one's. */
        val caseNamed = tokens.values.any { it.word in versus }
        /** Whether the noun at [index] is a definite one, whose being the text takes for granted: the hearing, this order, our opinion. */
        fun definite(index: Int): Boolean = under(index).any { relation(it) == "det" && lemma(it.dependent) in _s["the", "this", "that"] || relation(it) == "nmod:poss" } ||
            under(index).none { relation(it) in _s["det", "nummod"] } && tokens[index]?.tag == "NN"
        /** Whether the text speaks of one thing at [index], though it says a: a full date, before it or on what befell it, picks it out. */
        fun dated(index: Int): Boolean = !caseNamed && under(index).none { relation(it) == "det" && lemma(it.dependent) in general }
        /** The clause the phrase at [index] stands in, which is not the one [telling] of it, though the noun is an argument of that too. */
        fun host(index: Int, telling: Int): Int? {
            val climbed = HashSet<Int>()
            var at = index
            while (climbed.add(at)) { at = edges.firstOrNull { it.dependent == at && it.governor != 0 && it.governor != telling }?.governor ?: return null; if (clausal(at)) return at }
            return null
        }
        /** The clause [host] where a paper that claims is what it is about. */
        fun claimed(host: Int?): Int? = host?.takeIf { at -> under(at).any { relation(it) == "nsubj" && lemma(it.dependent) in claims } }
        // What tells which thing is meant: the hearing held on April 29, a motion which the court granted.
        do {
            val before = seen.size
            for (edge in edges) if (edge.dependent !in seen && (relation(edge) == "acl:relcl" && past(edge.dependent) || edge.dependent in told) &&
                under(edge.governor).none { relation(it) == "det" && lemma(it.dependent) in general }) {
                if (lemma(edge.governor) in measures || edges.any { it.dependent == edge.governor && relation(it).startsWith("nmod") && lemma(it.governor) in accounts }) continue
                val host = host(edge.governor, edge.dependent)
                val real = host != null && host in stated && host !in denied && host !in sayers && past(host)
                val ofItsDay = under(edge.dependent).any { it.dependent in dates } && dated(edge.governor)
                // Of a thing that another speaks of, what tells which one is his word too: a trial, he testified, scheduled for February 7.
                if (definite(edge.governor) && (edge.dependent in told || host != null && past(host)) || real || ofItsDay) { granted += edge.dependent; tell(edge.dependent, claimed(host) ?: if (definite(edge.governor)) null else host?.let { sayers[it] }, meant = definite(edge.governor)) }
            }
        } while (seen.size != before)

        fun word(t: NlpToken): String = sums[t.index] ?: if (t.index in offices) "clerk and master" else names.of(t)
        /** The last word of a heading that has run into the sentence: "OPINION", "I. Factual and Procedural Background". */
        val heading = tokens.keys.filter { it <= HEADING && lemma(it) in headings && tokens[it]?.word?.get(0)?.isUpperCase() == true && tokens[it + 1]?.word?.let { next -> next[0].isUpperCase() || next[0].isDigit() } == true }.maxOrNull() ?: 0
        /** What stands before the noun at [index] and is no part of its phrase: its article, and a heading. */
        fun determiner(index: Int): Int? = (under(index).filter { relation(it) == "det" && it.dependent < index }.map { it.dependent } + heading).filter { it < index }.maxOrNull()
        val places = HashMap<TermCode, PhrasePlace>()
        val twice = HashSet<TermCode>()
        /** Where [term], the name of the phrase at [index], stands; one that stands in two places of the sentence is not told apart. */
        fun place(term: TermCode, index: Int) {
            val held = places[term]
            if (term in twice || held != null && held.head != index) { twice += term; places -= term; return }
            if (held != null) return
            val words = under(index).filter { relation(it) in _s["compound", "amod", "nmod:poss", "flat", "nmod:desc"] && it.dependent !in dates }.map { it.dependent } + index
            places[term] = PhrasePlace(index, words.toSet(), tokens.getValue(index).let { it.ner in entities || it.tag.startsWith("NNP") })
        }
        fun phrase(t: NlpToken, complement: Boolean = true): String? {
            val (of, `for`) = _l["of", "for"].map { by -> if (!complement) null else under(t.index).firstOrNull { relation(it) == "nmod:$by" && it.dependent !in dates }
                ?.let { tokens[it.dependent] }?.let { phrase(it, false) }?.let { "$by $it" } }
            if (!t.tag.startsWith("NN")) return of?.removePrefix("of ")
            val before = under(t.index).filter { it.dependent < t.index && it.dependent !in dates && tokens[it.dependent]?.ner != "DATE" && relation(it) in _s["compound", "amod", "nmod:poss"] }.mapNotNull { tokens[it.dependent] }
                .filter { !it.tag.startsWith("PRP") && it.lemma.lowercase() !in _s["such", "said", "same", "mr.", "mrs.", "ms.", "dr."] && it.index > (determiner(t.index) ?: 0) }.sortedBy { it.index }
            val name = under(t.index).filter { it.dependent > t.index && it.dependent !in dates && relation(it) == "flat" }.mapNotNull { tokens[it.dependent] }.sortedBy { it.index }
            return (before.map(::word) + word(t) + name.map(::word) + listOfNotNull(of, `for`)).joinToString(" ")
        }
        fun named(index: Int): TermCode? = (dates[index]?.toString() ?: sums[index])?.let(terms::literal) ?: tokens[index]?.let { phrase(it) }?.let(terms::name)?.also { place(it, index) }
        fun kinds(index: Int, into: SeriesBuffer<TermCode>) {
            val t = tokens.getValue(index); val p = named(index) ?: return
            if (index in dates || index in sums) { into += terms.list(_a[terms.name("ner"), p, terms.literal(if (index in dates) "DATE" else "MONEY")]); return }
            if (t.tag.startsWith("NN")) into += terms.list(_a[terms.name("noun"), p, terms.literal(t.lemma.lowercase())])
            if (index in offices) into += terms.list(_a[terms.name("noun"), p, terms.literal("master")])
            if (t.ner in entities) into += terms.list(_a[terms.name("ner"), p, terms.literal(t.ner)])
            else if (t.tag.startsWith("NNP")) into += terms.list(_a[terms.name("proper"), p])
            for (edge in under(index)) if (edge.dependent !in dates) when (val r = relation(edge)) {
                "compound", "amod", "nmod:desc" -> into += terms.list(_a[terms.name(r), p, terms.literal(tokens.getValue(edge.dependent).lemma.lowercase())])
                "nmod:of", "nmod:for", "nmod:poss" -> tokens[edge.dependent]?.let { phrase(it, false) }?.let(terms::name)?.takeIf { it != p }?.let { q ->
                    into += terms.list(_a[terms.name(r), p, q])
                    into += terms.list(_a[terms.name("noun"), q, terms.literal(lemma(edge.dependent)!!)])
                    tokens[edge.dependent]?.ner?.takeIf { it in entities }?.let { into += terms.list(_a[terms.name("ner"), q, terms.literal(it)]) }
                    for (own in under(edge.dependent)) if (own.dependent !in dates) when (val s = relation(own)) {
                        "compound", "amod" -> into += terms.list(_a[terms.name(s), q, terms.literal(lemma(own.dependent)!!)])
                        // The result of the defendant's negligence: whose it was.
                        "nmod:poss", "nmod:of" -> tokens[own.dependent]?.let { phrase(it, false) }?.let { whose -> into += terms.list(_a[terms.name(s), q, terms.name(whose)])
                            into += terms.list(_a[terms.name("noun"), terms.name(whose), terms.literal(lemma(own.dependent)!!)])
                            tokens[own.dependent]?.ner?.takeIf { it in entities }?.let { into += terms.list(_a[terms.name("ner"), terms.name(whose), terms.literal(it)]) } }
                    }
                }
            }
        }
        fun name(head: Int) = "$source#${sentence.index}.$head"
        /** Whether what the head at [index] tells was to be only if another thing was: to pay if the house was sold, upon its sale, provided that it was. */
        fun conditional(index: Int): Boolean = under(index).any { relation(it) == "obl:upon" || relation(it).startsWith("advcl") && marks(it.dependent).any { by -> by in conditions } } ||
            tokens.values.any { it.index > index && it.word.lowercase() == "provided" && tokens[it.index + 1]?.word?.lowercase() == "that" }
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
        /** The clause that the one at [index] is joined to, where a day stands before its subject and no word of time moves this one: "On May 5 a hearing was held, and the court dismissed the charges". */
        fun fronted(index: Int): Int? = edges.firstOrNull { it.dependent == index && (relation(it) in conjoined || relation(it) == "parataxis") }?.governor?.let { first ->
            val subject = under(first).filter { relation(it).startsWith("nsubj") }.minOfOrNull { it.dependent } ?: return null
            if (words(index).any { tokens[it]?.ner in _s["DATE", "TIME", "DURATION"] || tokens[it]?.word?.lowercase() in later }) null
            else first.takeIf { under(first).any { it.dependent in dates && it.dependent < subject && relation(it) in _s["obl:on", "obl:tmod", "obl:unmarked"] } }
        }
        /** The clause whose session the one at [index] was done at: "a hearing was held, wherein (at which) the court ruled". */
        fun wherein(index: Int): Int? = edges.firstOrNull { it.dependent == index && (relation(it) == "acl:relcl" || relation(it).startsWith("advcl")) }?.let { edge ->
            val at = under(index).any { relation(it) in _s["advmod", "mark"] && lemma(it.dependent) in _s["wherein", "where"] || relation(it) in _s["obl:at", "obl:in", "obl:during"] && it.dependent == edge.governor }
            if (!at) null else if (clausal(edge.governor)) edge.governor else host(edge.governor, index)
        }
        fun atoms(head: Int, seen: MutableSet<Int>, into: SeriesBuffer<TermCode>, kinds: SeriesBuffer<TermCode>) {
            if (!seen.add(head)) return
            val e = terms.name(name(head))
            fronted(head)?.let { first -> into += terms.list(_a[terms.name("fronted"), e, terms.name(name(first))]) }
            wherein(head)?.let { above -> into += terms.list(_a[terms.name("wherein"), e, terms.name(name(above))]) }
            into += terms.list(_a[terms.name("clause"), e, terms.name(cause)])
            into += terms.list(_a[terms.name("head"), e, named(head)?.takeIf { head in dates } ?: terms.literal(lemma(head)!!)])
            if (head in dates) kinds(head, kinds)
            if (words(head).any { tokens[it]?.word in versus }) into += terms.list(_a[terms.name("cites"), e])
            else if (tokens.values.any { it.index < head && it.word in versus }) into += terms.list(_a[terms.name("afterCase"), e])
            if (thatCase) into += terms.list(_a[terms.name("elsewhere"), e])
            if (conditional(head)) into += terms.list(_a[terms.name("conditional"), e])
            if (under(head).any { relation(it) == "advcl:to" }) into += terms.list(_a[terms.name("purposed"), e])
            if (tense(head) == "VBP" && under(head).any { relation(it) == "nsubj" && lemma(it.dependent) == "we" }) into += terms.list(_a[terms.name("ours"), e])
            /** What something is, by a noun with words of its own: the ministerial duty of the clerk to issue it. */
            val nominal = tokens[head]?.tag?.startsWith("NN") == true && under(head).any { relation(it) == "cop" }
            adjuncts[head]?.let { above -> under(above).firstOrNull { relation(it) == "nsubj" }?.dependent }?.let { by -> named(by)?.let { into += terms.list(_a[terms.name("nsubj"), e, it]); kinds(by, kinds) } }
            told[head]?.let { noun -> named(noun)?.let { into += terms.list(_a[terms.name("nsubj:pass"), e, it]); kinds(noun, kinds) } }
            for (edge in under(head)) {
                val dependent = tokens[edge.dependent] ?: continue
                val relation = relation(edge)
                // "gave them until March 14 to file their answer": what for, where a day bounds it.
                val purpose = relation == "advcl:to" && predicate(dependent) && under(head).any { relation(it) == "obl:until" && it.dependent in dates }
                when {
                    relation in _s["case", "cop", "compound:prt"] -> into += terms.list(_a[terms.name(relation), e, terms.literal(dependent.lemma.lowercase())])
                    relation == "advmod" && dependent.word.endsWith("ly", ignoreCase = true) -> into += terms.list(_a[terms.name(relation), e, terms.literal(dependent.lemma.lowercase())])
                    nominal && relation in _s["amod", "compound"] -> into += terms.list(_a[terms.name(relation), e, terms.literal(dependent.lemma.lowercase())])
                    nominal && relation in _s["acl", "acl:to"] && predicate(dependent) -> { into += terms.list(_a[terms.name("acl"), e, terms.name(name(dependent.index))]); atoms(dependent.index, seen, into, kinds) }
                    relation in closed || relation.startsWith("conj") || relation.startsWith("advcl") && !purpose || relation.startsWith("acl") -> Unit
                    relation == "xcomp" && (predicate(dependent) || dependent.tag.startsWith("JJ")) || purpose -> {
                        into += terms.list(_a[terms.name(relation), e, terms.name(name(dependent.index))])
                        atoms(dependent.index, seen, into, kinds)
                    }
                    relation.startsWith("nsubj") && dependent.index <= heading -> Unit
                    else -> named(dependent.index)?.let {
                        into += terms.list(_a[terms.name(relation), e, it])
                        kinds(dependent.index, kinds)
                        if (dependent.index !in dates) dated(e, it, dependent.index, into, kinds)
                        for (of in under(dependent.index)) if (relation(of).startsWith("nmod:") && (relation(of) !in _s["nmod:of", "nmod:for", "nmod:poss"] || of.dependent in sums) && of.dependent !in dates)
                            named(of.dependent)?.let { q -> into += terms.list(_a[terms.name("hangs"), e, it, terms.literal(relation(of)), q]); kinds(of.dependent, kinds) }
                        if (relation == "obj" || relation == "nsubj:pass" || relation == "nsubj" && under(head).any { own -> relation(own) == "cop" }) for (of in under(dependent.index)) if (relation(of) in _s["acl", "acl:to", "acl:for"] && of.dependent !in told && tokens[of.dependent]?.let(::predicate) == true) {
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
        /** Each noun with a day of its own, and the days it has. */
        val dayed = LinkedHashMap<Int, SeriesBuffer<NlpDependency>>()
        for (edge in edges) if (edge.dependent in dates && !cited && edge.governor !in dates && tokens[edge.governor]?.tag?.startsWith("NN") == true && relation(edge).let { it.startsWith("nmod") || it == "compound" } &&
            (definite(edge.governor) || relation(edge) == "compound" && dated(edge.governor))) dayed.getOrPut(edge.governor) { SeriesBuffer() } += edge
        for ((noun, days) in dayed) {
            val e = terms.name(name(noun)); val p = named(noun) ?: continue
            val into = SeriesBuffer<TermCode>(); val kinds = SeriesBuffer<TermCode>()
            into += terms.list(_a[terms.name("mentioned"), e]); into += terms.list(_a[terms.name("clause"), e, terms.name(cause)])
            for (of in under(noun)) if (relation(of).startsWith("nmod:") && relation(of) !in _s["nmod:of", "nmod:for", "nmod:poss"] && of.dependent !in dates)
                named(of.dependent)?.let { q -> into += terms.list(_a[terms.name("hangs"), e, p, terms.literal(relation(of)), q]); kinds(of.dependent, kinds) }
            for (edge in days.drain().view) { into += terms.list(_a[terms.name("dated"), e, p, p, terms.literal(relation(edge)), named(edge.dependent)!!]); kinds(edge.dependent, kinds) }
            val above = HashSet<Int>(); val climb = ArrayDeque(_l[noun])
            while (climb.isNotEmpty()) { val at = climb.removeLast(); for (over in edges) if (over.dependent == at && over.governor != 0) {
                into += terms.list(_a[terms.name("under"), e, terms.literal(lemma(over.governor)!!), terms.literal(relation(over))])
                if (above.add(over.governor)) climb.add(over.governor)
            } }
            kinds(noun, kinds)
            mentions += StatedClause(name(noun), false, at.text, at.begin + sentence.begin, at.begin + sentence.end, quote, into.drain(), kinds.drain())
        }
        val named = mentions.drain()
        return (all.size + named.size) j { i: Int -> if (i >= all.size) named[i - all.size] else {
            val into = SeriesBuffer<TermCode>()
            val kinds = SeriesBuffer<TermCode>()
            val sayer = sayers[all[i]]
            into += if (sayer == null) terms.list(_a[terms.name(if (planned(all[i])) "planned" else if (all[i] in denied) "denied" else "stated"), terms.name(name(all[i]))])
                else terms.list(_a[terms.name(if (all[i] in denied) "saidNot" else "said"), terms.name(name(all[i])), terms.name(name(sayer))])
            atoms(all[i], HashSet(), into, kinds)
            StatedClause(name(all[i]), all[i] in denied, at.text, at.begin + sentence.begin, at.begin + sentence.end, quote, into.drain(), kinds.drain(), places = places)
        } }
    }

    /** The name of a series of reports, by which a case is cited: 193 S.W.3d 509, 2007 WL 2822921. */
    private val REPORTER = Regex("WL|S\\.?W\\.?|F\\.(2d|3d|Supp)?.*|U\\.S\\.|S\\. ?Ct\\.?|Cal\\.(App|Rptr).*")
    private val DAY_YEAR = Regex("^(\\d{1,2})[ ,](\\d{4})(?!\\d)")

    /** Entity tags of things that go by a name of their own. */
    val entities = _s["PERSON", "ORGANIZATION", "LOCATION", "CITY", "STATE_OR_PROVINCE", "COUNTRY", "MISC"]
}
