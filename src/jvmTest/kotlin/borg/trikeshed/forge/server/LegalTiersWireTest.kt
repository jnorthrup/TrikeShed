package borg.trikeshed.forge.server

import borg.trikeshed.couch.*
import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.dag.*
import borg.trikeshed.graal.ConfixBlackboard
import borg.trikeshed.job.*
import borg.trikeshed.lcnc.*
import borg.trikeshed.lib.*
import borg.trikeshed.module.*
import borg.trikeshed.narsese.*
import borg.trikeshed.nlp.*
import borg.trikeshed.parse.*
import borg.trikeshed.parse.confix.LogicChase
import borg.trikeshed.userspace.nio.file.spi.*
import borg.trikeshed.util.oroboros.*
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Path
import kotlin.test.*

/** The real corpus through its own axioms. The counts were recomputed from the module text by regular expressions, not read off the chase. */
class LegalTiersWireTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path
    private val corpus = File(LegalTiersWire.CORPUS)
    private val tiers = runBlocking { LegalTiersWire.read(corpus) }

    private fun LogicChase.texts(terms: IntArray): List<String> = terms.map(this.terms::text)

    @Test fun theCorpusReadsWholeAndKeepsItsOwnRules() {
        val chase = tiers.chase
        assertEquals(emptyList(), chase.texts(chase.unread.toIntArray()))
        assertEquals(emptyList(), chase.unmet().view.map { chase.texts(it.premises) })
        val contradicted = chase.facts.toIntArray().filter { f -> chase.terms.head(f) == chase.terms.not && chase.holds(chase.terms.elements(f)!![1]) }
        assertEquals(emptyList(), chase.texts(contradicted.toIntArray()))
    }

    @Test fun everyAtomStandsWhereTheAxiomsPutIt() {
        val atoms = tiers.doctrines.view.toList()
        assertEquals(_l[57, 61, 77, 45, 43, 51, 84], (7 downTo 1).map { tier -> atoms.count { it.tier == tier } })
        assertEquals(_l[0, 10, 6, 4, 2, 1, 2], (7 downTo 1).map { tier -> atoms.count { it.tier == tier && it.standing == DoctrineStanding.DEFEATER } })
        assertEquals(_s["t1.bl.parliament-sovereign", "t5.baldus.rex-imperator", "t5.digest.princeps-solutus", "t5.digest.quod-principi-placuit"],
            atoms.filter { it.standing == DoctrineStanding.OVERRIDDEN }.map { it.id }.toSet())
        assertEquals(389, atoms.count { it.standing == DoctrineStanding.ESTABLISHES })
        assertEquals(88, atoms.count { it.printed.size == 1 })
    }

    @Test fun anOverrideIsProvedByTheHighestAuthorityInTheConflict() {
        val chase = tiers.chase
        val terms = chase.terms
        val overrides = terms.list(_a[terms.name("overrides"), terms.name("t1.bracton.king-under-law"), terms.name("t1.bl.parliament-sovereign")])
        val proof = chase.support(overrides)
        assertEquals("(<prevails> <ruler-under-law> <ruler-above-law>)", terms.text(chase.steps[overrides]!![0].premises.first { terms.text(it).startsWith("(<prevails>") }))
        val tier = proof.view.single { terms.text(it).startsWith("(<doctrineTier> <t7.torah.king-under-law>") }
        assertEquals(_l["<tiers/seven-tiers.clif>"], chase.texts(chase.sources[tier]!!.toIntArray()))
    }

    private fun findings(vararg sentences: Pair<String, String>): LegalFindings =
        LegalFindings(tiers, StatedClauses.read(parsed(*sentences), "r", "cause", tiers.chase.terms), "cause")

    @Test fun aRecordOfDisobedienceComesToSequestrationUnderTwoAuthorities() {
        val found = findings(RecordSentences.DISOBEYED, RecordSentences.NOT_FOUND)
        val sequestered = found.findings.view.toList().filter { "<sequester>" in found.law.terms.text(it.conclusion) }
        assertEquals(_s["t2.tncode.sequestration", "t2.bacon.sequestration"], sequestered.map { it.doctrine.id }.toSet())
        assertTrue(sequestered.all { it.basis.toIntArray().toList() == _l[0, 1] })
        assertTrue(sequestered.any { found.law.terms.text(it.conclusion) == "(<power> <court> <defendant> (that (<sequester> <court> (<estateOf> <defendant>))))" })
    }

    @Test fun onlyAPartyAppears() {
        assertEquals(0, findings(RecordSentences.LANGUAGE_APPEARS).findings.size)
        val answered = findings(RecordSentences.ANSWERED)
        val terms = answered.law.terms
        assertTrue(answered.law.holds(terms.list(_a[terms.not, terms.list(_a[terms.name("failsToAppear"), terms.name("Dayco"), terms.name("cause")])])))
        assertTrue(findings(RecordSentences.LANGUAGE_APPEARS).law.facts.toIntArray().none { "<failsToAppear>" in terms.text(it) })
    }

    /** What [found] holds of [relation], each as its words after the relation's name. */
    private fun held(found: LegalFindings, relation: String): Set<String> = found.law.terms.let { terms ->
        found.law.facts.toIntArray().filter { terms.head(it) == terms.name(relation) }.map { terms.elements(it)!!.drop(1).joinToString(" ", transform = terms::lexical) }.toSet()
    }

    @Test fun aStepIsInTimeOrLateByTheRuleThatAllowsIt() {
        val found = findings(RecordSentences.GRANTED, RecordSentences.ALTER_IN_TIME)
        assertEquals(emptyList(), found.law.texts(found.law.unread.toIntArray()).filter { "<step" in it || "<period" in it }, "every rule of procedure is applied")
        assertEquals(_s["motionToAlter defendant cause 2022-06-16"], held(found, "inTime"))
        assertEquals(emptySet(), held(found, "late"))
        val allowed = found.findings.view.toList().single { "<stepWithin> <motionToAlter>" in found.law.terms.text(it.conclusion) }
        assertEquals("(<power> <party> <court> (that (<stepWithin> <motionToAlter> <cause> \"2022-05-18\" \"2022-06-17\")))", found.law.terms.text(allowed.conclusion))
        assertEquals("Tenn. R. Civ. P. 59.04", allowed.doctrine.locator)
        assertEquals(_l["grant"], allowed.basis.toIntArray().map { at -> found.law.terms.let { terms -> terms.lexical(terms.elements(found.clauses[at].atoms.view.first { terms.text(it).startsWith("(<head>") })!![2]) } })
        assertEquals(_s["motionToAlter defendant cause 2022-06-20"], held(findings(RecordSentences.GRANTED, RecordSentences.ALTER_LATE), "late"))
        assertEquals(emptySet(), held(findings(RecordSentences.ALTER_LATE), "late"), "with no judgment in the record no time has begun")
    }

    /** App. 4(b): a motion in time after judgment, and the time to appeal runs from its ruling. */
    @Test fun aTimelyMotionMovesTheTimeToAppeal() {
        fun toAppeal(vararg sentences: Pair<String, String>) = held(findings(*sentences), "deadline").filter { it.startsWith("noticeOfAppeal") }
        assertEquals(_l["noticeOfAppeal party cause 2022-06-17"], toAppeal(RecordSentences.GRANTED))
        assertEquals(emptyList(), toAppeal(RecordSentences.GRANTED, RecordSentences.ALTER_IN_TIME), "the time does not run")
        assertEquals(_l["noticeOfAppeal party cause 2022-09-28"], toAppeal(RecordSentences.GRANTED, RecordSentences.ALTER_IN_TIME, RecordSentences.ORDER_DENYING))
        assertEquals(_s["noticeOfAppeal defendant cause 2022-09-20"], held(findings(RecordSentences.GRANTED, RecordSentences.NOTICE_SEPTEMBER), "late"))
        val pending = findings(RecordSentences.GRANTED, RecordSentences.ALTER_IN_TIME, RecordSentences.NOTICE_SEPTEMBER)
        assertEquals(emptySet(), held(pending, "late"), "the ruling is not in the record, so nothing says the appeal is late")
        val ruled = findings(RecordSentences.GRANTED, RecordSentences.ALTER_IN_TIME, RecordSentences.ORDER_DENYING, RecordSentences.NOTICE_SEPTEMBER)
        assertEquals(_s["motionToAlter defendant cause 2022-06-16", "noticeOfAppeal defendant cause 2022-09-20"], held(ruled, "inTime"))
        assertEquals(_s["noticeOfAppeal defendant cause 2022-10-20"], held(findings(RecordSentences.GRANTED, RecordSentences.ALTER_IN_TIME, RecordSentences.ORDER_DENYING, RecordSentences.NOTICE_OCTOBER), "late"))
        assertEquals(_s["noticeOfAppeal defendant cause 2022-09-20"], held(findings(RecordSentences.GRANTED, RecordSentences.ALTER_LATE, RecordSentences.ORDER_DENYING, RecordSentences.NOTICE_SEPTEMBER), "late")
            .filter { it.startsWith("notice") }.toSet(), "a late motion moves nothing")
    }

    @Test fun aSessionIsSetForItsDay() {
        assertEquals(_s["trial cause 2022-03-18"], held(findings(RecordSentences.TRIAL_SET), "setFor"))
        for (planned in _l[RecordSentences.SCHEDULED_TRIAL, RecordSentences.SET_FOR_HEARING]) assertEquals(emptySet(), held(findings(planned), "sits"), "${planned.first}: nothing says it sat")
        assertEquals(_s["hearing cause 1991-04-29"], held(findings(RecordSentences.HEARING_HELD), "sits"))
    }

    /** What a wrong kind would do: call a motion about a pleading timely after judgment, or start the time to appeal from half a judgment. */
    @Test fun aStepIsOfItsOwnKind() {
        val pleading = findings(RecordSentences.GRANTED, RecordSentences.AMEND_COMPLAINT)
        assertTrue("motionToAmendPleading plaintiff cause 2022-06-16" in held(pleading, "step"), held(pleading, "step").toString())
        assertEquals(emptySet(), held(pleading, "inTime"))
        assertEquals(_s["order trial court cause 2022-05-18"], held(findings(RecordSentences.GRANTED_PARTIAL), "step"))
        assertEquals(_s["motionForSummaryJudgment Howell cause 2007-02-05"], held(findings(RecordSentences.MOVED), "step"))
    }

    @Test fun anOrderOnlySpokenOfIsAStepOfItsDay() {
        assertEquals(_s["order unnamed cause 2010-01-15"], held(findings(RecordSentences.ORDER_OF_THE_DAY), "step"), "though what it holds the court did not do is denied")
        val cited = RecordSentences.ORDER_OF_THE_DAY.let { (words, edges) -> words.replaceFirst("The/the/DT", "See/see/VB") to edges }
        assertEquals(emptySet(), held(findings(cited), "step"), "a citation speaks of another cause")
    }

    private fun LegalFindings.doctrines(statement: String): Set<String> =
        beliefs.view.toList().filter { law.terms.text(it.statement) == statement }.flatMap { belief -> belief.findings.view.toList().map { it.doctrine.id } }.toSet()

    /** The doctrines that say [statement] is not so. */
    private fun LegalFindings.denying(statement: String): Set<String> =
        findings.view.toList().filter { law.terms.text(it.conclusion) == "(not $statement)" }.map { it.doctrine.id }.toSet()

    /** A suspect silent before an officer, a witness who says no, a party absent on the day of trial: none of them let a bill go unanswered. */
    @Test fun aSilenceIsADefaultOnlyOfOneWhoWasServed() {
        fun defaults(vararg sentences: Pair<String, String>) = findings(*sentences).let { held(it, "failsToAnswer") + held(it, "failsToAppear") }
        for (silent in _l[RecordSentences.SILENT_SUSPECT, RecordSentences.ANSWERED_NO, RecordSentences.ABSENT_FROM_TRIAL, RecordSentences.NOT_ANSWERED]) {
            assertEquals(emptySet(), defaults(silent), silent.first)
            if (silent != RecordSentences.NOT_ANSWERED) assertEquals(emptySet(), defaults(RecordSentences.SERVED_MAY, silent), silent.first)
        }
        assertEquals(_s["defendant cause"], defaults(RecordSentences.SERVED_MAY, RecordSentences.NOT_ANSWERED))
        val absent = findings(RecordSentences.NOT_ANSWERED.let { (words, edges) -> words.replace("answer/answer/VB", "appear/appear/VB") to edges })
        assertEquals(_s["defendant cause"], held(absent, "failsToAppear"))
        assertEquals(emptySet(), held(absent, "failsToAnswer"), "nothing says he was served")
        assertTrue("trcp.55.01.default" in findings(RecordSentences.SERVED_MAY, RecordSentences.NOT_ANSWERED).findings.view.toList().map { it.doctrine.id })
    }

    @Test fun aStepIsOfTheCauseAndOfItsCourt() {
        assertEquals(_s["trial cause 2002-04-29"], held(findings(RecordSentences.TRIED), "sits"))
        assertEquals(_s["agencyOrder department cause 2009-02-24"], held(findings(RecordSentences.AFFIRMED_BY_AGENCY), "step"))
        assertEquals(emptySet(), held(findings(RecordSentences.CHARGE_WITH_AGENCY), "step"), "a charge to the commission is filed in no court")
        assertEquals(emptySet(), held(findings(RecordSentences.ANOTHER_DECISION), "step"), "our decision in Womack is another cause's")
        assertEquals(_s["Appellant brief cause 2012-07-17"], held(findings(RecordSentences.TO_BE_FILED_STANZA), "setFor"))
        assertEquals(emptySet(), held(findings(RecordSentences.TO_BE_BUILT_STANZA), "setFor"), "a building is no step")
        assertEquals(emptySet(), held(findings(RecordSentences.ON_OR_AFTER_STANZA), "step"), "a statute's reach is no filing")
    }

    /** Whatever a party files is a paper, and whatever a court does of a day is a ruling, whatever the noun or the verb. */
    @Test fun aFilingAndARulingAreKnownByWhoActs() {
        assertEquals(_s["proposal grandparent cause 2002-09-18"], held(findings(RecordSentences.PROPOSAL), "step"))
        assertEquals(_s["order chief justice cause 2008-05-15"], held(findings(RecordSentences.ASSIGNED), "step"))
        assertEquals(emptySet(), held(findings(RecordSentences.INVITED), "step"), "to invite rules nothing")
        assertEquals(_s["motionToAlter Finova cause 2004-08-05"], held(findings(RecordSentences.MOVED_TO_AMEND), "step"))
    }

    /** The denial, the answer, the hearing of a day: the day may stand on the noun, or deep in its phrase. */
    @Test fun whatIsSpokenOfByItsDayWasDoneThatDay() {
        assertEquals(_s["order court cause 2010-01-11"], held(findings(RecordSentences.GRANT_OF_THE_DAY_STANZA), "step"))
        assertEquals(_s["answer unnamed cause 2004-04-04"], held(findings(RecordSentences.ANSWER_OF_THE_DAY), "step"))
        assertEquals(_s["answer unnamed cause 1997-09-04"], held(findings(RecordSentences.ANSWER_FILED_STANZA), "step"))
        assertEquals(_s["hearing cause 2007-07-18"], held(findings(RecordSentences.DURING_THE_HEARING), "sits"))
        assertEquals(_s["judgment unnamed cause 2005-12-20"], held(findings(RecordSentences.ORDER_FILED), "step"), "an order files nothing, it is filed")
        assertEquals(_s["complaint unnamed cause 1989-08-16"], held(findings(RecordSentences.RELYING_ON_A_CASE_STANZA), "step"), "a complaint told of after a case is named is this one's")
        for (none in _l[RecordSentences.WORK_ORDER, RecordSentences.CITED_REPORT, RecordSentences.CITED_BY_REPORTER_STANZA, RecordSentences.IN_ANOTHER_CASE,
            RecordSentences.STRIKING_THE_NOTICE_STANZA, RecordSentences.UNPUBLISHED_OPINION_STANZA]) assertEquals(emptySet(), held(findings(none), "step"), none.first)
    }

    @Test fun whatIsDoneAtASessionIsDoneOnItsDay() {
        for ((sentence, day) in _l[RecordSentences.AT_THE_HEARING j "2003-05-05", RecordSentences.WHEREIN j "2011-05-16"]) {
            assertEquals(_s["order trial court cause $day"], held(findings(sentence), "step"), sentence.first)
            assertEquals(_s["hearing cause $day"], held(findings(sentence), "sits"), sentence.first)
        }
        assertEquals(_s["order trial court cause 2000-11-30"], held(findings(RecordSentences.DAY_PUT_FIRST), "step"), "a day put first stands over both")
        assertEquals(_s["complaint plaintiff cause 2000-11-30"], held(findings(RecordSentences.DISMISSED_LATER_STANZA), "step"), "but not over what came later")
        assertEquals(_s["complaint plaintiff cause 2000-11-30"], held(findings(RecordSentences.ANOTHER_ANSWERED), "step"), "nor over what another did")
        assertEquals(_s["hearing cause 2012-02-22"], held(findings(RecordSentences.NEXT_DAY_STANZA), "sits"))
        for (other in _l[RecordSentences.GRAND_JURY, RecordSentences.PUBLIC_HEARING]) assertEquals(emptySet(), held(findings(other), "sits"), other.first)
    }

    /** AllStates, as the Court of Appeals told it: ordered to reply by July 2, it filed on July 6, "one day after the deadline". */
    @Test fun anOrderedDayTakesThePlaceOfTheRules() {
        val ordered = findings(RecordSentences.ORDERED_BY_A_DAY_STANZA)
        assertEquals(_s["\"response\" plaintiff cause 2015-06-26", "\"reply\" AllStates cause 2015-07-02"].map { it.replace("\"", "") }.toSet(), held(ordered, "ordered"))
        val replied = findings(RecordSentences.ORDERED_BY_A_DAY_STANZA, RecordSentences.REPLY_FILED)
        assertEquals(_s["reply AllStates cause 2015-07-06"], held(replied, "late"))
        assertEquals(emptySet(), held(findings(RecordSentences.REPLY_FILED), "late"), "without the order nothing says it was late")
        val both = RecordSentences.ORDERED_BY_A_DAY_STANZA.let { (words, edges) -> words.replace("response/response/NN", "reply/reply/NN") to edges }
        assertEquals(emptySet(), held(findings(both, RecordSentences.REPLY_FILED), "late"), "where two were ordered to reply, whose it was is not told")
        val intime = RecordSentences.REPLY_FILED.let { (words, edges) -> words.replace("6/6/CD", "1/1/CD") to edges }
        assertEquals(_s["reply AllStates cause 2015-07-01"], held(findings(RecordSentences.ORDERED_BY_A_DAY_STANZA, intime), "inTime"))
        assertEquals(_s["answer Defendants cause 2012-03-14"], held(findings(RecordSentences.GRANTED_UNTIL_STANZA), "ordered"))
        assertEquals(_s["transcript party cause 2010-11-12"], held(findings(RecordSentences.TIME_EXTENDED), "ordered"))
    }

    @Test fun aDayIsSetByAnOrderADeadlineOrWhatWasToBeDone() {
        assertEquals(_s["reply cause 2015-07-02"], held(findings(RecordSentences.REPLY_TO_BE_FILED), "setFor"))
        assertEquals(emptySet(), held(findings(RecordSentences.REPLY_TO_BE_FILED), "actor").filter { "2015" in it }.toSet(), "a day files nothing")
        assertEquals(_s["deadline for discovery request cause 2013-05-01"], held(findings(RecordSentences.DEADLINE_WAS), "setFor"))
        assertEquals(_s["motion cause 2015-05-04"], held(findings(RecordSentences.ORDER_SETTING_STANZA), "setFor"))
    }

    /** Civ. P. 12.01 and 15.01: the time to answer waits on a motion to dismiss, runs from its denial, and an amended complaint gives a new one. */
    @Test fun theTimeToAnswerWaitsOnAMotionToDismiss() {
        val served = RecordSentences.SERVED_MAY; val answered = RecordSentences.ANSWERED_JULY
        val july = "answer defendant cause 2022-07-20"
        assertEquals(_s[july], held(findings(served, answered), "late"), "served on May 2")
        assertEquals(emptySet(), held(findings(served, RecordSentences.MOVED_TO_DISMISS, answered), "late"), "the motion was never told to be denied")
        assertEquals(_s[july], held(findings(served, RecordSentences.MOVED_TO_DISMISS, RecordSentences.DISMISSAL_DENIED, answered), "inTime"), "fifteen days from July 8")
        assertEquals(_s[july], held(findings(served, RecordSentences.AMENDED_COMPLAINT_JULY, answered), "inTime"), "fifteen days from July 10")
        assertEquals(emptySet(), held(findings(served, RecordSentences.AMENDED_COMPLAINT_JULY, answered), "late"))
    }

    /** G.E., Fulmarque and Aaron Rents, each brought into its cause by an amended complaint, answered months after it; no opinion calls them late. */
    @Test fun aTimeThatIsAnothersMakesNoAnswerLate() {
        val howell = RecordSentences.HOWELL_ANSWERED; val dayco = RecordSentences.DAYCO_ANSWERED_SEPTEMBER
        assertEquals(emptySet(), held(findings(RecordSentences.AMENDED_COMPLAINT_JULY, howell), "late"), "his summons is not told of")
        assertEquals(emptySet(), held(findings(RecordSentences.DAYCO_DENIED_JULY, howell), "late"), "it was Dayco's motion")
        assertEquals(_s["answer Dayco cause 2022-09-20"], held(findings(RecordSentences.DAYCO_DENIED_JULY, dayco), "late"))
        assertEquals(_s["answer Dayco cause 2022-09-20"], held(findings(RecordSentences.MOVED_TO_DISMISS, RecordSentences.DAYCO_DENIED_JULY, dayco), "late"), "the motion waited on nothing more once denied")
        assertEquals(_s["answer Dayco cause 2022-09-20"], held(findings(RecordSentences.DAYCO_DENIED_JULY, RecordSentences.AMENDED_COMPLAINT_JULY, dayco), "late"), "more time, and that too was gone")
    }

    @Test fun anAmendedAnswerIsNotTheAnswerToTheSummons() {
        val found = findings(RecordSentences.SERVED_MAY, RecordSentences.AMENDED_ANSWER)
        assertEquals(_s["serviceOfProcess defendant cause 2022-05-02", "amendedAnswer TRW cause 2003-06-13"], held(found, "step"))
        assertEquals(emptySet(), held(found, "late"))
    }

    /** Haskel Engineering v. Hartford, 78 Cal. App. 3d 371 (1978), from its one sentence of what was done; there he was held a constructive trustee of the land he bought with it. */
    @Test fun whatIsEmbezzledIsHeldOnTrustAndIsToBeRestored() {
        val found = findings(RecordSentences.EMBEZZLED)
        assertEquals(_s["pomeroy.1044", "t3.pomeroy.constructive-trust"], found.doctrines("(<holdsOnTrust> <Bentley> \"\$58,000\" <Haskel>)"))
        assertEquals(_s["t6.aristotle.corrective", "t6.pufendorf.restitution", "t5.digest.no-enrichment-12.6.14", "t5.digest.no-enrichment-50.17.206", "t5.grotius.restore-and-enrichment"], found.doctrines("(<burden> <Bentley> <Haskel> (that (<restore> <Bentley> <Haskel> \"\$58,000\")))"))
        assertEquals(_s["t6.cicero.no-gain-from-another"], found.doctrines("(<embargo> <Bentley> <Haskel> (that (<take> <Bentley> \"\$58,000\")))"))
        assertEquals(emptySet(), held(findings(RecordSentences.EMBEZZLED, RecordSentences.RETURNED_MONEY), "holdsOnTrust"), "he gave it back")
        assertEquals(1, held(findings(RecordSentences.EMBEZZLED, RecordSentences.RETURNED), "holdsOnTrust").size, "to come back to him is to give nothing back")
        assertEquals(_s["Bentley Haskel"], held(found, "steal"))
        assertEquals(emptySet(), found.denying("(<forgiven> <Bentley>)"), "whether he gave it back is not told")
        assertEquals(_s["t5.sext.peccatum-non-dimittitur"], findings(RecordSentences.EMBEZZLED, RecordSentences.NEVER_RETURNED_STANZA).denying("(<forgiven> <Bentley>)"))
    }

    @Test fun aFindingIsTheRecordsWordAndATestimonyIsNot() {
        assertEquals(_s["Smith \$20,000 Jones"], held(findings(RecordSentences.FOUND_FRAUD), "holdsOnTrust"))
        for (other in _l[RecordSentences.TESTIFIED_FRAUD, RecordSentences.CITED_FRAUD]) assertEquals(emptySet(), held(findings(other), "holdsOnTrust"), other.first)
    }

    @Test fun whichMeansRaiseATrustIsTheRulesToSay() {
        assertEquals(_s["pomeroy.1053", "t3.pomeroy.constructive-trust"], findings(RecordSentences.BY_FRAUD).doctrines("(<holdsOnTrust> <Barnes> <deed> <Miller>)"))
        val mistaken = findings(RecordSentences.BY_MISTAKE)
        assertEquals(emptySet(), held(mistaken, "holdsOnTrust"), "section 1053 does not name mistake")
        assertEquals(_s["t6.aristotle.corrective", "t5.digest.no-enrichment-12.6.14", "t5.grotius.restore-and-enrichment"],
            mistaken.doctrines("(<burden> <Barnes> <Miller> (that (<restore> <Barnes> <Miller> <deed>)))"), "but it is his gain at the other's cost, and no wrong of his")
    }

    /** One killing told, and what each tier says of it: the measure of the Torah and the Talmud's money for it, the Digest's harm no one, the open courts of Tennessee. */
    @Test fun aHarmToldComesToEveryTierThatSpeaksOfIt() {
        val found = findings(RecordSentences.KILLED)
        assertEquals(_s["defendant victim"], held(found, "harm"))
        assertEquals(_s["defendant victim death"], held(found, "injures"))
        assertEquals(_s["t7.torah.talion", "t7.talmud.talion-as-money", "t5.digest.tria-praecepta", "t4.tn.open-courts", "t1.case.marbury-ubi-jus"], found.findings.view.map { it.doctrine.id }.toSet())
        assertEquals(_s["defendant victim (that (<harm> <defendant> <victim>))"], held(found, "breach"))
        assertEquals(emptySet(), held(found, "murder"), "to kill is not yet to murder")
        assertEquals(emptySet(), held(found, "fault"), "nor to be at fault")
        assertEquals(_s["security guard Miller"], held(findings(RecordSentences.SHOT_BY), "harm"))
        for (neglect in _l[RecordSentences.INJURED_BY_NEGLIGENCE to "Howell Baker", RecordSentences.DIED_OF_NEGLIGENCE to "defendant Baker"]) {
            assertEquals(_s[neglect.second], held(findings(neglect.first), "harm"), neglect.first.first)
            assertEquals(1, held(findings(neglect.first), "fault").size, neglect.first.first)
        }
        assertEquals(emptySet(), held(findings(RecordSentences.STATE_ALLEGED_KILLED), "harm"), "that is the State's word")
        // Killed by whom is not told: he has his claim, and no one is in breach.
        val killed = findings(RecordSentences.KILLED_IN_ACCIDENT)
        assertEquals(_s["t4.tn.open-courts", "t1.case.marbury-ubi-jus"], killed.findings.view.map { it.doctrine.id }.toSet())
        assertEquals(emptySet(), held(killed, "breach"))
    }

    @Test fun aConvictionTellsTheCrimeAndNotAnAttemptAtIt() {
        assertEquals(_s["defendant Donald Williams"], held(findings(RecordSentences.CONVICTED_OF_MURDER), "murder"))
        assertEquals(_s["defendant God (that (<murder> <defendant> <Donald Williams>))"], held(findings(RecordSentences.CONVICTED_OF_MURDER), "breach").filter { "God" in it }.toSet())
        assertEquals(_s["defendant unnamed"], held(findings(RecordSentences.CONVICTED_OF_COUNTS), "harm"), "whom, the record does not say")
        assertEquals(emptySet(), held(findings(RecordSentences.CONVICTED_OF_COUNTS), "injuredBy"), "and no one unnamed has a claim")
        assertEquals(_s["Baltrip unnamed"], held(findings(RecordSentences.PLED_GUILTY), "harm"))
        assertEquals(emptySet(), held(findings(RecordSentences.CONVICTED_OF_ATTEMPT), "murder"))
        assertEquals(_s["Howell Baker"], held(findings(RecordSentences.TESTIFIED_FALSELY), "falseWitness"))
    }

    /** "The State further alleged that ... killed John Neely": one parser made the State the killer. */
    @Test fun whatOneParserAloneReadsChargesNoOne() {
        fun read(vararg readings: Pair<String, String>) = LegalFindings(tiers, StatedClauses.read(readings.withIndex().map { (i, r) -> "reader$i" j parsed(r) }.toSeries(), "r", "cause", tiers.chase.terms), "cause")
        val turned = RecordSentences.KILLED.let { (words, edges) -> words to edges.replace("3>2>nsubj", "3>5>nsubj").replace("3>5>obj", "3>2>obj") }
        assertEquals(_s["defendant victim"], held(read(RecordSentences.KILLED, RecordSentences.KILLED), "harm"))
        assertEquals(emptySet(), held(read(RecordSentences.KILLED, turned), "harm"))
        assertEquals(_s["defendant Donald Williams"], held(read(RecordSentences.CONVICTED_OF_MURDER, RecordSentences.CONVICTED_OF_MURDER_STANZA), "murder"), "though they draw the sentence otherwise")
        // The court's finding is one clause to both, and what it found is one reading apiece: the contract with Hurd Lock, or breached with him.
        val hung = RecordSentences.BREACHED.let { (words, edges) -> words to edges.split(' ').joinToString(" ") { if (it.endsWith(">nmod:with")) it.replaceBefore('>', "8").replace("nmod", "obl") else it } }
        assertNotEquals(RecordSentences.BREACHED, hung)
        assertEquals(1, held(read(RecordSentences.BREACHED, hung), "breach").size)
        // One of them finds whom Howell agreed to pay, the other no one.
        val whom = RecordSentences.AGREED_TO_PAY_ALLIED
        assertEquals(_s["county allied"], held(read(whom, whom.first to whom.second.replace("5>6>iobj", "5>6>dep")), "promises").map { it.substringBefore(" (that") }.toSet())
    }

    /** Appellant Keith King and plaintiff Appellant Keith King are one man, whom both parsers have Pro-Man employ. */
    @Test fun whatTwoParsersCallByTwoNamesIsOne() {
        val found = LegalFindings(tiers, StatedClauses.read(s_["corenlp" j parsed(RecordSentences.EMPLOYED_KING), "stanza" j parsed(RecordSentences.EMPLOYED_KING_STANZA)], "r", "cause", tiers.chase.terms), "cause")
        assertEquals(_s["Pro-Man Appellant Keith King"], held(found, "hires"))
        assertEquals(_s["defendant unnamed"], held(findings(RecordSentences.OPINION_CONVICTED), "harm"), "the heading is no part of his name")
        assertEquals(_s["Brett W. Woodroof unnamed"], held(findings(RecordSentences.BACKGROUND_WOODROOF), "promises").map { it.substringBefore(" (that") }.toSet())
    }

    /** What the parsers must agree on is who did it; of the rest one is enough, and of two who suffered it neither is told. */
    @Test fun agreementIsOnWhoDidIt() {
        fun did(vararg told: String): Set<String> = tiers.law().let { law ->
            for (fact in told) law.tell(law.terms.read(fact))
            law.run()
            law.facts.toIntArray().filter { law.terms.head(it) == law.terms.name("did") }.map { law.terms.elements(it)!!.drop(1).joinToString(" ", transform = law.terms::lexical) }.toSet()
        }
        val apart = arrayOf("(<alone> <e>)", "(<alone> <f>)", "(<twin> <e> <f>)", "(<twin> <f> <e>)")
        assertEquals(emptySet(), did(*apart, "(<tells> <e> <doe> <roe> <killing>)"))
        assertEquals(emptySet(), did(*apart, "(<tells> <e> <doe> <roe> <killing>)", "(<charged> <f> <poe>)"), "the other has another do it")
        assertEquals(_s["doe roe killing"], did(*apart, "(<tells> <e> <doe> <roe> <killing>)", "(<charged> <f> <doe>)"))
        assertEquals(_s["doe roe killing"], did(*apart, "(<tells> <e> <doe> <roe> <killing>)", "(<charged> <e> <doe>)", "(<tells> <f> <doe> <unnamed> <killing>)", "(<charged> <f> <doe>)"))
        assertEquals(_s["doe unnamed killing"], did(*apart, "(<tells> <e> <doe> <roe> <killing>)", "(<charged> <e> <doe>)", "(<tells> <f> <doe> <poe> <killing>)", "(<charged> <f> <doe>)"))
        assertEquals(_s["doe roe killing"], did("(<tells> <e> <doe> <roe> <killing>)"), "one parser asked")
    }

    /** In Smith, ... The defendant was convicted of theft: so was Smith, until the text comes back to its own case or begins another paragraph. */
    @Test fun anotherCaseIsNotThisOne() {
        val theft = RecordSentences.CONVICTED_OF_THEFT
        fun thefts(vararg sentences: Pair<String, String>, apart: String = " ") = held(LegalFindings(tiers, StatedClauses.read(parsed(*sentences, apart = apart), "r", "cause", tiers.chase.terms), "cause"), "steal")
        assertEquals(_s["defendant unnamed"], thefts(theft))
        assertEquals(emptySet(), thefts(RecordSentences.IN_STATE_V_SMITH, theft))
        assertEquals(_s["defendant unnamed"], thefts(RecordSentences.IN_STATE_V_SMITH, theft, apart = "\n\n"), "a paragraph of its own")
        assertEquals(_s["defendant unnamed"], thefts(RecordSentences.IN_STATE_V_SMITH, RecordSentences.IN_THIS_CASE))
        assertEquals(emptySet(), thefts(RecordSentences.IN_STATE_V_SMITH, RecordSentences.IN_SMITH, apart = "\n\n"), "by its short name")
        assertEquals(_s["defendant unnamed"], thefts(RecordSentences.IN_SMITH), "where no case of that name is cited")
        fun harms(vararg sentences: Pair<String, String>, apart: String = " ") = held(LegalFindings(tiers, StatedClauses.read(parsed(*sentences, apart = apart), "r", "cause", tiers.chase.terms), "cause"), "harm")
        assertEquals(emptySet(), harms(RecordSentences.IN_STATE_V_SMITH, RecordSentences.IN_THIS_CASE, RecordSentences.IN_SMITH, RecordSentences.KILLED), "the short name opens it again")
        // A text that has lost its paragraphs: its one line is longer than any, and Smith's story is as long as such stories are.
        val lost = " ".repeat(2000)
        assertEquals(emptySet(), harms(RecordSentences.IN_STATE_V_SMITH, theft, theft, theft, RecordSentences.KILLED, apart = lost))
        assertEquals(_s["defendant victim"], harms(RecordSentences.IN_STATE_V_SMITH, theft, theft, theft, theft, RecordSentences.KILLED, apart = lost))
        assertEquals(emptySet(), harms(RecordSentences.IN_STATE_V_SMITH, theft, theft, theft, theft, RecordSentences.KILLED))
    }

    @Test fun aManIsToKeepHisWord() {
        val broken = findings(RecordSentences.BREACHED)
        assertEquals(_s["t6.pufendorf.pacts-kept", "t5.liber-extra.pacta-nuda", "t5.grotius.appetitus-societatis", "t5.grotius.promises"], broken.doctrines("(<burden> <precision> <Hurd Lock> (that (<performs> <precision> <contract>)))"))
        assertEquals(_s["precision Hurd Lock (that (<performs> <precision> <contract>))"], held(broken, "breach"))
        assertEquals(emptySet(), held(findings(RecordSentences.AGREED_TO_PAY), "breach"))
        assertEquals(1, held(findings(RecordSentences.AGREED_TO_PAY, RecordSentences.NOT_PAID), "breach").size)
        assertEquals(emptySet(), held(findings(RecordSentences.NOT_PAID), "breach"), "who promised nothing broke no promise")
        for (open in _l[RecordSentences.AGREED_IF, RecordSentences.AGREED_UNLESS, RecordSentences.AGREED_PROVIDED, RecordSentences.AGREED_UPON])
            assertEquals(emptySet(), held(findings(open), "promises"), open.first)
        assertEquals(_s["county allied"], held(findings(RecordSentences.AGREED_TO_PAY_ALLIED), "promises").map { it.substringBefore(" (that") }.toSet(), "to the one it is to be paid")
    }

    @Test fun whoBindsHimselfAndToWhom() {
        fun promises(sentence: Pair<String, String>) = held(findings(sentence), "promises").map { it.substringBefore(" (that") }.toSet()
        assertEquals(_s["party unnamed"], promises(RecordSentences.PARTIES_AGREED))
        assertEquals(_s["Howell Baker", "Baker Howell"], promises(RecordSentences.REACHED_SETTLEMENT))
        assertEquals(_s["Daniel unnamed", "Howell unnamed"], promises(RecordSentences.SIGNED_BY_TWO_STANZA), "they may have signed on one side")
        assertEquals(_s["Howell unnamed"], promises(RecordSentences.CONTRACT_SIGNED_BY), "though the parser has the contract sign")
        assertEquals(_s["Howell unnamed (that (<performs> <Howell> <contract>))"], held(findings(RecordSentences.BREACHED_TERMS), "breach"), "its terms are the contract's")
    }

    /** The complaint that named the doctors is the plaintiff's word, and so is what it says of the defendant. */
    @Test fun whatAComplaintNamesIsItsWord() {
        assertEquals(emptySet(), held(findings(RecordSentences.COMPLAINT_NAMED), "harm"))
    }

    @Test fun hireSaleAndTheRecordOfThem() {
        for (task in _l[RecordSentences.HIRED_TO_SURVEY, RecordSentences.HIRED_TO_REPRESENT_STANZA]) assertEquals(emptySet(), held(findings(task), "hires"), task.first)
        assertEquals(_s["Howell unnamed"], held(findings(RecordSentences.SOLD_CAR), "sells"))
        assertEquals(_s["Howell Baker"], held(findings(RecordSentences.CONVEYED_LOT), "sells"))
        assertEquals(emptySet(), held(findings(RecordSentences.CONVEYED_MESSAGE), "sells"))
        assertEquals(_s["t7.torah.wages-same-day"], findings(RecordSentences.HIRED).doctrines("(<burden> <Dayco> <Howell> (that (<paySameDay> <Dayco> <Howell>)))"))
        assertEquals(_s["Dayco Howell (that (<paySameDay> <Dayco> <Howell>))"], held(findings(RecordSentences.HIRED, RecordSentences.WAGES_NOT_PAID), "breach"))
        assertEquals(emptySet(), held(findings(RecordSentences.HIRED, RecordSentences.WAGES_PAID), "breach"), "he was paid")
        assertEquals(emptySet(), held(findings(RecordSentences.HIRED_ATTORNEY), "hires"), "a lawyer is no hired labourer")
        assertEquals(_s["Howell Baker (that (<disclose> <Howell> <defect>))"], held(findings(RecordSentences.SOLD_HOUSE, RecordSentences.CONCEALED_DEFECT), "breach"))
        assertEquals(emptySet(), held(findings(RecordSentences.CONCEALED_DEFECT), "breach"), "he sold nothing")
    }

    /** What no rule concludes and no parse gives, no document will ever reach: a reference to a master waited on `MasterOffice`, which nothing said. */
    @Test fun theLexiconReadsNothingThatNothingConcludes() {
        val law = tiers.law()
        val terms = law.terms
        val apart = _s["tiers/lexicon.clif", "tiers/deontic-root.clif"].map(terms::name)
        val given = _s["Cause", "clause", "stated", "denied", "planned", "said", "saidNot", "head", "case", "cop", "dated", "hangs", "cites", "afterCase", "elsewhere", "conditional", "purposed", "ours", "alone", "twin", "fronted", "wherein",
            "mentioned", "under", "noun", "ner", "proper", "amod", "compound", "advmod", "nsubj", "obj", "iobj", "obl", "nmod", "acl", "advcl", "xcomp", "periodEnds", "periodStarts"]
        val concluded = law.rules.view.toList().map { law.relation(it.head) }.toSet() + law.relations.keys
        val matters = law.matters + law.matters.map { -1 - it }
        val dead = law.rules.view.toList().filter { it.source in apart }.flatMap { law.reads(it.given, it.closed) }.map { it.a }.toSet().filter { it !in concluded && it !in matters && terms.lexical(it).substringBefore(':') !in given }
        assertEquals(emptyList(), dead.map { if (it < 0) "not " + terms.lexical(-1 - it) else terms.lexical(it) })
        assertEquals(_s["t2.daniell.masters-references"], findings(RecordSentences.REFERRED_TO_MASTER).doctrines("(<burden> <master> <court> (that (<report> <master> <case>)))"))
    }

    /** High on mandamus: the officer's duty leaves him nothing to judge of, he refused it, and there is no other remedy. */
    @Test fun aMinisterialDutyRefusedComesToMandamus() {
        val duty = "(that (<performs> <clerk> (<act> \"file\" <complaint>)))"
        val whole = findings(RecordSentences.MINISTERIAL_DUTY, RecordSentences.REFUSED_THE_COMPLAINT, RecordSentences.NO_OTHER_REMEDY)
        assertEquals(_s["t2.high.mandamus-ministerial"], whole.doctrines("(<power> <court> <clerk> (that (<mandamus> <court> <clerk> $duty)))"))
        assertEquals(_s["clerk Howell $duty"], held(whole, "breach"))
        assertEquals(_s["clerk court (that (<mandamus> <court> <clerk> $duty))"], held(whole, "liability"), "the officer is liable to what the court has power for")
        for (part in _l[_l[RecordSentences.MINISTERIAL_DUTY, RecordSentences.REFUSED_THE_COMPLAINT], _l[RecordSentences.MINISTERIAL_DUTY, RecordSentences.NO_OTHER_REMEDY], _l[RecordSentences.REFUSED_THE_COMPLAINT, RecordSentences.NO_OTHER_REMEDY]])
            assertEquals(emptySet(), findings(*part.toTypedArray()).findings.view.map { it.doctrine.id }.filter { "mandamus" in it }.toSet(), part.map { it.first }.toString())
        val issue = _s["clerk (that (<performs> <clerk> (<act> \"issue\" <summons>)))"]
        assertEquals(issue, held(findings(RecordSentences.DUTY_IS_MINISTERIAL), "ministerialDuty"), "though the parser makes a clause of the duty")
        assertEquals(issue, held(findings(RecordSentences.WAS_THE_DUTY), "ministerialDuty"))
        assertEquals(issue, held(findings(RecordSentences.DUTY_IS_DISCRETIONARY), "discretionaryDuty"))
        assertEquals(emptySet(), held(findings(RecordSentences.DUTY_IS_DISCRETIONARY), "ministerialDuty"))
    }

    @Test fun theClerkAndMasterIsOneOfficer() {
        val found = findings(RecordSentences.CLERK_AND_MASTER)
        assertEquals(_s["clerk and master"], held(found, "ClerkAndMaster"))
        assertEquals(_s["clerk and master"], held(found, "nsubj").map { it.substringAfter(' ') }.toSet(), "and no one else refused it")
        assertEquals(_s["t2.tncode.clerk-master-duties"], found.doctrines("(<burden> <clerk and master> <court> (that (<keepRuleDocket> <clerk and master>)))"))
        assertEquals(emptySet(), held(findings(RecordSentences.REFUSED_THE_COMPLAINT), "ClerkAndMaster"), "a clerk is not the master")
    }

    @Test fun whatAWritingSaysAndWhetherItIsPlain() {
        val plain = findings(RecordSentences.CLEAR_AND_UNAMBIGUOUS)
        assertEquals(_s["language of agreement"], held(plain, "unambiguous"))
        assertEquals(_s["t5.vattel.no-interpretation-needed"], plain.doctrines("(<embargo> <interpreter> <parties> (that (<interpret> <interpreter> <language of agreement>)))"))
        assertEquals(_s["t5.digest.no-ambiguity"], plain.denying("(<admitIntentInquiry> <language of agreement>)"))
        assertEquals(_s["lease"], held(findings(RecordSentences.NOT_AMBIGUOUS), "unambiguous"))
        assertEquals(_s["exculpatory language"], held(findings(RecordSentences.WE_FIND_AMBIGUOUS), "ambiguous"))
        assertEquals(_s["contract"], held(findings(RecordSentences.LATENT_AMBIGUITY), "ambiguous"))
        assertEquals(emptySet(), held(findings(RecordSentences.A_CONTRACT_IS_CLEAR), "unambiguous"), "of a contract, and not of this one")
    }

    /** An opinion speaks as we: what it holds is found, and what it disagrees with is not. */
    @Test fun whatTheOpinionHoldsIsFound() {
        assertEquals(_s["t4.federalist.78", "t1.case.marbury-say-what-law-is"], findings(RecordSentences.WE_HOLD_VOID).doctrines("(<void> <ordinance>)"))
        assertEquals(_s["Dayco unnamed (that (<performs> <Dayco> <contract>))"], held(findings(RecordSentences.WE_CONCLUDE), "breach"))
        assertEquals(emptySet(), held(findings(RecordSentences.WE_DISAGREE), "breach"))
        val agreed = RecordSentences.WE_CONCLUDE.let { (words, edges) -> words.replace("conclude/conclude/VBP", "agree/agree/VBP") to edges }
        assertEquals(1, held(findings(agreed), "breach").size)
        val held = RecordSentences.WE_CONCLUDE.let { (words, edges) -> words.replace("conclude/conclude/VBP", "concluded/conclude/VBD") to edges }
        assertEquals(emptySet(), held(findings(held), "breach"), "what we concluded was another case's")
    }

    @Test fun anOralContractForLandIsNotEnforced() {
        val sale = "<oral agreement for sale>"
        assertEquals(_s["t1.stat.frauds"], findings(RecordSentences.ORAL_SALE).denying("(<enforceable> $sale)"))
        assertEquals(_s["t1.stat.frauds"], findings(RecordSentences.ORALLY_AGREED).denying("(<enforceable> (<word> \"sell\" <farm>))"))
        assertEquals(_s["Howell Baker"], held(findings(RecordSentences.ORALLY_AGREED), "promises").map { it.substringBefore(" (that") }.toSet(), "yet in conscience he owes it to the one he was to sell it to")
        val car = RecordSentences.ORALLY_AGREED.let { (words, edges) -> words.replace("farm/farm/NN", "car/car/NN") to edges }
        assertEquals(emptySet(), findings(car).denying("(<enforceable> (<word> \"sell\" <car>))"), "a car is no land")
        val unwritten = findings(RecordSentences.ENTERED_CONTRACT, RecordSentences.NEVER_WRITTEN)
        assertEquals(emptySet(), unwritten.denying("(<enforceable> <contract>)"), "it is not told to be for land")
        assertEquals(_s["t5.pothier.common-intention"], unwritten.doctrines("(<governedBy> (<meaningOf> <contract>) (<commonIntentionOf> <contract>))"))
    }

    @Test fun whereTheLawGivesNoRemedyEquityDoes() {
        val petition = findings(RecordSentences.SOUGHT_INJUNCTION, RecordSentences.NO_REMEDY_AT_LAW)
        assertEquals(_s["t3.selden.no-remedy-at-law"], petition.doctrines("(<power> <chancellor> <defendant> (that (<relieve> <chancellor> <plaintiff> <injunction>)))"))
        assertEquals(emptySet(), findings(RecordSentences.SOUGHT_INJUNCTION).findings.view.map { it.doctrine.id }.toSet())
        val broken = findings(RecordSentences.BREACHED, RecordSentences.NO_REMEDY_AT_LAW.let { (words, edges) -> words.replace("The/the/DT plaintiff/plaintiff/NN", "The/the/DT Lock/Lock/NNP/ORGANIZATION") to edges })
        assertEquals(emptySet(), broken.doctrines("(<claim> <Hurd Lock> <precision> (that (<performSpecifically> <precision> <contract>)))"), "Lock is not Hurd Lock")
    }

    /** What a court or the State withheld, and the immunity it broke. */
    @Test fun aRightWithheldIsABreachByWhoWithheldIt() {
        assertEquals(_s["tennessee defendant (that (<denyJuryTrial> <tennessee> <defendant>))"], held(findings(RecordSentences.DENIED_JURY), "breach"))
        assertEquals(_s["crown defendant (that (<denyOrDelayJustice> <crown> <defendant>))", "crown defendant (that (<speedyJustice> <defendant>))"], held(findings(RecordSentences.DENIED_SPEEDY), "breach"))
        val jailed = findings(RecordSentences.JAILED)
        assertEquals(_s["t4.mc.c39-law-of-land", "t4.tn.law-of-land"], jailed.findings.view.map { it.doctrine.id }.toSet())
        assertEquals(_s["tennessee", "crown"], held(jailed, "disability").filter { "Howell" in it }.map { it.substringBefore(' ') }.toSet(), "against whom he is immune, that one has no power")
        assertEquals(_s["judge God (that (<takeBribe> <judge>))"], held(findings(RecordSentences.BRIBED), "breach"))
    }

    @Test fun equityTheConstitutionAndDueProcess() {
        val barred = findings(RecordSentences.SOUGHT_INJUNCTION, RecordSentences.BARRED_BY_LACHES)
        assertEquals(_s["t3.case.smith-v-clay-laches", "t3.pomeroy.maxim-vigilant"], barred.denying("(<relief> <plaintiff> <injunction>)"))
        assertEquals(emptySet(), findings(RecordSentences.SOUGHT_INJUNCTION).denying("(<relief> <plaintiff> <injunction>)"))
        val void = findings(RecordSentences.ORDINANCE_VIOLATES)
        assertEquals(_s["t4.federalist.78", "t1.case.marbury-say-what-law-is"], void.doctrines("(<void> <ordinance>)"))
        assertEquals(_s["t4.us.supremacy"], void.doctrines("(<overrides> <usConstitution> <ordinance>)"))
        assertEquals(_s["t4.us.fourteenth"], findings(RecordSentences.DEPRIVED).doctrines("(<immunity> <Howell> <city> (that (<deprive> <city> <Howell> (<without> <dueProcessOfLaw>))))"))
    }

    /** The deontic root: what one owes, the other may claim; what one is permitted, the other has no right to stop. */
    @Test fun whatIsOwedIsClaimed() {
        val law = tiers.law()
        for (told in _l["(<permit> <doe> <roe> (that (<enters> <doe>)))", "(<noright> <moe> <poe> (that (<passes> <poe>)))"]) law.tell(law.terms.read(told))
        law.run()
        assertTrue(law.holds(law.terms.read("(<noright> <roe> <doe> (that (<enters> <doe>)))")))
        assertTrue(law.holds(law.terms.read("(<permit> <poe> <moe> (that (<passes> <poe>)))")))
        assertTrue("Howell Dayco (that (<paySameDay> <Dayco> <Howell>))" in held(findings(RecordSentences.HIRED), "claim"))
        // "If he summons to court, let him go."
        val summoned = findings(RecordSentences.COMPLAINT_FILED, RecordSentences.SERVED)
        assertEquals(_s["t6.xii.summons"], summoned.doctrines("(<burden> <defendant> <plaintiff> (that (<appear> <defendant>)))"))
        assertEquals(_s["defendant plaintiff (that (<appear> <defendant>))"], held(summoned, "breach"))
        assertEquals(emptySet(), held(findings(RecordSentences.COMPLAINT_FILED, RecordSentences.SERVED_MAY), "breach"), "whether he came is not told")
    }

    private class Fixture(val ctx: ModuleContext, val documents: InMemoryProjectCorpus, val english: DocumentEnglishWire, val legal: LegalTiersWire, val owner: CompletableJob)

    /** A document of the two sentences, its parse retained by the English wire: the same receipt a parser run leaves. */
    private suspend fun fixture(name: String, parent: Job?): Fixture {
        val files = JvmFileOperations(); val cas = FileCasStore(files, directory.resolve(name).toString())
        val owner = SupervisorJob(parent); val store = CouchStoreFactory.casBacked(cas); val documents = InMemoryProjectCorpus()
        val ctx = ModuleContext(Couch(name, store, cas), ReteNetwork(), ReteProductionRegistry(), null, null, ConfixBlackboard.empty(), cas,
            CouchAttachmentGateway(store, cas), ModuleRouteRegistry(), CoroutineScope(Dispatchers.IO + owner + files), { 123L }, directory.toFile())
        val english = DocumentEnglishWire(ctx, documents) { NlpReader { text -> papers.first { it.text == text } } }.also { it.attach() }
        return Fixture(ctx, documents, english, LegalTiersWire(ctx, documents, corpus) { second }.also { it.attach() }, owner)
    }
    private val record = parsed(RecordSentences.DISOBEYED, RecordSentences.NOT_FOUND)
    /** What the parser gives for each text it may be handed. */
    private val papers = mutableListOf(record)
    private var second: NlpDocument? = null

    private suspend fun Fixture.inspected(name: String = "return.txt", paper: NlpDocument = record, before: String = ""): String {
        val text = before + paper.text; val bytes = text.encodeToByteArray()
        ctx.casStore.put(bytes); documents.put("legal", name, bytes)
        val row = documents.document("legal", name)!!
        val reply = english.route("POST", DocumentEnglishWire.PATH, jsonOf(_m["project" j row.project, "id" j row.id, "cid" j row.cid, "rev" j row.rev,
            "seq" j row.seq, "begin" j before.length, "end" j text.length]), null)
        assertEquals(200, reply.status, reply.body)
        return (reifyStrict(reply.body) as Map<*, *>)["receiptCid"] as String
    }
    private suspend fun Fixture.ask(inspection: String, question: String, mode: String = "current", status: Int = 200): Map<*, *> =
        ask(if (inspection.isEmpty()) emptyList() else _l[inspection], question, mode, status)
    private suspend fun Fixture.ask(inspections: List<String>, question: String, mode: String = "current", status: Int = 200): Map<*, *> {
        val reply = ctx.routes.match(LegalTiersWire.PATH)!!.route("POST", LegalTiersWire.PATH,
            jsonOf(_m["receiptCids" j inspections, "mode" j mode, "cause" j "doe-v-roe", "question" j question]), null)!!
        assertEquals(status, reply.status, reply.body)
        return reifyStrict(reply.body) as Map<*, *>
    }
    private suspend fun Fixture.close() { legal.drain(); english.drain(); owner.complete(); owner.join() }
    private fun rows(value: Any?): List<Map<*, *>> = (value as List<*>).map { it as Map<*, *> }

    @Test fun aRetainedRecordIsConcludedFromWithAProofDownToItsSentences(): Unit = runBlocking {
        val f = fixture("record", coroutineContext[Job])
        try {
            val result = f.ask(f.inspected(), "")
            assertEquals("not-performed", result["beliefAdmission"])
            val clauses = rows(result["clauses"]).associateBy { it["name"] }
            val belief = rows(result["beliefs"]).single { it["statement"] == "(<power> <court> <defendant> (that (<sequester> <court> (<estateOf> <defendant>))))" }
            val finding = rows(belief["findings"]).single()
            assertEquals("t2.tncode.sequestration", finding["doctrine"])
            assertEquals(_l["The defendant failed to perform the decree .", "The sheriff could not find the defendant ."],
                (finding["clauses"] as List<*>).map { clauses.getValue(it)["quote"] })
            for (clause in clauses.values) assertEquals(clause["quote"], record.text.substring((clause["begin"] as Number).toInt(), (clause["end"] as Number).toInt()))
            // The proof is whole: every premise has its row, and what nothing concludes is stated by the corpus or by a clause, or is a cause's or a word's own.
            val proof = rows(belief["proof"]).associateBy { it["cid"] }
            assertEquals(belief["statementCid"], proof.values.first()["cid"])
            for (row in proof.values) for (step in rows(row["from"])) for (premise in step["premises"] as List<*>) assertTrue(premise in proof, "$premise has no row")
            val stated = proof.values.flatMap { it["statedBy"] as List<*> }.toSet()
            assertEquals(clauses.keys + "tiers/lexicon.clif", stated)
            assertTrue(proof.values.flatMap { rows(it["from"]) }.any { it["authority"] == "t2.tncode.sequestration" })
        } finally { f.close() }
        assertEquals(null, f.ctx.routes.match(LegalTiersWire.PATH))
    }

    /** The other parser misses that the sheriff could not find him, and reads the disobedience alike. */
    @Test fun aSecondReadingSaysWhereTheParsersAgree(): Unit = runBlocking {
        second = parsed(RecordSentences.DISOBEYED, RecordSentences.NOT_FOUND.let { (words, edges) -> words to edges.replace("5>7>obj", "5>7>obl:tmod") })
        val f = fixture("second", coroutineContext[Job])
        try {
            val result = f.ask(f.inspected(), "")
            assertEquals(_l["corenlp", "stanza"], rows(result["readers"]).map { it["reader"] })
            val readers = rows(result["clauses"]).associate { (it["quote"] as String).substringBefore(" .") + ("/stanza#" in it["name"].toString()) to it["readers"] }
            assertEquals(_m["The defendant failed to perform the decreefalse" j _l["corenlp", "stanza"],
                "The sheriff could not find the defendantfalse" j _l["corenlp"], "The sheriff could not find the defendanttrue" j _l["stanza"]], readers)
            val belief = rows(result["beliefs"]).single { it["statement"] == "(<power> <court> <defendant> (that (<sequester> <court> (<estateOf> <defendant>))))" }
            assertEquals(1, rows(belief["findings"]).size, "what one parser alone reads is still read")
        } finally { f.close() }
    }

    @Test fun aRecordAnswersOnlyWhatItSettles(): Unit = runBlocking {
        val f = fixture("question", coroutineContext[Job])
        try {
            val inspection = f.inspected()
            for (question in _l["(exists (d) (cannotBeFound d))", "[*d] (cannotBeFound ?d)"]) {
                val answer = rows(f.ask(inspection, question)["answers"]).single()
                assertEquals(_l["defendant"], answer["bindings"])
                assertTrue(rows(answer["proof"]).any { (it["statedBy"] as List<*>).any { name -> name.toString().startsWith("urn:trikeshed:english:") } })
            }
            assertEquals(0, rows(f.ask(inspection, "(exists (d) (and (cannotBeFound d) (not (failsToAppear d doe-v-roe))))")["answers"]).size, "the return does not say whether he appeared")
        } finally { f.close() }
    }

    /** The judgment stands in one paper and the notice of appeal in another: neither alone says the appeal is late. */
    @Test fun thePapersOfACauseAreReadTogether(): Unit = runBlocking {
        val order = parsed(RecordSentences.GRANTED); val notice = parsed(RecordSentences.NOTICE_OCTOBER); papers += _l[order, notice]
        val f = fixture("papers", coroutineContext[Job])
        try {
            val caption = "IN THE CIRCUIT COURT.\n"
            val (first, other) = f.inspected("order.txt", order, before = caption) to f.inspected("notice.txt", notice)
            val late = "(exists (a x d) (late a x doe-v-roe d))"
            for (alone in _l[first, other]) assertEquals(0, rows(f.ask(alone, late)["answers"]).size)
            val result = f.ask(_l[first, other], late)
            assertEquals(_l["noticeOfAppeal", "defendant", "2022-10-20"], rows(result["answers"]).single()["bindings"])
            val clauses = rows(result["clauses"]).associateBy { it["quote"] }
            assertEquals(_s[order.text, notice.text], clauses.keys, "what the answer rests on, from both papers")
            val granted = clauses.getValue(order.text)
            assertEquals(f.documents.document("legal", "order.txt")!!.cid, granted["text"])
            assertEquals(order.text, (caption + order.text).substring((granted["begin"] as Number).toInt(), (granted["end"] as Number).toInt()))
            assertEquals(2, rows((result["source"] as Map<*, *>)["sources"]).size)
            assertTrue("distinct" in f.ask(_l[first, first], late, status = 409)["error"].toString())
        } finally { f.close() }
    }

    /** The order's parse has allstates, the reply's allstate, a plural. One company was ordered, and it was late. */
    @Test fun aPartyIsOneInAllThePapersOfItsCause(): Unit = runBlocking {
        val order = parsed(RecordSentences.ORDERED_BY_A_DAY_STANZA.let { (words, edges) -> words.replace("AllStates/AllState/NNP", "Allstates/Allstate/NNP") to edges })
        val reply = parsed(RecordSentences.REPLY_NAMED.let { (words, edges) -> words.replace("AllStates/allstate/NNS", "Allstates/Allstates/NNP/ORGANIZATION") to edges }); papers += _l[order, reply]
        val f = fixture("names", coroutineContext[Job])
        try {
            val both = _l[f.inspected("order.txt", order), f.inspected("reply.txt", reply)]
            assertEquals(_l["reply", "Allstates", "2015-07-06"], rows(f.ask(both, "(exists (a x d) (late a x doe-v-roe d))")["answers"]).single()["bindings"])
        } finally { f.close() }
    }

    @Test fun theDeadlinesPanelAsksTheRecordItsThreeQuestions(): Unit = runBlocking {
        val order = parsed(RecordSentences.GRANTED); val notice = parsed(RecordSentences.NOTICE_OCTOBER); papers += _l[order, notice]
        val f = fixture("panel", coroutineContext[Job])
        try {
            val program = LegalDeadlinesPreset.build(_l[f.inspected("order.txt", order), f.inspected("notice.txt", notice)], "current", "doe-v-roe")
            assertEquals(emptyList(), LcncTypeCheck.check(program, LcncContracts.all().associateBy { it.type }, strict = true))
            val display = TribunalNodes.registry(TribunalDialog { _, _, _ -> error("the law calls no model") }).filterKeys { it == "display" }
            val returns = LcncRunner(PureNodes.registry { 123L } + f.ctx.lcncRunners + display).runProcedure(program).returns
            fun answers(name: String) = rows(returns[name]).map { it["bindings"] }.toSet()
            assertTrue(_l["judgment", "circuit court", "2022-05-18"] in answers("steps"))
            assertTrue(_l["noticeOfAppeal", "party", "2022-06-17"] in answers("deadlines"))
            assertEquals(_s[_l["noticeOfAppeal", "defendant", "2022-10-20"]], answers("late"))
        } finally { f.close() }
    }

    @Test fun theCorpusIsAskedWithoutARecordThroughTheNode(): Unit = runBlocking {
        val f = fixture("corpus", coroutineContext[Job])
        try {
            val node = LcncNode("tiers", LegalTiersWire.TYPE, _m["question" j "(exists (d) (overrides d \"t1.bl.parliament-sovereign\"))"])
            val answers = rows(f.ctx.lcncRunners.getValue(LegalTiersWire.TYPE).run(node, emptyMap())["answers"])
            assertEquals(8, answers.size)
            assertTrue(answers.any { it["bindings"] == _l["t7.torah.king-under-law"] })
            assertTrue(answers.all { a -> rows(a["proof"]).any { it["statedBy"] == _l["tiers/seven-tiers.clif"] } })
            assertNotNull(LcncNodeKey.of(LegalTiersWire.TYPE)); assertNotNull(LcncContracts.find(LegalTiersWire.TYPE))
        } finally { f.close() }
    }

    @Test fun whatCannotBeAnsweredIsRefused(): Unit = runBlocking {
        val f = fixture("refused", coroutineContext[Job])
        try {
            assertTrue("one sentence" in f.ask("", "(Tier 7) (Tier 6)", status = 409)["error"].toString())
            assertTrue("walks more than" in f.ask("", "(exists (a b c d) (and (sameAuthority a b) (sameAuthority c d) (< a c)))", status = 409)["error"].toString())
            assertTrue("question" in f.ask("", "", status = 409)["error"].toString())
            val inspection = f.inspected()
            f.documents.put("legal", "return.txt", "The defendant performed the decree.".encodeToByteArray())
            assertTrue("stale" in f.ask(inspection, "", status = 409)["error"].toString())
            assertEquals(2, rows(f.ask(inspection, "", mode = "snapshot")["clauses"]).size)
        } finally { f.close() }
    }

    @Test fun theTiersReachThePlaneAndAReadOfThemAgainChangesNothing() = runBlocking {
        val rete = ReteNetwork()
        val board = BlackboardContext(LegalTierFacts.PARTITION)
        assertEquals(418, LegalTiersWire.publish(rete, tiers))
        assertEquals(0, LegalTiersWire.publish(rete, LegalTiersWire.read(corpus)))
        assertEquals(4, rete.query(board, "standing" j "OVERRIDDEN").size)
        assertEquals(418, LegalTiersWire.publish(rete, LegalTiers(emptySeriesOf())))
        assertTrue(rete.query(board, PlaneFacts.KIND j LegalTierFacts.DOCTRINE).size == 0)
    }
}
