package borg.trikeshed.ccek

import borg.trikeshed.forge.ForgeBlockId
import borg.trikeshed.forge.ForgeBlockKind
import borg.trikeshed.forge.ForgeDoc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ArticulatedNode: the signal loop, its projections, the agent fan-out and the admission gate.
 *
 *  MockAgents stand in for the real subscribers: one records what it receives, one fails, one throws on demand. */
class ArticulatedNodeTest {
    private class MockAgent(val name: String, private val fail: Boolean = false) {
        val received = ArrayList<ForgeSignal>()
        val callable: suspend (ForgeSignal) -> Unit = { signal ->
            received += signal
            if (fail) error("$name failed on $signal")
        }
    }

    private fun doc() = ForgeDoc.page(ForgeBlockId("page"), "Page")

    @Test
    fun appendBlockProjectsAndFansOut() = runTest {
        val node = ArticulatedNode(doc(), this, record = true)
        val agent = MockAgent("recorder")
        val delivered = CompletableDeferred<ForgeSignal>()
        node.subscribeAgent(agent.name) { signal ->
            agent.callable(signal)
            delivered.complete(signal)
        }
        node.sendSignal(ForgeSignal.AppendBlock(ForgeBlockKind.TEXT, "hello"))
        withTimeout(5_000) { delivered.await() }
        assertEquals(1, agent.received.size)
        assertTrue(node.documentProjections.replayCache.first().blocks.values.any { it.text == "hello" })
        assertTrue(node.boardProjections.replayCache.isNotEmpty())
        assertTrue(node.markdownProjections.replayCache.first().contains("hello"))
        assertEquals(listOf(ForgeSignal.AppendBlock(ForgeBlockKind.TEXT, "hello")), node.recording())
        node.drain()
    }

    @Test
    fun disabledProjectionsAreNotEmitted() = runTest {
        val node = ArticulatedNode(doc(), this, enabledProjections = setOf(ProjectionKind.MARKDOWN))
        val delivered = CompletableDeferred<Unit>()
        node.subscribeAgent("mark") { delivered.complete(Unit) }
        node.sendSignal(ForgeSignal.AppendBlock(ForgeBlockKind.TEXT, "only markdown"))
        withTimeout(5_000) { delivered.await() }
        assertTrue(node.documentProjections.replayCache.isEmpty())
        assertTrue(node.boardProjections.replayCache.isEmpty())
        assertTrue(node.markdownProjections.replayCache.first().contains("only markdown"))
        node.drain()
    }

    @Test
    fun failingAgentIsReportedAndDoesNotStopTheNode() = runTest {
        val node = ArticulatedNode(doc(), this)
        val events = ArrayList<AgentStatusEvent>()
        val collector = launch { node.agentStatus.collect { events += it } }
        node.subscribeAgent("bad", MockAgent("bad", fail = true).callable)
        node.subscribeAgent("good") { }
        node.sendSignal(ForgeSignal.AppendBlock(ForgeBlockKind.TEXT, "x"))
        runCurrent()
        assertTrue(events.any { it is AgentStatusEvent.Failed && it.agentName == "bad" })
        assertTrue(events.any { it is AgentStatusEvent.Completed && it.agentName == "good" })
        assertTrue(node.projections.replayCache.first() is ForgeProjection.Error)
        collector.cancel()
        node.drain()
    }

    @Test
    fun signalMappingsApplyToTheDocument() = runTest {
        val node = ArticulatedNode(doc(), this, autoStart = false)
        val appended = node.applySignalForTest(
            ForgeSignal.AppendBlock(ForgeBlockKind.HEADING_1, "card", mapOf("kanban.column.id" to "todo")),
        )
        val card = appended.blocks.values.first { it.kind == ForgeBlockKind.HEADING_1 }
        val moved = node.applySignalForTest(ForgeSignal.MoveCard(card.id.value, "col-inprogress"))
        assertEquals("col-inprogress", moved.block(card.id)?.properties?.get("kanban.column.id"))
        assertEquals("in-progress", moved.block(card.id)?.properties?.get("kanban.status"))
        val updated = node.applySignalForTest(ForgeSignal.UpdateText(card.id.value, "renamed"))
        assertEquals("renamed", updated.block(card.id)?.text)
        val joined = node.applySignalForTest(ForgeSignal.Join("c1", "group-a", 2))
        val joinBlock = joined.blocks.values.last()
        assertEquals("join c1", joinBlock.text)
        assertEquals("2", joinBlock.properties["requiredBranches"])
        val deleted = node.applySignalForTest(ForgeSignal.DeleteBlock(card.id.value))
        assertNull(deleted.block(card.id))
        node.drain()
    }

    @Test
    fun maxConcurrencyIsBounded() = runTest {
        assertFailsWith<IllegalArgumentException> { ArticulatedNode(doc(), this, maxConcurrency = 0) }
        assertFailsWith<IllegalArgumentException> { ArticulatedNode(doc(), this, maxConcurrency = 257) }
    }

    @Test
    fun drainClosesTheNode() = runTest {
        val node = ArticulatedNode(doc(), this)
        node.drain()
        assertFailsWith<IllegalStateException> {
            node.sendSignal(ForgeSignal.AppendBlock(ForgeBlockKind.TEXT, "late"))
        }
    }

    @Test
    fun abortPropagatesCancellation() = runTest {
        val node = ArticulatedNode(doc(), this)
        node.abort()
        assertFailsWith<CancellationException> { node.drain() }
    }
}
