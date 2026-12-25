package borg.trikeshed.procedural

import borg.trikeshed.collections.bits.*
import borg.trikeshed.lib.*
import borg.trikeshed.narsese.Modality
import borg.trikeshed.procedural.Role.*
import kotlin.math.abs
import kotlin.math.round
import kotlin.random.Random
import kotlin.test.*
import kotlinx.coroutines.test.runTest

class ProceduralTest {
    private val table = Terms.all

    private fun relation(vararg parties: Join<String, Series<Role>>, events: Series<Event> = emptySeriesOf()) =
        Relation("the dealing", (parties.size j { i: Int -> Party(parties[i].a, parties[i].b) }), events)

    @Test fun aRoleIsACaseOfItsParentsAndCallsForTheirCounterparts() {
        assertTrue(DEPOSITARY isA DEBTOR && BANK isA DEPOSITARY && BANK isA LENDER && MANAGING_PARTNER isA FIDUCIARY)
        assertFalse(DEBTOR isA DEPOSITARY || DEPOSITOR isA DEBTOR)
        assertEquals(_l[DEPOSITARY], DEPOSITOR.counterparts.toList())
        assertEquals(_l[CORPORATION], CASHIER.counterparts.toList())
        assertTrue(BANK.counterparts.toList().containsAll(_l[DEPOSITOR, HOLDER, BORROWER, SOVEREIGN]))
        assertEquals(0, PARTY.counterparts.size)
    }

    /** One Roaring AND and a count, against the definition: a row fires when everything it waits on is present. */
    @Test fun onePassFiresWhatEveryRowsOwnConditionsSay() {
        val random = Random(1816)
        repeat(400) {
            val present = Terms.present(Role.entries.shuffled(random).take(random.nextInt(0, 7)), Event.entries.shuffled(random).take(random.nextInt(0, 3)))
            assertEquals((1..table.rows.size).filter { row -> table[row].needs.all(present::contains) }, table.fire(present).toList())
        }
    }

    @Test fun aRowKeepsItsNumberWhenTheTableGrowsAndWhenOthersAreStruck() {
        val present = Terms.present(_l[DEPOSITARY, DEPOSITOR], emptyList())
        val before = table.fire(present).toList()
        val clause = Term(Framework.DEONTIC, Authority.CONTRACT, "Account agreement, s. 4", Modality.MAY, DEPOSITARY, DEPOSITOR, Subject.DEMAND, "ask for seven days' notice", "")
        val grown = table + s_[clause]
        assertEquals(before + (table.rows.size + 1), grown.fire(present).toList())
        val struck = grown.strike { it.authority == Authority.STATUTE }
        assertEquals((before + (table.rows.size + 1)).filter { grown[it].authority != Authority.STATUTE }, struck.fire(present).toList())
        assertEquals(before, table.fire(present).toList())
    }

    /** The answer to "what is infallible": the charter's duties that unwritten law imposes too, with every enactment struck, the charter's own among them. */
    @Test fun whatTheCharterOwesWithoutAnyEnactment() {
        val charterRows = (1..table.rows.size).filter { table[it].authority == Authority.CHARTER }
        assertEquals(
            _l["1 SHARES", "2 ACCOUNT", "3 SHARES", "4 RESTITUTION", "4 CUSTODY", "4 COMPENSATION", "6 INTEREST", "7 TERM", "10 COMPENSATION", "11 art. 6 LOYALTY", "11 art. 8 PAYMENT",
                "11 art. 12 PAYMENT", "11 art. 12 TRANSFER", "11 art. 13 STATEMENT", "17 DEMAND", "17 DEMAND", "21 EXCLUSIVITY", "23 HEARING"],
            charterRows.filter(table::infallible).map { table[it].cite.substringAfter("s. ") + " " + table[it].subject })
        val unwrittenAlone = table.strike { !it.authority.ground }
        for (row in charterRows.filter(table::infallible)) {
            assertEquals(table.grounds(row).toList(), unwrittenAlone.grounds(row).toList())
            assertTrue(table.grounds(row).view.none { table[it].authority == Authority.STATUTE || table[it].authority == Authority.CHARTER })
        }
        // Gold and silver, the twelve per cent and the six per cent were the enactment's own, and went with it.
        for (subject in _l[Subject.MEDIUM, Subject.PENALTY, Subject.RATE]) assertTrue(charterRows.filter { table[it].subject == subject }.none(table::infallible))
    }

