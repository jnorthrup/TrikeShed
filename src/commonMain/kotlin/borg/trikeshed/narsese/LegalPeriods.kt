package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.parse.confix.LogicChase
import borg.trikeshed.parse.confix.LogicRule
import borg.trikeshed.parse.confix.LogicStep
import borg.trikeshed.parse.confix.TermCode
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/**
 * The time a rule allows, counted as [law] itself says time is counted; the numbers and the holidays are its facts, only the
 * arithmetic is here:
 *
 *  - `(excludesIntermediate r 11)`: the rule `r` leaves out the day a period runs from and counts the last day, unless that is a
 *    Saturday, a Sunday or a legal holiday, when the period runs to the next day that is none of them; and in a period of fewer
 *    than 11 days it does not count those days at all;
 *  - `(legalHoliday h)`, where `h` is `(day 7 4)`, `(weekday 1 monday 3)`, `(weekday 5 monday last)` or `goodFriday`, and
 *    `(heldFrom h 2023)` the first year of one added since;
 *  - `(substitutes saturday friday)`: a holiday that falls on the first is held on the second.
 */
class LegalPeriods(val law: LogicChase) {
    private val terms = law.terms
    private fun facts(relation: String): List<TermCode> = law.relations[terms.name(relation)]?.rows?.let { rows -> List(rows.n) { law.facts[rows[it]] } } ?: emptyList()
    private fun all(relation: String): List<IntArray> = facts(relation).map { terms.elements(it)!! }
    private fun whole(term: TermCode): Int = requireNotNull(terms.number(term)) { "no number: ${terms.text(term)}" }.toInt()
    private fun weekday(term: TermCode): DayOfWeek = DayOfWeek.valueOf(terms.lexical(term).uppercase())

    private val holidays: List<TermCode> = facts("legalHoliday")
    private val heldFrom: Map<TermCode, Int> = all("heldFrom").associate { it[1] to whole(it[2]) }
    private val substitutes: Map<DayOfWeek, DayOfWeek> = all("substitutes").associate { weekday(it[1]) to weekday(it[2]) }
    /** The fact by which each work counts time. */
    private val counting: Map<TermCode, TermCode> = facts("excludesIntermediate").associateBy { terms.elements(it)!![1] }
    private val years = HashMap<Int, Map<LocalDate, TermCode>>()

    private fun day(holiday: TermCode, year: Int): LocalDate {
        val e = terms.elements(holiday)
        if (e == null) {
            require(terms.lexical(holiday) == "goodFriday") { "no such holiday: ${terms.text(holiday)}" }
            return easter(year).minus(2, DateTimeUnit.DAY)
        }
        val first = LocalDate(year, whole(e[1]), 1)
        if (terms.lexical(e[0]) == "day") return first.plus(whole(e[2]) - 1, DateTimeUnit.DAY)
        val nearest = first.plus((weekday(e[2]).ordinal - first.dayOfWeek.ordinal + 7) % 7, DateTimeUnit.DAY)
        if (terms.lexical(e[3]) != "last") return nearest.plus(7 * (whole(e[3]) - 1), DateTimeUnit.DAY)
        return generateSequence(nearest) { it.plus(7, DateTimeUnit.DAY) }.takeWhile { it.month == first.month }.last()
    }

    /** The days the holidays of [year] are held, each with the fact that makes it one; New Year's Day may be held in the year before. */
    private fun held(year: Int): Map<LocalDate, TermCode> = years.getOrPut(year) {
        holidays.map { it to terms.elements(it)!![1] }.filter { (_, holiday) -> year >= (heldFrom[holiday] ?: year) }.associate { (fact, holiday) ->
            val on = day(holiday, year)
            (substitutes[on.dayOfWeek]?.let { other -> _l[-1, 1].map { on.plus(it, DateTimeUnit.DAY) }.single { it.dayOfWeek == other } } ?: on) to fact
        }
    }

    /** The fact that makes [date] a legal holiday, or null. */
    fun holiday(date: LocalDate): TermCode? = held(date.year)[date] ?: held(date.year + 1)[date]

