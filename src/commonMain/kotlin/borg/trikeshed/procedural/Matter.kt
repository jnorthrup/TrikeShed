package borg.trikeshed.procedural

import borg.trikeshed.lib.*
import borg.trikeshed.narsese.Modality
import kotlin.enums.enumEntries

/** A party of one relation, by name, and the roles it fills there. */
class Party(val name: String, val roles: Series<Role>) {
    infix fun fills(role: Role): Boolean = roles.view.any { it isA role }
}

/**
 * One dealing among parties: a contract, an account, an engagement, a suit. Rows bind inside it, so one debt is never paid by
 * another's debtor. Its [facts] are the ones that bear on it; a small model shown the whole record argues from the page limit.
 */
class Relation(val instrument: String, val parties: Series<Party>, val events: Series<Event> = emptySeriesOf(), val facts: String = "")

/** One step of what happened, in the record's words: the first led to the second. */
typealias Link = Twin<String>

/**
 * A matter: its [relations], what happened step by step ([links], from the [breach] to the [loss] where the record names them),
 * and the [terms] the parties set for themselves, which join the table for this matter alone.
 */
class Matter(
    val name: String, val text: String, val relations: Series<Relation>,
    val links: Series<Link> = emptySeriesOf(), val breach: String? = null, val loss: String? = null,
    val terms: Series<Term> = emptySeriesOf(),
) {
    /** How many steps the record puts between the breach and the loss; null where it does not connect them. */
    val degree: Int? by lazy {
        val from = breach
        val to = loss
        if (from == null || to == null) null else {
            var reached = _s[from]
            var steps = 0
            while (to !in reached) {
                val next = reached + links.filter { it.a in reached }.view.map { it.b }
                if (next.size == reached.size) break
                reached = next
                steps++
            }
            steps.takeIf { to in reached }
        }
    }

    /** A loss one step from the breach is direct; one that follows only from a result of the breach is consequential. */
    val lossKind: Event? get() = degree?.let { if (it <= 1) Event.DIRECT_LOSS else Event.CONSEQUENTIAL_LOSS }

    companion object {
        /** The words that show a mark of adhesion. A non-negotiable note is an instrument, not a form nobody could bargain over, so the noun counts. */
        val marks: Map<Event, Regex> = _m[
            Event.STANDARD_FORM j Regex("""\b(form (contract|agreement)|standard(ized)? (form|terms|contract|agreement)|boilerplate|signed [^.]*\bform)\b""", RegexOption.IGNORE_CASE),
            Event.NO_BARGAIN j Regex("""\bnon-?negotiable (form|contract|agreement|terms)\b|\b(no|without( any)?)( real| realistic)? (chance|opportunity|room) to (bargain|negotiate)\b|\b(refused|declined|would not) to negotiate\b""", RegexOption.IGNORE_CASE),
            Event.TAKE_IT_OR_LEAVE_IT j Regex("""\btake[- ]it[- ]or[- ]leave[- ]it\b""", RegexOption.IGNORE_CASE),
            Event.NO_ALTERNATIVE j Regex("""\b(only|sole) (supplier|provider|source)\b|\bno other (supplier|provider|source|way)\b""", RegexOption.IGNORE_CASE),
        ]
    }
}

/** A row that fired in [relation], and whom it binds there. */
class Bound(val number: RowNumber, val term: Term, val relation: Relation, val from: Series<String>, val to: Series<String>) {
    /** Whether a side can argue from it: a rule in force between two different roles. The charter has expired and the booklet only explains. */
    val arguable: Boolean get() = term.authority != Authority.CHARTER && term.authority != Authority.BOOKLET && term.from != term.to
}

/**
 * A matter read through the three frameworks against one generation of the table: what caused the outcome, what the rule is,
 * and what is fair. It is a lookup, done before a model sees anything; a model is handed the rows and answers with their numbers.
 */
class Reading(val matter: Matter, table: Terms = Terms.all) {
    val terms: Terms = if (matter.terms.size == 0) table else table + matter.terms

