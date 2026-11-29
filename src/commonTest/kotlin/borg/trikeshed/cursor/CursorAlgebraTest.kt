package borg.trikeshed.cursor

import borg.trikeshed.isam.meta.IOMemento.IoInt
import borg.trikeshed.isam.meta.IOMemento.IoString
import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The Cursor operations PRELOAD.md states, one test per stated form, over three rows of name, age and debug. */
class CursorAlgebraTest {
    private val keys: Series<CharSequence> = s_["name", "age", "debug"]
    private val people: Cursor = s_[
        cellsToRowVec(s_["ann", 30, "x"], keys),
        cellsToRowVec(s_["bob", 41, "y"], keys),
        cellsToRowVec(s_["cy", 25, "z"], keys),
    ]

    private fun names(cursor: Cursor): List<String> = (cursor.columnNames α { it.toString() }).toList()
    private fun column(cursor: Cursor, c: Int): List<Any?> = (cursor α { it[c].a }).toList()

    @Test
    fun rowByIndex() {
        assertEquals("bob", people[1][0].a)
    }

    @Test
    fun rowRangeIsAView() {
        val view = people[1 until 3]
        assertEquals(2, view.size)
        assertEquals(_l["bob", "cy"], column(view, 0))
    }

    @Test
    fun columnsByOrdinalReorder() {
        val view = people[2, 0]
        assertEquals(_l["debug", "name"], names(view))
        assertEquals(_l["x", "y", "z"], column(view, 0))
        assertEquals(_l["ann", "bob", "cy"], column(view, 1))
    }

    @Test
    fun columnsByName() {
        val view = people["age", "name"]
        assertEquals(_l["age", "name"], names(view))
        assertEquals(_l[30, 41, 25], column(view, 0))
        assertFailsWith<IllegalStateException> { people["height", "name"] }
    }

    @Test
    fun columnsExcludedByName() {
        assertEquals(_l["name", "age"], names(people[-"debug"]))
        assertEquals(_l["name"], names(people[-"debug", -"age"]))
    }

    @Test
    fun projectionsKeepColumnMetadata() {
        val view = people["age", "name"]
        assertEquals(IoInt, view[0][0].b().type)
        assertEquals(IoString, view[0][1].b().type)
        assertEquals("age", view[2][0].b().name.toString())
    }

    @Test
    fun joinWidensAlongColumns() {
        val height: Series<CharSequence> = s_["height"]
        val tall: Cursor = s_[
            cellsToRowVec(s_[180], height),
            cellsToRowVec(s_[175], height),
            cellsToRowVec(s_[160], height),
        ]
        val wide = join(people, tall)
        assertEquals(3, wide.size)
        assertEquals(_l["name", "age", "debug", "height"], names(wide))
        assertEquals(_l[180, 175, 160], column(wide, 3))
        assertEquals(_l["ann", "bob", "cy"], column(wide, 0))
    }

    @Test
    fun combineConcatenatesAlongRows() {
        val more: Cursor = s_[cellsToRowVec(s_["di", 52, "w"], keys)]
        val stacked = combine(people, more)
        assertEquals(4, stacked.size)
        assertEquals(_l["ann", "bob", "cy", "di"], column(stacked, 0))
        assertEquals(_l["name", "age", "debug"], names(stacked))
    }
}
