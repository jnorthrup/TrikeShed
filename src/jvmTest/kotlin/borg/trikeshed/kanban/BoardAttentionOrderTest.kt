package borg.trikeshed.kanban

import borg.trikeshed.cursor.BudgetCoord
import borg.trikeshed.narsese.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

/** The garnish the board adds to backlog cards: one sweep per distinct centroid, none for an empty bag, the same answers as one sweep per card. */
class BoardAttentionOrderTest {
    private fun card(id: String, title: String, col: BoardCol) = CardRow(id, title, col, 1, 1, 0, 2, 0, emptyList(), emptyList())

    private fun withBag(body: suspend (BeliefBagElement) -> Unit): Unit = runBlocking {
        withTimeout(10_000) {
            val bag = BeliefBagElement(capacity = 64).also { it.open() }
            try { body(bag) } finally { bag.drain() }
        }
    }

    @Test fun anEmptyBagGivesEveryBacklogCardTheNeutralGarnishAndTheRestNone() = withBag { bag ->
        val rows = listOf(card("a", "alpha one", BoardCol.TRIAGE), card("b", "beta two", BoardCol.TODO), card("c", "gamma three", BoardCol.DONE))
        val garnish = BoardAttentionOrder.garnish(bag, rows)
        assertEquals(setOf("a", "b"), garnish.keys)
        assertTrue(garnish.values.all { it == BoardAttentionOrder.Garnish(0f, false) })
    }

    @Test fun cardsThatShareATermGetTheSameGarnishAndASupportingBeliefScoresAboveZero() = withBag { bag ->
        val one = card("a", "alpha one", BoardCol.TODO)
        val two = card("b", "alpha two", BoardCol.TODO)
        val other = card("c", "omega three", BoardCol.TODO)
        bag.submit(BeliefIntake.Mint(SemanticSignal(BoardAttentionOrder.angularOf(one), EvidenceCoord(3L shl 32), RelationKind.CAUSALITY, "alpha"), BudgetCoord(.8f, .5f, .5f)))
        bag.awaitProcessed()
        val garnish = BoardAttentionOrder.garnish(bag, listOf(one, two, other))
        assertEquals(garnish.getValue("a"), garnish.getValue("b"))
        assertTrue(garnish.getValue("a").score > 0f, "the belief sits on alpha's centroid")
        assertTrue(garnish.getValue("a").score > garnish.getValue("c").score, "omega is farther from it")
    }
}
