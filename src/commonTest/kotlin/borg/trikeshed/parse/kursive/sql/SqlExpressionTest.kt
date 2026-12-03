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
    private val types = mapOf("id" to "bigint", "a" to "bigint", "b" to "double precision", "tid" to "bigint", "g" to "bigint", "v" to "text")
    private val surface = PostgrestSurface(Catalog(listOf({ listOf(
        CursorTable("t") { rowsCursor(listOf("id", "a", "b"), listOf(
            mapOf("id" to 1L, "a" to 10L, "b" to 1.5),
            mapOf("id" to 2L, "a" to null, "b" to -2.5),
            mapOf("id" to 3L, "a" to -4L, "b" to null),
        ), types) },
        CursorTable("u") { rowsCursor(listOf("id", "tid"), listOf(mapOf("id" to 1L, "tid" to 1L)), types) },
        CursorTable("d") { rowsCursor(listOf("g", "v"), listOf(
            mapOf("g" to 1L, "v" to "x"), mapOf("g" to 1L, "v" to "x"), mapOf("g" to 2L, "v" to "y"),
            mapOf("g" to 2L, "v" to "z"), mapOf("g" to null, "v" to "x"), mapOf("g" to null, "v" to "x"),
        ), types) },
    ) })))

    /** The reply's cells row by row, numbers as Double. */
    private fun rows(sql: String): List<List<Any?>> {
        val reply = surface.sql(sql)
        assertEquals(200, reply.status, "$sql: ${reply.body}")
        @Suppress("UNCHECKED_CAST")
        return (reify(reply.body) as List<Map<String, Any?>>).map { row -> row.values.map { (it as? Number)?.toDouble() ?: it } }
    }

    @Test
    fun aFractionIsNeverTakenForAWholeNumberOnAnyTarget() {
        // Kotlin/JS has one number type, so `0.5 is Int` is true there: `integral` asked the type, and `7 + 0.5` truncated, a sign
        // truncated a fraction, and a fractional operand was cut to a Long against a whole-number column.
        assertFalse(integral(0.5))
        assertFalse(integral(-2.25f))
        assertTrue(integral(7) && integral(7L) && integral(-3))
        assertEquals(7.5, SqlRuntime.add(7, 0.5))
        assertEquals(listOf(listOf(1.0), listOf(3.0)), rows("select id from t where a < 10.5 order by id"))
        assertEquals(emptyList<List<Any?>>(), rows("select id from t where a >= 10.5 order by id"))
        assertEquals(emptyList<List<Any?>>(), rows("select id from t where a = 10.5 order by id"))
        assertEquals(listOf(listOf(1.0)), rows("select id from t where a > 9.5 order by id"))
        // a bigint column without nulls takes the column kernels, which compare a Long: 1 >= 1.5 is false, not 1 >= 1
        assertEquals(emptyList<List<Any?>>(), rows("select id from u where tid >= 1.5"))
        assertEquals(listOf(listOf(1.0)), rows("select id from u where tid >= 0.5"))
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
    fun aCommentIsWhitespaceAndOnlyAClosedOne() {
        assertEquals(listOf(listOf(1.0), listOf(2.0), listOf(3.0)), rows("select id from t -- the rows\norder by id"))
        assertEquals(listOf(listOf(2.0)), rows("select /* the key */ id from t where id = 2"))
        assertEquals(listOf(listOf(1.0)), rows("-- first\nselect id from t where id = 1 /* last */"))
        assertEquals(listOf(listOf(5.0)), rows("select 2 /* two */ + /* three */ 3 -- five"))
        assertEquals(listOf(listOf(7.0)), rows("select 1 /* a /* nested */ still a comment */ + 6"), "block comments nest, as in pg")
        assertEquals(listOf(listOf(5.0)), rows("select 5--2"), "two minus signs start a comment even before a digit")
        assertEquals(listOf(listOf(3.0)), rows("select 1 --5\n+ 2"))
        assertEquals(listOf(listOf(6.0)), rows("select 5 - -1"), "two minus signs with a space between are two signs")
        assertEquals(listOf(listOf("a--b /* c */")), rows("select 'a--b /* c */'"), "a comment sign inside a string is text")
        assertEquals(400, surface.sql("select 1 /* never closed").status, "an unclosed block comment is a syntax error, not the rest of the text")
    }

    @Test
    fun betweenIsTwoComparisonsOverOneOperand() {
        assertEquals(listOf(listOf(1.0), listOf(3.0)), rows("select id from t where a between -10 and 10 order by id"))
        assertEquals(listOf(listOf(1.0), listOf(3.0)), rows("select id from t where a not between 0 and 5 order by id"), "null is neither between nor not between")
        assertEquals(listOf(listOf(1.0, true), listOf(2.0, null), listOf(3.0, false)), rows("select id, a between 0 and 10 from t order by id"))
        assertEquals(listOf(listOf(1.0)), rows("select id from t where a between 2 * 2 and 5 + 5 order by id"), "a bound is an expression")
        assertEquals(listOf(listOf(1.0)), rows("select id from t where a between 0 and 10 and b > 1 order by id"), "the AND of BETWEEN is not the conjunction's")
        assertEquals(listOf(listOf(1.0), listOf(2.0), listOf(3.0)), rows("select id from t where id between 1 and 2 or id = 3 order by id"))
        assertEquals(emptyList(), rows("select id from t where id between 3 and 1"), "bounds are not swapped")
        assertEquals(listOf(listOf(2.0)), rows("select id from t where id between 2 and 2"))
    }

    @Test
    fun castIsTheDoubleColonForm() {
        for ((x, type) in listOf("a" to "bigint", "a" to "float8", "a" to "text", "b" to "float8", "id" to "text", "'12'" to "bigint", "'1.5'" to "float8", "1" to "boolean"))
            assertEquals(rows("select $x::$type from t order by id"), rows("select cast($x as $type) from t order by id"), "$x as $type")
        assertEquals(listOf(listOf(10.0), listOf(null), listOf(-4.0)), rows("select cast(a as double precision) from t order by id"))
        assertEquals(rows("select a::float8 from t order by id"), rows("select cast(a as double precision) from t order by id"))
        assertEquals(rows("select id::varchar from t order by id"), rows("select cast(id as character varying) from t order by id"))
        assertEquals(listOf(listOf(11.0), listOf(null), listOf(-3.0)), rows("select cast(a + 1 as bigint) from t order by id"), "the operand is an expression")
        assertEquals(listOf(listOf(10.0), listOf(null), listOf(-4.0)), rows("select cast(cast(a as text) as bigint) from t order by id"))
        assertEquals(400, surface.sql("select cast(a as nosuchtype) from t").status)
        assertEquals(400, surface.sql("select cast(id as varchar(2)) from t").status, "a modifier is refused, not ignored: varchar(2) would cut the text")
    }

    @Test
    fun selectDistinctKeepsOneRowPerOutputRowBeforeOrderAndLimit() {
        assertEquals(listOf(listOf(1.0), listOf(2.0), listOf(null)), rows("select distinct g from d order by g"))
        assertEquals(listOf(listOf(1.0, "x"), listOf(2.0, "y"), listOf(2.0, "z"), listOf(null, "x")), rows("select distinct g, v from d order by g, v"))
        assertEquals(listOf(listOf(1.0, "x"), listOf(2.0, "y"), listOf(2.0, "z"), listOf(null, "x")), rows("select distinct * from d order by g, v"))
        assertEquals(listOf(listOf("x"), listOf("y"), listOf("z")), rows("select distinct v from d order by v"))
        assertEquals(listOf(listOf("y"), listOf("z")), rows("select distinct v from d where g is not null order by v limit 2 offset 1"), "limit and offset count distinct rows")
        assertEquals(listOf(listOf(0.0), listOf(1.0)), rows("select distinct g % 2 from d where g is not null order by 1"))
        assertEquals(listOf(listOf(2.0)), rows("select distinct count(*) from d group by g"))
        assertEquals(rows("select id from t order by id"), rows("select distinct id from t order by id"), "nothing to drop")
        assertEquals(listOf(listOf(1.0), listOf(2.0), listOf(3.0), listOf(null)), rows("select distinct g from d union select id from t order by 1"), "distinct on the head, then the union")
        // pg's DISTINCT ON (...) is a different operation (the first row of each group): refused as a syntax error, never read as a plain DISTINCT
        surface.sql("select distinct on (g) g, v from d").let { assertEquals(400, it.status); assertTrue("\"42601\"" in it.body, it.body) }
    }

    @Test
    fun divisionByZeroIsPostgresqlsErrorAndANullOperandStaysNull() {
        for (q in listOf("select 1 / 0", "select 7 % 0", "select id / 0 from t", "select 1.5 / 0", "select b / 0.0 from t where id = 1", "select 0 / 0", "select 1.0 / 0.0")) {
            val reply = surface.sql(q)
            assertEquals(400, reply.status, "$q: ${reply.body}")
            assertTrue("\"22012\"" in reply.body && "division by zero" in reply.body, "$q: ${reply.body}")
        }
        assertEquals(listOf(listOf(null)), rows("select a / 0 from t where id = 2"), "a null operand: no division happens")
        assertEquals(listOf(listOf(2.0, 1.0, 0.0)), rows("select 7 / 3, 7 % 3, 0 / 5"))
        assertEquals(listOf(listOf(0.75)), rows("select 3 / 4.0"))
    }

    @Test
    fun limitAllAndFetchFirstAreTheLimitTheySpell() {
        assertEquals(listOf(listOf(1.0), listOf(2.0), listOf(3.0)), rows("select id from t order by id limit all"), "LIMIT ALL is no limit")
        assertEquals(listOf(listOf(1.0), listOf(2.0)), rows("select id from t order by id fetch first 2 rows only"))
        assertEquals(listOf(listOf(1.0)), rows("select id from t order by id fetch first row only"), "no count is one row")
        assertEquals(listOf(listOf(2.0), listOf(3.0)), rows("select id from t order by id offset 1 row fetch next 2 rows only"))
        assertEquals(listOf(listOf(2.0), listOf(3.0)), rows("select id from t order by id fetch first 2 rows only offset 1"), "LIMIT and OFFSET in either order")
        assertEquals(rows("select id from t order by id limit 2 offset 1"), rows("select id from t order by id fetch first 2 rows only offset 1 row"))
        assertEquals(400, surface.sql("select id from t fetch first 2 rows with ties").status, "WITH TIES is not read")
        assertEquals(400, surface.sql("select id from t fetch first 2").status, "a FETCH without ROWS ONLY is a syntax error")
    }

    @Test
    fun positionIsTheStandardSpellingOfItsFunction() {
        assertEquals(listOf(listOf(2.0)), rows("select position('b' in 'abc')"))
        assertEquals(listOf(listOf(0.0)), rows("select position('z' in 'abc')"), "no match is 0, not NULL")
        assertEquals(listOf(listOf(1.0)), rows("select position('' in 'abc')"), "an empty needle is at 1")
        assertEquals(listOf(listOf(3.0)), rows("select position('b' in 'a\uD83D\uDE00b')"), "a position counts characters, not UTF-16 units")
        assertEquals(listOf(listOf(null)), rows("select position('a' in null)"), "NULL in, NULL out")
        assertEquals(listOf(listOf(null)), rows("select position(null in 'abc')"))
        assertEquals(listOf(listOf(3.0)), rows("select position('b' in 'abc') + 1"), "it is an expression")
        assertEquals(listOf(listOf(1.0), listOf(1.0), listOf(0.0), listOf(0.0), listOf(1.0), listOf(1.0)), rows("select position('x' in v) from d order by g, v"))
    }

    @Test
    fun aQualifiedStarIsThatItemsColumns() {
        val t = listOf(listOf<Any?>(1.0, 10.0, 1.5), listOf(2.0, null, -2.5), listOf(3.0, -4.0, null))
        assertEquals(t, rows("select t.* from t order by id"))
        assertEquals(listOf(listOf(1.0, 10.0, 1.5, 1.0)), rows("select t.*, u.tid from t join u on t.id = u.id order by t.id"))
        assertEquals(listOf(listOf(1.0, 1.0, 1.0)), rows("select u.*, t.id from t join u on t.id = u.id order by u.id"), "the qualifier picks its own columns")
        assertEquals(listOf(listOf(2.0, null, -2.5)), rows("select t.* from t where t.id = 2"))
        assertEquals(t, rows("select t.* from t, u order by t.id"), "a comma join still has t's columns first")
        assertEquals(listOf(listOf(1.0, 10.0, 1.5), listOf(2.0, null, -2.5)), rows("select t.* from t order by id limit 2"))
        assertEquals(400, surface.sql("select x.* from t").status, "a qualifier that is not a FROM item")
    }

    @Test
    fun intersectAndExceptAreTheSetOperations() {
        // t.id: 1, 2, 3; u is one row (id 1, tid 1); d.g: 1, 1, 2, 2, null, null
        assertEquals(listOf(listOf(1.0)), rows("select id from t intersect select tid from u order by 1"))
        assertEquals(listOf(listOf(2.0), listOf(3.0)), rows("select id from t except select tid from u order by 1"))
        assertEquals(emptyList(), rows("select id from t intersect select tid from u where tid > 90"))
        assertEquals(listOf(listOf(1.0), listOf(2.0), listOf(3.0)), rows("select id from t except select tid from u where tid > 90 order by 1"))
        assertEquals(listOf(listOf(1.0), listOf(2.0)), rows("select g from d intersect select g from d where g is not null order by 1"), "duplicates of either side are one row")
        assertEquals(emptyList(), rows("select id from t intersect select tid from u intersect select id from t where id = 2"), "a chain folds left to right")
        assertEquals(listOf(listOf(null)), rows("select g from d intersect select g from d where g is null"), "NULLs group together, as in a UNION")
        assertEquals(listOf(listOf(3.0), listOf(2.0)), rows("select id from t except select tid from u order by 1 desc"))
        assertEquals(500, surface.sql("select id from t intersect all select tid from u").status, "INTERSECT ALL is refused for now")
    }

    @Test
    fun inAndExistsOverASubselect() {
        // u is one row (id 1, tid 1); d.g: 1, 1, 2, 2, null, null
        assertEquals(listOf(listOf(1.0)), rows("select id from t where id in (select tid from u) order by id"))
        assertEquals(listOf(listOf(2.0), listOf(3.0)), rows("select id from t where id not in (select tid from u) order by id"))
        assertEquals(emptyList(), rows("select id from t where id in (select tid from u where false)"))
        assertEquals(listOf(listOf(1.0), listOf(2.0), listOf(3.0)), rows("select id from t where id not in (select tid from u where false) order by id"), "NOT IN over an empty set is true")
        assertEquals(listOf(listOf(1.0), listOf(2.0)), rows("select id from t where id in (select g from d) order by id"))
        assertEquals(emptyList(), rows("select id from t where id not in (select g from d) order by id"), "a NULL in the subselect makes NOT IN unknown")
        assertEquals(listOf(listOf(1.0)), rows("select id from t where exists (select 1 from u where u.tid = t.id) order by id"))
        assertEquals(listOf(listOf(2.0), listOf(3.0)), rows("select id from t where not exists (select 1 from u where u.tid = t.id) order by id"))
        assertEquals(listOf(listOf(true), listOf(false), listOf(false)), rows("select exists (select 1 from u where u.tid = t.id) from t order by id"), "EXISTS ignores the select list")
        assertEquals(emptyList(), rows("select id from t where exists (select 1 from u where false)"))
    }

    @Test
    fun anAggregateOverDistinctValues() {
        // d.g: 1, 1, 2, 2, null, null; d.v: x, x, y, z, x, x
        assertEquals(listOf(listOf(2.0, 4.0, 6.0)), rows("select count(distinct g), count(g), count(*) from d"))
        assertEquals(listOf(listOf(3.0)), rows("select sum(distinct g) from d"))
        assertEquals(listOf(listOf(1.5)), rows("select avg(distinct g) from d"))
        assertEquals(listOf(listOf(1.0, 2.0)), rows("select min(distinct g), max(distinct g) from d"))
        assertEquals(listOf(listOf(0.0)), rows("select count(distinct g) from d where false"), "count over no rows is 0")
        assertEquals(listOf(listOf(1.0)), rows("select count(distinct 1) from d"))
        assertEquals(listOf(listOf(1.0, 1.0), listOf(2.0, 2.0), listOf(null, 1.0)), rows("select g, count(distinct v) from d group by g order by g"))
        assertEquals(listOf(listOf(3.0)), rows("select count(distinct v) from d"))
    }

    @Test
    fun withIsACommonTableExpression() {
        assertEquals(listOf(listOf(1.0), listOf(2.0)), rows("with a as (select id from t where id < 3) select id from a order by id"))
        assertEquals(listOf(listOf(3.0)), rows("with a as (select id from t), b as (select count(*) as n from a) select n from b"), "a later CTE reads an earlier one")
        assertEquals(listOf(listOf(1.0)), rows("with t as (select 1 as one) select one from t"), "a CTE shadows a table of its name")
        assertEquals(listOf(listOf(1.0, 1.0)), rows("with a as (select id from t where id = 1) select x.id, y.id from a x, a y"), "one CTE read twice")
        assertEquals(listOf(listOf(1.0)), rows("select id from t where id in (with a as (select tid from u) select tid from a) order by id"))
        assertEquals(400, surface.sql("with recursive a as (select 1) select * from a").status, "WITH RECURSIVE is not read")
    }

    @Test
    fun aSubqueryOrValuesInFrom() {
        assertEquals(listOf(listOf(1.0), listOf(2.0)), rows("select x.id from (select id from t where id < 3) x order by x.id"))
        assertEquals(listOf(listOf(1.0), listOf(2.0)), rows("select x.id from (select id from t) as x where x.id < 3 order by 1"))
        assertEquals(listOf(listOf(1.0, "a"), listOf(2.0, "b")), rows("select n, c from (values (1, 'a'), (2, 'b')) as v(n, c) order by n"))
        assertEquals(listOf(listOf(2.0)), rows("select v.n from (values (1), (2)) v(n) where n = 2"))
        assertEquals(listOf(listOf(1.0, 1.0)), rows("select x.id, y.id from (select id from t where id = 1) x, (select id from t where id = 1) y"))
        assertEquals(listOf(listOf(1.0, null)), rows("select n, c from (values (1, null)) as v(n, c)"))
        assertEquals(400, surface.sql("select * from (values (1, 2), (3)) v(a, b)").status, "rows of different widths")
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
