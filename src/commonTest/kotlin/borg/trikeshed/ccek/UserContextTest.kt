package borg.trikeshed.ccek

import borg.trikeshed.forge.ForgeBlockKind
import borg.trikeshed.forge.ForgeDoc
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** UserContext: the supervised scope, its causal table, forks, paradigms and the admission gate. */
class UserContextTest {
    @Test
    fun activateAndDeactivateGateTheContext() = runTest {
        val context = UserContext("root", this)
        assertFalse(context.active)
        context.activate()
        assertTrue(context.active)
        context.deactivate()
        assertFalse(context.active)
        context.drain()
    }

    @Test
    fun forkInheritsFactsAndPolyglotFacts() = runTest {
        val context = UserContext("root", this)
        context.assertFact(CausalAssertion("block:appended", mapOf("text" to "a")))
        context.loadPolyglotFacts(listOf(PolyglotFact("kotlin", "invokevirtual", "m", "method:call")))
        val child = context.fork("child")
        assertEquals(context.id, child.parentId)
        assertEquals(1, child.factCount)
        assertEquals(1, child.queryPolyglot("kotlin", "method:call").size)
        assertEquals(0, child.queryPolyglot("typescript", "method:call").size)
        assertEquals(1, context.fanoutSubscribers.size)
        context.drain()
    }

    @Test
    fun drainClosesAdmission() = runTest {
        val context = UserContext("root", this)
        context.activate()
        context.drain()
        assertFailsWith<IllegalStateException> { context.assertFact(CausalAssertion("late", emptyMap())) }
        assertFailsWith<IllegalStateException> { context.fork("late") }
        assertFailsWith<IllegalStateException> { context.loadPolyglotFacts(emptyList()) }
    }

    @Test
    fun reteTableMatchesKindsByPrefix() {
        val table = CausalReteTable()
        table.assert(CausalAssertion("rule:p:r1", emptyMap()))
        table.assert(CausalAssertion("rule:p:r2", emptyMap()))
        table.assert(CausalAssertion("block:appended", emptyMap()))
        assertEquals(2, table.query("rule:p").size)
        assertEquals(1, table.query("rule:p:r2").size)
        assertEquals(3, table.all().size)
        assertEquals(3, table.rowCount)
    }

    @Test
    fun predictionIsTestedAgainstTheTable() = runTest {
        val context = UserContext("root", this)
        val predicted = context.predictModel("forge", mapOf("method" to "appendBlock", "count" to 1))
        assertEquals(2, predicted["expectedBlocks"])
        val prediction = mapOf<String, Any>("expectedBlocks" to 2)
        assertFalse(context.tableTest(prediction).passed)
        context.assertFact(CausalAssertion("block:appended", emptyMap()))
        context.assertFact(CausalAssertion("block:appended", emptyMap()))
        assertTrue(context.tableTest(prediction).passed)
        assertEquals("OK", context.tableTest(prediction).evidence)
        context.drain()
    }

    @Test
    fun spreadsheetVeneerFacetsRows() = runTest {
        val context = UserContext("root", this)
        context.assertFact(CausalAssertion("card:moved", mapOf("status" to "in-progress")))
        context.assertFact(CausalAssertion("card:moved", mapOf("status" to "done")))
        context.assertFact(CausalAssertion("card:abort", mapOf("lane" to "x")))
        assertEquals(1, context.spreadsheetVeneer().facet("status", "done").size)
        assertEquals(1, context.spreadsheetVeneer().facet("lane", "x").size)
        context.drain()
    }

    @Test
    fun adaptedParadigmIsSupervisedAndRecorded() = runTest {
        val context = UserContext("root", this)
        val adapted = context.adaptParadigm(MetaLcncParadigm("ladder", listOf(LcncRule("rung1", "a and b"))))
        assertTrue(adapted.isActive)
        assertEquals(1, context.reteTable.query("rule:ladder").size)
        assertEquals(1, context.toDocument()["factCount"])
        context.drain()
        assertFalse(adapted.isActive)
    }

    @Test
    fun aChoreographedNodesSignalsBecomeContextFacts() = runTest {
        val context = UserContext("root", this)
        context.activate()
        val doc = ForgeDoc.empty()
        val node = context.choreograph(doc)
        val agent = object {
            val seen = ArrayList<ForgeSignal>()
        }
        node.subscribeAgent("observer") { agent.seen += it }
        node.sendSignal(ForgeSignal.AppendBlock(ForgeBlockKind.TEXT, "hello"))
        node.sendSignal(ForgeSignal.UpdateText(doc.cursor.blockId.value, "hello2"))
        runCurrent()
        assertEquals(2, agent.seen.size)
        assertEquals(1, context.reteTable.query("block:appended").size)
        assertEquals(1, context.reteTable.query("block:updated").size)
        context.drain()
    }

    @Test
    fun cancelStopsTheContext() = runTest {
        val context = UserContext("root", this)
        context.activate()
        context.cancel()
        assertFalse(context.active)
        assertFailsWith<IllegalStateException> { context.assertFact(CausalAssertion("after", emptyMap())) }
    }
}
