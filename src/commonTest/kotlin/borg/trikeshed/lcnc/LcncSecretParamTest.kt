package borg.trikeshed.lcnc

import borg.trikeshed.agent.keymux.CouchKeyStore
import borg.trikeshed.couch.Couch
import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.graal.ConfixBlackboard
import borg.trikeshed.job.CasStore
import borg.trikeshed.lib.*
import borg.trikeshed.parse.jsonOf
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * A param its contract draws as a password (a placeholder that starts with `secret:`) is typed once and stored once, in the credential
 * store: no saved document, board entry, fact graph, observed default, observation or node output carries it. The contract of
 * `credential.enter` says the key is "stored, never shown again"; a saved panel held it, and the daemon's fact routes answered it.
 */
class LcncSecretParamTest {
    private val probe = "PROBE-KEY-ZZ-0001"
    private val other = "PROBE-KEY-ZZ-0002"

    private val entered = LcncNode("cred", "credential.enter",
        mapOf("key_type" to "probezz", "url" to "http://x.invalid", "api_type" to "openai", "key" to probe))
    private val asking = LcncNode("chat", "prompt.chat", mapOf("model" to "m", "prompt" to "hi", "key" to other))
    private val ring = LcncNode("ring", LcncContracts.SCOPE, children = _l[entered].toSeries())
    private val program = LcncProgram("probe-cred", _l[ring, asking].toSeries(), emptySeriesOf())

    private fun params(program: LcncProgram, id: String): Map<String, String> {
        fun find(nodes: Series<LcncNode>): LcncNode? {
            for (i in 0 until nodes.size) {
                if (nodes[i].id == id) return nodes[i]
                find(nodes[i].children)?.let { return it }
            }
            return null
        }
        return requireNotNull(find(program.nodes)) { "no node $id" }.params
    }

    @Test fun theSavedDocumentHoldsNoSecretAndEverythingElseOfTheNode() {
        val document = LcncProgramConfix.toJson(program)
        assertFalse(probe in document, "the key of credential.enter is in the document")
        assertFalse(other in document, "the key of prompt.chat is in the document")
        val back = LcncProgramConfix.fromJson(program.name, document)
        assertEquals(mapOf("key_type" to "probezz", "url" to "http://x.invalid", "api_type" to "openai", "key" to ""), params(back, "cred"))
        assertEquals(mapOf("model" to "m", "prompt" to "hi", "key" to ""), params(back, "chat"))
    }

    @Test fun aParamNoContractCallsSecretIsKept() {
        val plain = LcncNode("n", "note", mapOf("text" to "key $probe"))
        assertEquals(plain.params, plain.publicParams)
        assertTrue(probe in LcncProgramConfix.toJson(LcncProgram("p", _l[plain].toSeries(), emptySeriesOf())))
    }

    @Test fun theBoardEntryOfAPublishedProgramHoldsNoSecret() = runTest {
        val board = ConfixBlackboard.empty()
        val publisher = LcncPublisher(board, { emptyMap() }, null)
        publisher.publishProgram(program.name, program)
        assertFalse(probe in jsonOf(board.snapshot().values), "the key of credential.enter is on the board")
        assertFalse(other in jsonOf(board.snapshot().values), "the key of prompt.chat is on the board")
        assertFalse(probe in publisher.boardDocumentJson(program.name).orEmpty())
    }

    @Test fun theFactGraphOfAProgramHoldsNoSecret() {
        val turtle = LcncRdf.turtle(LcncRdf.graph(program))
        assertFalse(probe in turtle)
        assertFalse(other in turtle)
        assertTrue("probezz" in turtle, "the rest of the node is still a fact")
    }

    @Test fun anObservedDefaultIsNeverASecret() {
        val fills = LcncMating.paramFills("credential.enter", listOf(program))
        assertTrue(fills.none { it.value == probe }, "the corpus's key is offered as the default of a new node")
        assertEquals("probezz", fills.first { it.param == "key_type" }.value)
    }

    @Test fun credentialEnterStoresTheKeyAndDoesNotEchoIt() = runTest {
        val store = CouchKeyStore(Couch("credentials", CouchStoreFactory.inMemory(), CasStore.inMemory()))
        val output = BrainMuxNodes.registry(credStore = store).getValue("credential.enter").execute(entered, emptyMap())
        assertEquals(probe, store.readCredential("probezz")?.get("key"), "the key is stored")
        assertFalse(probe in jsonOf(output), "the node's output carries the key")
        val credential = output["credential"] as Map<*, *>
        assertEquals(listOf("probezz", "http://x.invalid", "openai"), listOf(credential["key_type"], credential["manualUrl"], credential["api_type"]))
    }

    /** A program run by name reaches the node with the key blank (the document holds none): what was stored must stay. */
    @Test fun aRunByNameWithTheKeyBlankLeavesWhatWasStored() = runTest {
        val store = CouchKeyStore(Couch("credentials", CouchStoreFactory.inMemory(), CasStore.inMemory()))
        val registry = BrainMuxNodes.registry(credStore = store)
        registry.getValue("credential.enter").execute(entered, emptyMap())
        val saved = LcncProgramConfix.fromJson("p", LcncProgramConfix.toJson(LcncProgram("p", _l[entered].toSeries(), emptySeriesOf())))
        assertEquals("", saved.nodes[0].params["key"], "the saved node holds a key")
        val output = registry.getValue("credential.enter").execute(saved.nodes[0], emptyMap())
        assertEquals(probe, store.readCredential("probezz")?.get("key"), "a blank key overwrote the stored one")
        assertEquals("probezz", (output["credential"] as Map<*, *>)["key_type"])
    }
}
