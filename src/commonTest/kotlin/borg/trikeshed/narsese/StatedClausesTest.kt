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
    private fun heads(vararg sentences: Pair<String, String>): List<String> = read(*sentences).filter { clause -> texts(clause.atoms).none { it.startsWith("(<mentioned>") } }.map { clause ->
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
        assertEquals(_l["-file"], heads(RecordSentences.NEITHER_PARTY))
    }

    @Test fun whatIsSupposedDoubtedOwedOrCitedIsNotStated() {
        for (sentence in _l[RecordSentences.IF_FAILS, RecordSentences.APPEARS_LIABLE, RecordSentences.SHALL_APPEAR, RecordSentences.CITATION, RecordSentences.MAY_HAVE_FILED,
            RecordSentences.ALLEGEDLY_FILED, RecordSentences.NEITHER_FILED, RecordSentences.IS_FILED])
            assertEquals(emptyList(), heads(sentence), sentence.first)
    }

    @Test fun aQuestionStatesNothingButWhatItTakesForGranted() {
        assertEquals(emptyList(), heads(RecordSentences.DID_HE_FILE))
        assertEquals(_l["grant"], heads(RecordSentences.DID_IT_ERR_WHEN))
    }

    @Test fun aNegativePutFirstDeniesTheClause() {
        assertEquals(_l["-give", "-account"], heads(RecordSentences.NOR_DID_IT_STANZA))
        assertEquals(_l["-diminish"], heads(RecordSentences.IN_NO_WAY))
        assertEquals(_l["-answer"], heads(RecordSentences.AT_NO_TIME))
        assertEquals(_l["grant"], heads(RecordSentences.WITH_NO_OBJECTION), "it was granted, and nobody objected")
    }

    /** In a rule, a supposition or an allegation nothing is told of what was, though its verbs stand in the past. */
    @Test fun aRuleTellsOfNoEvent() {
        for (rule in _l[RecordSentences.LIABLE_IF_WHEN, RecordSentences.PARTY_TO_WHOM, RecordSentences.WHEN_DENIED, RecordSentences.HAD_HE_NOT_BEEN, RecordSentences.HAD_HE_NOT_BEEN_STANZA,
            RecordSentences.MAY_RECOVER_WHEN])
            assertEquals(emptyList(), heads(rule), rule.first)
        assertEquals(_l["consider"], heads(RecordSentences.EXTENT_TO_WHICH), "not that it had circulated")
        for (alleged in _l[RecordSentences.ALLEGATION_OF, RecordSentences.DAMAGES_ALLEGED_STANZA]) assertFalse("suffer" in heads(alleged), "the damages are alleged")
        assertFalse("occur" in heads(RecordSentences.INJURY_IN_A_RULE_STANZA))
        for (request in _l[RecordSentences.REQUEST_DENIED, RecordSentences.REQUEST_DENIED_STANZA]) assertFalse("deny" in heads(request), "when one has been denied, not that one was")
    }

    /** That he alleged it is the text's word; what he alleged is his. */
    @Test fun whatAnotherSaysIsPassedOnAsHisWord() {
        for ((sentence, says) in _l[RecordSentences.ALLEGED j "allege", RecordSentences.ARGUES_ERRED j "argue", RecordSentences.ASIDE j "argue"]) {
            val (own, other) = read(sentence).partition { clause -> texts(clause.atoms).any { it.startsWith("(<stated>") } }
            assertTrue(texts(own.single().atoms).any { "\"$says\"" in it }, sentence.first)
            assertTrue(texts(other.single().atoms).any { it == "(<said> <${other.single().name}> <${own.single().name}>)" }, sentence.first)
        }
    }

    /** "But not its substantive rights", "without prejudice": what other phrases say leaves the act as it is. */
    @Test fun aClauseStandsByItsOwnVerbAndNotByTheWordsOfItsPhrases() {
        assertEquals(_l["enter"], heads(RecordSentences.NOT_IN_ANOTHER_PHRASE))
        assertEquals(_l["file"], heads(RecordSentences.WITHOUT_PREJUDICE))
        for (granted in _l[RecordSentences.NOT_ONLY_GRANTED, RecordSentences.NOT_ONLY_GRANTED_STANZA]) assertEquals(_l["grant", "dismiss"], heads(granted))
        assertEquals(_l["arrest", "charge"], heads(RecordSentences.ARRESTED_AND_CHARGED))
    }

    @Test fun whatTellsWhenIsTakenForDoneThoughTheMainClauseIsDenied() {
        assertEquals(_l["-err", "grant"], heads(RecordSentences.DID_NOT_ERR_WHEN))
        val held = read(RecordSentences.AFTER_CONDUCTING).last()
        assertTrue(texts(held.atoms).containsAll(_l["(<head> <r#0.2> \"conduct\")", "(<nsubj> <r#0.2> <trial court>)", "(<obj> <r#0.2> <hearing>)"]), texts(held.atoms).toString())
        assertEquals(_l["-rule"], heads(RecordSentences.BEFORE_THE_NOTICE), "what came before may never have come")
        assertEquals(_l["rule", "file"], heads(RecordSentences.BEFORE_HE_ANSWERED), "but what has its day did")
    }

    /** "Not until a year after filing her answer, on April 25": the day is that of the main clause, though the parser hangs it on the filing. */
    @Test fun aDaySetOffByACommaIsNotTheInnerClauses() {
        val filed = read(RecordSentences.NOT_UNTIL_AFTER_STANZA).single { clause -> texts(clause.atoms).any { it.endsWith("\"file\")") } }
        assertTrue(texts(filed.atoms).none { "2012-04-25" in it }, texts(filed.atoms).toString())
    }

    /** "Twelve days after the meeting on June 28", "three years after the suit settled, on May 2, he filed": the day goes with what it stands beside, or, set off by a comma, with the main clause. */
    @Test fun aDayGoesWithWhatItStandsBeside() {
        val suit = read(RecordSentences.AFTER_THE_MEETING_STANZA).first { clause -> texts(clause.atoms).any { it.endsWith("\"file\")") } }
        assertTrue(texts(suit.atoms).none { it.startsWith("(<obl:on>") }, texts(suit.atoms).toString())
        val filed = read(RecordSentences.SET_OFF).single { clause -> texts(clause.atoms).any { it.endsWith("\"file\")") } }
        assertTrue(texts(filed.atoms).any { it.startsWith("(<obl:on>") && it.endsWith("\"2014-05-02\")") }, texts(filed.atoms).toString())
    }

    /** One lemmatizer has AllStates, the other AllState: one company all the same. */
    @Test fun aNounGoesByOneNameInAllReadings() {
        val one = parsed(RecordSentences.REPLY_FILED)
        val two = parsed(RecordSentences.REPLY_FILED.let { (words, edges) -> words.replace("reply/reply/NN", "reply/replie/NN") to edges })
        val read = StatedClauses.read(s_["a" j one, "b" j two], "r", "cause", terms)
        assertEquals(1, read.size)
        assertEquals(_s["a", "b"], read[0].readers)
    }

    @Test fun aDayMakesAPracticeOneEvent() {
        assertEquals(_l["set"], heads(RecordSentences.HEARING_IS_SET))
        assertEquals(_l["argue", "schedule"], heads(RecordSentences.SCHEDULED_WOULD_BE), "it was scheduled, whatever it would have been")
    }

    @Test fun aClauseBesideTheMainOneIsItsSayerOnlyInPassing() {
        assertEquals(_l["enter", "hold"], heads(RecordSentences.HELD_AS_FOLLOWS))
        assertTrue(read(RecordSentences.HELD_AS_FOLLOWS).none { clause -> texts(clause.atoms).any { it.startsWith("(<said>") } })
    }

    @Test fun aStrayMarkQuotesNothing() {
        assertEquals(_l["file"], heads(RecordSentences.STRAY_MARK_STANZA))
    }

    @Test fun notUntilADayIsOnThatDay() {
        val filed = read(RecordSentences.UNTIL).single()
        assertFalse(filed.denied)
        assertTrue("(<obl:on> <r#0.5> \"2024-06-05\")" in texts(filed.atoms), texts(filed.atoms).toString())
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

    /** The parser knows a name in one sentence and misses it in the next, and tags the Defendants for a company. */
    @Test fun aPartyGoesByOneNameThroughoutAText() {
        fun subjects(vararg sentences: Pair<String, String>) = read(*sentences).flatMap { texts(it.atoms) }.filter { it.startsWith("(<nsubj") }.map { it.substringAfterLast(' ') }.toSet()
        val missed = RecordSentences.ANSWERED.let { (words, edges) -> words.replace("Dayco/Dayco/NNP/ORGANIZATION", "Dayco/dayco/NNP") to edges }
        assertEquals(_s["<Dayco>)"], subjects(RecordSentences.ANSWERED, missed))
        assertEquals(_s["<dayco>)"], subjects(missed), "where nothing says it is a name")
        assertEquals(_s["<AllStates>)"], subjects(RecordSentences.REPLY_NAMED), "a capital within it makes it a name")
        val record = NounNames(s_[parsed(missed), parsed(RecordSentences.ANSWERED)])
        val told = StatedClauses.read(parsed(missed), "r", "cause", terms, names = record).view.toList().flatMap { texts(it.atoms) }
        assertTrue("(<nsubj> <r#0.2> <Dayco>)" in told, "another paper of the record says it")
        assertEquals(_s["<defendant>)"], subjects(RecordSentences.TRIED, RecordSentences.NOT_ANSWERED))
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
        val filed = read(RecordSentences.BRIEF_FILED).single { it.name == "r#0.5" }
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
