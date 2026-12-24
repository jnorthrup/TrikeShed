package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import borg.trikeshed.nlp.RecordSentences
import borg.trikeshed.nlp.parsed
import borg.trikeshed.parse.confix.TermCode
import kotlin.test.*

/** A lexicon of a few lines between a parse and two doctrines: what is concluded, from which clauses, how surely. */
class LegalFindingsTest {
    private fun module(name: String, clif: String): LegalModule = name j ByteArraySeries(clif.encodeToByteArray())

    private val tiers = LegalTiers(
        s_[module("tiers", """
            (forall (d p) (if (asserts d p) (establishes d p)))
            (doctrineTier "t2.default" 2) (memoryTruth "t2.default" 0.9 0.4)
            (asserts "t2.default" (that (forall (d c) (if (and (servedOn d c) (failsToAppear d c)) (power complainant d (that (confessed c)))))))
            (doctrineTier "t2.sequester" 2) (memoryTruth "t2.sequester" 1.0 0.5)
            (asserts "t2.sequester" (that (forall (d) (if (and (disobeys d) (cannotBeFound d)) (power court d (that (sequester d)))))))""")],
        s_[module("lexicon", """
            (forall (x) (if (noun x 'defendant') (Party x)))
            (forall (e c d) (if (and (stated e) (clause e c) (head e 'serve') (nsubj:pass e d) (Party d)) (servedOn d c)))
            (forall (e c d) (if (and (denied e) (clause e c) (head e 'appear') (nsubj e d) (Party d)) (failsToAppear d c)))
            (forall (e f d) (if (and (stated e) (head e 'fail') (nsubj e d) (xcomp e f) (head f 'perform')) (disobeys d)))
            (forall (e d) (if (and (denied e) (head e 'find') (obj e d) (Party d)) (cannotBeFound d)))""")],
    )

    private fun find(vararg sentences: Pair<String, String>): LegalFindings =
        LegalFindings(tiers, StatedClauses.read(parsed(*sentences), "r", "cause", tiers.chase.terms), "cause")

    private fun LegalFindings.text(term: TermCode): String = law.terms.text(term)

    @Test fun aConclusionRestsOnTheClausesItNeeds() {
        val found = find(RecordSentences.NO_RELATIONSHIP, RecordSentences.DISOBEYED, RecordSentences.NOT_FOUND)
        val finding = found.findings.view.single()
        assertEquals("(<power> <court> <defendant> (that (<sequester> <defendant>)))", found.text(finding.conclusion))
        assertEquals("t2.sequester", finding.doctrine.id)
        assertEquals(_l["The defendant failed to perform the decree .", "The sheriff could not find the defendant ."],
            finding.basis.toIntArray().map { found.clauses[it].quote }, "and not on the court's finding, which finds no one")
        // f = 1 x 1; c = 1 x 1 x 0.5 x (0.9 x 0.9), the doctrine's confidence by two input judgments.
        assertEquals(1f, finding.truth.frequency, 0.002f)
        assertEquals(0.405f, finding.truth.confidence, 0.002f)
    }

    @Test fun oneSentenceThatSaysBothIsTwoJudgments() {
        val finding = find(RecordSentences.SERVED).findings.view.single()
        assertEquals("t2.default", finding.doctrine.id)
        assertEquals(_l[0, 1], finding.basis.toIntArray().toList())
        // c = 0.9 x 1 x 0.4 x 0.81
        assertEquals(0.9f, finding.truth.frequency, 0.002f)
        assertEquals(0.2916f, finding.truth.confidence, 0.002f)
    }

    @Test fun eachWayTheRecordSaysAThingIsItsOwnBasis() {
        val found = find(RecordSentences.DISOBEYED, RecordSentences.NOT_FOUND, RecordSentences.NOT_FOUND)
        assertEquals(_s[_l[0, 1], _l[0, 2]], found.findings.view.map { it.basis.toIntArray().toList() }.toSet(), "never all three, which would make saying it twice less sure")
    }

    @Test fun aWordInAnotherClauseIsNoEvidence() {
        // Eighteen clauses name the defendant before the two that matter; what kind of thing a defendant is rests on none of them.
        val found = find(*Array(9) { RecordSentences.AFTER }, RecordSentences.DISOBEYED, RecordSentences.NOT_FOUND)
        assertEquals(_l[_l[18, 19]], found.findings.view.map { it.basis.toIntArray().toList() })
    }

    /** Doctrines of `tier frequency confidence rule`, over a lexicon that calls what was served a thing served and what was disobeyed a thing refused. */
    private fun beliefs(vararg doctrines: String): Map<String, LegalBelief> {
        val atoms = doctrines.withIndex().joinToString("\n") { (i, doctrine) ->
            val (tier, frequency, confidence, rule) = doctrine.split(' ', limit = 4)
            """(doctrineTier "d$i" $tier) (memoryTruth "d$i" $frequency $confidence) (asserts "d$i" (that $rule))"""
        }
        val tiers = LegalTiers(s_[module("tiers", "(forall (d p) (if (asserts d p) (establishes d p))) $atoms")], s_[module("lexicon", """
            (forall (e x) (if (and (stated e) (head e 'serve') (nsubj:pass e x)) (served x)))
            (forall (e x) (if (and (stated e) (head e 'fail') (nsubj e x)) (refused x)))""")])
        val found = LegalFindings(tiers, StatedClauses.read(parsed(RecordSentences.SERVED, RecordSentences.DISOBEYED), "r", "cause", tiers.chase.terms), "cause")
        return found.beliefs.view.associateBy { found.text(it.statement) }
    }

