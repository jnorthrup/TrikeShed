package borg.trikeshed.host

import borg.trikeshed.agent.modelmux.QuotaLegion
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModelCommandsTest {
    @Test
    fun theModelCommandAsksTheLane() = runTest {
        val host = Host()
        val lane = ModelLane(AnswerWorker("mock") { "fixed answer" })
        var askedModel: String? = null
        host.installModelCommands(lane) { l, p ->
            askedModel = p.modelId
            runBlocking { l.complete(p) }
        }
        val outcome = host.line("model hi") as HostOutcome.Command
        assertEquals(0, outcome.result.code)
        assertEquals("fixed answer", outcome.result.out)
        assertEquals("default", askedModel)
    }

    @Test
    fun anExhaustedGateRefusesBeforeTheLane() = runTest {
        val host = Host()
        var asked = false
        val gate = QuotaGate(QuotaLegion(), "k1", "anthropic") { 0L }
        gate.exhaust()
        host.installModelCommands(ModelLane(AnswerWorker("mock") { "answer" }), gate) { l, p ->
            asked = true
            runBlocking { l.complete(p) }
        }
        val outcome = host.line("model hi") as HostOutcome.Command
        assertEquals(1, outcome.result.code)
        assertEquals(false, asked)
        assertTrue(outcome.result.err.contains("quota"), outcome.result.err)
    }

    @Test
    fun anEmptyQuestionIsAUsageError() = runTest {
        val host = Host()
        host.installModelCommands(ModelLane(AnswerWorker("mock") { "never" })) { l, p -> runBlocking { l.complete(p) } }
        val outcome = host.line("model") as HostOutcome.Command
        assertEquals(2, outcome.result.code)
        assertEquals("model: what should I ask?\n", outcome.result.err)
    }
}
