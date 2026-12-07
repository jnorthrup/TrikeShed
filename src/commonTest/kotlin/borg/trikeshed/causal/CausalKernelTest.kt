package borg.trikeshed.causal

import borg.trikeshed.lib.*
import kotlin.test.*

/** The causal kernel's graph answers by the ordinals' numbers: `Join` compares by identity, and an ordinal read back from a log is a new instance. */
class CausalKernelTest {
    private val payload = EventPayload.Dispatched("session", 1)

    private fun chain(parentOf: (EventNode) -> EventOrdinal): Series<EventNode> {
        val builder = CausalGraphBuilder()
        val first = builder.append("w", 100, RootOrdinal, CausalEdgeKind.Inducted, payload)
        val second = builder.append("w", 200, parentOf(first), CausalEdgeKind.Dispatched, payload)
        builder.append("w", 300, parentOf(second), CausalEdgeKind.Delivered, payload)
        builder.append("other", 400, RootOrdinal, CausalEdgeKind.Inducted, payload)
        return builder.toGraph()
    }

    private fun ordinals(events: Series<EventNode>) = (0 until events.size).map { events[it].ordinal.a }

    @Test fun theAncestryOfAnEventIsItsParentChainWhenParentsAreTheInstancesTheNodesHold() {
        val graph = chain { it.ordinal }
        assertEquals(listOf(0L, 1L, 2L), ordinals(graph.ancestryOf(graph[2].ordinal)))
    }

    @Test fun theAncestryOfAnEventIsItsParentChainWhenParentsAreEqualNumbers() {
        val graph = chain { it.ordinal.a j it.ordinal.b }
        assertEquals(listOf(0L, 1L, 2L), ordinals(graph.ancestryOf(graph[2].ordinal)))
    }

    @Test fun theAncestryOfAnOrdinalAsNumbersIsTheSameChain() {
        val graph = chain { it.ordinal }
        assertEquals(listOf(0L, 1L), ordinals(graph.ancestryOf(1L j 200L)))
    }

    @Test fun theAncestryStopsAtTheRootAndLeavesOtherWorkOut() {
        val graph = chain { it.ordinal }
        assertEquals(listOf(3L), ordinals(graph.ancestryOf(graph[3].ordinal)))
    }
}
