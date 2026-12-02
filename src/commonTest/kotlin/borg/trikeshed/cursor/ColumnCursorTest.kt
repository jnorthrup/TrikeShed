package borg.trikeshed.cursor

import borg.trikeshed.lib.*
import borg.trikeshed.lib.intp.Selection
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The column-major cursor against the rows it stands for: a list of rows with nulls where the column's validity says so. Rows read through
 * the ordinary Cursor surface (`values`, `metas`), and every column operation (take, slice, with, renamed, widen) must agree with the same
 * operation on the list.
 */
class ColumnCursorTest {
    private val metas = arrayOf(ColumnMeta("id", IOMemento.IoLong), ColumnMeta("x", IOMemento.IoDouble), ColumnMeta("s", IOMemento.IoString), ColumnMeta("ok", IOMemento.IoBoolean))

    private class Table(val cursor: ColumnCursor, val model: List<List<Any?>>)

    /** Four typed columns of [n] rows; every third row of `x`, `s` and `ok` is null when [withNulls]. */
    private fun table(random: Random, n: Int, withNulls: Boolean): Table {
        val ids = LongArray(n) { random.nextLong(-1000, 1000) }
        val xs = DoubleArray(n) { random.nextInt(-50, 51) / 4.0 }
        val words = arrayOf("a", "bb", "", "a", "ccc", "bb")
        val strings = Array(n) { words[random.nextInt(words.size)] }
        val flags = BooleanArray(n) { random.nextBoolean() }
        val missing = BooleanArray(n) { withNulls && random.nextInt(3) == 0 }
        val valid = if (withNulls) BooleanArray(n) { !missing[it] } else null
        val cursor = ColumnCursor.of(metas, arrayOf(
            DenseColumn(ids), DenseColumn(xs, valid), DenseColumn(DictColumn.of(strings), valid), DenseColumn(flags, valid),
        ))
        val model = List(n) { r -> listOf(ids[r], if (missing[r]) null else xs[r], if (missing[r]) null else strings[r], if (missing[r]) null else flags[r]) }
        return Table(cursor, model)
    }

    private fun rowsOf(cursor: Cursor): List<List<Any?>> = List(cursor.size) { r -> cursor[r].values.let { v -> List(v.size) { v[it] } } }

    private fun namesOf(cursor: ColumnCursor): List<String> = cursor.metas.map { it.name.toString() }

    @Test
    fun rowsReadAsTheModelWithNullsWhereTheColumnIsNotValid() {
        for (seed in 0 until 40) for (n in listOf(0, 1, 5, 64)) for (withNulls in listOf(false, true)) {
            val t = table(Random(seed * 10 + n), n, withNulls)
            assertEquals(n, t.cursor.size)
            assertEquals(n, t.cursor.rows)
            assertEquals(4, t.cursor.width)
            assertEquals(t.model, rowsOf(t.cursor), "seed $seed n $n nulls $withNulls")
            for (r in 0 until n) assertEquals(listOf("id", "x", "s", "ok"), t.cursor[r].metas.let { m -> List(m.size) { m[it]().name.toString() } })
        }
    }

    @Test
    fun takeSliceAndIdentityAreTheListsSelectionSublistAndRange() {
        for (seed in 0 until 40) for (n in listOf(1, 7, 64)) {
            val random = Random(seed * 7 + n)
            val t = table(random, n, true)
            val m = random.nextInt(0, n + 1)
            val sel: Selection = IntArray(m) { random.nextInt(n) }
            assertEquals(List(m) { t.model[sel[it]] }, rowsOf(t.cursor.take(sel, m)))
            val from = random.nextInt(0, n + 1)
            val until = random.nextInt(from, n + 1)
            assertEquals(t.model.subList(from, until), rowsOf(t.cursor.slice(from, until)))
            assertEquals(List(n) { it }, t.cursor.identity.toList())
            assertSame(t.cursor.identity, t.cursor.identity)
            // a take of a take is a take of the composed selection
            val again: Selection = IntArray(m) { random.nextInt(maxOf(m, 1)) }
            if (m > 0) assertEquals(List(m) { t.model[sel[again[it]]] }, rowsOf(t.cursor.take(sel, m).take(again, m)))
        }
    }

