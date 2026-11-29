package borg.trikeshed.agent.modelmux

import borg.trikeshed.agent.keymux.*
import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.parse.reifyStrict
import borg.trikeshed.userspace.reactor.MuxReactorElement
import kotlinx.coroutines.*
import kotlin.test.*

/** The request body of an embedding call is JSON (RFC 8259) whatever the texts hold: a provider answers anything else with a 400 that reads like a model failure. */
class ModelMuxEmbedJsonTest {
    private class Recording : HtxRouteService {
        val bodies = mutableListOf<String>()
        override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
            bodies += request.body.toArray().decodeToString()
            val body = """{"data":[{"embedding":[0.1,0.2]},{"embedding":[0.3,0.4]}]}"""
            return HtxExchangeResult(state.copy(lifecycle = HtxExchangeLifecycle.RESPONDED, request = request,
                response = HtxResponse(status = 200, body = ByteSeries(body.encodeToByteArray()))))
        }
    }

    @Test fun textsWithQuotesBackslashesAndControlCharactersGoOutExactly() = runBlocking {
        val awkward = "a \"quoted\" \\ slash\ttab\r\nnext\u000Cpage\u0001end"
        val keys = KeyMux { bind("llm.first.key", TestKeySource(value = "one")) }
        val mux = ModelMux(keys) { model("first/model", caps = _s["embed"], provider = "first", baseUrl = "https://first.invalid/v1") }
        val transport = Recording()
        val htx = openHtxElement(routeService = transport)
        val reactor = MuxReactorElement(parentJob = coroutineContext[Job])
        try {
            withContext(reactor + htx) { mux.embed("first/model", s_[awkward, "plain"]) }
            val sent = transport.bodies.single()
            assertTrue(sent.none { it.code < 0x20 }, "a raw control character in a JSON string is not JSON")
            assertEquals(listOf(awkward, "plain"), (reifyStrict(sent) as Map<*, *>)["input"])
        } finally {
            reactor.close()
            htx.close()
        }
    }
}
