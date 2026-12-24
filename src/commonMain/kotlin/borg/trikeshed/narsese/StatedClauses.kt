package borg.trikeshed.narsese

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*
import borg.trikeshed.nlp.NlpDependency
import borg.trikeshed.nlp.NlpDocument
import borg.trikeshed.nlp.NlpSentence
import borg.trikeshed.nlp.NlpToken
import borg.trikeshed.parse.confix.LogicTerms
import borg.trikeshed.parse.confix.TermCode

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
 *  - `(nsubj:pass e defendant)`, `(obl:with e process)`: each dependent of the head by its enhanced relation, as the phrase it heads;
 *  - `(xcomp e f)`: a clause the head governs, with atoms of its own but neither stated nor denied;
 *  - of the phrases themselves, `(noun "decree of court" 'decree')` the head noun, whose kind the phrase is, and
 *    `(ner King 'PERSON')` where the parser tags it as a named entity.
 *
 * A clause has a subject: a citation (`See Smith v. Clay`) or a heading states nothing. Only the main clause of a sentence,
 * its `and`/`but` conjuncts and, in a narrative of the past, the clause it came `after` or `when` are stated: a condition, a
 * relative clause or a reported one is not the text's own assertion. A sentence [NormClauses.maySupplyPositivePremise]
 * excludes yields nothing, save what is read here by its attachment: a negator on a stated clause's head, or a `no` on its
 * subject or object, denies that clause; a verb of [reporting] that governs no clause reports nothing, it is the act itself
 * (a party appears, a court denies a motion); a relative pronoun only opens a clause that is not filed; and the month of May
 * is a date.
 */
object StatedClauses {
    val negators = _s["not", "never", "no", "n't"]
    val conjoined = _s["conj:and", "conj:but"]
    val reporting = _s["say", "claim", "allege", "suggest", "report", "assert", "argue", "deny", "dispute", "appear"]
    /** Relations that hold no phrase of the clause: its function words, and the attachments read on their own. */
    val closed = _s["punct", "det", "aux", "aux:pass", "cc", "cc:preconj", "mark", "advmod", "neg", "ref", "discourse", "expl", "root", "cop", "case"]

    /** The clauses [doc] states of [cause], named under [source]. */
    fun read(doc: NlpDocument, source: String, cause: String, terms: LogicTerms): Series<StatedClause> {
        val out = SeriesBuffer<StatedClause>()
        for (sentence in doc.sentences.view) for (clause in clauses(doc, sentence, source, cause, terms).view) out += clause
        return out.drain()
    }

