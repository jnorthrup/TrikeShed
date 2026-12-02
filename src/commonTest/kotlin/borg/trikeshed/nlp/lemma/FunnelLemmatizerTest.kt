package borg.trikeshed.nlp.lemma

import borg.trikeshed.cas.MatchGrade
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the class comment of [FunnelLemmatizer] says it does, each claim on a dictionary small enough to read. */
class FunnelLemmatizerTest {
    private fun o(word: String, lemma: String, prev: String? = null, next: String? = null, weight: Int = 1) =
        LemmaObservation(word, prev, next, lemma, weight)

    @Test fun aWholeWordExceptionIsLearnedFromOneObservation() {
        val lemmatizer = FunnelLemmatizer.freeze(listOf(o("ran", "run")))
        assertEquals("run", lemmatizer.resolveContentOnly("ran"))
        assertEquals("run", lemmatizer.resolve("Ran ", null, null).lemma)
    }

    @Test fun aSuffixRuleNeedsTwoVotesAndOneObservationIsNotARule() {
        assertEquals("tries", FunnelLemmatizer.freeze(listOf(o("flies", "fly"))).resolveContentOnly("tries"))
        val two = FunnelLemmatizer.freeze(listOf(o("flies", "fly"), o("cries", "cry")))
        assertEquals("try", two.resolveContentOnly("tries"))
        assertEquals(FunnelLemmatizer.freeze(listOf(o("flies", "fly", weight = 2))).resolveContentOnly("tries"), "try")
    }

    @Test fun aVowelChangeNeverBecomesASuffixRule() {
        val lemmatizer = FunnelLemmatizer.freeze(listOf(o("sang", "sing", weight = 5), o("rang", "ring", weight = 5)))
        assertEquals("sing", lemmatizer.resolveContentOnly("sang"))
        assertEquals("bang", lemmatizer.resolveContentOnly("bang"))
    }

    @Test fun aWordTheDictionaryNeverSawAndNoRuleCoversIsItsOwnLemmaLowerCased() {
        val lemmatizer = FunnelLemmatizer.freeze(listOf(o("flies", "fly"), o("cries", "cry")))
        val miss = lemmatizer.resolve("  Zebra ", "a", null)
        assertEquals("zebra", miss.lemma)
        assertNull(miss.grade)
        assertEquals(0, miss.suffixLength)
    }

    @Test fun theWholeWordIsFoundBeforeASuffixAndTheMostSpecificContextBeforeTheLeastSpecific() {
        val lemmatizer = FunnelLemmatizer.freeze(listOf(
            o("saw", "saw", prev = "the", weight = 3), o("saw", "see", prev = "he", next = "him", weight = 2)))
        val linked = lemmatizer.resolve("saw", "he", "him")
        assertEquals("see" to MatchGrade.LINKED, linked.lemma to linked.grade)
        assertEquals(3, linked.suffixLength)
        val partial = lemmatizer.resolve("saw", "he", "her")
        assertEquals("see" to MatchGrade.PARTIAL_PREV, partial.lemma to partial.grade)
        val content = lemmatizer.resolve("saw", "a", "b")
        assertEquals("saw" to MatchGrade.CONTENT_ONLY, content.lemma to content.grade)
        assertEquals("saw", lemmatizer.resolveContentOnly("saw"))
    }

    @Test fun aNullNeighbourIsTheSentenceEdgeAndMatchesTheObservationsRecordedAtTheEdge() {
        val lemmatizer = FunnelLemmatizer.freeze(listOf(
            o("saw", "saw", prev = "the", weight = 3), o("saw", "see", prev = "he", next = "him", weight = 2)))
        val edge = lemmatizer.resolve("saw", "the", null)
        assertEquals("saw" to MatchGrade.LINKED, edge.lemma to edge.grade)
        val alone = lemmatizer.resolve("saw", null, null)
        assertEquals("saw" to MatchGrade.PARTIAL_NEXT, alone.lemma to alone.grade)
    }

    @Test fun aSentenceIsLemmatizedWithTheLemmasOfItsNeighbours() {
        val lemmatizer = FunnelLemmatizer.freeze(listOf(
            o("saw", "saw", prev = "the", weight = 3), o("saw", "see", prev = "he", next = "him", weight = 2)))
        assertEquals(listOf("he", "see", "him"), lemmatizer.lemmatize(listOf("he", "saw", "him")))
        assertEquals(listOf("the", "saw"), lemmatizer.lemmatize(listOf("the", "saw")))
        assertEquals(emptyList(), lemmatizer.lemmatize(emptyList()))
    }

    @Test fun freezingTheSameObservationsAgainGivesTheSameFunnel() {
        val observations = listOf(o("flies", "fly"), o("cries", "cry"), o("ran", "run"), o("saw", "see", prev = "he", next = "him"))
        val a = FunnelLemmatizer.freeze(observations, seed = 7)
        val b = FunnelLemmatizer.freeze(observations, seed = 7)
        assertEquals(a.vocabulary to a.linkedContexts, b.vocabulary to b.linkedContexts)
        val words = listOf("he", "saw", "him", "ran", "tries", "zebra")
        assertEquals(a.lemmatize(words), b.lemmatize(words))
    }

    @Test fun aSuffixRuleIsDerivedFromTheCommonPrefixOfTheWordAndItsLemma() {
        assertEquals(SuffixRule(4, ""), SuffixRule.derive("running", "run"))
        assertEquals(SuffixRule(3, "y"), SuffixRule.derive("flies", "fly"))
        assertEquals(SuffixRule(3, "run"), SuffixRule.exception("ran", "run"))
        assertEquals(listOf(true, true, false, false), listOf(SuffixRule(3, "y"), SuffixRule(2, "")).map { it.isStripping } + listOf(SuffixRule.derive("ran", "run"), SuffixRule.derive("sang", "sing")).map { it.isStripping })
        assertEquals(SuffixRule(3, "y"), SuffixRule.decode(SuffixRule(3, "y").encoded))
        assertEquals("fly", SuffixRule(3, "y").apply("flies"))
    }
}
