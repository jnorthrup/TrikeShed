package borg.trikeshed.agent.modelmux

import borg.trikeshed.agent.keymux.*
import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.reactor.MuxReactorElement
import kotlinx.coroutines.*
import kotlin.test.*

/** A 2xx reply that is not an embedding reply is refused and not kept: the next identical call asks the provider again. */
class ModelMuxEmbedCacheTest {
    private class Replies(private vararg val bodies: String) : HtxRouteService {
        var asked = 0
        override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
            val body = bodies[minOf(asked++, bodies.lastIndex)]
            return HtxExchangeResult(state.copy(lifecycle = HtxExchangeLifecycle.RESPONDED, request = request,
                response = HtxResponse(status = 200, body = ByteSeries(body.encodeToByteArray()))))
        }
    }

    private fun refusedThenAnswered(refused: String): Unit = runBlocking {
        val keys = KeyMux { bind("llm.first.key", TestKeySource(value = "one")) }
        val mux = ModelMux(keys) { model("first/model", caps = _s["embed"], provider = "first", baseUrl = "https://first.invalid/v1") }
        val transport = Replies(refused, """{"data":[{"embedding":[0.1,0.2]}]}""")
        val htx = openHtxElement(routeService = transport)
        val reactor = MuxReactorElement(parentJob = coroutineContext[Job])
        try {
            withContext(reactor + htx) {
                assertFailsWith<IllegalArgumentException> { mux.embed("first/model", s_["plain"]) }
                assertEquals(listOf(0.1, 0.2), mux.embed("first/model", s_["plain"])[0].b.toList())
            }
            assertEquals(2, transport.asked, "the second call went to the provider")
        } finally {
            reactor.close()
            htx.close()
        }
    }

    @Test fun aReplyWithNoDataIsNotKept() = refusedThenAnswered("""{"error":{"message":"overloaded"}}""")

    @Test fun aVectorWithANonNumberIsNotKept() = refusedThenAnswered("""{"data":[{"embedding":[0.1,"x"]}]}""")
}