    /** The marks of adhesion the record shows, by the relation that has a drafter. The doubt is the adherent's: one mark raises it. */
    val adhesions: Series<Join<Relation, Series<Event>>> = matter.relations.filter { r -> r.parties.view.any { it fills Role.DRAFTER } }.map { r ->
        val shown = Event.adhesionMarks.filter { mark -> r.events.view.any { it isA mark } || Matter.marks.getValue(mark).containsMatchIn(matter.text) }
        r j if (shown.isEmpty()) r.events.filter { it == Event.ADHESION } else shown
    }.filter { it.b.size > 0 }.toSeries()

    val bound: Series<Bound> = matter.relations.view.flatMap { relation ->
        val events = relation.events.toList() + adhesions.filter { it.a === relation }.view.flatMap { it.b.view } + listOfNotNull(matter.lossKind)
        terms.fire(Terms.present(relation.parties.view.flatMap { it.roles.view }, events)).view.mapNotNull { number ->
            val term = terms[number]
            val owes = relation.parties.filter { it fills term.from } α { it.name }
            val owed = relation.parties.filter { it fills term.to } α { it.name }
            // A row binds two parties, and nobody to himself: a bank is a creditor too, but not its own.
            val from = owes.filter { name -> owed.view.any { it != name } }
            if (from.size == 0) null else Bound(number, term, relation, from, owed.filter { name -> owes.view.any { it != name } })
        }
    }.distinctBy { it.number }.sortedWith(compareBy({ it.term.framework }, { Subject.closure.id(it.term.subject.ordinal) }, { it.term.authority })).toSeries()

    fun of(framework: Framework): Series<Bound> = bound.filter { it.term.framework == framework }

    /**
     * The strict rows an [equitable] one acts on, where its relief stays a right. Equity acts on the person who holds the right a
     * strict rule gives, for the one who owes it, so the two rows bind the same two parties the other way round. A statute it may
     * not set aside.
     */
    fun actsOn(equitable: Bound): Series<Bound> = of(Framework.DEONTIC).filter { strict ->
        val term = strict.term
        equitable.term.relief?.stays == true && term.authority != Authority.STATUTE && term.authority != Authority.CHARTER && term.force != Modality.MAY && strict.relation === equitable.relation &&
            strict.to.view.any { it in equitable.from } && strict.from.view.any { it in equitable.to }
    }

    /** The row as the page prints it. The charter of 1816 binds nobody now, and its rows say so: which rows of this page carry the duty without it, and what an enactment says of it today. */
    fun line(row: Bound): String {
        fun here(numbers: Series<RowNumber>) = numbers.view.toList().filter { number -> bound.view.any { it.number == number } }.joinToString("") { "[$it]" }
        val expired = if (row.term.authority != Authority.CHARTER) "" else {
            val stands = here(terms.grounds(row.number))
            val current = here(terms.inForce(row.number))
            "; EXPIRED 1836" + (if (stands.isEmpty()) "" else ", but the duty stands in $stands") + (if (current.isEmpty()) "" else "; today see $current")
        }
        return "[${row.number}] ${row.term.sentence(nameOf(row.from, row.term.from), nameOf(row.to, row.term.to))} (${row.term.cite}$expired)"
    }

    /** The people a row binds, by name while they are few. */
    fun nameOf(names: Series<String>, role: Role): String = if (names.size <= 2) names.view.joinToString(" and ") else "each ${role.label}"

