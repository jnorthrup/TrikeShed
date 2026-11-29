package borg.trikeshed.narsese

import borg.trikeshed.graal.ConfixBlackboard
import borg.trikeshed.lib.*
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.userspace.nio.channels.spi.JvmProcessOperations
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class JevaKaliWireTest {
    lateinit var directory: Path
    @BeforeTest fun home() { directory = Files.createTempDirectory("kali-wire") }

    private val sha = "ca52d054c4a7d116b836bd42d85d0ee0e321da6d4732a45317084f0e08e46308"
    private val kaliQuestion = mapOf("q" to Jev.noul("Is it so?"))
    private var kaliCalls = 0
    private var kaliUp = true
    private var clock = 0L

    private fun mlxWorker(): String = directory.resolve("worker.sh").also {
        Files.writeString(it, """#!/bin/sh
            |IFS= read -r init || exit 1
            |echo started >> "${directory.resolve("worker.started")}"
            |printf '%s\n' '{"available":true,"loaded":true,"model_identity":"mlx-fixture","runtime":"kotlin","device":"mlx"}'
            |while IFS= read -r request; do
            |  case "${'$'}request" in *'"op":"status"'*) printf '%s\n' '{"available":true,"loaded":true,"model_identity":"mlx-fixture","runtime":"kotlin","device":"mlx"}'; continue;; esac
            |  printf '%s\n' '{"model":"mlx-fixture","answers":{"q":{"kind":"noul","candidate_probabilities":[0.25,0.75],"null_probability":0,"noul":0.75}},"usage":{"input_tokens":3}}'
            |done
            |""".trimMargin())
        check(it.toFile().setExecutable(true))
    }.toString()

    private fun kaliLane(transport: KaliTransport = KaliTransport { texts -> kaliCalls++; if (kaliUp) texts.map { floatArrayOf(0f) } else error("ssh: connect timed out") }): JevaKali {
        val weights = JevaKaliTest.Tensors()
        val decision = JevaDecision(JevaDecisionConfig(projectionDim = 1, numHeads = 1, ffnRatio = 0.0), weights::get, JevaMatrix(JevaKaliTest.Matrix()))
        val model = JevaModel(1, JevaPooling.LAST, decision, weights::get)
        val bare = JevaTokenizer(emptyMap(), emptySeriesOf())
        val tokenizer = JevaTokenizer((0..255).associate { bare.bytes[it].toString() to it }, emptySeriesOf())
        return JevaKali(model, tokenizer, JevaConfig(), "head-fixture", { _, _ -> throw KaliUnavailable("down") },
            transport,
            "kali-fixture", sha, now = { clock }, backoffMs = 1_000, backoffMaxMs = 4_000)
    }

    private fun CoroutineScope.nodes(kali: JevaKali?): Pair<ConstellationNodes, JevaElement> {
        val element = JevaElement(CoroutineScope(coroutineContext + JvmProcessOperations()),
            JevaConfig(model = "fixture", device = "mlx", worker = mlxWorker(), timeoutMs = 5_000), kali = kali)
        val scope = CoroutineScope(coroutineContext + JvmProcessOperations() + element)
        return ConstellationNodes(directory.toFile(), ConfixBlackboard.empty(), decisionProvider = DecisionProvider.JEVA, scope = scope) to element
    }

    private fun stores(): Map<String, List<Map<*, *>>> = File(directory.toFile(), "constellations/decisions").listFiles().orEmpty()
        .filter { it.isDirectory }.associate { dir -> dir.name to dir.listFiles { f -> f.name.endsWith(".json") }!!.map { reifyMap(it.readText()) } }

    private fun started() = File(directory.toFile(), "worker.started").takeIf { it.isFile }?.readLines()?.size ?: 0

    /** A run mixing books Kali scored with unscored ones rises to Kali; one holding a book MLX scored stays with MLX. */
    @Test fun aRunRisesToKaliUnlessAnMlxSelectionHoldsABook(): Unit = runBlocking {
        val lane = kaliLane()
        val (nodes, _) = nodes(lane)
        try {
            val books = File(directory.toFile(), "constellations/books").apply { mkdirs() }
            fun select(name: String, model: String) = File(books, "$name.decision.json").writeText(
                """{"provider":"jeva","namespace":"jeva-x","model":"$model"}""")
            assertTrue(nodes.unscored(listOf("fresh", "other")), "no selection: rises")
            select("heldByKali", lane.identity)
            assertTrue(nodes.unscored(listOf("heldByKali", "fresh")), "a Kali selection does not hold the run on the MLX worker")
            select("heldByMlx", "mlx-fixture")
            assertFalse(nodes.unscored(listOf("heldByKali", "heldByMlx", "fresh")), "an MLX selection keeps its book on MLX")
        } finally { nodes.drain() }
    }

    @Test fun switchOffAsksOnlyTheMlxWorkerUnderItsIdentity(): Unit = runBlocking {
        val (nodes, element) = nodes(null)
        try {
            val reply = nodes.asked("", mapOf("page" to "a"), kaliQuestion)
            assertEquals("mlx-fixture", reply["model"])
            val held = stores()
            assertEquals(1, held.size)
            assertTrue(held.keys.single().startsWith("jeva-"))
            assertEquals("mlx-fixture", held.values.single().single()["model"])
            assertEquals(0, kaliCalls)
        } finally { nodes.drain() }
    }

    @Test fun kaliAnswersStandUnderTheKaliIdentityAndNeverStartTheMlxWorker(): Unit = runBlocking {
        val lane = kaliLane()
        val (nodes, _) = nodes(lane)
        try {
            val reply = nodes.ingestAccess().asked("", mapOf("page" to "a"), kaliQuestion)
            assertEquals(lane.identity, reply["model"])
            val held = stores()
            assertEquals(1, held.size)
            assertEquals(lane.identity, held.values.single().single()["model"])
            assertEquals(0, started(), "MLX worker must not start for a Kali answer")
            val again = nodes.ingestAccess().asked("", mapOf("page" to "a"), kaliQuestion)
            assertEquals(0, again["asked"], "a standing Kali answer is read, not asked")
            assertEquals(1, kaliCalls)
        } finally { nodes.drain() }
    }

    @Test fun aKaliFailureIsAnsweredByMlxUnderMlxAndTheStoresStayApart(): Unit = runBlocking {
        val lane = kaliLane()
        val (nodes, _) = nodes(lane)
        try {
            kaliUp = false
            val reply = nodes.ingestAccess().asked("", mapOf("page" to "a"), kaliQuestion)
            assertEquals("mlx-fixture", reply["model"])
            assertEquals(1, kaliCalls)
            assertEquals(1, started())
            val held = stores()
            assertEquals(1, held.size, "only the MLX store holds the answer")
            assertEquals("mlx-fixture", held.values.single().single()["model"])
            // Backed off: the next ask goes straight to MLX, standing answers are MLX's.
            val next = nodes.ingestAccess().asked("", mapOf("page" to "a"), kaliQuestion)
            assertEquals("mlx-fixture", next["model"]); assertEquals(0, next["asked"]); assertEquals(1, kaliCalls)
            // Kali returns: a state MLX holds stays MLX's on the node that holds it, a new state goes to Kali.
            kaliUp = true; clock = 1_000
            val fresh = nodes.asked("", mapOf("page" to "b"), kaliQuestion)
            assertEquals("mlx-fixture", fresh["model"], "asked on the MLX-held node, no rise mid-book")
            val viaKali = nodes.ingestAccess().asked("", mapOf("page" to "c"), kaliQuestion)
            assertEquals(lane.identity, viaKali["model"])
            val held2 = stores()
            assertEquals(2, held2.size)
            assertEquals(setOf("mlx-fixture", lane.identity), held2.values.flatten().map { it["model"] }.toSet())
            for ((_, answers) in held2) assertEquals(1, answers.map { it["model"] }.toSet().size)
        } finally { nodes.drain() }
    }

    @Test fun aBookWithASelectionKeepsItsIdentityWhileKaliIsAvailable(): Unit = runBlocking {
        val lane = kaliLane()
        val (nodes, _) = nodes(lane)
        try {
            val namespace = "jeva-${Jeva.MODEL.replace('/', '-')}-0123"
            File(directory.toFile(), "constellations/books").mkdirs()
            File(directory.toFile(), "constellations/books/old.decision.json").writeText(
                """{"provider":"jeva","namespace":"$namespace","model":"mlx-fixture"}""")
            val read = nodes.forBook("old")
            assertEquals(namespace, read.decisionNamespace)
            assertNotSame(nodes, read)
            assertEquals(0, kaliCalls)
        } finally { nodes.drain() }
    }

    private fun pages(n: Int) = (0 until n).map { mapOf("page" to "page $it") }

    @Test fun asksOnKaliRunTogetherAndAnswerAsOneAtATimeDoes(): Unit = runBlocking {
        val running = java.util.concurrent.atomic.AtomicInteger(); val peak = java.util.concurrent.atomic.AtomicInteger()
        val lane = kaliLane { texts ->
            peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            try { Thread.sleep(100); texts.map { floatArrayOf(0f) } } finally { running.decrementAndGet() }
        }
        val (nodes, _) = nodes(lane)
        try {
            val serial = pages(16).take(4).map { nodes.ingestAccess().asked("", it, kaliQuestion) }
            assertEquals(1, peak.get(), "one at a time before the burst")
            val together = pages(16).map { async(Dispatchers.Default) { nodes.ingestAccess().asked("", it, kaliQuestion) } }.awaitAll()
            assertEquals(JevaKali.ASKS, peak.get(), "asks in flight together reach the server's slots")
            assertEquals(16, together.size)
            assertEquals(setOf(lane.identity), together.map { it["model"] }.toSet())
            for (i in 0 until 4) assertEquals(serial[i]["answers"], together[i]["answers"])
            assertEquals(1, together.map { it["answers"] }.toSet().size, "the fixture head answers every page alike")
            assertEquals(0, started())
            assertEquals(1, stores().size); assertEquals(16, stores().values.single().size)
        } finally { nodes.drain() }
    }

    @Test fun oneKaliFailureInFlightIsOneOutageAndEveryAskIsAnsweredOnceByMlx(): Unit = runBlocking {
        val lane = kaliLane { Thread.sleep(100); error("ssh: connect timed out") }
        val (nodes, _) = nodes(lane)
        try {
            val replies = pages(8).map { async(Dispatchers.Default) { nodes.ingestAccess().asked("", it, kaliQuestion) } }.awaitAll()
            assertEquals(setOf("mlx-fixture"), replies.map { it["model"] }.toSet())
            assertEquals(8, replies.size)
            assertEquals(1, stores().size); assertEquals(8, stores().values.single().size)
            // Eight failures of one outage back off once: 1 s, not 128 s capped at 4 s.
            assertFalse(lane.admitted()); clock = 999; assertFalse(lane.admitted()); clock = 1_000; assertTrue(lane.admitted())
        } finally { nodes.drain() }
    }

    @Test fun cancelledKaliAsksFreeTheirPlacesAndLaterAsksStillAnswer(): Unit = runBlocking {
        val lane = kaliLane { texts -> Thread.sleep(200); texts.map { floatArrayOf(0f) } }
        val (nodes, element) = nodes(lane)
        try {
            val asks = pages(12).map { launch(Dispatchers.Default) { nodes.ingestAccess().asked("", it, kaliQuestion) } }
            delay(50); asks.forEach { it.cancel() }; asks.joinAll()
            val after = withTimeout(10_000) { nodes.ingestAccess().asked("", mapOf("page" to "after"), kaliQuestion) }
            assertEquals(lane.identity, after["model"])
        } finally { nodes.drain() }
    }

    @Test fun theSwitchNamesTheShaAndRefusesWhatIsMalformed() {
        assertNull(JevaConfig.kali({ null }, { null }))
        assertNull(JevaConfig.kali({ null }, { if (it == "TRIKESHED_JEVA_KALI") "  " else null }))
        assertEquals(KaliSwitch(sha), JevaConfig.kali({ null }, { if (it == "TRIKESHED_JEVA_KALI") sha else null }))
        assertEquals(KaliSwitch(sha), JevaConfig.kali(mapOf("trikeshed.jeva.kali" to sha)::get, { null }))
        for (bad in listOf("kali", "kali:$sha", sha.take(63), sha.uppercase(), sha + "0", "${sha.take(63)}g"))
            assertFailsWith<IllegalArgumentException>(bad) { JevaConfig.kali({ null }, { if (it == "TRIKESHED_JEVA_KALI") bad else null }) }
    }

    @Test fun theHttpTransportSendsTheBearerAndReadsFlatAndNestedRows() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val seen = mutableListOf<Pair<String?, Int>>()
        server.createContext("/embedding") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            val n = (reifyMap(body)["content"] as List<*>).size
            seen += ex.requestHeaders.getFirst("Authorization") to n
            val ok = ex.requestHeaders.getFirst("Authorization") == "Bearer k"
            val reply = if (ok) (n - 1 downTo 0).joinToString(",", "[", "]") { i ->
                if (i % 2 == 0) """{"index":$i,"embedding":[[$i.5,2]]}""" else """{"index":$i,"embedding":[$i.5,2]}""" } else "{}"
            val bytes = reply.encodeToByteArray()
            ex.sendResponseHeaders(if (ok) 200 else 401, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val rows = HttpKaliTransport(url, "k").embed((0 until 10).map { "t$it" })
            assertEquals(10, rows.size)
            assertEquals(listOf(8, 2), seen.map { it.second })
            assertEquals(setOf("Bearer k"), seen.map { it.first }.toSet())
            assertContentEquals(floatArrayOf(1.5f, 2f), rows[1]); assertContentEquals(floatArrayOf(0.5f, 2f), rows[0])
            val refused = assertFailsWith<IllegalStateException> { HttpKaliTransport(url, "wrong").embed(listOf("a")) }
            assertTrue("401" in refused.message!! && "wrong" !in refused.message!!)
        } finally { server.stop(0) }
    }
}
