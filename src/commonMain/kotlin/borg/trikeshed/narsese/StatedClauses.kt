package borg.trikeshed.narsese

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*
import borg.trikeshed.nlp.NlpDependency
import borg.trikeshed.nlp.NlpDocument
import borg.trikeshed.nlp.NlpSentence
import borg.trikeshed.nlp.NlpToken
import borg.trikeshed.parse.confix.LogicTerms
import borg.trikeshed.parse.confix.TermCode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month

/**
 * A main clause a text states, or states not to be so ([denied]). [name] is its head's token in its sentence, the term its
 * [atoms] are about; [quote] is the sentence, at `[begin, end)` of the text. Its [kinds] are of its words, not of what it
 * states: they hold of a phrase wherever it stands, so they are no evidence from this clause.
 */
class StatedClause(val name: String, val denied: Boolean, val begin: Int, val end: Int, val quote: String, val atoms: Series<TermCode>, val kinds: Series<TermCode>)

/**
 * What a parsed text states as fact, as ground atoms in the parser's own terms, for a lexicon of CLIF axioms to read:
 *
 *  - `(clause e c)`: `e` is a clause of the cause `c`, and `(stated e)` or `(denied e)`;
 *  - `(head e 'serve')`: the lemma of its head, and `(case e 'in')` that of a preposition the head stands under;
 *  - `(nsubj:pass e defendant)`, `(obl:with e process)`: each dependent of the head by its enhanced relation, as the phrase it
 *    heads; a full date is the phrase '2026-03-03';
 *  - `(dated e order order 'nmod:of' '2024-05-30')`: a date that hangs, however deep, under a phrase of the clause: that phrase,
 *    the one the date hangs on, and by which relation;
 *  - `(xcomp e f)`: a clause the head governs, and `(acl e f)`: one that says what its object is or is to do (an order denying the
 *    motion, a motion to dismiss), each with atoms of its own but neither stated nor denied;
 *  - of the phrases themselves, `(noun "decree of court" 'decree')` the head noun, whose kind the phrase is, `(nmod:for p q)` the
 *    phrase that completes it, `(compound q 'summary')` or `(amod q 'new')` what qualifies it, and `(ner King 'PERSON')` where the
 *    parser tags it as a named entity.
 *
 * A clause has a subject: a citation (`See Smith v. Clay`) or a heading states nothing, but a sentence a heading has run into is
 * still read. The main clause of a sentence is stated, its `and`/`but` conjuncts and, in a narrative of the past, the clause it
 * came `after` or `when` and the relative clause that tells more of one thing in it (a motion which the court granted, an
 * affidavit filed April 30, whose noun is then what was filed). A condition or a reported clause is not the text's own assertion.
 *
 * A run of conjoined clauses stands or falls on its own words and those of a condition on it, by
 * [NormClauses.maySupplyPositivePremise]; the words of a clause it merely holds, and of a quoted title, are not its own. Beyond
 * that filter these are read by their attachment: a negator on a stated clause's head, or a `no` on its subject or object,
 * denies that clause; a verb of [reporting] that governs no clause reports nothing, it is the act itself (a party appears, a
 * court denies a motion); an `or` below the clause's own subject and object leaves the act certain (a motion to alter or amend);
 * a relative pronoun and its preposition only open a clause; and the month of May is a date.
 */
object StatedClauses {
    val negators = _s["not", "never", "no", "n't"]
    val conjoined = _s["conj:and", "conj:but"]
    val reporting = _s["say", "claim", "allege", "suggest", "report", "assert", "argue", "deny", "dispute", "appear"]
    /** The words that make what they open a condition or a time on the clause they stand under. */
    val conditions = _s["if", "unless", "until", "when", "whenever", "before", "after", "whether", "assuming", "provided"]
    /** Determiners of no one thing: what is said of `any motion` tells of no motion. */
    val general = _s["any", "every", "each", "no", "either", "neither", "whatever", "whichever"]
    /** Relations that hold no phrase of the clause: its function words, and the attachments read on their own. */
    val closed = _s["punct", "det", "aux", "aux:pass", "cc", "cc:preconj", "mark", "advmod", "neg", "ref", "discourse", "expl", "root", "cop", "case"]

    /** The clauses [doc] states of [cause], named under [source]. */
    fun read(doc: NlpDocument, source: String, cause: String, terms: LogicTerms): Series<StatedClause> {
        val out = SeriesBuffer<StatedClause>()
        for (sentence in doc.sentences.view) for (clause in clauses(doc, sentence, source, cause, terms).view) out += clause
        return out.drain()
    }

    /** The full dates of [sentence], each under the token of it that the others hang on: the month in one parser, the day in another. */
    fun dates(sentence: NlpSentence): Map<Int, LocalDate> {
        val out = HashMap<Int, LocalDate>()
        val tokens = sentence.tokens
        for (i in 0 until tokens.size) {
            val month = Month.entries.firstOrNull { it.name.equals(tokens[i].word, ignoreCase = true) } ?: continue
            val rest = (i + 1 until minOf(i + 4, tokens.size)).filter { tokens[it].word != "," }
            val day = rest.getOrNull(0)?.let { tokens[it].word.toIntOrNull() } ?: continue
            val year = rest.getOrNull(1)?.let { tokens[it].word }?.takeIf { it.length == 4 }?.toIntOrNull() ?: continue
            val first = LocalDate(year, month, 1)
            val date = LocalDate.fromEpochDays(first.toEpochDays() + day - 1).takeIf { it.month == month } ?: continue
            val span = tokens[i].index..tokens[rest[1]].index
            out[span.firstOrNull { at -> sentence.dependencies.view.any { it.dependent == at && it.governor !in span } } ?: tokens[i].index] = date
        }
        return out
    }