    /** The page a person or a model reads: adhesion first and largest, then who is who, then each framework's question and its rows. */
    fun page(vararg frameworks: Framework = Framework.entries.toTypedArray()): String = buildString {
        for ((relation, shown) in adhesions.view) {
            fun filling(role: Role) = relation.parties.filter { it fills role }.view.joinToString(" and ") { it.name }
            fun rows(subject: Subject, framework: Framework) = numbers(of(framework).filter { it.term.subject == subject && it.term.from == Role.DRAFTER && it.relation === relation })
            append("##### ADHESION #####\n")
            append(filling(Role.DRAFTER)).append(" wrote the terms and ").append(filling(Role.ADHERENT)).append(" had to take them. Shown by: ").append(shown.view.joinToString("; ") { it.label }).append(".\n")
            Event.adhesionMarks.filter { it !in shown }.let { if (it.size > 0) append("Still to be shown: ").append(it.view.joinToString("; ") { mark -> mark.label }).append(".\n") }
            append("The benefit of the doubt goes to ").append(filling(Role.ADHERENT)).append(" ").append(rows(Subject.CONSTRUCTION, Framework.DEONTIC)).append(". A court may refuse to enforce what is unfair ")
                .append(rows(Subject.UNCONSCIONABILITY, Framework.EQUITY)).append(". A form is not unfair just for being a form: name the term that is, and say why.\n####################\n\n")
        }
        append(matter.name).append("\n").append(matter.text.trim()).append("\n\nWHO IS WHO\n")
        for (relation in matter.relations.view) append("- ").append(relation.instrument).append(": ")
            .append(relation.parties.view.joinToString("; ") { party -> party.name + " (" + party.roles.view.joinToString(", ") { it.label } + vacancy(relation, party) + ")" }).append("\n")
        for (framework in frameworks) {
            append("\n").append(framework.ordinal + 1).append(". ").append(framework.question.uppercase()).append("\n")
            if (framework == Framework.CAUSAL) append(causation())
            for (row in of(framework).view) {
                append(line(row))
                if (framework == Framework.EQUITY) actsOn(row).let { if (it.size > 0) append(" Acts on ").append(numbers(it)).append(".") }
                append("\n")
            }
        }
    }

    /** The rows in force that bind someone else toward [party]: what its side argues from. The other side argues from the rows [against] it. */
    fun owedTo(party: String): Series<Bound> = bound.filter { row -> row.arguable && party in row.to && row.from.view.any { it != party } }

    fun against(party: String): Series<Bound> = bound.filter { row -> row.arguable && party in row.from && row.to.view.any { it != party } }

    /** One step of a draft for [party]: one row and the facts of its dealing, to be answered in one sentence. The number is put on it here, not by the model. */
    fun step(row: Bound, party: String): String = "FACTS\n" + row.relation.facts.ifBlank { matter.text } + "\n\nRULE\n" + row.term.sentence(nameOf(row.from, row.term.from), nameOf(row.to, row.term.to)) +
        "\n\nIn one plain sentence, apply this rule to these facts for $party. Add no fact and no other rule."

    fun numbers(rows: Series<Bound>): String = rows.view.joinToString("") { "[${it.number}]" }

    /** The counterpart a party's role calls for, where nobody in the relation is named to fill it. */
    fun vacancy(relation: Relation, party: Party): String = party.roles.view.flatMap { it.counterparts.view }.distinct().let { calls ->
        if (calls.isEmpty() || calls.any { role -> relation.parties.view.any { it !== party && it fills role } }) "" else "; no ${calls.first().label} is named"
    }

    fun causation(): String = when (val degree = matter.degree) {
        null -> "The record does not connect a breach to a loss. Say what was done, what it led to, and what is still to be proved.\n"
        else -> "The record puts ${if (degree == 1) "one step" else "$degree steps"} between \"${matter.breach}\" and \"${matter.loss}\", so it is ${matter.lossKind!!.label}.\n"
    }

    /** The sentences of an [answer] that rest on no row of this page: they cite none, or a number the page does not have. */
    fun unsupported(answer: String): Series<String> {
        val here = bound.view.map { it.number }.toSet()
        return sentences(answer).filter { sentence ->
            val cited = Regex("""\[(\d+)]""").findAll(sentence).map { it.groupValues[1].toInt() }.toList()
            cited.isEmpty() || cited.any { it !in here }
        }.toSeries()
    }

