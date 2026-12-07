package borg.trikeshed.parse.kursive.sql

import borg.trikeshed.cursor.query.Catalog
import borg.trikeshed.cursor.query.CursorTable
import borg.trikeshed.cursor.query.PostgrestSurface
import borg.trikeshed.cursor.query.rowsCursor
import borg.trikeshed.parse.reify
import java.sql.DriverManager
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The SQL surface against an engine that is not ours: every SELECT of `sql/agreeing.txt` runs through [PostgrestSurface.sql] and through
 * SQLite over the same rows, and the answers must be the same, number for number (booleans as 0 and 1, every number as a Double).
 * The file holds the queries the two agreed on when it was written; a query the surface refuses or answers differently is a gap, not a line.
 */
class SqlSqliteDifferentialTest {
    private val tColumns = listOf("id", "a", "b", "s")
    private val tTypes = mapOf("id" to "bigint", "a" to "bigint", "b" to "double precision", "s" to "text")
    private val tRows: List<Map<String, Any?>> = listOf(
        row(1, 10, 1.5, "apple"), row(2, 20, 2.5, "banana"), row(3, null, 3.5, "cherry"), row(4, 40, null, "apple"),
        row(5, -5, 0.0, null), row(6, 20, 2.5, "date"), row(7, 0, -1.25, ""), row(8, 7, 7.0, "Elder"),
        row(9, null, null, null), row(10, 100, 10.0, "fig"),
    )
    private fun row(id: Long, a: Long?, b: Double?, s: String?): Map<String, Any?> = mapOf("id" to id, "a" to a, "b" to b, "s" to s)
    private fun row(id: Int, a: Int?, b: Double?, s: String?) = row(id.toLong(), a?.toLong(), b, s)

    private val uColumns = listOf("id", "tid", "v")
    private val uTypes = mapOf("id" to "bigint", "tid" to "bigint", "v" to "text")
    private val uRows: List<Map<String, Any?>> = listOf(
        mapOf("id" to 1L, "tid" to 1L, "v" to "x"), mapOf("id" to 2L, "tid" to 1L, "v" to "y"), mapOf("id" to 3L, "tid" to 2L, "v" to "z"),
        mapOf("id" to 4L, "tid" to 5L, "v" to "w"), mapOf("id" to 5L, "tid" to 99L, "v" to "orphan"),
    )

    private fun normal(v: Any?): Any? = when (v) {
        null -> null
        is Boolean -> if (v) 1.0 else 0.0
        is Number -> v.toDouble()
        else -> v.toString()
    }

    private fun same(x: Any?, y: Any?): Boolean =
        if (x is Double && y is Double) x == y || abs(x - y) <= 1e-9 * maxOf(1.0, abs(x), abs(y)) else x == y

    @Test
    fun everyQueryTheTwoEnginesAgreedOnStillAgrees() {
        val queries = javaClass.getResourceAsStream("/sql/agreeing.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(queries.size >= 170, "the file holds ${queries.size} queries")
        assertEquals(queries.size, queries.toSet().size, "a query twice")
        val surface = PostgrestSurface(Catalog(listOf({ listOf(
            CursorTable("t") { rowsCursor(tColumns, tRows, tTypes) },
            CursorTable("u") { rowsCursor(uColumns, uRows, uTypes) },
        ) })))
        DriverManager.getConnection("jdbc:sqlite::memory:").use { lite ->
            lite.createStatement().use {
                it.executeUpdate("create table t (id integer, a integer, b real, s text)")
                it.executeUpdate("create table u (id integer, tid integer, v text)")
            }
            for ((table, columns, rows) in listOf(Triple("t", tColumns, tRows), Triple("u", uColumns, uRows)))
                lite.prepareStatement("insert into $table values (${columns.joinToString(",") { "?" }})").use { insert ->
                    for (r in rows) { columns.forEachIndexed { i, c -> insert.setObject(i + 1, r[c]) }; insert.executeUpdate() }
                }
            val failures = ArrayList<String>()
            for (q in queries) {
                val expected: List<List<Any?>> = lite.createStatement().use { st ->
                    st.executeQuery(q).use { rs ->
                        val n = rs.metaData.columnCount
                        generateSequence { if (rs.next()) List(n) { normal(rs.getObject(it + 1)) } else null }.toList()
                    }
                }
                val reply = surface.sql(q)
                if (reply.status != 200) { failures += "$q\n    answered ${reply.status}: ${reply.body.take(160)}"; continue }
                @Suppress("UNCHECKED_CAST")
                val actual = (reify(reply.body) as List<Map<String, Any?>>).map { m -> m.values.map(::normal) }
                val equal = expected.size == actual.size && expected.indices.all { r ->
                    expected[r].size == actual[r].size && expected[r].indices.all { c -> same(expected[r][c], actual[r][c]) }
                }
                if (!equal) failures += "$q\n    sqlite: $expected\n    here:   $actual"
            }
            assertTrue(failures.isEmpty(), "${failures.size} of ${queries.size} queries differ:\n" + failures.joinToString("\n"))
        }
    }
}
