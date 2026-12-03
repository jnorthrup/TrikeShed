package borg.trikeshed.parse.kursive.sql

import borg.trikeshed.cursor.query.Catalog
import borg.trikeshed.cursor.query.CursorTable
import borg.trikeshed.cursor.query.PostgrestSurface
import borg.trikeshed.cursor.query.rowsCursor
import borg.trikeshed.parse.reify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The scalar functions of pg's catalog that a client writes in a SELECT list, by the values PostgreSQL's documentation gives them; the same on every target. */
class SqlFunctionsTest {
    private val surface = PostgrestSurface(Catalog(listOf({ listOf(
        CursorTable("t") { rowsCursor(listOf("id", "s", "a", "b"), listOf(
            mapOf("id" to 1L, "s" to "apple", "a" to 10L, "b" to 1.5),
            mapOf("id" to 2L, "s" to null, "a" to null, "b" to null),
        ), mapOf("id" to "bigint", "s" to "text", "a" to "bigint", "b" to "double precision")) },
    ) })))

    /** The cell of a SELECT that names no table, a number as Double. */
    private fun one(sql: String): Any? {
        val reply = surface.sql(sql)
        assertEquals(200, reply.status, "$sql: ${reply.body}")
        @Suppress("UNCHECKED_CAST")
        return (reify(reply.body) as List<Map<String, Any?>>).single().values.single().let { (it as? Number)?.toDouble() ?: it }
    }

    private fun refused(sql: String, message: String) {
        val reply = surface.sql(sql)
        assertTrue(reply.status >= 400 && message in reply.body, "$sql answered ${reply.status}: ${reply.body}")
    }

    @Test
    fun leftAndRightTakeCharactersFromEachEndAndANegativeCountDropsThem() {
        assertEquals("ab", one("select left('abcde', 2)"))
        assertEquals("abc", one("select left('abcde', -2)"))
        assertEquals("de", one("select right('abcde', 2)"))
        assertEquals("cde", one("select right('abcde', -2)"))
        assertEquals("abc", one("select left('abc', 10)"))
        assertEquals("abc", one("select right('abc', 10)"))
        assertEquals("", one("select left('abc', 0)"))
        assertEquals("", one("select right('abc', -10)"))
        assertEquals("\uD83D\uDE00", one("select left('\uD83D\uDE00bc', 1)"), "a character is a code point, not a UTF-16 unit")
        assertEquals("\uD83D\uDE00", one("select right('ab\uD83D\uDE00', 1)"))
        assertEquals(null, one("select left(null, 1)"))
    }

    @Test
    fun substrCountsFromOneAndPositionsBeforeTheStartUseUpTheCount() {
        assertEquals("ell", one("select substr('hello', 2, 3)"))
        assertEquals("he", one("select substr('hello', 0, 3)"))
        assertEquals("h", one("select substr('hello', -1, 3)"))
        assertEquals("lo", one("select substr('hello', 4)"))
        assertEquals("hello", one("select substr('hello', -5)"))
        assertEquals("", one("select substr('hello', 6)"))
        assertEquals("", one("select substr('hello', 2, 0)"))
        assertEquals("\uD83D\uDE00b", one("select substr('a\uD83D\uDE00bc', 2, 2)"))
        assertEquals(null, one("select substr(null, 1, 2)"))
        refused("select substr('hello', 2, -1)", "negative substring length not allowed")
    }

    @Test
    fun repeatReverseAndInitcapReadCharacters() {
        assertEquals("PgPgPgPg", one("select repeat('Pg', 4)"))
        assertEquals("", one("select repeat('x', 0)"))
        assertEquals("", one("select repeat('x', -3)"))
        assertEquals("edcba", one("select reverse('abcde')"))
        assertEquals("b\uD83D\uDE00a", one("select reverse('a\uD83D\uDE00b')"))
        assertEquals("", one("select reverse('')"))
        assertEquals("Hi Thomas", one("select initcap('hi THOMAS')"))
        assertEquals("Foo-Bar_Baz 1abc", one("select initcap('foo-bar_baz 1ABC')"))
        assertEquals(null, one("select repeat(null, 2)"))
    }

    @Test
    fun splitPartReadsFieldsFromEitherEnd() {
        assertEquals("def", one("select split_part('abc~@~def~@~ghi', '~@~', 2)"))
        assertEquals("", one("select split_part('abc~@~def~@~ghi', '~@~', 4)"))
        assertEquals("ghi", one("select split_part('abc~@~def~@~ghi', '~@~', -1)"))
        assertEquals("abc", one("select split_part('abc~@~def~@~ghi', '~@~', -3)"))
        assertEquals("", one("select split_part('abc~@~def~@~ghi', '~@~', -4)"))
        assertEquals("", one("select split_part('a,,b', ',', 2)"))
        assertEquals("abc", one("select split_part('abc', '', 1)"))
        assertEquals("", one("select split_part('abc', '', 2)"))
        assertEquals("", one("select split_part('', ',', 1)"))
        refused("select split_part('a,b', ',', 0)", "field position must not be zero")
    }