    @Test fun everyDollarOwedOnOneSideIsOwnedOnTheOther() {
        assertEquals((1..41).toList(), illustrations.toList().map { it.number })
        for (illustration in illustrations.view) for (sheet in illustration.postings.toList().map { it.sheet }.distinct())
            assertEquals(illustration.sum(sheet, Side.ASSET) { true }, illustration.sum(sheet, Side.LIABILITY) { true }, "illustration ${illustration.number}, ${sheet.label}")
    }

    /** Page 11 of the booklet, as printed: required, excess. */
    @Test fun expansionIsThePrintedTable() {
        val printed = _m[1 j (1900 j 8100), 2 j (2710 j 7290), 3 j (3439 j 6561), 4 j (4095 j 5905), 5 j (4686 j 5314), 6 j (5217 j 4783), 7 j (5695 j 4305), 8 j (6126 j 3874),
            9 j (6513 j 3487), 10 j (6862 j 3138), 20 j (8906 j 1094)]
        val stages = expansion(10_000.0, 0.10, 20)
        for ((stage, figures) in printed) {
            assertEquals(figures.a, round(stages[stage].required).toInt(), "stage $stage")
            assertEquals(figures.b, round(stages[stage].excess).toInt(), "stage $stage")
        }
        // The requirement has been zero since 2020, and there is no multiple of nothing.
        assertFailsWith<IllegalArgumentException> { expansion(10_000.0, 0.0, 20) }
    }

    private val friday = Matter(
        "Wilkins v. Datacorp", "Section 7.2 bars consequential damages; our claim is for direct damages. Wilkins signed a non-negotiable form.",
        s_[relation("Wilkins" j s_[ADHERENT], "Datacorp" j s_[DRAFTER], events = s_[Event.BREACH]), relation("Wilkins" j s_[COMPLAINANT], "Datacorp" j s_[DEFENDANT], "the court" j s_[COURT])],
        terms = s_[Term(Framework.DEONTIC, Authority.CONTRACT, "Agreement, s. 7.2", Modality.MUST_NOT, ADHERENT, DRAFTER, Subject.RECOVERY, "recover consequential damages", "")])

    @Test fun adhesionLeadsThePageAndEquityActsOnTheClause() {
        val reading = Reading(friday)
        assertEquals(_l[Event.STANDARD_FORM, Event.NO_BARGAIN], reading.adhesions[0].b.toList())
        val page = reading.page()
        assertTrue(page.startsWith("##### ADHESION #####\nDatacorp wrote the terms and Wilkins had to take them."), page)
        val clause = table.rows.size + 1
        val restraints = reading.of(Framework.EQUITY).filter { it.term.subject == Subject.UNCONSCIONABILITY }
        assertTrue(restraints.size > 0)
        for (restraint in restraints.view) assertEquals(_l[clause], reading.actsOn(restraint).toList().map { it.number })
        // A statute binds the same two parties the same way round, and equity leaves it standing.
        val barred = Reading(Matter(friday.name, friday.text, friday.relations, terms = s_[Term(Framework.DEONTIC, Authority.STATUTE, "a statute", Modality.MUST_NOT, ADHERENT, DRAFTER, Subject.RECOVERY, "recover consequential damages", "")]))
        assertTrue(barred.of(Framework.EQUITY).toList().none { barred.actsOn(it).size > 0 })
    }

