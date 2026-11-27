package borg.trikeshed.parse

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** RFC 8259 through reifyStrict, reify and jsonOf: what is accepted, what is refused, what text comes back. */
class JsonReifyTest {
    private fun accepts(text: String) = runCatching { reifyStrict(text) }.isSuccess

    @Test
    fun strictAcceptsEveryRfc8259Shape() {
        for (text in _l["0", "-0", "1", "-12", "0.5", "-0.5e-3", "1E+5", "1e5", "\"\"", "\"a\\\"b\"", "\"\\u00e9\\ud83d\\ude00\"",
            "true", "false", "null", "[]", "{}", "[1, 2.5, \"x\", null, true, [], {}]", "{\"a\": {\"b\": [1, {\"c\": false}]}}",
            " \t\r\n[ 1 ,\n2 ] \n", "{\"k\":1,\"k\":2}", "\"a/b\\/c\"", "\"\\b\\f\\n\\r\\t\\\\\""]) {
            assertTrue(accepts(text), text)
        }
    }

    @Test
    fun strictRefusesWhatTheGrammarRefuses() {
        for (text in _l["", " ", "01", "-", "+1", "1.", ".5", "1e", "1e+", "0x10", "NaN", "Infinity", "-Infinity", "[1,]", "[,1]",
            "{\"a\":1,}", "{a:1}", "{'a':1}", "'a'", "\"\\x\"", "\"\\u12g4\"", "\"\\u12\"", "\"unterminated", "[1 2]", "{\"a\" 1}",
            "[1]]", "[1] x", "tru", "nul", "True", "\"a\tb\"", "{\"a\":1 \"b\":2}", "{1:2}", "[", "{", "{\"a\"}", "\"\\\"", "--1", "1.5.5"]) {
            assertTrue(!accepts(text), "accepted: $text")
        }
    }

    @Test
    fun nestingStopsAtTheStatedBound() {
        fun nested(levels: Int) = "[".repeat(levels) + "]".repeat(levels)
        assertTrue(accepts(nested(256)), "256 levels")
        assertTrue(!accepts(nested(257)), "257 levels exceed the 256 the grammar check states")
    }

    @Test
    fun valuesComeBackAsTheyAreWritten() {
        assertEquals(_l[1.0, 2.5, "x", null, true], reifyStrict("[1, 2.5, \"x\", null, true]"))
        assertEquals("é😀", reifyStrict("\"\\u00e9\\ud83d\\ude00\""))
        assertEquals("a\nb\t\"\\/", reifyStrict("\"a\\nb\\t\\\"\\\\\\/\""))
        assertEquals(_l["b", "a"], reifyMap("{\"b\":1,\"a\":2}").keys.toList())
        assertEquals(-0.0, reifyStrict("-0"))
        assertFailsWith<IllegalArgumentException> { reifyMap("[1]") }
    }

    @Test
    fun jsonOfWritesTheEscapesJsonRequires() {
        assertEquals("[1, \"a\", null]", jsonOf(_l[1, "a", null]))
        assertEquals("{\"a\":1, \"b\":[true]}", jsonOf(mapOf("a" to 1, "b" to _l[true])))
        assertEquals("\"\\b\\f\\n\\r\\t\\\"\\\\\"", jsonOf("\b\u000C\n\r\t\"\\"))
        assertEquals("\"\\u0001\\u001f\"", jsonOf("\u0001\u001f"))
        assertEquals("\"é😀/\"", jsonOf("é😀/"))
    }

    @Test
    fun whatJsonOfWritesReifiesToTheSameText() {
        val text = jsonOf(mapOf("s" to "q\"\\\n\u0001é", "n" to _l[1.0, 2.5, -3.0], "o" to mapOf("t" to true, "z" to null)))
        assertEquals(text, jsonOf(reifyStrict(text)))
    }

    @Test
    fun nonFiniteNumbersAreNotWrittenAsJson() {
        for (value in _l[Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Float.NaN, Float.POSITIVE_INFINITY]) {
            val text = jsonOf(_l[value])
            assertTrue(accepts(text), "jsonOf wrote $text")
        }
        assertEquals("[null, null, null]", jsonOf(_l[Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY]))
    }

    @Test
    fun aNumberPastDoubleRangeComesBackAsJson() {
        val text = jsonOf(reifyStrict("[1e400, -1e400]"))
        assertTrue(accepts(text), "jsonOf wrote $text")
    }

    @Test
    fun utf8CodesSurrogatePairsAsFourBytes() {
        assertEquals("c3a9f09f9880", utf8("é😀").joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') })
    }
}
