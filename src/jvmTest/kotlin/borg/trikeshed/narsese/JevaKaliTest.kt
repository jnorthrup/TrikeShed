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

    fun lane(host: String = "kali-fixture", transport: KaliTransport): JevaKali {
        val weights = Tensors()
        val decision = JevaDecision(JevaDecisionConfig(projectionDim = 1, numHeads = 1, ffnRatio = 0.0), weights::get, JevaMatrix(Matrix()))
        val model = JevaModel(1, JevaPooling.LAST, decision, weights::get)
        val bare = JevaTokenizer(emptyMap(), emptySeriesOf())
        val tokenizer = JevaTokenizer((0..255).associate { bare.bytes[it].toString() to it }, emptySeriesOf())
        return JevaKali(model, tokenizer, JevaConfig(), "local-identity",
            { _, _ -> localCalls++; mapOf("model" to "local-identity", "answers" to emptyMap<String, Any?>()) },
            { texts -> kaliCalls++; transport.embed(texts) }, host, "ca52d054", now = { clock }, backoffMs = 1_000, backoffMaxMs = 4_000)
    }

    fun ask(lane: JevaKali, state: String = "state") = runBlocking { lane.infer(state, questions) }

    /** A choice answer carries `choice` and `probabilities` as the MLX worker's normalized reply does; the raw distribution alone fails Jev.answerOf. */
    @Test fun aChoiceAnswerIsNormalizedLikeTheWorkers() {
        val choice: JevaQuestions = Jeva.questions(mapOf("s0" to Jev.choice("Which?", mapOf("a" to "first", "b" to "second"))))
        val lane = lane { texts -> texts.map { floatArrayOf(0f) } }
        val answer = runBlocking { lane.infer("state", choice) }
        assertEquals("kali", answer["encoder"])
        val checked = Jev.answerOf(answer["answers"] as Map<*, *>, "s0", Jev.choice("Which?", mapOf("a" to "first", "b" to "second")))
        assertTrue(checked["choice"] in setOf("a", "b"))
        assertEquals(setOf("a", "b"), (checked["probabilities"] as Map<*, *>).keys)
    }

    @Test fun everyFailureGoesToLocalOnceAndMarksKaliDown() {
        val failures = listOf<Pair<String, KaliTransport>>(
            "ssh failure" to KaliTransport { error("ssh: connect timed out") },
            "short reply" to KaliTransport { listOf(floatArrayOf(0f)) },
            "wrong width" to KaliTransport { texts -> texts.map { floatArrayOf(0f, 0f) } },
            "not finite" to KaliTransport { texts -> texts.map { floatArrayOf(Float.NaN) } },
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
        assertEquals("kali", answer["encoder"])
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
        assertEquals("kali", ask(lane)["encoder"])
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
            assertEquals("kali", lane.infer("state", questions)["encoder"])
        }
        assertEquals(1, kaliCalls)
        assertEquals("kali", runBlocking { lane("kali-open-fixture") { texts -> texts.map { floatArrayOf(0f) } }.infer("state", questions)["encoder"] })
    }
}
