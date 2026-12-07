package borg.trikeshed.parse.kursive.sql

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

/** An integer literal in a SELECT list is the number it spells; one past a Long is a Double that keeps its exact lexeme. */
class SqlNumberLiteralTest {
    private fun literal(sql: String): NumericLiteral {
        val statement = SqlParser.parse(sql.toSeries()) ?: error("not a statement: $sql")
        return (statement.columns[0].expr as LitExpr).lit as NumericLiteral
    }

    @Test
    fun integersInRangeReadAsThemselves() {
        assertEquals(1, literal("SELECT 1").value)
        assertEquals(-5, literal("SELECT -5").value)
        assertEquals(2147483647, literal("SELECT 2147483647").value)
        assertEquals(2147483648L, literal("SELECT 2147483648").value)
        assertEquals(Long.MAX_VALUE, literal("SELECT 9223372036854775807").value)
        assertEquals(Long.MIN_VALUE, literal("SELECT -9223372036854775808").value)
        assertEquals(null, literal("SELECT 7").text)
    }

    @Test
    fun decimalsReadAsDoublesWithTheirLexeme() {
        assertEquals(1.5, literal("SELECT 1.5").value)
        assertEquals(-0.25, literal("SELECT -0.25").value)
        assertEquals(0.7, literal("SELECT 0.7").value)
        assertEquals("1.5", literal("SELECT 1.50").text)
    }

    @Test
    fun anExponentIsPartOfTheNumber() {
        assertEquals(1000.0, literal("SELECT 1e3").value)
        assertEquals(150.0, literal("SELECT 1.5e2").value)
        assertEquals(0.01, literal("SELECT 1e-2").value)
        assertEquals(2000.0, literal("SELECT 2E3").value)
        assertEquals(1000.0, literal("SELECT 1e+3").value)
        assertEquals(100.0, literal("SELECT 1.e2").value)
        assertEquals(5.0, literal("SELECT .5e1").value)
        assertEquals(null, literal("SELECT 1e3").text)
    }

    @Test
    fun anEWithNoDigitsAfterItIsNotAnExponent() {
        // `1e` stays the integer 1 followed by the alias `e`, as it was
        val statement = SqlParser.parse("SELECT 1e".toSeries()) ?: error("not a statement")
        assertEquals(1, ((statement.columns[0].expr as LitExpr).lit as NumericLiteral).value)
    }

    @Test
    fun anIntegerPastALongIsNotWrapped() {
        val past = literal("SELECT 9223372036854775808")
        assertEquals(9.223372036854775808E18, past.value)
        assertEquals("9223372036854775808", past.text)
        val below = literal("SELECT -9223372036854775809")
        assertEquals(-9.223372036854775809E18, below.value)
        assertEquals("-9223372036854775809", below.text)
        val large = literal("SELECT 99999999999999999999")
        assertEquals(1.0E20, large.value)
        assertEquals("99999999999999999999", large.text)
    }
}