    @Test
    fun withAddsOneColumnComputedOnceAndRenamedKeepsTheColumns() {
        val t = table(Random(5), 20, true)
        var computed = 0
        val extraMeta = ColumnMeta("n", IOMemento.IoLong)
        val wider = t.cursor.with(extraMeta) { computed++; DenseColumn(LongArray(20) { it * 10L }) }
        assertEquals(0, computed, "lazy until a row or column of it is read")
        assertEquals(5, wider.width)
        assertEquals(t.model.mapIndexed { r, row -> row + (r * 10L) }, rowsOf(wider))
        rowsOf(wider)
        assertEquals(1, computed)
        assertEquals(listOf("id", "x", "s", "ok", "n"), namesOf(wider))
        val renamed = t.cursor.renamed(arrayOf("a.id", "a.x", "a.s", "a.ok").map { ColumnMeta(it, IOMemento.IoLong) }.toTypedArray())
        assertEquals(listOf("a.id", "a.x", "a.s", "a.ok"), namesOf(renamed))
        assertEquals(t.model, rowsOf(renamed))
        assertSame(t.cursor.dense(1), renamed.dense(1), "no column is copied")
        assertFailsWith<IllegalArgumentException> { t.cursor.renamed(arrayOf(extraMeta)) }
    }

    @Test
    fun widenPutsLeftRowsBesideRightRows() {
        for (seed in 0 until 30) {
            val random = Random(seed)
            val left = table(random, 9, true)
            val right = table(random, 6, true)
            val m = random.nextInt(0, 12)
            val lsel: Selection = IntArray(m) { random.nextInt(9) }
            val rsel: Selection = IntArray(m) { random.nextInt(6) }
            val wide = ColumnCursor.widen(left.cursor, lsel, right.cursor, rsel, m)
            assertEquals(8, wide.width)
            assertEquals(List(m) { left.model[lsel[it]] + right.model[rsel[it]] }, rowsOf(wide))
        }
    }

    @Test
    fun aRowOutsideTheCursorAndColumnsOfDifferentLengthsAreRefused() {
        val t = table(Random(1), 3, false)
        assertFailsWith<IllegalArgumentException> { t.cursor.b(3) }
        assertFailsWith<IllegalArgumentException> { t.cursor.b(-1) }
        assertFailsWith<IllegalArgumentException> { ColumnCursor.of(arrayOf(metas[0], metas[1]), arrayOf(DenseColumn(LongArray(3)), DenseColumn(DoubleArray(2)))) }
        assertFailsWith<IllegalArgumentException> { ColumnCursor.of(arrayOf(metas[0]), arrayOf(DenseColumn(LongArray(3)), DenseColumn(DoubleArray(3)))) }
        assertEquals(0, ColumnCursor.of(emptyArray(), emptyArray()).rows)
    }

    @Test
    fun aDictColumnCodesByFirstOccurrenceAndFindsItsValues() {
        val values = arrayOf("b", "a", "b", "", "c", "a")
        val column = DictColumn.of(values)
        assertEquals(listOf(0, 1, 0, 2, 3, 1), column.codes.toList())
        assertEquals(listOf("b", "a", "", "c"), column.dictionary.toList())
        assertEquals(values.toList(), List(values.size) { column[it] })
        assertEquals(1, column.codeOf("a"))
        assertEquals(-1, column.codeOf("zz"))
        val sel = intArrayOf(4, 0, 0, 5)
        val gathered = column.gather(sel, 4)
        assertEquals(listOf("c", "b", "b", "a"), List(4) { gathered[it] })
        assertSame(column.dictionary, gathered.dictionary, "the dictionary is shared, not copied")
    }

    @Test
    fun aDenseColumnKnowsItsSizeAndGathersItsValidityWithIt() {
        val valid = booleanArrayOf(true, false, true, true)
        val column = DenseColumn(doubleArrayOf(1.0, 2.0, 3.0, 4.0), valid)
        assertEquals(4, column.size)
        assertEquals(listOf(1.0, null, 3.0, 4.0), List(4) { column[it] })
        val picked = column.gather(intArrayOf(1, 3, 0), 3)
        assertEquals(listOf(null, 4.0, 1.0), List(3) { picked[it] })
        assertNull(DenseColumn(LongArray(2)).valid)
        assertFailsWith<IllegalStateException> { DenseColumn("not a column").size }
    }
}