    /** Whether a period may end on [date]; a holiday that keeps it from that is put among [met]. */
    private fun counted(date: LocalDate, met: MutableCollection<TermCode>): Boolean =
        date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY && holiday(date).let { if (it != null) met.add(it); it == null }

    /** The last day of a period of [count] [unit]s that runs from [from] under [rule], and among [met] the holidays that moved it. */
    fun ends(rule: TermCode, from: LocalDate, count: Int, unit: DateTimeUnit.DateBased, met: MutableCollection<TermCode> = ArrayList()): LocalDate {
        val short = whole(terms.elements(requireNotNull(counting[rule]) { "no rule for counting time: ${terms.text(rule)}" })!![2])
        var at = from
        if (unit == DateTimeUnit.DAY && count < short) {
            var left = count
            while (left > 0) { at = at.plus(1, DateTimeUnit.DAY); if (counted(at, met)) left-- }
        } else at = from.plus(count, unit)
        while (!counted(at, met)) at = at.plus(1, DateTimeUnit.DAY)
        return at
    }

    /** The last day from which a period of [count] [unit]s under [rule] has ended by [by]: the latest an act may be done that must come so long before it. */
    fun starts(rule: TermCode, by: LocalDate, count: Int, unit: DateTimeUnit.DateBased, met: MutableCollection<TermCode> = ArrayList()): LocalDate {
        var at = by.minus(count, unit)
        while (true) {
            met.clear()
            if (ends(rule, at, count, unit, met) <= by) return at
            at = at.minus(1, DateTimeUnit.DAY)
        }
    }

    /**
     * Tell [law] every period its rules ask for, counted from each of [days]: `(periodEnds r s n u d)`, `d` the last day of `n` `u`
     * from `s`, and `(periodStarts r t n u d)`, `d` the last day that is `n` `u` before `t`. Each is derived: its authority is the
     * rule that says how `r` counts, and its premises are that rule and every holiday that moved the day.
     */
    fun tell(days: Iterable<TermCode>) {
        val ends = terms.name("periodEnds"); val starts = terms.name("periodStarts")
        val asked = LinkedHashSet<List<TermCode>>()
        fun walk(term: TermCode) {
            val e = terms.elements(term) ?: return
            if ((e[0] == ends || e[0] == starts) && e.size == 6) asked.add(_l[e[0], e[1], e[3], e[4]]) else e.forEach(::walk)
        }
        for (rule in law.rules.view) walk(rule.given)
        for (day in days) for ((relation, rule, count, unit) in asked) {
            val from = requireNotNull(terms.date(day)) { "no date: ${terms.text(day)}" }
            val length = when (val u = terms.lexical(unit)) {
                "day" -> DateTimeUnit.DAY
                "month" -> DateTimeUnit.MONTH
                "year" -> DateTimeUnit.YEAR
                else -> throw IllegalArgumentException("no unit of time: $u")
            }
            val met = LinkedHashSet<TermCode>()
            val found = if (relation == ends) ends(rule, from, whole(count), length, met) else starts(rule, from, whole(count), length, met)
            val fact = terms.list(_a[relation, rule, day, count, unit, terms.literal(found.toString())])
            val by = counting.getValue(rule)
            val authority = law.sources[by]?.takeIf { it.n > 0 }?.get(0) ?: by
            if (law.tell(fact)) law.steps.getOrPut(fact) { SeriesBuffer(2) } += LogicStep(LogicRule(-1, authority, by, by, fact, closed = true), (_l[by] + met).toIntArray())
        }
    }

    companion object {
        /** Easter Sunday of the Gregorian calendar: the anonymous computus. */
        fun easter(year: Int): LocalDate {
            val a = year % 19; val b = year / 100; val c = year % 100
            val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
            val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
            val m = (a + 11 * h + 22 * l) / 451
            val n = h + l - 7 * m + 114
            return LocalDate(year, n / 31, n % 31 + 1)
        }
    }
}