    companion object {
        /** A period that ends no sentence: `Smith v. Jones`, `U.S.C.`, `s. 7.2`, `Datacorp, Inc.` */
        val ABBREVIATED = Regex("""(^|[\s.(])(v|vs|s|ss|art|no|inc|co|corp|cir|ed|ex|cas|comm|rep|mr|mrs|ms|dr|[a-z])\.$""", RegexOption.IGNORE_CASE)

        fun sentences(text: String): List<String> = text.split(Regex("""\n+""")).flatMap { line ->
            line.trim().split(Regex("""(?<=[.!?\]])\s+(?=[A-Z0-9"\[])""")).fold(emptyList<String>()) { said, next -> if (said.isNotEmpty() && ABBREVIATED.containsMatchIn(said.last())) said.dropLast(1) + "${said.last()} $next" else said + next }
        }.filter { it.any(Char::isLetter) }

        /** What a model is told before it is shown a page. */
        const val RULES: String = "Answer from the numbered rows only. After every rule you state, give its row number in brackets, like [12]. " +
            "If you need a rule that no row gives, say what is missing. Never name a case, a statute or a rule that is not in a row."
    }
}

/** The constant of [E] that [label] names, however it is spaced or cased. */
inline fun <reified E : Enum<E>> named(label: Any?): E {
    val key = label.toString().trim().uppercase().replace(' ', '_').replace('-', '_')
    return enumEntries<E>().firstOrNull { it.name == key } ?: throw IllegalArgumentException("$label is not one of ${enumEntries<E>().joinToString { it.name.lowercase() }}")
}

private fun Map<*, *>.text(key: String): String = this[key]?.toString()?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("$key is missing")
private fun Map<*, *>.rows(key: String): List<*> = this[key] as? List<*> ?: emptyList<Any?>()

/** A row as its columns name it. A party's own term says so by its authority, contract, unless another is given. */
fun termOf(row: Map<*, *>): Term = Term(
    framework = row["framework"]?.let { named<Framework>(it) } ?: Framework.DEONTIC, authority = row["authority"]?.let { named<Authority>(it) } ?: Authority.CONTRACT,
    cite = row.text("cite"), force = row["force"]?.let { named<Modality>(it) }, from = named(row.text("from")), to = named(row.text("to")), subject = named(row.text("subject")),
    text = row.text("text"), quote = row["quote"]?.toString() ?: "", given = row["given"]?.let { named<Event>(it) }, relief = row["relief"]?.let { named<Relief>(it) },
).also { require((it.force == null) == (it.framework == Framework.CAUSAL)) { "a causal row has no force, and every other row has one" } }

fun Term.columns(): Map<String, Any?> = _m[
    "framework" j framework.label, "authority" j authority.label, "cite" j cite, "force" j force?.key, "from" j from.label, "to" j to.label, "subject" j subject.label,
    "text" j text, "quote" j quote, "given" j given?.name?.lowercase(), "relief" j relief?.name?.lowercase()]

fun matterOf(matter: Map<*, *>): Matter = Matter(
    name = matter.text("name"), text = matter.text("text"),
    relations = matter.rows("relations").map { r ->
        val relation = r as? Map<*, *> ?: throw IllegalArgumentException("a relation is an object")
        Relation(relation.text("instrument"), relation.rows("parties").map { p ->
            val party = p as? Map<*, *> ?: throw IllegalArgumentException("a party is an object")
            Party(party.text("name"), party.rows("roles").map { named<Role>(it) }.toSeries())
        }.toSeries(), relation.rows("events").map { named<Event>(it) }.toSeries(), relation["facts"]?.toString() ?: "")
    }.toSeries(),
    links = matter.rows("links").map { l -> (l as? List<*>)?.takeIf { it.size == 2 }?.let { it[0].toString() j it[1].toString() } ?: throw IllegalArgumentException("a link is a cause and an effect") }.toSeries(),
    breach = matter["breach"]?.toString(), loss = matter["loss"]?.toString(),
    terms = matter.rows("terms").map { termOf(it as? Map<*, *> ?: throw IllegalArgumentException("a term is an object")) }.toSeries(),
)
