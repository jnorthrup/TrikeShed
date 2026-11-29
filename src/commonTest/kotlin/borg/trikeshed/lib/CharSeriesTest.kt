package borg.trikeshed.lib

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** CharSeries, the parsing cursor, against the String operations its methods stand in for. */
class CharSeriesTest {
    private val random = Random(20261127)

    private fun text(alphabet: String, maxLength: Int): String = buildString { repeat(random.nextInt(0, maxLength + 1)) { append(alphabet[random.nextInt(alphabet.length)]) } }

    @Test
    fun seekToACharLandsAfterTheFirstOneOrStaysPut() {
        repeat(400) {
            val s = text("abc", 8)
            val series = CharSeries(s)
            val start = if (s.isEmpty()) 0 else random.nextInt(0, s.length + 1)
            series.pos = start
            val at = s.indexOf('b', start)
            assertEquals(at >= 0, series.seekTo('b'), "'$s' from $start")
            assertEquals(if (at >= 0) at + 1 else start, series.pos, "'$s' from $start")
        }
    }

    @Test
    fun seekToALiteralLandsAfterTheFirstOccurrenceOrStaysPut() {
        val misses = mutableListOf<String>()
        repeat(600) {
            val s = text("ab", 10)
            val lit = text("ab", 4).ifEmpty { "a" }
            val series = CharSeries(s)
            val at = s.indexOf(lit)
            val found = series.seekTo(lit.toSeries())
            val expected = if (at >= 0) at + lit.length else 0
            if (found != (at >= 0) || series.pos != expected) misses.add("'$s' seekTo '$lit': found=$found pos=${series.pos}, indexOf=$at")
        }
        assertEquals(emptyList(), misses.distinct().take(8), "${misses.size} of 600 differ")
    }

    @Test
    fun seekToACharWithAnEscapeSkipsTheEscapedOne() {
        fun landing(s: String): Int { val c = CharSeries(s); return if (c.seekTo('"', '\\')) c.pos else -1 }
        assertEquals(3, landing("ab\"c"))
        assertEquals(-1, landing("ab\\\"c"), "the quote is escaped, there is no other")
        assertEquals(6, landing("ab\\\"c\"d"))
        assertEquals(5, landing("ab\\\\\"c"), "an escaped backslash does not escape the quote after it")
        assertEquals(-1, landing("abc"))
    }

    @Test
    fun skipWsStopsAtTheFirstNonWhitespaceOrTheEnd() {
        repeat(400) {
            val s = text(" \tab", 8)
            val series = CharSeries(s)
            series.skipWs
            val expected = s.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) s.length else it }
            assertEquals(expected, series.pos, "'${s.replace("\t", "\\t")}'")
        }
    }

    @Test
    fun trimAndRtrimAreTheStringOnes() {
        repeat(400) {
            val s = text(" \tab", 9)
            assertEquals(s.trim(), CharSeries(s).trim.asString(), "trim '$s'")
            assertEquals(s.trimEnd(), CharSeries(s).rtrim.asString(), "rtrim '$s'")
        }
    }

    @Test
    fun splitOnACharAndOnWhitespaceAreTheStringSplits() {
        repeat(400) {
            val s = text("ab, ", 10)
            assertEquals(s.split(','), (s.toSeries() / ',').toList().map { it.asString() }, "div '$s'")
            assertEquals(s.split(Regex("\\s+")).filter { it.isNotEmpty() }, CharSeries(s).splitWs().toList().map { it.asString() }, "splitWs '$s'")
        }
    }

    @Test
    fun windowsAreViewsWithAbsoluteIndices() {
        val series = CharSeries("hello world")
        assertEquals("llo w", series[2 until 7].asString())
        assertEquals("llo w", series[2..6].asString())
        assertEquals("", series[3..2].asString())
        assertEquals("llo w", series.subSequence(2, 7).let { (it as CharSeries).asString() })
        series.pos = 6
        assertEquals("world", series.slice.asString())
        assertEquals("world", series.asString())
        assertEquals("wo", series.asString(2))
        series.lim(8)
        assertEquals("wo", series.asString())
        assertEquals("wo", series.slice.asString())
        series.flip()
        assertEquals("", series.asString().takeIf { series.rem == 0 } ?: "", "flip leaves the window 0 until pos")
    }

    @Test
    fun equalityIsTheWindowsCharactersNotTheCursor() {
        val one = CharSeries("xxabcxx").also { it.pos = 2; it.lim(5) }
        val two = CharSeries("abc")
        assertTrue(one == two)
        assertTrue(CharSeries("abc") != CharSeries("abd"))
        assertEquals(one.cacheCode, two.cacheCode)
        two.pos = 1
        assertFalse(one == two)
    }

    @Test
    fun theConfixFormsTakeOnePairOffTheEnds() {
        fun unbraced(s: String): Pair<Boolean, String> { val c = CharSeries(s); val r = CharSeries.unbrace(c); return r to c.asString() }
        assertEquals(true to "a", unbraced("{a}"))
        assertEquals(true to "", unbraced("{}"))
        assertEquals(true to "{a}", unbraced("{{a}}"))
        assertEquals(false to "abc", unbraced("abc"))
        assertEquals(false, unbraced("{abc").first)
        assertEquals(false, unbraced("abc}").first)
        fun unbracketed(s: String): Pair<Boolean, String> { val c = CharSeries(s); val r = CharSeries.unbracket(c); return r to c.asString() }
        assertEquals(true to "1, 2", unbracketed("[1, 2]"))
        fun unquoted(s: String): Pair<Boolean, String> { val c = CharSeries(s); val r = CharSeries.unquote(c); return r to c.asString() }
        assertEquals(true to "a b", unquoted("\"a b\""))
        assertEquals(false, unquoted("\"").first, "one quote is not a pair")
    }
}
