package borg.trikeshed.lcnc

import borg.trikeshed.narsese.Challenge
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Expectations and challenges arrive "as a list or its JSON text", and a row that is not whole is refused (an author that is neither
 * person nor model, a claim left empty, a missing `states`). Their text was read with `reify`, the lenient reader, which answers null
 * for a sentence of prose (so a person's expectation typed into the field became "no expectations", with no refusal) and answers a
 * list for text cut off after any row (so the rows after the cut were silently not there).
 */
class RowsTextTest {
    private val expectations = listOf(
        "the model should cite the statute",
        """[{"author":"person","claim":"cites the statute"}""",
        """[{"author":"person","claim":"cites the statute"},]""",
        """[{author:"person",claim:"cites the statute"}]""",
        """[{'author':'person','claim':'cites the statute'}]""",
        """[{"author":"person","claim":"a"} {"author":"model","claim":"b"}]""",
    )
    private val challenges = listOf(
        "the passage does not state it",
        """[{"author":"person","claim":"c","states":true,"confidence":0.9}""",
        """[{"author":"person","claim":"c","states":true,"confidence":0.9},]""",
        """[{author:"person",claim:"c",states:true,confidence:0.9}]""",
        """[{"author":"person","claim":"c","states":true,"confidence":0.9} {"author":"person","claim":"d","states":false,"confidence":0.5}]""",
    )

    private fun accepted(texts: List<String>, rows: (Any?) -> List<Any>) =
        texts.filter { runCatching { rows(it) }.isSuccess }.map { it.take(50) }

    @Test fun textThatIsNotAJsonListOfRowsIsRefused() {
        val e = accepted(expectations) { Expectation.rows(it) }
        val c = accepted(challenges) { Challenge.rows(it) }
        assertTrue(e.isEmpty() && c.isEmpty(), "expectations read ${e.size} of ${expectations.size} and challenges ${c.size} of ${challenges.size} texts that are not JSON lists: $e $c")
    }

    @Test fun wholeRowsAreReadAsBefore() {
        assertEquals(listOf(Expectation("person", "a"), Expectation("model", "b")),
            Expectation.rows("""[{"author":"person","claim":"a"},{"author":"model","claim":"b"}]"""))
        assertEquals(emptyList(), Expectation.rows("  "))
        assertEquals(emptyList(), Expectation.rows(null))
        assertEquals(emptyList(), Expectation.rows("[]"))
        assertEquals(1, Expectation.rows(listOf(mapOf("author" to "person", "claim" to "a"))).size)
        assertEquals(listOf(Challenge("person", "c", true, 0.9)), Challenge.rows("""[{"author":"person","claim":"c","states":true,"confidence":0.9}]"""))
        assertEquals(emptyList(), Challenge.rows(""))
    }
}