    fun clauses(doc: NlpDocument, sentence: NlpSentence, source: String, cause: String, terms: LogicTerms): Series<StatedClause> {
        val tokens = sentence.tokens.view.associateBy { it.index }
        val edges = sentence.dependencies.view.toList().filter { it.governorCopy == 0 && it.dependentCopy == 0 }
        fun relation(edge: NlpDependency) = edge.relation.lowercase()
        fun under(head: Int) = edges.filter { it.governor == head }
        fun predicate(t: NlpToken) = t.tag.startsWith("VB") || under(t.index).any { relation(it) == "cop" }

        /** The tense is on the auxiliary or copula where there is one: "was served", "did not answer". */
        fun past(index: Int) = (under(index).firstOrNull { relation(it) in _s["aux", "aux:pass", "cop"] }?.dependent ?: index).let { tokens[it]?.tag == "VBD" }

        val read = HashSet<Int>()
        val heads = LinkedHashSet<Int>()
        fun state(index: Int) {
            val head = tokens[index] ?: return
            if (!predicate(head) || under(index).none { relation(it).startsWith("nsubj") } || !heads.add(index)) return
            for (edge in under(index)) when {
                relation(edge) in conjoined -> state(edge.dependent)
                relation(edge).startsWith("advcl") && past(index) && past(edge.dependent) -> {
                    val mark = under(edge.dependent).firstOrNull { relation(it) in _s["mark", "advmod"] && tokens[it.dependent]?.lemma?.lowercase() in _s["after", "when"] }
                    if (mark != null) { read.add(mark.dependent); state(edge.dependent) }
                }
                // "after the hearing", "before trial": a time, not a condition.
                relation(edge).startsWith("obl") && past(index) -> for (case in under(edge.dependent))
                    if (relation(case) == "case" && tokens[case.dependent]?.lemma?.lowercase() in _s["after", "before"]) read.add(case.dependent)
            }
        }
        for (edge in edges) if (edge.governor == 0) state(edge.dependent)

        // A negator belongs to the clause it denies: on its head, or as the determiner of its subject or object.
        val denied = HashSet<Int>()
        for (edge in edges) if (tokens[edge.dependent]?.lemma?.lowercase() in negators) {
            val at = if (relation(edge) != "det") edge.governor
                else edges.firstOrNull { it.dependent == edge.governor && it.governor in heads && relation(it) in _s["nsubj", "nsubj:pass", "obj"] }?.governor
            if (at != null && at in heads) { denied.add(at); read.add(edge.dependent) }
        }
        // "could not find" did not find: inability denies the act as plainly as a past tense does.
        for (edge in edges) if (edge.governor in denied && relation(edge) == "aux" && tokens[edge.dependent]?.lemma?.lowercase() in _s["can", "could"]) read.add(edge.dependent)
        val governed = heads + heads.flatMap { h -> under(h).filter { relation(it) == "xcomp" }.map { it.dependent } }
        for (t in tokens.values) if (t.lemma.lowercase() in reporting && (t.tag.startsWith("NN") || t.index in governed && under(t.index).let { own ->
                own.none { relation(it) in _s["ccomp", "parataxis"] } && (own.none { relation(it) == "xcomp" } || own.any { relation(it) == "obj" }) }) ||
                t.ner == "DATE" && t.tag == "NNP" || edges.any { it.dependent == t.index && relation(it) == "ref" }) read.add(t.index)
        if (heads.isEmpty() || !NormClauses.maySupplyPositivePremise(doc, sentence, pastTense = true, read = read)) return emptySeriesOf()

        /** A named entity keeps its own spelling: the party King is not the king. */
        fun word(t: NlpToken): String = if (t.ner in entities) t.word else t.lemma.lowercase()
        fun phrase(t: NlpToken, complement: Boolean = true): String? {
            val of = if (complement) under(t.index).firstOrNull { relation(it) == "nmod:of" }?.let { tokens[it.dependent] }?.let { phrase(it, false) } else null
            if (!t.tag.startsWith("NN")) return of
            val before = under(t.index).filter { it.dependent < t.index && relation(it) in _s["compound", "amod", "nmod:poss"] }.mapNotNull { tokens[it.dependent] }
                .filter { !it.tag.startsWith("PRP") && it.lemma.lowercase() !in _s["such", "said", "same", "mr.", "mrs.", "ms.", "dr."] }.sortedBy { it.index }
            return (before.map(::word) + word(t) + listOfNotNull(of?.let { "of $it" })).joinToString(" ")
        }
        fun name(head: Int) = "$source#${sentence.index}.$head"
        fun atoms(head: Int, seen: MutableSet<Int>, into: SeriesBuffer<TermCode>, kinds: SeriesBuffer<TermCode>) {
            if (!seen.add(head)) return
            val e = terms.name(name(head))
            into += terms.list(_a[terms.name("clause"), e, terms.name(cause)])
            into += terms.list(_a[terms.name("head"), e, terms.literal(tokens.getValue(head).lemma.lowercase())])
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
                    else -> phrase(dependent)?.let {
                        val named = terms.name(it)
                        into += terms.list(_a[terms.name(relation), e, named])
                        if (dependent.tag.startsWith("NN")) kinds += terms.list(_a[terms.name("noun"), named, terms.literal(dependent.lemma.lowercase())])
                        if (dependent.ner in entities) kinds += terms.list(_a[terms.name("ner"), named, terms.literal(dependent.ner)])
                    }
                }
            }
        }
        val quote = doc.text.substring(sentence.begin, sentence.end)
        val stated = heads.toList()
        return stated.size j { i: Int ->
            val into = SeriesBuffer<TermCode>()
            val kinds = SeriesBuffer<TermCode>()
            into += terms.list(_a[terms.name(if (stated[i] in denied) "denied" else "stated"), terms.name(name(stated[i]))])
            atoms(stated[i], HashSet(), into, kinds)
            StatedClause(name(stated[i]), stated[i] in denied, sentence.begin, sentence.end, quote, into.drain(), kinds.drain())
        }
    }

    /** Entity tags of things that go by a name of their own. */
    val entities = _s["PERSON", "ORGANIZATION", "LOCATION", "CITY", "STATE_OR_PROVINCE", "COUNTRY", "MISC"]
}
