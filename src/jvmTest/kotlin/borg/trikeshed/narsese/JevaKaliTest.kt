package borg.trikeshed.narsese

import borg.trikeshed.agent.modelmux.Airgap
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.spi.EgressAllowlist
import borg.trikeshed.userspace.nio.platform.spi.MatrixSession
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class JevaKaliTest {
    class Matrix : MatrixSession {
        override val identity = "fixture"
        override fun gemm(m: Int, n: Int, k: Int, a: FloatArray, aOffset: Int, lda: Int,
                          b: FloatArray, bOffset: Int, ldb: Int, transposeB: Boolean,
                          c: FloatArray, cOffset: Int, ldc: Int) {
            for (i in 0 until m) for (j in 0 until n) {
                var sum = 0f
                for (l in 0 until k) sum += a[aOffset + i * lda + l] * (if (transposeB) b[bOffset + j * ldb + l] else b[bOffset + l * ldb + j])
                c[cOffset + i * ldc + j] = sum
            }
        }
        override fun close() {}
    }

    class Tensors : JevaTensors {
        override val mappedBytes = 0L
        override fun get(name: String): MetaSeries<Tensor, Float> =
            if (name.endsWith(".weight")) tensorOf(shapeOf(1, 1), _a[0f]) else tensorOf(shapeOf(), _a[0f])
        override fun close() {}
    }

    val questions: JevaQuestions = Jeva.questions(mapOf("q" to mapOf("type" to "noul", "instructions" to "Is it so?")))
    var localCalls = 0
    var kaliCalls = 0
    var clock = 0L

    fun lane(host: String = "kali-fixture", transport: (List<String>) -> List<FloatArray>): JevaKali {
        val weights = Tensors()
        val decision = JevaDecision(JevaDecisionConfig(projectionDim = 1, numHeads = 1, ffnRatio = 0.0), weights::get, JevaMatrix(Matrix()))
        val model = JevaModel(1, JevaPooling.LAST, decision, weights::get)
        val bare = JevaTokenizer(emptyMap(), emptySeriesOf())
        val tokenizer = JevaTokenizer((0..255).associate { bare.bytes[it].toString() to it }, emptySeriesOf())
        return JevaKali(model, tokenizer, JevaConfig(), "local-identity",
            { _, _ -> localCalls++; mapOf("model" to "local-identity", "answers" to emptyMap<String, Any?>()) },
            JevaPort.gguf("ca52d054", host) { texts -> kaliCalls++; transport(texts) }, now = { clock }, backoffMs = 1_000, backoffMaxMs = 4_000)
    }

    fun ask(lane: JevaKali, state: String = "state") = runBlocking { lane.infer(state, questions) }

    /** A choice answer carries `choice` and `probabilities` as the MLX worker's normalized reply does; the raw distribution alone fails Jev.answerOf. */
    @Test fun aChoiceAnswerIsNormalizedLikeTheWorkers() {
        val choice: JevaQuestions = Jeva.questions(mapOf("s0" to Jev.choice("Which?", mapOf("a" to "first", "b" to "second"))))
        val lane = lane { texts -> texts.map { floatArrayOf(0f) } }
        val answer = runBlocking { lane.infer("state", choice) }
        assertEquals(JevaKali.VERSION, answer["encoder"])
        val checked = Jev.answerOf(answer["answers"] as Map<*, *>, "s0", Jev.choice("Which?", mapOf("a" to "first", "b" to "second")))
        assertTrue(checked["choice"] in setOf("a", "b"))
        assertEquals(setOf("a", "b"), (checked["probabilities"] as Map<*, *>).keys)
    }

    @Test fun everyFailureGoesToLocalOnceAndMarksKaliDown() {
        val failures = listOf<Pair<String, (List<String>) -> List<FloatArray>>>(
            "ssh failure" to { _: List<String> -> error("ssh: connect timed out") },
            "short reply" to { _: List<String> -> listOf(floatArrayOf(0f)) },
            "wrong width" to { texts: List<String> -> texts.map { floatArrayOf(0f, 0f) } },
            "not finite" to { texts: List<String> -> texts.map { floatArrayOf(Float.NaN) } },
        )
        for ((name, transport) in failures) {
            localCalls = 0; kaliCalls = 0; clock = 0
            val lane = lane(transport = transport)
            val answer = ask(lane)
            assertEquals("mlx", answer["encoder"], name)
            assertEquals("local-identity", answer["model"], name)
            assertEquals(1, localCalls, name)
            assertEquals(1, kaliCalls, name)
            ask(lane)
            assertEquals(1, kaliCalls, "$name: no second Kali attempt while backed off")
            assertEquals(2, localCalls, name)
        }
    }

    @Test fun backoffGrowsAndKaliReturnsWithoutRestart() {
        var up = false
        val lane = lane { texts -> if (up) texts.map { floatArrayOf(0f) } else error("down") }
        ask(lane); assertEquals(1, kaliCalls)
        clock = 999; ask(lane); assertEquals(1, kaliCalls)
        clock = 1_000; ask(lane); assertEquals(2, kaliCalls)
        clock = 2_999; ask(lane); assertEquals(2, kaliCalls)
        clock = 3_000; ask(lane); assertEquals(3, kaliCalls)
        clock = 6_999; ask(lane); assertEquals(3, kaliCalls)
        up = true
        clock = 7_000
        val answer = ask(lane)
        assertEquals(JevaKali.VERSION, answer["encoder"])
        assertEquals(lane.identity, answer["model"])
        assertNotEquals("local-identity", lane.identity)
        assertTrue(lane.identity.contains("@${JevaKali.VERSION}:"))
        assertEquals(4, kaliCalls)
        assertEquals(6, localCalls)
        ask(lane, "another state")
        assertEquals(5, kaliCalls)
    }

    @Test fun aPromptTooLongForOneSequenceGoesLocalWithoutMarkingKaliDown() {
        val lane = lane { texts -> texts.map { floatArrayOf(0f) } }
        assertEquals("mlx", ask(lane, "x".repeat(JevaKali.SEQUENCE_TOKENS + 1_000))["encoder"])
        assertEquals(0, kaliCalls)
        assertEquals(JevaKali.VERSION, ask(lane)["encoder"])
    }

    @Test fun theGgufPortKeepsTheIdentityKaliDecisionsAreStoredUnder() {
        val lane = lane { texts -> texts.map { floatArrayOf(0f) } }
        val config = JevaConfig()
        val before = config.model + "@" + JevaKali.VERSION + ":" + borg.trikeshed.job.ContentId.of(borg.trikeshed.parse.jsonOf(mapOf(
            "encoder" to "llama-embedding gguf last-token", "gguf_sha256" to "ca52d054",
            "head" to "local-identity", "state_limit" to config.maxStateLength, "option_limit" to config.maxOptionLength,
        )).encodeToByteArray()).hex
        assertEquals(before, lane.identity)
        val mlx = JevaKali(lane.model, lane.tokenizer, config, "local-identity", lane.local,
            JevaPort.mlx("weights-fixture") { texts -> texts.map { floatArrayOf(0f) } })
        assertNotEquals(lane.identity, mlx.identity)
        assertEquals("mlx-q4-1", runBlocking { mlx.infer("state", questions) }["encoder"])
    }

    @Test fun fidelityOfTwoPortsUnderOneHead() {
        val choice: JevaQuestions = Jeva.questions(mapOf("s0" to Jev.choice("Which?", mapOf("a" to "first", "b" to "second")), "q" to Jev.noul("Is it so?")))
        val gguf = lane { texts -> texts.map { floatArrayOf(0f) } }
        val mlx = JevaKali(gguf.model, gguf.tokenizer, JevaConfig(), "local-identity", gguf.local,
            JevaPort.mlx("weights-fixture") { texts -> texts.map { floatArrayOf(0f) } })
        val agreement = runBlocking { jevaFidelity(gguf.infer("state", choice), mlx.infer("state", choice)) }
        assertEquals(mlx.identity, agreement["model"])
        assertEquals(2, agreement["asked"]); assertEquals(2, agreement["agree"]); assertEquals(0.0, agreement["difference"])
    }

    /** A port's own deadline (HTX's exchange timeout surfaces as a cancellation) is a port failure: the ask goes to MLX, the port backs off. */
    @Test fun aPortTimeoutGoesToLocalAndTheCallersCancellationStillPropagates() {
        val lane = lane { _ -> runBlocking { kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.delay(1_000) } }; emptyList() }
        assertEquals("mlx", ask(lane)["encoder"])
        assertEquals(1, localCalls); assertFalse(runBlocking { lane.admitted() })
        val base = lane { texts -> texts.map { floatArrayOf(0f) } }
        val slow = JevaKali(base.model, base.tokenizer, JevaConfig(), "local-identity", base.local,
            JevaPort.gguf("ca52d054", "kali-fixture") { texts -> kotlinx.coroutines.delay(1_000); texts.map { floatArrayOf(0f) } })
        assertFailsWith<kotlinx.coroutines.TimeoutCancellationException> {
            runBlocking { kotlinx.coroutines.withTimeout(50) { slow.infer("state", questions) } }
        }
    }

    /** The Kali lane's limit is its own (TRIKESHED_JEVA_KALI_TIMEOUT_MS), the worker's when unset; a value that is no positive number refuses. */
    @Test fun theKaliLaneLimitIsItsOwn() {
        val none: (String) -> String? = { null }
        fun env(value: String): (String) -> String? = { name -> if (name == "TRIKESHED_JEVA_KALI_TIMEOUT_MS") value else null }
        assertEquals(600_000L, JevaConfig.kaliTimeoutMs(none, none, 600_000L))
        assertEquals(14_400_000L, JevaConfig.kaliTimeoutMs(none, env("14400000"), 600_000L))
        assertEquals(7_000L, JevaConfig.kaliTimeoutMs({ name -> if (name == "trikeshed.jeva.kali_timeout_ms") "7000" else null }, env("14400000"), 600_000L))
        for (bad in s_["soon", "0", "-5"].view) assertFailsWith<IllegalArgumentException> { JevaConfig.kaliTimeoutMs(none, env(bad), 600_000L) }
    }

    @Test fun airgapAdmitsKaliOnlyForAnAllowlistedHost() {
        val host = "kali-airgap-fixture"
        val lane = lane(host) { texts -> texts.map { floatArrayOf(0f) } }
        runBlocking(Airgap(true)) {
            assertEquals("mlx", lane.infer("state", questions)["encoder"])
            assertEquals(0, kaliCalls)
            assertFalse(lane.admitted())
            EgressAllowlist.allow(host)
            assertTrue(lane.admitted())
            assertEquals(JevaKali.VERSION, lane.infer("state", questions)["encoder"])
        }
        assertEquals(1, kaliCalls)
        assertEquals(JevaKali.VERSION, runBlocking { lane("kali-open-fixture") { texts -> texts.map { floatArrayOf(0f) } }.infer("state", questions)["encoder"] })
    }
}
