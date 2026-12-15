package borg.trikeshed.ccek

import kotlin.test.Test
import kotlin.test.assertEquals

class CcekTest {
    @Test
    fun vennIsTheIntersection() {
        val v = MuxVenn(
            keyLinkedProviders = setOf("anthropic", "openai"),
            discoverableModels = mapOf("m1" to "anthropic", "m2" to "local", "m3" to "openai"),
            muxableProviders = setOf("openai", "local"),
        )
        // a model runs when its provider is both key-linked and muxable
        assertEquals(setOf("m3"), v.runnableNow)
        val d = v.document()
        assertEquals(listOf("anthropic", "openai"), d.linkedProviders)
        assertEquals(3, d.discoveredModelCount)
        assertEquals(listOf("local", "openai"), d.muxableProviders)
        assertEquals(listOf("m3"), d.runnableModels)
    }

    @Test
    fun aSlotFollowsItsSourceUntilTheSupervisorCloses() {
        val supervisor = RealSupervisorJob("test")
        val source = MutableObservable(1)
        val slot = supervisor.slot(source)
        val seen = mutableListOf<Int>()
        slot.observe { seen += it }
        source.update(2)
        assertEquals(listOf(1, 2), seen)
        assertEquals(1, supervisor.fanoutSubscribers)
        supervisor.close()
        assertEquals(0, supervisor.fanoutSubscribers)
        source.update(3) // the slot was released with the supervisor
        assertEquals(listOf(1, 2), seen)
    }
}
