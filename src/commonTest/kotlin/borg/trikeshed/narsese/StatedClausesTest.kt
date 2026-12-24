package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import borg.trikeshed.nlp.RecordSentences
import borg.trikeshed.nlp.parsed
import borg.trikeshed.parse.confix.LogicTerms
import kotlin.test.*

/** What a parse is taken to state, and what it is not. */
class StatedClausesTest {
    private val terms = LogicTerms()
    private fun read(vararg sentences: Pair<String, String>): List<StatedClause> = StatedClauses.read(parsed(*sentences), "r", "cause", terms).view.toList()
    private fun texts(atoms: Series<Int>): Set<String> = atoms.view.map(terms::text).toSet()
    /** The heads of the clauses stated and, after a minus, denied. */
    private fun heads(vararg sentences: Pair<String, String>): List<String> = read(*sentences).map { clause ->
        (if (clause.denied) "-" else "") + texts(clause.atoms).single { it.startsWith("(<head> <${clause.name}> ") }.substringAfter('"').substringBefore('"')
    }

    @Test fun aConjunctIsItsOwnClauseWithItsOwnDenial() {
        val (served, appeared) = read(RecordSentences.SERVED)
        assertEquals(_s["(<stated> <r#0.4>)", "(<clause> <r#0.4> <cause>)", "(<head> <r#0.4> \"serve\")", "(<nsubj:pass> <r#0.4> <defendant>)", "(<obl:with> <r#0.4> <process>)"], texts(served.atoms))
        assertEquals(_s["(<denied> <r#0.10>)", "(<clause> <r#0.10> <cause>)", "(<head> <r#0.10> \"appear\")", "(<nsubj> <r#0.10> <defendant>)"], texts(appeared.atoms))
        assertEquals(_s["(<noun> <defendant> \"defendant\")", "(<noun> <process> \"process\")"], texts(served.kinds))
        assertFalse(served.denied)
        assertTrue(appeared.denied)
        assertEquals("The defendant was served with process but did not appear .", appeared.quote)
    }

    @Test fun aGovernedClauseHasAtomsButIsNotStated() {
        val atoms = texts(read(RecordSentences.DISOBEYED).single().atoms)
        assertTrue("(<xcomp> <r#0.3> <r#0.5>)" in atoms)
        assertTrue("(<obj> <r#0.5> <decree>)" in atoms)
        assertEquals(_s["(<stated> <r#0.3>)"], atoms.filter { it.startsWith("(<stated>") || it.startsWith("(<denied>") }.toSet())
    }

    @Test fun aNegatorDeniesTheClauseItIsAttachedTo() {
        assertEquals(_l["-find"], heads(RecordSentences.NOT_FOUND), "inability denies the act")
        assertEquals(_l["-find"], heads(RecordSentences.NO_RELATIONSHIP), "a `no` on the object")
    }

    @Test fun whatIsSupposedReportedOwedOrCitedIsNotStated() {
        for (sentence in _l[RecordSentences.IF_FAILS, RecordSentences.ALLEGED, RecordSentences.ALLEGED_DEBT, RecordSentences.APPEARS_LIABLE, RecordSentences.SHALL_APPEAR, RecordSentences.CITATION])
            assertEquals(emptyList(), heads(sentence), sentence.first)
        assertEquals(emptyList(), heads(RecordSentences.UNTIL), "not until June is in June")
    }

    @Test fun anActNamedByAReportingVerbIsStated() {
        assertEquals(_l["deny"], heads(RecordSentences.DENIED_MOTION))
        assertEquals(_l["file"], heads(RecordSentences.REPORTED_IN_MAY))
        assertEquals(_l["move", "fail"], heads(RecordSentences.AFTER), "and what a past act came after")
        assertEquals(emptyList(), heads(RecordSentences.PRACTICE), "but a practice is no event")
    }

    @Test fun aNameKeepsItsSpelling() {
        val answered = read(RecordSentences.ANSWERED).first()
        assertTrue("(<nsubj> <r#0.2> <Dayco>)" in texts(answered.atoms))
        assertTrue("(<obj> <r#0.2> <King complaint>)" in texts(answered.atoms))
        assertTrue("(<ner> <Dayco> \"ORGANIZATION\")" in texts(answered.kinds))
    }

    @Test fun aRelativeClauseOfThePastTellsMoreOfOneThing() {
        val (filed, granted) = read(RecordSentences.GRANTED)
        assertTrue("(<obj> <r#0.3> <motion for summary judgment>)" in texts(filed.atoms))
        assertTrue("(<obj> <r#0.13> <motion for summary judgment>)" in texts(granted.atoms))
        assertTrue("(<nsubj> <r#0.13> <circuit court>)" in texts(granted.atoms))
        assertEquals(_l["file"], heads(RecordSentences.GRANTED.let { (words, edges) -> words.replace("a/a/DT motion", "any/any/DT motion") to edges }), "of any motion it tells of none")
    }

