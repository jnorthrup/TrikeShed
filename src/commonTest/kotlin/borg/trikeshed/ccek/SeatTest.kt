package borg.trikeshed.ccek

import borg.trikeshed.agent.keymux.KeyMux
import borg.trikeshed.agent.keymux.TestKeySource
import borg.trikeshed.agent.modelmux.ModelCatalogEntry
import borg.trikeshed.agent.modelmux.ModelMux
import borg.trikeshed.agent.modelmux.PriorityStrategy
import borg.trikeshed.lib._s
import borg.trikeshed.lib.get
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Seat.select: capability routing first, then the seat's own ranking, and the strategy is stamped. */
class SeatTest {
    private val priority = PriorityStrategy<ModelCatalogEntry, Unit>()

    private fun mux(): ModelMux {
        val keys = KeyMux { bind("llm.p.key", TestKeySource(value = "secret")) }
        return ModelMux(keys) {
            model("p/one", caps = _s["chat"], provider = "p", baseUrl = "https://p.invalid/v1")
            model("p/two", caps = _s["chat"], provider = "p", baseUrl = "https://p.invalid/v1")
            model("p/embed", caps = _s["embed"], provider = "p", baseUrl = "https://p.invalid/v1")
        }
    }

    @Test
    fun selectionRanksOnlyTheCapabilityCandidates() = runTest {
        val mux = mux()
        val seat = Seat("lane-1", "reviewer", "ctx-1", priority)
        val routed = mux.route("chat")
        val result = seat.select(mux, "chat")
        assertEquals("chat", result.b)
        assertEquals(routed.a.a, result.a.a, "the same candidates, none dropped or added")
        val routedNames = (0 until routed.a.a).map { routed.a[it].a }
        val resultNames = (0 until result.a.a).map { result.a[it].a }
        assertEquals(routedNames, resultNames, "priority is an identity: the route order stands")
        assertFalse("p/embed" in routedNames, "a seat sees only what supports its action")
        assertEquals("capability+priority", mux.strategyName)
    }

    @Test
    fun aSeatDefaultsToOneVote() {
        assertEquals(1.0, Seat("l", "r", "c", priority).quorumWeight)
        assertEquals(2.5, Seat("l", "r", "c", priority, quorumWeight = 2.5).quorumWeight)
    }

    @Test
    fun anActionNoModelSupportsRoutesEmpty() = runTest {
        val mux = mux()
        val seat = Seat("lane-1", "reviewer", "ctx-1", priority)
        val result = seat.select(mux, "transcribe")
        assertEquals(0, result.a.a)
        assertEquals("transcribe", result.b)
    }
}
