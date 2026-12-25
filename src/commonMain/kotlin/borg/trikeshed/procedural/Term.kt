package borg.trikeshed.procedural

import borg.trikeshed.collections.bits.*
import borg.trikeshed.collections.bits.IntAccumulator
import borg.trikeshed.lib.*
import borg.trikeshed.narsese.ClassRete
import borg.trikeshed.narsese.Modality

/** A row's number, from 1 up, as a page prints it and a model answers it; 0 says that no row answers. */
typealias RowNumber = Int

/**
 * One row: what [from] must, may or must not do toward [to], once [given] has happened, in words that [cite] prints. A causal
 * row says what an event leads to and has no [force]; an equity row says what [relief] follows. The [quote] is the source's.
 */
class Term(
    val framework: Framework, val authority: Authority, val cite: String, val force: Modality?,
    val from: Role, val to: Role, val subject: Subject,
    val text: String, val quote: String,
    val given: Event? = null, val relief: Relief? = null,
) {
    /** The cardinals this row waits on. It fires when every one of them is present, so their count is all it has to check. */
    val needs: IntArray get() = listOfNotNull(from.cardinal, to.cardinal, given?.cardinal).distinct().toIntArray()

    val sentence: String get() = sentence("the ${from.label}", "the ${to.label}")

    /** The row said of whoever stands on its two sides. */
    fun sentence(who: String, whom: String): String = if (force == null) text else ((given?.let { "After ${it.label}, $who" } ?: who) + " ${force.key.replace('-', ' ')} $text" +
        (if (to == Role.PARTY || to == from) "" else " (toward $whom)") + "." + (relief?.let { " Relief: ${it.label}." } ?: "")).replaceFirstChar { it.uppercase() }
}

/**
 * A generation of the table. Its rows are matched in one pass: the cardinals present and the rows' own are one Roaring AND, and
 * a row fires when as many of its cardinals met as it has. Nothing here changes; a table that grows or loses rows is the next
 * generation, by [plus] and [strike], and a row keeps its number in every one of them.
 */
class Terms(val rows: Series<Term>, val struck: RoaringSeries = RoaringSeries.EMPTY) {
    val arity: IntArray = IntArray(rows.size) { rows[it].needs.size }
    val rete: ClassRete

    init {
        val keys = LongArray(arity.sum())
        var n = 0
        for (row in 0 until rows.size) for (cardinal in rows[row].needs) keys[n++] = packInts(cardinal, row)
        rete = ClassRete(keys, LongArray(n))
    }

    operator fun get(number: RowNumber): Term = rows[number - 1]

    operator fun plus(more: Series<Term>): Terms = Terms(rows + more, struck)

    /** This table without the rows [out] picks. */
    fun strike(out: (Term) -> Boolean): Terms = Terms(rows, struck or RoaringSeries.of((0 until rows.size).filter { out(rows[it]) }))

    /** The numbers of the rows whose every cardinal is in [present]. */
    fun fire(present: RoaringSeries): Series<RowNumber> {
        val met = IntArray(rows.size)
        for (match in rete.fire(present)) met[rete.consequent(match)]++
        val out = IntAccumulator(16)
        for (row in met.indices) if (met[row] == arity[row] && !struck.contains(row)) out.add(row + 1)
        return out.toIntArray().toSeries()
    }

    /**
     * The rows of unwritten law that [number] is a case of, with the same force. They are what still imposes the duty when every
     * enactment is struck from the table, so a row that has one is [infallible], and they are the reason. It is the duty they
     * carry, not the figures and dates an enactment puts on it.
     */
    fun grounds(number: RowNumber): Series<RowNumber> {
        val row = this[number]
        if (row.force == null || row.force == Modality.MAY) return emptySeriesOf()
        return fire(present(_l[row.from, row.to], listOfNotNull(row.given))).view.toList().filter {
            val ground = this[it]
            it != number && ground.authority.ground && ground.force == row.force && row isCaseOf ground
        }.toSeries()
    }

    /** The causal rows that say what gives rise to the duty of [number]. */
    fun causes(number: RowNumber): Series<RowNumber> =
        (1..rows.size).filter { this[it].let { cause -> cause.framework == Framework.CAUSAL && !struck.contains(it - 1) && this[number] isCaseOf cause } }.toSeries()

    fun infallible(number: RowNumber): Boolean = grounds(number).size > 0

    /** Today's enactments on the subject of [number], between the same two sides, whichever of them they bind. */
    fun inForce(number: RowNumber): Series<RowNumber> {
        val row = this[number]
        val turned = Term(row.framework, row.authority, row.cite, row.force, row.to, row.from, row.subject, row.text, row.quote)
        return (1..rows.size).filter { this[it].authority == Authority.STATUTE && !struck.contains(it - 1) && (this[it] answersFor row || this[it] answersFor turned) }.toSeries()
    }

    companion object {
        /** Every cardinal that holds of a relation where [roles] are filled and [events] happened: each one, and all it is a case of. */
        fun present(roles: Iterable<Role>, events: Iterable<Event>): RoaringSeries {
            val out = IntAccumulator()
            for (role in roles) out.addAll(Role.closure.selfAndAncestorIds(role.ordinal))
            for (event in events) for (id in Event.closure.selfAndAncestorIds(event.ordinal).toIntArray()) out.add(Role.entries.size + id)
            return out.toRoaring()
        }

        val all: Terms by lazy { Terms(causes + unwritten + charter + statutes + equity + firm + moneyMechanics) }
    }
}

/** The same duty, on sides and of a kind that are cases of the other row's. */
infix fun Term.isCaseOf(other: Term): Boolean = from isA other.from && to isA other.to && subject isA other.subject

/** Whether two rows speak to the same relation on the same subject, whichever of them is the broader. */
infix fun Term.answersFor(other: Term): Boolean =
    (from isA other.from || other.from isA from) && (to isA other.to || other.to isA to) && (subject isA other.subject || other.subject isA subject)
