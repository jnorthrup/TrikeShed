package borg.trikeshed.forge

import borg.trikeshed.kanban.KanbanBoard
import borg.trikeshed.kanban.KanbanBoardId
import borg.trikeshed.kanban.KanbanColumn
import borg.trikeshed.kanban.KanbanColumnId
import kotlin.test.*

/** A board's columns come back from its Forge document as they went in, whatever characters their names hold. */
class KanbanColumnsRoundTripTest {
    private val columns = listOf(
        KanbanColumn(KanbanColumnId("col-a"), "Q\"A \\ team", 0),
        KanbanColumn(KanbanColumnId("col-b"), "Done {2026} }{", 1, 3),
        KanbanColumn(KanbanColumnId("col-c"), "two\nlines\tand a tab", 2),
        KanbanColumn(KanbanColumnId("col-\"d\""), "plain", 3),
    )

    @Test fun aColumnNameSurvivesTheProjectionToAForgeDocumentAndBack() {
        val board = KanbanBoard(KanbanBoardId("board-1"), "Board", columns, emptyList())
        val back = board.toForgeDocument().toKanbanBoard()
        assertEquals(columns.map { Triple(it.id, it.name, it.wipLimit) }, back.columns.map { Triple(it.id, it.name, it.wipLimit) })
    }
}
