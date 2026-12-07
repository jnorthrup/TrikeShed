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

    /** A lone surrogate, built at run time: a literal one in a test source can be mangled by a stale JS bundle (C77). */
    private fun lone(code: Int): String = code.toChar().toString()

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

    @Test
    fun sameCharsIsContentEqualityOfAnyTwoCharSequences() {
        val s = "ab\u00e9\uD83D\uDE00z"
        val kinds = listOf<CharSequence>(s, StringBuilder(s), object : CharSequence by s {}, s.subSequence(0, s.length))
        for (a in kinds) for (b in kinds) assertTrue(sameChars(a, b), "${a::class.simpleName} and ${b::class.simpleName}")
        for (i in s.indices) {
            val flipped = StringBuilder(s.substring(0, i) + (if (s[i] == 'x') 'y' else 'x') + s.substring(i + 1))
            for (a in kinds) assertFalse(sameChars(a, flipped), "position $i differs")
        }
        for (a in kinds) {
            assertFalse(sameChars(a, s.substring(0, s.length - 1)), "a prefix")
            assertFalse(sameChars(s.substring(0, s.length - 1), a), "a longer text, the other order")
            assertFalse(sameChars(a, s + "x"), "a longer text")
            assertFalse(sameChars(a, ""), "empty")
        }
        assertTrue(sameChars("", StringBuilder()))
        assertFalse(sameChars("abc", "aBc"), "a case apart")
        assertFalse(sameChars(lone(0xD800), lone(0xD801)), "two lone surrogates")
    }

    @Test
    fun twoDifferentTextsWithTheSameHashAreNotEqual() {
        // the hash is over the UTF-8 bytes of the text, and a lone surrogate encodes to the replacement bytes whichever it is
        val a = CharStr(lone(0xD800))
        val b = CharStr(lone(0xD801))
        assertEquals(computeXXH3(lone(0xD800)), computeXXH3(lone(0xD801)), "a pair that collides under the hash")
        assertEquals(a.hashCode(), b.hashCode())
        assertFalse(a == b, "the hashes agree and the content decides")
        assertFalse(CharStr("a" + lone(0xD800) + "b") == CharStr("a" + lone(0xD801) + "b"))
        assertTrue(a == CharStr(StringBuilder(lone(0xD800))))
    }

    @Test
    fun differentTextsHashApart() {
        val texts = listOf(text, "h\u00e9llo w\u00f6rld \uD83D\uDE00", "h\u00e9llo w\u00f6rld \uD83D\uDE00\r", "H\u00e9llo w\u00f6rld \uD83D\uDE00\n", "x", "")
        val hashes = texts.map { CharStr(it).hashCode() }
        assertEquals(texts.size, hashes.toSet().size, "$hashes")
    }
}
