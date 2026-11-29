package borg.trikeshed.lib

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** parseLong and parseDouble over Series<Char>, against the standard library's String.toLong and String.toDouble. */
class SeriesNumberParseTest {
    private fun longOf(text: String): Result<Long> = runCatching { text.toSeries().parseLong() }
    private fun doubleOf(text: String): Result<Double> = runCatching { text.toSeries().parseDouble() }

    /** Negative zero reads as 0.0 here: the parser has always said so (`isNegative && result != 0.0`), and this keeps it. */
    private fun expectedDouble(text: String): Double = text.toDouble().let { if (it == 0.0) 0.0 else it }

    @Test
    fun longsReadLikeToLong() {
        val failures = mutableListOf<String>()
        for (text in _l["0", "-0", "+5", "7", "123", "-123", "00012", "9223372036854775807", "-9223372036854775808", "+9223372036854775807"]) {
            val got = longOf(text)
            if (got.getOrNull() != text.toLong()) failures.add("\"$text\" read as ${got.getOrNull() ?: got.exceptionOrNull()}, toLong gives ${text.toLong()}")
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun longsRefuseWhatToLongRefuses() {
        val accepted = mutableListOf<String>()
        for (text in _l["", "-", "+", "12x", "x", "1-2", "9223372036854775808", "-9223372036854775809", " 1", "1 ", "1.5", "1e3", "--1", "+-1", "99999999999999999999"]) {
            val got = longOf(text)
            if (got.isSuccess) accepted.add("\"$text\" -> ${got.getOrNull()}")
        }
        assertEquals(emptyList(), accepted)
    }

    @Test
    fun doublesReadLikeToDoubleBitForBit() {
        val random = Random(20261127)
        val texts = mutableListOf<String>()
        for (text in _l["0", "-0", "0.0", "1", "1.5", "-2.5", "0.1", "0.7", "0.30000000000000004", "1e5", "1E5", "1e-5", "1.5e3", "2.5E-3",
            "123456789012345678", "0.123456789012345678", "9007199254740993", "1e22", "1e23", "1e-22", "1e-23", "4.9e-324", "1.7976931348623157e308",
            "1e308", "1e309", "1e-400", "123.456e-7", "0.000001", "100", "3.14159265358979323846", ".5", "5.", "+.5e-1", "-1e999999999999"]) texts.add(text)
        repeat(3000) {
            val digits = random.nextInt(1, 20)
            val whole = buildString { repeat(digits) { append(random.nextInt(10)) } }
            val point = random.nextInt(0, digits + 1)
            val mantissa = if (point == 0) "0.$whole" else if (point == digits) whole else whole.substring(0, point) + "." + whole.substring(point)
            val exponent = if (random.nextInt(3) == 0) "e" + random.nextInt(-30, 31) else ""
            texts.add((if (random.nextBoolean()) "-" else "") + mantissa + exponent)
        }
        repeat(3000) {
            val d = Double.fromBits(random.nextLong())
            if (d.isFinite()) texts.add(d.toString())
        }
        val mismatches = mutableListOf<String>()
        for (text in texts) {
            val expected = expectedDouble(text)
            val got = doubleOf(text).getOrNull()
            if (got == null || got.toRawBits() != expected.toRawBits()) mismatches.add("$text: got $got expected $expected")
        }
        assertEquals(emptyList(), mismatches.take(12), "${mismatches.size} of ${texts.size} differ")
    }

    @Test
    fun doublesRefuseTextOutsideTheGrammar() {
        val accepted = mutableListOf<String>()
        for (text in _l["", "-", "+", ".", "-.", "e5", "E", "1e", "1e+", "1e-", "--1", "1.2.3", "0x10", " 1", "1 ", "1_0", "1,5", "٣", "NaN", "Infinity", "1e5e5"]) {
            val got = doubleOf(text)
            if (got.isSuccess) accepted.add("\"$text\" -> ${got.getOrNull()}")
        }
        assertEquals(emptyList(), accepted)
    }
}