    @Test fun nobodyOwesHimself() {
        val reading = Reading(Matter("", "", s_[relation("First Bank" j s_[BANK], "Ann" j s_[DEPOSITOR], events = s_[Event.INSOLVENCY])]))
        for (row in reading.bound.view) assertTrue(row.from.view.all { from -> row.to.view.any { it != from } } && row.to.view.all { to -> row.from.view.any { it != to } }, reading.line(row))
        val coin = reading.bound.toList().single { it.term.subject == Subject.MEDIUM && it.term.authority == Authority.CHARTER }
        assertEquals(_l["First Bank"], coin.from.toList())
        assertEquals(_l["Ann"], coin.to.toList())
        // Creditors of the same rank each owe the other the same.
        val equals = Reading(Matter("", "", s_[relation("Ann" j s_[CREDITOR], "Ben" j s_[CREDITOR], events = s_[Event.INSOLVENCY])]))
        assertEquals(_l["Ann", "Ben"], equals.bound.toList().single { it.term.subject == Subject.EQUALITY }.from.toList())
    }

    @Test fun aNonNegotiableNoteIsNotAFormNobodyCouldBargainOver() {
        val note = Matter("a note", "The maker signed a non-negotiable note for \$500.", s_[relation("Ann" j s_[ADHERENT], "Bank" j s_[DRAFTER])])
        assertEquals(0, Reading(note).adhesions.size)
    }

    /** Two judgments of the Tennessee Court of Appeals on accounts that changed hands: with a confidential relationship found, and with none. */
    @Test fun aConfidentialRelationshipDecidesWhoKeepsTheAccounts() {
        fun influence(vararg parties: Join<String, Series<Role>>) =
            Reading(Matter("", "", s_[relation(*parties, events = s_[Event.BENEFIT])])).bound.toList().filter { it.term.subject == Subject.UNDUE_INFLUENCE }
        // Lewis v. Lewis (2015): the funds "returned to their status prior to any changes of ownership" and then held in "a constructive trust for the use and benefit of Dorothy Lewis".
        val lewis = influence("Sam Lewis" j s_[DOMINANT_PARTY], "Roscoe Lewis" j s_[WEAKER_PARTY], "Dorothy Lewis" j s_[WEAKER_PARTY])
        assertEquals(_s[Relief.RESCISSION, Relief.CONSTRUCTIVE_TRUST], lewis.mapNotNull { it.term.relief }.toSet())
        for (row in lewis) assertEquals(_l["Sam Lewis"] to _l["Roscoe Lewis", "Dorothy Lewis"], row.from.toList() to row.to.toList())
        // Young-Green v. Green (2000): "the trial court found no confidential relationship between the parties".
        assertEquals(emptyList(), influence("Richard Green" j s_[PARTY], "Kathleen Young-Green" j s_[PARTY]))
        // "Fiduciary relationships are confidential per se": the power of attorney alone would do.
        assertEquals(lewis.map { it.number }, influence("Sam Lewis" j s_[FIDUCIARY], "Dorothy Lewis" j s_[BENEFICIARY]).map { it.number })
    }

    @Test fun aLossIsDirectOneStepFromTheBreachAndConsequentialAfterThat() {
        val links = s_["the backup was lost" j "the data had to be rebuilt", "the data had to be rebuilt" j "the launch was missed"]
        fun loss(end: String) = Matter("", "", emptySeriesOf(), links, "the backup was lost", end)
        assertEquals(Event.DIRECT_LOSS, loss("the data had to be rebuilt").lossKind)
        assertEquals(2, loss("the launch was missed").degree)
        assertEquals(Event.CONSEQUENTIAL_LOSS, loss("the launch was missed").lossKind)
        assertNull(loss("the office flooded").lossKind)
        assertNull(friday.lossKind)
    }

