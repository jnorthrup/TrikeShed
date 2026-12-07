package borg.trikeshed.nlp.lemma

import kotlin.test.Test
import kotlin.test.assertEquals

/** The dictionary's text format round-trips: a comment is a `#` and a space, and a word that begins with `#` is an observation. */
class LemmaDictionaryTest {
    @Test fun aWordThatBeginsWithTheCommentMarkIsAnObservation() {
        val observations = listOf(
            LemmaObservation("#", null, "foo", "#", 3),
            LemmaObservation("##", "a", null, "##", 1),
            LemmaObservation("ran", "he", "home", "run", 2),
        )
        assertEquals(observations, LemmaDictionary.parse(LemmaDictionary.render(observations, "a header\n\nsecond line")))
    }

    @Test fun aCommentIsAHashAndASpaceOrAHashAlone() {
        val text = "# word\tprevLemma\tnextLemma\tlemma\tcount\n#\n# note\nrun\t-\t-\trun\t2\n#\t-\t-\t#\t5\n"
        assertEquals(listOf(LemmaObservation("run", null, null, "run", 2), LemmaObservation("#", null, null, "#", 5)),
            LemmaDictionary.parse(text))
    }
}
