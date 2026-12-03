package borg.trikeshed.charstr

import borg.trikeshed.lib.Series
import borg.trikeshed.lib.j
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Two [CharStr]s of the same text are equal, whatever kind of [CharSequence] holds the text ("equality: canonical NFC witness + XXH3 hash"):
 * a `String`, a `StringBuilder`, a view over a `Series<Char>`, a slice of a longer string. Equal values hash alike. The normal form is the
 * identity here (C121 keeps the facet's own row), so a composed and a decomposed é are not asked to be equal.
 */
class CharStrEqualityTest {
    private val text = "h\u00e9llo w\u00f6rld \uD83D\uDE00\n"

    private fun series(s: String): Series<Char> = s.length j { i: Int -> s[i] }

    private fun witnesses(s: String): List<Pair<String, CharStr>> = listOf(
        "String" to CharStr(s),
        "StringBuilder" to CharStr(StringBuilder(s)),
        "Series view" to CharStr(series(s), 0, s.length - 1),
        "Series view of a slice" to CharStr(series("<<$s>>"), 2, s.length + 1),
        "subSequence of a longer String" to CharStr(("x$s" + "y").subSequence(1, s.length + 1)),
    )

    @Test
    fun theSameTextIsEqualWhicheverWitnessHoldsItAndEveryPairAgrees() {
        val all = witnesses(text)
        for ((na, a) in all) for ((nb, b) in all) {
            assertTrue(a == b, "$na == $nb")
            assertEquals(a.hashCode(), b.hashCode(), "hashCode of $na and $nb")
        }
    }

    @Test
    fun twoViewsOfOneSeriesAreEqual() {
        val s = series(text)
        assertEquals(CharStr(s, 0, text.length - 1), CharStr(s, 0, text.length - 1))
        assertEquals(CharStr(s, 1, 4), CharStr(s, 1, 4))
    }

    @Test
    fun differentTextIsNotEqualWhicheverWitnessHoldsIt() {
        val others = listOf("h\u00e9llo w\u00f6rld \uD83D\uDE00", "h\u00e9llo w\u00f6rld \uD83D\uDE00\r", "H\u00e9llo w\u00f6rld \uD83D\uDE00\n", "x", "")
        for ((na, a) in witnesses(text)) for (o in others) for ((nb, b) in witnesses(o)) {
            assertFalse(a == b, "$na of the text == $nb of ${o.length} chars")
        }
    }

    @Test
    fun theEmptyTextIsEqualToItselfInEveryWitness() {
        val all = witnesses("")
        for ((na, a) in all) for ((nb, b) in all) assertTrue(a == b, "$na == $nb")
    }

    @Test
    fun aCharStrIsNotEqualToItsStringOrToNull() {
        val a = CharStr(text)
        assertFalse(a.equals(text))
        assertFalse(a.equals(null))
        assertTrue(a == a)
    }
}