    @Test fun aSentenceThatRestsOnNoRowIsNamed() {
        val reading = Reading(friday)
        val drafter = reading.of(Framework.DEONTIC).toList().first { it.term.from == DRAFTER }.number
        val answer = "Doubt goes to Wilkins [$drafter]. The Supreme Court settled this in Smith v. Jones. Datacorp must pay treble damages [9999]."
        assertEquals(_l["The Supreme Court settled this in Smith v. Jones.", "Datacorp must pay treble damages [9999]."], reading.unsupported(answer).toList())
        assertEquals(_l["Under 26 U.S.C. 6321 and s. 7.2 Datacorp, Inc. owes tax.", "So be it."], Reading.sentences("Under 26 U.S.C. 6321 and s. 7.2 Datacorp, Inc. owes tax. So be it."))
    }

    @Test fun aRowTheModelWillNotStandByIsNoRow() = runTest {
        val question = Criterion().questions(3, reversed = false).first { it.arm == Arm.CITE }
        val asked = mutableListOf<String>()
        fun writer(vararg replies: String): Answerer { val left = replies.toMutableList(); return Answerer.writer { asked += it; left.removeAt(0) } }
        assertEquals(question.answer, writer("${question.answer}", "1").answer(question))
        assertEquals(0, writer("${question.answer}", "2").answer(question))
        assertEquals(0, writer("0").answer(question))
        assertNull(writer("I cannot say").answer(question))
        assertTrue(question.passage!! in asked[1] && question.options.getValue(question.answer) in asked[1])
    }

    @Test fun aWithheldRowLeavesNoOtherThatCouldAnswer() {
        val criterion = Criterion()
        for (question in criterion.questions(1, reversed = false)) if (question.arm == Arm.WITHHELD) assertEquals(0, question.answer) else assertTrue(question.answer in question.options, question.prompt)
        for (number in criterion.quoted) for (near in criterion.neighbors(number, criterion.quoted)) assertFalse(table[near] answersFor table[number], "$near beside $number")
    }

    /** One of the three is the row; the others are the row turned around. */
    @Test fun aRuleTurnedAroundIsNotTheRule() {
        val criterion = Criterion()
        for (number in criterion.sided) for (reversed in _l[false, true]) {
            val question = criterion.inversion(number, reversed)
            assertEquals(3, question.options.values.toSet().size, question.prompt)
            assertEquals(table[number].sentence.substringBefore(" Relief:"), question.options[question.answer], question.prompt)
        }
    }

    /** What Datacorp owes Wilkins is his to argue from, and what he owes it is what he must meet. */
    @Test fun eachSideArguesFromWhatTheOtherOwesIt() {
        val reading = Reading(friday)
        assertTrue(reading.owedTo("Wilkins").view.any { it.term.subject == Subject.UNCONSCIONABILITY } && reading.owedTo("Wilkins").view.none { it.term.subject == Subject.RECOVERY && it.term.authority == Authority.CONTRACT })
        assertEquals(_l[table.rows.size + 1], reading.against("Wilkins").filter { it.term.authority == Authority.CONTRACT }.toList().map { it.number })
        val step = reading.step(reading.owedTo("Wilkins")[0], "Wilkins")
        assertTrue("RULE\n" in step && "for Wilkins" in step, step)
    }

    @Test fun theDoubtIsTheModels() {
        val score = Score(Framework.EQUITY, Arm.CITE, 8, 10)
        assertTrue(abs(score.low - 0.4902) < 1e-3 && abs(score.high - 0.9433) < 1e-3, "${score.low} ${score.high}")
        fun fit(right: Int, asked: Int) = Measurement("m", Criterion().table, s_[Score(Framework.EQUITY, Arm.WITHHELD, right, asked)], 1.0).fit(Framework.EQUITY)
        assertTrue(fit(4, 10))
        assertFalse(fit(40, 100).also { assertTrue(Score(Framework.EQUITY, Arm.WITHHELD, 40, 100).high < 0.5) })
    }

    @Test fun aMatterAndARowReadTheirColumns() {
        assertFailsWith<IllegalArgumentException> { named<Role>("landlord") }
        for (row in table.rows.view) assertEquals(row.columns(), termOf(row.columns()).columns())
    }
}
