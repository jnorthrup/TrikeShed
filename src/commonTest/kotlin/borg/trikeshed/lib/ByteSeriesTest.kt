package borg.trikeshed.lib

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** ByteSeries, the byte parsing cursor: the two operations CharSeries has the same text for. */
class ByteSeriesTest {
    private val random = Random(20261127)

    private fun text(alphabet: String, maxLength: Int): String = buildString { repeat(random.nextInt(0, maxLength + 1)) { append(alphabet[random.nextInt(alphabet.length)]) } }

    @Test
    fun seekToALiteralLandsAfterTheFirstOccurrenceOrStaysPut() {
        val misses = mutableListOf<String>()
        repeat(600) {
            val s = text("ab", 10)
            val lit = text("ab", 4).ifEmpty { "a" }
            val series = ByteSeries(s.encodeToByteArray().toSeries())
            val at = s.indexOf(lit)
            val found = series.seekTo(lit.encodeToByteArray().toSeries())
            val expected = if (at >= 0) at + lit.length else 0
            if (found != (at >= 0) || series.pos != expected) misses.add("'$s' seekTo '$lit': found=$found pos=${series.pos}, indexOf=$at")
        }
        assertEquals(emptyList(), misses.distinct().take(8), "${misses.size} of 600 differ")
    }

    @Test
    fun skipWsStopsAtTheFirstNonWhitespaceOrTheEnd() {
        repeat(400) {
            val s = text(" \tab", 8)
            val series = ByteSeries(s.encodeToByteArray().toSeries())
            series.skipWs
            val expected = s.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) s.length else it }
            assertEquals(expected, series.pos, "'${s.replace("\t", "\\t")}'")
        }
    }
}