    @Test
    fun startsWithAndTheTrimsAndReplaceAreStringFunctionsOfText() {
        assertEquals(true, one("select starts_with('alphabet', 'alph')"))
        assertEquals(false, one("select starts_with('alphabet', 'bet')"))
        assertEquals(true, one("select starts_with('a', '')"))
        assertEquals(null, one("select starts_with(null, 'a')"))
        assertEquals("x", one("select trim('  x  ')"))
        assertEquals("hi", one("select trim('xxhixx', 'x')"))
        assertEquals("x  ", one("select ltrim('  x  ')"))
        assertEquals("  x", one("select rtrim('  x  ')"))
        assertEquals("test", one("select ltrim('zzzytest', 'xyz')"))
        assertEquals("", one("select trim('   ')"))
        assertEquals("abXXefabXXef", one("select replace('abcdefabcdef', 'cd', 'XX')"))
        assertEquals("abc", one("select replace('abc', '', 'x')"), "an empty search text replaces nothing")
        assertEquals("ac", one("select replace('abc', 'b', '')"))
    }

    @Test
    fun concatSkipsNullsAndGreatestAndLeastDoToo() {
        assertEquals("abcde222", one("select concat('abcde', 2, NULL, 22)"))
        assertEquals("", one("select concat(NULL)"))
        assertEquals(5.0, one("select greatest(1, 5, 3)"))
        assertEquals(1.0, one("select least(1, 5, 3)"))
        assertEquals(2.0, one("select greatest(null, 2)"))
        assertEquals(null, one("select least(null, null)"))
        assertEquals(2.5, one("select greatest(2, 2.5)"))
        assertEquals("b", one("select greatest('a', 'b')"))
    }

    @Test
    fun theNumericFunctionsKeepWholeNumbersWholeAndRoundTiesAwayFromZero() {
        assertEquals(-2.0, one("select floor(-1.5)"))
        assertEquals(-1.0, one("select ceil(-1.5)"))
        assertEquals(2.0, one("select ceil(1.2)"))
        assertEquals(7.0, one("select floor(7)"))
        assertEquals(3.0, one("select round(2.5)"))
        assertEquals(-3.0, one("select round(-2.5)"))
        assertEquals(0.0, one("select round(0.49999999999999994)"), "the sum 0.49999999999999994 + 0.5 is 1.0 in a double; the fraction is below one half")
        assertEquals(7.0, one("select round(7)"))
        assertEquals(4.0, one("select sqrt(16)"))
        assertEquals(1.4142135623730951, one("select sqrt(2)"))
        assertEquals(1024.0, one("select power(2, 10)"))
        assertEquals(0.5, one("select power(2, -1)"))
        assertEquals(1.0, one("select mod(10, 3)"))
        assertEquals(-1.0, one("select mod(-10, 3)"))
        assertEquals(1.0, one("select mod(10, -3)"))
        assertEquals(1.5, one("select mod(5.5, 2)"))
        assertEquals(-1.0, one("select sign(-3)"))
        assertEquals(0.0, one("select sign(0)"))
        assertEquals(1.0, one("select sign(2.5)"))
        assertEquals(null, one("select sign(null)"))
        refused("select mod(10, 0)", "division by zero")
        refused("select sqrt(-1)", "cannot take square root of a negative number")
        refused("select power(0, -1)", "zero raised to a negative power is undefined")
        refused("select power(-8, 0.5)", "a negative number raised to a non-integer power yields a complex result")
        // a whole number stays a whole number in the reply (7, not 7.0), as it does through abs
        assertEquals("""[{"floor":7,"round":7,"sign":-1,"mod":1}]""", surface.sql("select floor(7), round(7), sign(-3), mod(10, 3)").body)
    }

    @Test
    fun aCountOrAPositionIsAWholeNumberAndATextHasALimit() {
        refused("select left('abc', 1.5)", "function left(")
        refused("select repeat('x', 2000000000)", "requested length too large")
        assertEquals("xxx", one("select repeat('x', 3)"))
    }

    @Test
    fun aFunctionOfANullColumnIsNullWhereItIsStrictAndTheRowsOfAColumnKeepTheirOrder() {
        val reply = surface.sql("select left(s, 2), repeat(s, 2), reverse(s), initcap(s), starts_with(s, 'a'), split_part(s, 'p', 1), floor(b), sign(a), concat(s, a) from t order by id")
        assertEquals(200, reply.status, reply.body)
        @Suppress("UNCHECKED_CAST")
        val rows = (reify(reply.body) as List<Map<String, Any?>>).map { row -> row.values.map { (it as? Number)?.toDouble() ?: it } }
        assertEquals(listOf("ap", "appleapple", "elppa", "Apple", true, "a", 1.0, 1.0, "apple10"), rows[0])
        assertEquals(listOf(null, null, null, null, null, null, null, null, ""), rows[1])
    }
}