    @Test fun aParticipleTellsWhatItsNounUnderwent() {
        val (swore, filed) = read(RecordSentences.FILED_AFFIDAVIT)
        assertEquals(_s["(<obl:in> <r#0.11> <affidavit>)"], texts(swore.atoms).filter { "obl:in" in it }.toSet())
        assertTrue(texts(filed.atoms).containsAll(_l["(<stated> <r#0.4>)", "(<nsubj:pass> <r#0.4> <affidavit>)", "(<obl:tmod> <r#0.4> \"2024-04-30\")"]))
    }

    @Test fun anOrIsOpenOnlyWhereItLeavesTheActOpen() {
        assertEquals(_l["file"], heads(RecordSentences.ALTER_IN_TIME), "a motion to alter or amend is one motion")
        assertEquals(emptyList(), heads(RecordSentences.PAID_OR_TENDERED), "which of the two he did is not stated")
    }

    @Test fun aQuotedTitleIsTheTextsOwnWords() {
        assertTrue("(<obj> <r#0.8> <response>)" in texts(read(RecordSentences.QUOTED_TITLE).single().atoms))
        val said = RecordSentences.QUOTED_TITLE.let { (words, edges) -> words.replace("Response/response/NN", "Respond/respond/VBP") to edges }
        assertEquals(emptyList(), heads(said), "but what quoted words say is another's")
    }

    @Test fun aDateIsOnePhraseWhicheverOfItsWordsTheParserHangsItBy() {
        assertTrue("(<dated> <r#0.2> <King complaint> <King complaint> \"nmod:on\" \"2024-06-06\")" in texts(read(RecordSentences.ANSWERED).first().atoms))
        assertTrue("(<obl:on> <r#0.2> \"2024-06-06\")" in texts(read(RecordSentences.ANSWERED_STANZA).single().atoms))
    }

    @Test fun whoAnswersNoIsNotSaidNotToAnswer() {
        assertTrue(read(RecordSentences.ANSWERED_NO).none { it.denied })
        assertTrue(read(RecordSentences.NOT_ANSWERED).single().denied)
    }

    @Test fun whatIsSoAccordingToAnotherIsNotStated() {
        assertEquals(0, read(RecordSentences.ACCORDING_TO).size)
    }

    @Test fun aBriefFiledOnADayWasFiledThoughAClauseOnlyMentionsIt() {
        val filed = read(RecordSentences.BRIEF_FILED).single()
        assertTrue(texts(filed.atoms).containsAll(_l["(<head> <r#0.5> \"file\")", "(<nsubj:pass> <r#0.5> <supplemental brief>)", "(<obl:tmod> <r#0.5> \"2005-10-31\")"]), texts(filed.atoms).toString())
    }

    /** Not "obl:on", though that is what the parser draws: the day is a bound. */
    @Test fun onOrBeforeADayIsNotThatDay() {
        val planned = read(RecordSentences.TO_BE_FILED_STANZA).single()
        assertTrue(texts(planned.atoms).containsAll(_l["(<planned> <r#0.7>)", "(<obl:before> <r#0.7> \"2012-07-17\")"]), texts(planned.atoms).toString())
        val told = read(RecordSentences.ON_OR_AFTER_STANZA).flatMap { texts(it.atoms) }
        assertTrue("(<obl:after> <r#0.6> \"2011-07-01\")" in told && told.none { "obl:on" in it }, told.toString())
    }

    @Test fun whatACourtFindsIsPassedOnAndNotStated() {
        val (finds, found) = read(RecordSentences.FOUND_FRAUD)
        assertTrue("(<stated> <r#0.3>)" in texts(finds.atoms))
        assertTrue(texts(found.atoms).containsAll(_l["(<said> <r#0.6> <r#0.3>)", "(<nsubj> <r#0.6> <Smith>)", "(<hangs> <r#0.6> <Jones> \"nmod:of\" \"\$20,000\")"]), texts(found.atoms).toString())
        assertFalse("(<stated> <r#0.6>)" in texts(found.atoms))
        assertTrue("(<saidNot> <r#0.8> <r#0.3>)" in texts(read(RecordSentences.FOUND_NOT_RETURNED).last().atoms))
        assertTrue("(<cites> <r#0.8>)" in texts(read(RecordSentences.CITED_FRAUD).first().atoms))
    }
}
