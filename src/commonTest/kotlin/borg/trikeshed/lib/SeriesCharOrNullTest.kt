package borg.trikeshed.lib

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The `OrNull` readers of `Series<Char>` (`lib/SeriesCharExtensions.kt`) against the standard library's `String` ones, and its
 * trims against `String`'s. `parse/yaml` types every plain scalar through `toIntOrNull`, `toLongOrNull` and `toDoubleOrNull`.
 */
class SeriesCharOrNullTest {
    private val random = Random(20261203)

    private fun digits(count: Int): String = buildString { repeat(count) { append('0' + random.nextInt(10)) } }

    @Test
    fun longsReadLikeToLongOrNullAcrossTheWholeRange() {
        val texts = mutableListOf<String>()
        for (text in _l["0", "-0", "+0", "7", "-7", "+7", "007", "9223372036854775807", "+9223372036854775807", "-9223372036854775807",
            "-9223372036854775808", "9223372036854775808", "-9223372036854775809", "92233720368547758070", "-92233720368547758080",
            "00000000000000000000000000009223372036854775807", "", "+", "-", "--1", "1-", "1_0", "1.0", " 1", "1 ", "0x10", "1e3", "1/1", "1:1"]) texts.add(text)
        repeat(4000) { texts.add((if (random.nextInt(3) == 0) "-" else if (random.nextInt(5) == 0) "+" else "") + digits(random.nextInt(1, 22))) }
        val mismatches = texts.filter { it.toSeries().toLongOrNull() != it.toLongOrNull() }
            .map { "\"$it\": got ${it.toSeries().toLongOrNull()} expected ${it.toLongOrNull()}" }
        assertEquals(emptyList(), mismatches.take(12), "${mismatches.size} of ${texts.size} differ")
    }

    @Test
    fun intsReadLikeToIntOrNullAcrossTheWholeRange() {
        val texts = mutableListOf<String>()
        for (text in _l["0", "-0", "+0", "7", "-7", "007", "2147483647", "+2147483647", "-2147483647", "-2147483648", "2147483648", "-2147483649",
            "21474836470", "-21474836480", "000000000000000000002147483647", "", "+", "-", "1-", "1.0", " 1", "1 ", "1e3", "1/1", "1:1"]) texts.add(text)
        repeat(4000) { texts.add((if (random.nextInt(3) == 0) "-" else if (random.nextInt(5) == 0) "+" else "") + digits(random.nextInt(1, 13))) }
        val mismatches = texts.filter { it.toSeries().toIntOrNull() != it.toIntOrNull() }
            .map { "\"$it\": got ${it.toSeries().toIntOrNull()} expected ${it.toIntOrNull()}" }
        assertEquals(emptyList(), mismatches.take(12), "${mismatches.size} of ${texts.size} differ")
    }

    @Test
    fun doublesReadLikeToDoubleOrNullBitForBit() {
        val texts = mutableListOf<String>()
        for (text in _l["0", "-0", "0.0", "-0.0", "1", "1.5", "-2.5", "0.1", "0.7", "0.30000000000000004", "1e5", "1E5", "1e-5", "1.5e3", "2.5E-3",
            "123456789012345678", "12345678901234567890", "-12345678901234567890", "123456789012345678901234567890", "0.123456789012345678",
            "9007199254740993", "1e22", "1e23", "1e-22", "1e-23", "4.9e-324", "5e-324", "1.7976931348623157e308", "1e308", "1e309", "1e-400",
            "123.456e-7", "0.000001", "100", "3.14159265358979323846", ".5", "5.", "5.e3", "+.5e-1", "-1e999999999999", "1e99999999999"]) texts.add(text)
        repeat(4000) {
            val count = random.nextInt(1, 26)
            val whole = digits(count)
            val point = random.nextInt(0, count + 1)
            val mantissa = if (point == 0) "0.$whole" else if (point == count) whole else whole.substring(0, point) + "." + whole.substring(point)
            val exponent = if (random.nextInt(3) == 0) "e" + random.nextInt(-30, 31) else ""
            texts.add((if (random.nextBoolean()) "-" else "") + mantissa + exponent)
        }
        repeat(2000) {
            val d = Double.fromBits(random.nextLong())
            if (d.isFinite()) texts.add(d.toString())
        }
        val mismatches = mutableListOf<String>()
        for (text in texts) {
            val expected = text.toDoubleOrNull()
            val got = text.toSeries().toDoubleOrNull()
            if (got?.toRawBits() != expected?.toRawBits()) mismatches.add("\"$text\": got $got expected $expected")
        }
        assertEquals(emptyList(), mismatches.take(12), "${mismatches.size} of ${texts.size} differ")
    }

    @Test
    fun aTextWithoutAMantissaDigitIsNotANumber() {
        val numbers = mutableListOf<String>()
        for (text in _l["e5", "E5", "-e5", "+e5", ".e5", "-.e5", "e-5", "e+5", "e", ".", "-.", "+", "-", "", ".e", "e.5", "1e", "1e+", "1e-", "1ee5", "1.5.5", "--1", "1 ", " 1"]) {
            val got = text.toSeries().toDoubleOrNull()
            if (got != null) numbers.add("\"$text\" -> $got")
        }
        assertEquals(emptyList(), numbers)
        assertNull("e5".toSeries().toLongOrNull())
        assertNull("e5".toSeries().toIntOrNull())
    }

    @Test
    fun trimsReadLikeString() {
        val alphabet = " \t\n\u000B\u000C\r\u00A0\u1680\u2007\u2028\u2029\u202F\u3000\u0085\u001C\u001F\u200Bab"
        val mismatches = mutableListOf<String>()
        repeat(3000) {
            val text = buildString { repeat(random.nextInt(0, 9)) { append(alphabet[random.nextInt(alphabet.length)]) } }
            val series = text.toSeries()
            val label = text.map { it.code.toString(16) }
            if (series.trim().asString() != text.trim()) mismatches.add("trim $label: got ${series.trim().asString().map { it.code.toString(16) }}")
            if (series.trimStart().asString() != text.trimStart()) mismatches.add("trimStart $label")
            if (series.trimEnd().asString() != text.trimEnd()) mismatches.add("trimEnd $label")
        }
        assertEquals(emptyList(), mismatches.take(12), "${mismatches.size} differ")
    }
}