    @Test fun findingsOnSeparateClausesAreRevisedAndFindingsOnOneClauseAreNot() {
        val bound = "(<bound> <defendant>)"
        // c = 0.9 x 0.4 x 0.9 = 0.324 (w 0.4793) and 1 x 0.5 x 0.9 = 0.45 (w 0.8182): revised, w 1.2975.
        val separate = beliefs("2 0.9 0.4 (forall (x) (if (served x) (bound x)))", "2 1.0 0.5 (forall (x) (if (refused x) (bound x)))").getValue(bound)
        assertEquals(0.963f, separate.truth.frequency, 0.003f)
        assertEquals(0.565f, separate.truth.confidence, 0.003f)
        // The same two doctrines on the one clause: the surer alone, w 0.8182.
        val shared = beliefs("2 0.9 0.4 (forall (x) (if (served x) (bound x)))", "2 1.0 0.5 (forall (x) (if (served x) (bound x)))").getValue(bound)
        assertEquals(2, shared.findings.size)
        assertEquals(1f, shared.truth.frequency, 0.003f)
        assertEquals(0.45f, shared.truth.confidence, 0.003f)
    }

    @Test fun oneSentenceReadByTwoParsersIsOneObservation() {
        val tiers = LegalTiers(s_[module("tiers", """(forall (d p) (if (asserts d p) (establishes d p)))
            (doctrineTier "a" 2) (memoryTruth "a" 0.9 0.4) (asserts "a" (that (forall (x) (if (served x) (bound x)))))
            (doctrineTier "b" 2) (memoryTruth "b" 1.0 0.5) (asserts "b" (that (forall (x) (if (summoned x) (bound x)))))""")], s_[module("lexicon", """
            (forall (e x) (if (and (stated e) (head e 'serve') (nsubj:pass e x)) (served x)))
            (forall (e x) (if (and (stated e) (head e 'serve') (obj e x)) (summoned x)))""")])
        val first = parsed(RecordSentences.SERVED)
        fun bound(second: Pair<String, String>): LegalBelief = LegalFindings(tiers, StatedClauses.read(s_["p" j first, "q" j parsed(second)], "r", "cause", tiers.chase.terms), "cause").beliefs.view.single()
        val alike = bound(RecordSentences.SERVED)
        val apart = bound(RecordSentences.SERVED.let { (words, edges) -> words to edges.replace("4>2>nsubj:pass", "4>2>obj 4>6>nsubj") })
        assertEquals(1, alike.findings.size)
        assertEquals(2, apart.findings.size)
        // The surer of the two alone, c = 1 x 0.5 x 0.9: the other parser's word on the same sentence adds nothing.
        assertEquals(0.45f, apart.truth.confidence, 0.003f)
        // Two inspections of one place in one paper are no more than that place; the same words in another paper are another statement.
        val served = parsed(RecordSentences.SERVED.let { (words, edges) -> words to edges.replace("4>2>nsubj:pass", "4>2>obj 4>6>nsubj") })
        fun twice(paper: String): Float {
            val terms = tiers.chase.terms
            val clauses = StatedClauses.read(first, "r1", "cause", terms, ClauseSource("order")).view + StatedClauses.read(served, "r2", "cause", terms, ClauseSource(paper)).view
            return LegalFindings(tiers, clauses.toList().toSeries(), "cause").beliefs.view.single().truth.confidence
        }
        assertEquals(0.45f, twice("order"), 0.003f)
        assertEquals(0.565f, twice("motion"), 0.003f)
    }

    @Test fun theHighestTierDecidesAConflictAndOneTierLeavesItOpen() {
        val law = "(<Law> <defendant>)"
        val higher = beliefs("1 0.95 0.45 (forall (x) (if (served x) (Law x)))", "7 0.9 0.4 (forall (x) (if (refused x) (not (Law x))))").getValue(law)
        assertTrue(higher.settled)
        assertEquals(2, higher.findings.size, "the finding that does not count is still shown")
        assertEquals(0.1f, higher.truth.frequency, 0.003f, "only the denial counts, though the lower finding is the surer")
        val level = beliefs("1 0.9 0.4 (forall (x) (if (served x) (Law x)))", "1 0.9 0.4 (forall (x) (if (refused x) (not (Law x))))").getValue(law)
        assertFalse(level.settled)
        assertEquals(0.5f, level.truth.frequency, 0.003f)
    }

    @Test fun aStatedLackOfOnePremiseConcludesNothing() {
        assertEquals(0, find(RecordSentences.DISOBEYED).findings.size)
        assertEquals(0, find(RecordSentences.IF_FAILS, RecordSentences.ALLEGED).findings.size)
    }
}
