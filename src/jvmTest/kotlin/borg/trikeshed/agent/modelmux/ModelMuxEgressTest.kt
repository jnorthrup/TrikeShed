package borg.trikeshed.agent.modelmux

import borg.trikeshed.agent.keymux.*
import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.reactor.MuxReactorElement
import kotlinx.coroutines.*
import kotlin.test.*

/** Under airgap a card the operator declared his own host reaches only a destination the egress allowlist names: the declaration is not the permission. */
class ModelMuxEgressTest {
    private class Counting : HtxRouteService {
        var asked = 0
        override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
            asked++
            return HtxExchangeResult(state.copy(lifecycle = HtxExchangeLifecycle.RESPONDED, request = request,
                response = HtxResponse(status = 200, body = ByteSeries("""{"data":[{"embedding":[0.1]}]}""".encodeToByteArray()))))
        }
    }

    private fun declared(baseUrl: String) = ModelMux(KeyMux { bind("llm.first.key", TestKeySource(value = "one")) }) {
        model("first/model", caps = _s["embed"], provider = "first", baseUrl = baseUrl, providerOnly = true, airgapHost = true)
    }

    @Test fun aDeclaredCardIsRefusedWhereTheAllowlistDoesNotNameItsHost() = runBlocking {
        val transport = Counting()
        val htx = openHtxElement(routeService = transport)
        val reactor = MuxReactorElement(parentJob = coroutineContext[Job])
        try {
            withContext(reactor + htx + Airgap()) {
                assertFailsWith<Airgap.Rejection> { declared("http://203.0.113.9:8089/v1").embed("first/model", s_["a"]) }
                assertEquals(0, transport.asked, "nothing was sent to the host the allowlist does not name")
                assertEquals(1, declared("http://127.0.0.1:8089/v1").embed("first/model", s_["a"]).size)
                assertEquals(1, transport.asked)
            }
        } finally {
            reactor.close()
            htx.close()
        }
    }
}