    fun clauses(doc: NlpDocument, sentence: NlpSentence, source: String, cause: String, terms: LogicTerms): Series<StatedClause> {
        val tokens = sentence.tokens.view.associateBy { it.index }
        val edges = sentence.dependencies.view.toList().filter { it.governorCopy == 0 && it.dependentCopy == 0 }
        val dates = dates(sentence)
        fun relation(edge: NlpDependency) = edge.relation.lowercase()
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
                r.startsWith("advcl") && under(edge.dependent).none { relation(it) in _s["mark", "advmod", "case"] && lemma(it.dependent) in conditions } ||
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
        for (edge in edges) if (relation(edge) == "ref") { read.add(edge.dependent); if (edges.any { it.dependent == edge.dependent - 1 && relation(it) == "case" }) read.add(edge.dependent - 1) }

        val denied = HashSet<Int>()
        val stated = LinkedHashSet<Int>()
        /** State the run of clauses that [index] opens, if its words let it, and what its relative clauses tell. */
        fun state(index: Int) {
            val run = heads(index)
            if (run.isEmpty() || run.any { it in stated }) return
            val own = HashSet<Int>()
            // A negator belongs to the clause it denies: on its head, or as the determiner of its subject or object.
            for (edge in edges) if (lemma(edge.dependent) in negators) {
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
            for (edge in edges) if (relation(edge) == "cc" && lemma(edge.dependent) == "or" &&
                edges.none { it.dependent == edge.governor && relation(it).startsWith("conj") && it.governor in core }) own.add(edge.dependent)
            val words = words(run)
            if (!NormClauses.maySupplyPositivePremise(doc, sentence, pastTense = true, read = read + own + (tokens.keys - words))) return
            stated.addAll(run)
            for (edge in edges) if ((relation(edge) == "acl:relcl" || edge.dependent in told) && edge.governor in words && past(edge.dependent) && run.all { past(it) && it !in denied } &&
                under(edge.governor).none { relation(it) == "det" && lemma(it.dependent) in general }) state(edge.dependent)
        }
        for (edge in edges) if (edge.governor == 0) {
            if (tokens[edge.dependent]?.let(::predicate) == true) state(edge.dependent)
            // A heading or a page number run into the sentence leaves its clause under the heading's own noun.
            else for (run in under(edge.dependent)) if (relation(run) in _s["dep", "parataxis"]) state(run.dependent)
        }

        /** A named entity keeps its own spelling: the party King is not the king. */
        fun word(t: NlpToken): String = if (t.ner in entities) t.word else t.lemma.lowercase()
        fun phrase(t: NlpToken, complement: Boolean = true): String? {
            val (of, `for`) = _l["of", "for"].map { by -> if (!complement) null else under(t.index).firstOrNull { relation(it) == "nmod:$by" && it.dependent !in dates }
                ?.let { tokens[it.dependent] }?.let { phrase(it, false) }?.let { "$by $it" } }
            if (!t.tag.startsWith("NN")) return of?.removePrefix("of ")
            val before = under(t.index).filter { it.dependent < t.index && it.dependent !in dates && relation(it) in _s["compound", "amod", "nmod:poss"] }.mapNotNull { tokens[it.dependent] }
                .filter { !it.tag.startsWith("PRP") && it.lemma.lowercase() !in _s["such", "said", "same", "mr.", "mrs.", "ms.", "dr."] }.sortedBy { it.index }
            val name = under(t.index).filter { it.dependent > t.index && it.dependent !in dates && relation(it) == "flat" }.mapNotNull { tokens[it.dependent] }.sortedBy { it.index }
            return (before.map(::word) + word(t) + name.map(::word) + listOfNotNull(of, `for`)).joinToString(" ")
        }
        fun named(index: Int): TermCode? = dates[index]?.let { terms.literal(it.toString()) } ?: tokens[index]?.let { phrase(it) }?.let(terms::name)
        fun kinds(index: Int, into: SeriesBuffer<TermCode>) {
            val t = tokens.getValue(index); val p = named(index) ?: return
            if (index in dates) { into += terms.list(_a[terms.name("ner"), p, terms.literal("DATE")]); return }
            if (t.tag.startsWith("NN")) into += terms.list(_a[terms.name("noun"), p, terms.literal(t.lemma.lowercase())])
            if (t.ner in entities) into += terms.list(_a[terms.name("ner"), p, terms.literal(t.ner)])
            for (edge in under(index)) if (edge.dependent !in dates) when (val r = relation(edge)) {
                "compound", "amod" -> into += terms.list(_a[terms.name(r), p, terms.literal(tokens.getValue(edge.dependent).lemma.lowercase())])
                "nmod:of", "nmod:for" -> tokens[edge.dependent]?.let { phrase(it, false) }?.let(terms::name)?.takeIf { it != p }?.let { q ->
                    into += terms.list(_a[terms.name(r), p, q])
                    into += terms.list(_a[terms.name("noun"), q, terms.literal(lemma(edge.dependent)!!)])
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
        return all.size j { i: Int ->
            val into = SeriesBuffer<TermCode>()
            val kinds = SeriesBuffer<TermCode>()
            into += terms.list(_a[terms.name(if (all[i] in denied) "denied" else "stated"), terms.name(name(all[i]))])
            atoms(all[i], HashSet(), into, kinds)
            StatedClause(name(all[i]), all[i] in denied, sentence.begin, sentence.end, quote, into.drain(), kinds.drain())
        }
    }

    /** Entity tags of things that go by a name of their own. */
    val entities = _s["PERSON", "ORGANIZATION", "LOCATION", "CITY", "STATE_OR_PROVINCE", "COUNTRY", "MISC"]
}
