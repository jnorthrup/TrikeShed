package borg.trikeshed.forge

import borg.trikeshed.kanban.CardPriority
import borg.trikeshed.kanban.KanbanBoard
import borg.trikeshed.kanban.KanbanBoardId
import borg.trikeshed.kanban.KanbanCard
import borg.trikeshed.kanban.KanbanCardId
import borg.trikeshed.kanban.KanbanColumn
import borg.trikeshed.kanban.KanbanColumnId
import kotlin.random.Random
import kotlin.test.*

/** ForgeDoc's block editor keeps its tree and cursor whole, and a card moved on the board moves nothing else in the document. */
class ForgeDocTest {
    /** What is wrong with [doc], one line each; empty when the tree, the parent links and the cursor agree. */
    private fun problems(doc: ForgeDocument): List<String> {
        val out = ArrayList<String>()
        for ((key, block) in doc.blocks) {
            if (key != block.id.value) out += "key $key holds ${block.id.value}"
            val parentId = block.parentId
            if (parentId != null) {
                val parent = doc.block(parentId)
                if (parent == null) out += "${block.id.value}: parent ${parentId.value} is missing"
                else if (parent.children.count { it == block.id } != 1) out += "${block.id.value}: listed ${parent.children.count { it == block.id }} times by its parent"
            } else if (block.id != doc.rootPageId) out += "${block.id.value}: no parent and not the root"
            for (childId in block.children) {
                val child = doc.block(childId)
                if (child == null) out += "${block.id.value}: child ${childId.value} is missing"
                else if (child.parentId != block.id) out += "${block.id.value}: child ${childId.value} names ${child.parentId?.value}"
            }
        }
        val reached = HashSet<String>()
        fun walk(id: ForgeBlockId) { if (reached.add(id.value)) doc.block(id)?.children?.forEach { walk(it) } }
        walk(doc.rootPageId)
        for (key in doc.blocks.keys) if (key !in reached) out += "$key is not reached from the root"
        val focus = doc.block(doc.cursor.blockId)
        if (focus == null) out += "the cursor's block ${doc.cursor.blockId.value} is missing"
        else if (doc.cursor.textOffset !in 0..focus.text.length) out += "the cursor offset ${doc.cursor.textOffset} lies outside a text of length ${focus.text.length}"
        return out
    }

    @Test fun randomEditsKeepTheTreeAndTheCursorWhole() {
        val failures = ArrayList<String>()
        for (seed in 1..200) {
            val random = Random(seed)
            var doc = ForgeDoc.empty("t$seed")
            repeat(40) { step ->
                val at = doc.blocks.keys.sorted().let { ForgeBlockId(it[random.nextInt(it.size)]) }
                val edit = random.nextInt(6)
                doc = when (edit) {
                    0 -> ForgeDoc.appendBlock(doc, at, ForgeBlockKind.TEXT, "x".repeat(random.nextInt(8)))
                    1 -> ForgeDoc.insertBlockAfter(doc, at, ForgeBlockKind.BULLET, "y".repeat(random.nextInt(8)))
                    2 -> ForgeDoc.updateText(doc, at, "z".repeat(random.nextInt(12)))
                    3 -> ForgeDoc.deleteBlock(doc, at)
                    4 -> ForgeDoc.setProperty(doc, at, "k", "v")
                    else -> ForgeDoc.appendBlock(doc, at, ForgeBlockKind.HEADING_2, "h")
                }
                val wrong = problems(doc)
                if (wrong.isNotEmpty() && failures.size < 5) failures += "seed $seed step $step edit $edit: ${wrong.take(2)}"
            }
        }
        assertEquals(emptyList(), failures)
    }

    @Test fun deletingTheFocusedBlockLeavesTheCursorInsideTheTextItLandsOn() {
        val page = ForgeBlockId("p")
        var doc = ForgeDoc.page(page, "Title")
        doc = ForgeDoc.appendBlockWithId(doc, page, ForgeBlockId("short"), ForgeBlockKind.TEXT, "short")
        doc = ForgeDoc.appendBlockWithId(doc, page, ForgeBlockId("long"), ForgeBlockKind.TEXT, "a much longer text than the one before it")
        assertEquals(ForgeBlockId("long"), doc.cursor.blockId)
        val after = ForgeDoc.deleteBlock(doc, ForgeBlockId("long"))
        assertEquals(ForgeBlockId("short"), after.cursor.blockId)
        assertEquals(5, after.cursor.textOffset)
    }

