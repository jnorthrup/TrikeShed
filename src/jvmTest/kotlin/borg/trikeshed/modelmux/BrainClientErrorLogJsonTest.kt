package borg.trikeshed.modelmux

import borg.trikeshed.agent.keymux.*
import borg.trikeshed.agent.modelmux.*
import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.parse.reifyStrict
import borg.trikeshed.userspace.reactor.MuxReactorElement
import kotlinx.coroutines.*
import kotlin.test.*

/** What the brain client appends to its error trail is JSON (RFC 8259) whatever text the failure carried. */
class BrainClientErrorLogJsonTest {
    @Test fun aFailureWhoseMessageHoldsControlCharactersIsLoggedAsJson() = runBlocking {
        val awkward = "boom \u001b[31mred\u001b[0m \"q\" \\ \u000C\u0001 end"
        val spec = BrainClient.EndpointSpec("hermes-go", "HERMES_CUSTOM_API_TOKENROUTER_COM_API_KEY", "https://one.invalid/v1", "nousresearch/hermes-3-llama-3.1-405b")
        val keys = KeyMux {
            bind("llm.api-tokenrouter-com.key", TestKeySource(value = "one"))
            bind("llm.default.key", TestKeySource(value = "default"))
        }
        val htx = openHtxElement(routeService = object : HtxRouteService {
            override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult = throw IllegalStateException(awkward)
        })
        val entries = mutableListOf<String>()
        val brain = BrainClient(keyMux = keys, endpointSpecs = _l[spec], errorSink = BrainErrorSink { entries += it })
        val reactor = MuxReactorElement()
        try {
            assertFailsWith<IllegalStateException> {
                withContext(htx + reactor + MuxCallContext(onFinished = { })) {
                    brain.chat(BrainChatOptions(models = s_[spec.name j spec.model]), _l["user" to "hello"])
                }
            }
        } finally {
            reactor.close()
            htx.close()
        }
        val entry = entries.first()
        assertTrue(entry.none { it.code < 0x20 }, "a raw control character in a JSON string is not JSON")
        assertContains((reifyStrict(entry) as Map<*, *>)["body"].toString(), awkward)
    }
}
