package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.*
import kotlinx.datetime.*
import kotlin.test.*

/** Last days worked out by hand from a calendar and the rules' own words. */
class LegalPeriodsTest {
    private val law = LogicChase()
    private val terms = law.terms
    private val periods: LegalPeriods

    init {
        val text = """
            (excludesIntermediate civil 11) (excludesIntermediate appellate 7)
            (legalHoliday (day 1 1)) (legalHoliday (weekday 1 monday 3)) (legalHoliday (weekday 2 monday 3)) (legalHoliday goodFriday) (legalHoliday (weekday 5 monday last))
            (legalHoliday (day 6 19)) (heldFrom (day 6 19) 2023) (legalHoliday (day 7 4)) (legalHoliday (weekday 9 monday 1)) (legalHoliday (weekday 10 monday 2))
            (legalHoliday (day 11 11)) (legalHoliday (weekday 11 thursday 4)) (legalHoliday (day 12 25)) (substitutes sunday monday) (substitutes saturday friday)
            (forall (s t) (if (and (judgment s) (periodEnds civil s 30 day t)) (due s t)))
        """.trimIndent()
        for (sentence in LogicSyntax.CLIF.index(ByteArraySeries(text.encodeToByteArray()), terms.store).facet(ConfixIndexK.Sentences).view)
            law.read(terms.read(sentence), terms.name("rules"))
        periods = LegalPeriods(law)
    }

    private fun ends(from: String, count: Int, unit: DateTimeUnit.DateBased = DateTimeUnit.DAY, rule: String = "civil"): String =
        periods.ends(terms.name(rule), LocalDate.parse(from), count, unit).toString()

    @Test fun aLastDayThatIsNoWorkingDayRunsToTheNext() {
        assertEquals("2022-06-17", ends("2022-05-18", 30))
        // The advisory comment to Rule 6.01: November 9 a Saturday, November 11 a legal holiday, so the end of Tuesday, November 12.
        assertEquals("2024-11-12", ends("2024-10-10", 30))
        assertEquals("2024-04-01", ends("2024-02-28", 30), "Good Friday, March 29")
        assertEquals("2023-05-18", ends("2022-05-18", 1, DateTimeUnit.YEAR))
    }

    @Test fun aHolidayIsHeldWhereItsSubstituteFalls() {
        assertEquals("2026-07-06", ends("2026-06-03", 30), "July 4, 2026 is a Saturday, held Friday July 3")
        assertEquals("2028-01-03", ends("2027-12-01", 30), "New Year's Day 2028 is a Saturday, held December 31")
        assertEquals("2022-06-20", ends("2022-05-20", 30), "June 19 was no legal holiday before 2023")
        assertEquals("2023-06-20", ends("2023-05-20", 30))
    }

    @Test fun aShortPeriodLeavesOutWeekendsAndHolidays() {
        assertEquals("2024-07-12", ends("2024-06-27", 10))
        assertEquals("2024-07-08", ends("2024-06-27", 10, rule = "appellate"), "ten days are not fewer than seven")
        assertEquals("2024-06-30", periods.starts(terms.name("civil"), LocalDate.parse("2024-07-08"), 5, DateTimeUnit.DAY).toString())
    }

    @Test fun easterFallsWhereTheTablesPutIt() {
        for (day in _l["2008-03-23", "2024-03-31", "2025-04-20", "2026-04-05", "2038-04-25"]) assertEquals(LocalDate.parse(day), LegalPeriods.easter(day.take(4).toInt()))
    }

    @Test fun aPeriodIsDerivedFromTheRuleThatCountsItAndTheHolidayThatMovedIt() {
        val day = terms.literal("2024-10-10")
        law.tell(terms.list(_a[terms.name("judgment"), day]))
        periods.tell(_l[day])
        law.run()
        assertTrue(law.holds(terms.list(_a[terms.name("due"), day, terms.literal("2024-11-12")])))
        val period = law.steps.keys.single { terms.text(it).startsWith("(<periodEnds>") }
        val step = law.steps.getValue(period)[0]
        assertEquals("rules", terms.lexical(step.rule.source))
        assertEquals(_l["excludesIntermediate", "legalHoliday"], step.premises.map { terms.lexical(terms.head(it)) })
        assertEquals("(<legalHoliday> (<day>", terms.text(step.premises[1]).substringBefore(" \""))
    }

    @Test fun aRuleThatDoesNotSayHowItCountsIsRefused() {
        assertFailsWith<IllegalArgumentException> { ends("2024-10-10", 30, rule = "criminal") }
    }
}
