package borg.trikeshed.nlp.lemma

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The shipped dictionary holds the observations its own header counts (`tokens=N rawObservations=N aggregated=M`), and a word
 * that begins with `#` is lemmatized by its own line, not by a suffix rule learned from other words.
 */
class LemmaDictionaryResourceTest {
    private fun shipped(): String = assertNotNull(LemmaDictionary::class.java.getResourceAsStream("/" + LemmaDictionary.RESOURCE_PATH))
        .use { it.readBytes().decodeToString() }

    @Test fun theShippedDictionaryParsesToTheObservationsAndTokensItsHeaderCounts() {
        val text = shipped()
        val header = text.lineSequence().first { it.startsWith("# generated:") }
        fun count(name: String) = Regex("""\b$name=(\d+)""").find(header)!!.groupValues[1].toInt()
        val observations = LemmaDictionary.parse(text)
        assertEquals(count("aggregated"), observations.size)
        assertEquals(count("tokens"), observations.sumOf { it.weight })
    }

    @Test fun aWordThatBeginsWithAHashKeepsItsLemmaWhereASuffixRuleWouldStripIt() {
        val lemmatizer = FunnelLemmatizer.freeze(LemmaDictionary.parse(shipped()))
        assertEquals(listOf("the", "#blackboard"), lemmatizer.lemmatize(listOf("the", "#blackboard")))
        assertEquals(listOf("#blackboard"), lemmatizer.lemmatize(listOf("#blackboard")))
    }
}