    @Test fun movingACardChangesItsColumnAndNothingElse() {
        val page = ForgeBlockId("p")
        var doc = ForgeDoc.page(page, "Plan")
        doc = ForgeDoc.appendBlockWithId(doc, page, ForgeBlockId("c1"), ForgeBlockKind.HEADING_2, "Card one", mapOf("kanban.status" to "backlog"))
        doc = ForgeDoc.appendBlockWithId(doc, page, ForgeBlockId("n1"), ForgeBlockKind.TEXT, "a note between cards")
        doc = ForgeDoc.appendBlockWithId(doc, page, ForgeBlockId("c2"), ForgeBlockKind.HEADING_1, "Card two", mapOf("kanban.priority" to "high"))
        doc = ForgeDoc.setProperty(doc, page, "owner", "jim")
        val moved = doc.moveCard(KanbanCardId("c1"), KanbanColumnId("col-done"))
        assertEquals("a note between cards", moved.block(ForgeBlockId("n1"))?.text)
        assertEquals("jim", moved.block(page)?.properties?.get("owner"))
        assertEquals(doc.block(ForgeBlockId("c2")), moved.block(ForgeBlockId("c2")))
        assertEquals(doc.cursor, moved.cursor)
        assertEquals(doc.blocks.keys, moved.blocks.keys)
        assertEquals("col-done", moved.block(ForgeBlockId("c1"))?.properties?.get("kanban.column.id"))
        assertEquals(listOf("col-done", "col-backlog"), moved.toKanbanBoard().cards.map { it.columnId.value })
        assertEquals(doc, doc.moveCard(KanbanCardId("n1"), KanbanColumnId("col-done")), "a block that is not a heading is not a card")
        assertEquals(doc, doc.moveCard(KanbanCardId("absent"), KanbanColumnId("col-done")))
    }

    @Test fun aCardMovedThroughTheCanonicalColumnsIsReadBackThere() {
        val page = ForgeBlockId("p")
        var doc = ForgeDoc.page(page, "Plan")
        doc = ForgeDoc.appendBlockWithId(doc, page, ForgeBlockId("c1"), ForgeBlockKind.HEADING_2, "Card one")
        val there = listOf("col-inprogress", "col-done", "col-backlog").map { column ->
            doc = doc.moveCard(KanbanCardId("c1"), KanbanColumnId(column))
            doc.toKanbanBoard().cards.single().columnId.value
        }
        assertEquals(listOf("col-inprogress", "col-done", "col-backlog"), there)
    }

    @Test fun cardsComeBackFromTheirDocumentAsTheyWentIn() {
        val columns = listOf(KanbanColumn(KanbanColumnId("col-backlog"), "Backlog", 0), KanbanColumn(KanbanColumnId("col-done"), "Done", 1, 2))
        val cards = listOf(
            KanbanCard(KanbanCardId("a"), "Alpha", "- first\n- second", KanbanColumnId("col-backlog"), 0, "ann", CardPriority.HIGH, tags = setOf("x", "y")),
            KanbanCard(KanbanCardId("b"), "Beta", "", KanbanColumnId("col-done"), 1, null, CardPriority.LOW),
            KanbanCard(KanbanCardId("c"), "Gamma", "- only", KanbanColumnId("col-done"), 2, null, CardPriority.CRITICAL),
        )
        val back = KanbanBoard(KanbanBoardId("bd"), "Board", columns, cards).toForgeDocument().toKanbanBoard()
        fun shape(c: KanbanCard) = listOf(c.id.value, c.title, c.description, c.columnId.value, c.order.toString(), c.priority.name, c.assignee.orEmpty(), c.tags.sorted().joinToString(","))
        assertEquals(cards.map(::shape), back.cards.map(::shape))
    }

    @Test fun aColumnOrderAndALimitBelowZeroSurviveTheProjection() {
        val columns = listOf(KanbanColumn(KanbanColumnId("c1"), "One", -1, -5), KanbanColumn(KanbanColumnId("c2"), "Two", 7, 100000), KanbanColumn(KanbanColumnId("c3"), "Three", 0, 0))
        val back = KanbanBoard(KanbanBoardId("b"), "B", columns, emptyList()).toForgeDocument().toKanbanBoard()
        assertEquals(columns.map { Triple(it.id.value, it.order, it.wipLimit) }, back.columns.map { Triple(it.id.value, it.order, it.wipLimit) })
    }
}
