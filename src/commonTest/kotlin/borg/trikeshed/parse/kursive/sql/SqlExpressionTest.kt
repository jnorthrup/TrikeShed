package borg.trikeshed.parse.kursive.sql

import borg.trikeshed.cursor.query.Catalog
import borg.trikeshed.cursor.query.CursorTable
import borg.trikeshed.cursor.query.PostgrestSurface
import borg.trikeshed.cursor.query.rowsCursor
import borg.trikeshed.parse.reify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a SELECT over two small tables answers for the expression forms a client writes: a sign, a parenthesis, an unknown or ambiguous name. */
class SqlExpressionTest {
    private val types = mapOf("id" to "bigint", "a" to "bigint", "b" to "double precision", "tid" to "bigint")
    private val surface = PostgrestSurface(Catalog(listOf({ listOf(
        CursorTable("t") { rowsCursor(listOf("id", "a", "b"), listOf(
            mapOf("id" to 1L, "a" to 10L, "b" to 1.5),
            mapOf("id" to 2L, "a" to null, "b" to -2.5),
            mapOf("id" to 3L, "a" to -4L, "b" to null),
        ), types) },
        CursorTable("u") { rowsCursor(listOf("id", "tid"), listOf(mapOf("id" to 1L, "tid" to 1L)), types) },
    ) })))

    /** The reply's cells row by row, numbers as Double. */
    private fun rows(sql: String): List<List<Any?>> {
        val reply = surface.sql(sql)
        assertEquals(200, reply.status, "$sql: ${reply.body}")
        @Suppress("UNCHECKED_CAST")
        return (reify(reply.body) as List<Map<String, Any?>>).map { row -> row.values.map { (it as? Number)?.toDouble() ?: it } }
    }

    @Test
    fun aSignBeforeAColumnOrAParenthesisNegatesOrKeeps() {
        assertEquals(listOf(listOf(-10.0), listOf(null), listOf(4.0)), rows("select -a from t order by id"))
        assertEquals(listOf(listOf(10.0), listOf(null), listOf(-4.0)), rows("select +a from t order by id"))
        assertEquals(listOf(listOf(-1.5), listOf(2.5), listOf(null)), rows("select -b from t order by id"))
        assertEquals(listOf(listOf(-11.0), listOf(null), listOf(3.0)), rows("select -(a + 1) from t order by id"))
        assertEquals(listOf(listOf(-15.0), listOf(null), listOf(null)), rows("select a * -b from t order by id"))
        assertEquals(listOf(listOf(15.0), listOf(null), listOf(1.0)), rows("select a - -5 from t order by id"))
        assertEquals(listOf(listOf(10.0), listOf(null), listOf(4.0)), rows("select abs(-a) from t order by id"))
        assertEquals(listOf(listOf(3L.toDouble())), rows("select id from t where -a = 4"))
    }

    @Test
    fun aSignBeforeALiteralOrAParenthesisIsStillANumber() {
        assertEquals(listOf(listOf(-1.0, -3.0, 1.0, 7.0, -7.0)), rows("select - 1, -(1 + 2), -(-1), 2 * (3 + 4) - 7, -(2 * 3 + 1)"))
    }

    @Test
    fun anErrorNamesTheColumnNotTheWindowItWasReadFrom() {
        val ambiguous = surface.sql("select id from t, u where id = 1")
        assertEquals(400, ambiguous.status)
        assertTrue("column reference \\\"id\\\" is ambiguous" in ambiguous.body, ambiguous.body)
        val absent = surface.sql("select current_date from t")
        assertEquals(400, absent.status)
        assertTrue("column \\\"current_date\\\" does not exist" in absent.body, absent.body)
        assertFalse("CharSeries" in ambiguous.body + absent.body)
    }
}
