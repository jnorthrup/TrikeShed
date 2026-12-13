package borg.trikeshed.ccek

import kotlin.test.Test
import kotlin.test.assertEquals

/** The Venn of what can run now: a discovered model whose provider is both key-linked and muxable. */
class MuxVennTest {
    private val venn = MuxVenn(
        keyLinkedProviders = setOf("anthropic", "openrouter"),
        discoverableModels = mapOf("m-a" to "anthropic", "m-b" to "openrouter", "m-c" to "nvidia", "m-d" to "anthropic"),
        muxableProviders = setOf("anthropic", "nvidia"),
    )

    @Test
    fun runnableNowIsTheIntersection() {
        assertEquals(setOf("m-a", "m-d"), venn.runnableNow)
    }

    @Test
    fun documentSortsEachFacet() {
        val document = venn.document()
        assertEquals(listOf("anthropic", "openrouter"), document.linkedProviders)
        assertEquals(4, document.discoveredModelCount)
        assertEquals(listOf("anthropic", "nvidia"), document.muxableProviders)
        assertEquals(listOf("m-a", "m-d"), document.runnableModels)
    }

    @Test
    fun nothingRunsWithoutAKeyOrAMuxableProvider() {
        val empty = MuxVenn(setOf("x"), mapOf("m" to "y"), setOf("z"))
        assertEquals(emptySet(), empty.runnableNow)
    }
}
