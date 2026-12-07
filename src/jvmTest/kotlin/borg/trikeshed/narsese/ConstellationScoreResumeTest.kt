package borg.trikeshed.narsese

import borg.trikeshed.cas.SectionShelf
import borg.trikeshed.graal.ConfixBlackboard
import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.userspace.nio.channels.spi.JvmProcessOperations
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

/** A book scored through a Jeva worker that fails part way resumes from its stage, and keeps each namespace's stage apart. */
class ConstellationScoreResumeTest {
    private val directory: Path = Files.createTempDirectory("score-resume")

    private val sections = 6
    private val book = "resume.pdf"

    /** Answers every question noul 0.75; once [fail] exists, every request after the first [after] is an error. */
    private fun worker(name: String, after: Int, fail: File, model: String = "fixture"): String = directory.resolve("$name.py").also {
        Files.writeString(it, """#!/opt/homebrew/bin/python3.12
import json, sys
n = 0
sys.stdin.readline()
print(json.dumps({"available": True, "loaded": True, "model_identity": "$model", "runtime": "kotlin", "device": "mlx"}), flush=True)
for line in sys.stdin:
    r = json.loads(line)
    if r.get("op") == "status":
        print(json.dumps({"available": True, "loaded": True, "model_identity": "$model", "runtime": "kotlin", "device": "mlx"}), flush=True)
        continue
    n += 1
    if n > $after and ${'$'}FAIL:
        print(json.dumps({"error": "worker power loss"}), flush=True)
        continue
    print(json.dumps({"model": "$model", "usage": {"input_tokens": 10}, "answers": {q: {"kind": "noul", "candidate_probabilities": [0.25, 0.75], "null_probability": 0, "noul": 0.75} for q in r["questions"]}}), flush=True)
""".replace("${'$'}FAIL", "__import__('os').path.exists(${jsonOf(fail.path)})"))
        check(it.toFile().setExecutable(true))
    }.toString()

    private fun home(name: String, book: String = this.book, sections: Int = this.sections, says: String = "states a distinct thing"): File = directory.resolve(name).toFile().also { h ->
        val books = File(h, "constellations/books").apply { mkdirs() }
        Files.writeString(File(books, "$book.json").toPath(), jsonOf(mapOf("name" to book, "work" to "synthetic", "date" to "2026",
            "headings" to (0 until sections).map { "h$it" }, "statements" to emptyList<Any>(), "support" to emptyList<Any>(),
            "facts" to emptyList<String>(), "sections" to (0 until sections).map { "urn:sha256:$it" })))
        Files.writeString(File(books, "$book.sections.jsonl").toPath(), (0 until sections).joinToString("\n") { jsonOf("section $it $says") } + "\n")
        for (k in 0 until sections) {
            val readings = File(books, "$book.readings").apply { mkdirs() }
            Files.writeString(File(readings, "$k.json").toPath(), jsonOf(listOf(mapOf("text" to "section $k $says",
                "statements" to emptyList<Any>(), "entities" to emptyMap<String, Any>(), "concepts" to emptyList<Any>()))))
        }
    }

    private suspend fun scoring(h: File, executable: String, model: String = "fixture", run: suspend (ConstellationNodes) -> Unit): String {
        val lane = JevaElement(CoroutineScope(currentCoroutineContext() + JvmProcessOperations()),
            JevaConfig(model = model, device = "mlx", worker = executable, timeoutMs = 20_000))
        val nodes = ConstellationNodes(h, ConfixBlackboard(), decisionProvider = DecisionProvider.JEVA, scope = CoroutineScope(currentCoroutineContext() + lane))
        try { run(nodes) } finally { nodes.drain(); runCatching { lane.drain() } }
        return nodes.decisionNamespace
    }

    private fun stages(h: File) = File(h, "constellations").listFiles { f -> f.isDirectory && f.name.startsWith(".$book.") }.orEmpty().sortedBy { it.name }
    /** The namespace a stage or table directory is named for: the scoring node takes the identity the worker reports, not the one it was built with. */
    private fun namespaces(h: File) = stages(h).map { it.name.removePrefix(".$book.").substringBeforeLast('.') }
    /** The published tables, section by section: each provider's shelf is a pack beside the book, or a directory while it is loose. */
    private fun tables(h: File) = File(h, "constellations/books").listFiles { f -> f.name.startsWith("$book.") && f.name != "$book.readings" && f.name != "$book.readings.zst" && (f.isDirectory || f.name.endsWith(SectionShelf.PACK)) }.orEmpty()
        .map { it.path.removeSuffix(SectionShelf.PACK) }.distinct()
        .flatMap { d -> SectionShelf(JvmFileOperations(), d).let { shelf -> shelf.ordinals().map { k -> k to shelf.read(k)!!.decodeToString() } } }
        .sortedBy { it.first }.map { it.second }
    /** What the section's table says apart from what it cost to ask. */
    private fun judged(table: String) = reifyMap(table).filterKeys { it !in setOf("asked", "requests", "tokens") }

    @Test fun aFailedScoreKeepsItsStageAndTheNextResumesFromIt(): Unit = runBlocking {
        val none = File(directory.toFile(), "never")
        val fail = File(directory.toFile(), "fail")
        val whole = home("whole"); val cut = home("cut")
        scoring(whole, worker("whole", 1000, none)) { it.score("k", listOf(book)) }
        assertEquals(emptyList(), stages(whole), "a score that succeeds leaves no stage")
        val uninterrupted = tables(whole)
        assertEquals(sections, uninterrupted.size)

        // The first score ends in the worker's power loss and its lane is gone with it, as the daemon is after a restart.
        fail.writeText("")
        val cutWorker = worker("cut", 3, fail)
        var staged = emptyList<File>()
        scoring(cut, cutWorker) { nodes ->
            assertFails { nodes.score("k", listOf(book)) }
            staged = stages(cut).single().listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
            assertTrue(staged.size in 1 until sections, "the failure keeps what was staged: ${staged.size}")
            assertEquals(staged.size, nodes.scoring().single()["tabled"], "progress counts sections staged, not published")
            assertEquals(0, tables(cut).size, "nothing is published by a failed score")
        }
        val kept = staged.associate { it.name to it.readText() }
        fail.delete()
        scoring(cut, cutWorker) { nodes ->
            nodes.score("k", listOf(book))
            assertEquals(emptyList(), stages(cut), "the stage is gone once the tables are published")
            assertEquals(sections, nodes.scoring().single()["tabled"]); assertEquals(staged.size, nodes.scoring().single()["resumed"])
            val resumed = tables(cut)
            val shelves = File(cut, "constellations/books").listFiles { f -> f.name.startsWith("$book.") && f.name != "$book.readings" && f.name != "$book.readings.zst" }.orEmpty()
            assertTrue(shelves.none { it.isDirectory } && shelves.any { it.name.endsWith(SectionShelf.PACK) }, "the published tables are one pack per provider, no loose directory: ${shelves.map { it.name }}")
            for ((n, text) in kept) assertEquals(text, resumed[n.removeSuffix(".json").toInt()], "staged section $n is published as staged")
            assertEquals(uninterrupted.map(::judged), resumed.map(::judged), "the resumed book is judged as the uninterrupted one")
        }
    }

    @Test fun anotherNamespaceStagesApartAndSectionsOfAnotherSignatureAreStale(): Unit = runBlocking {
        val fail = File(directory.toFile(), "fail").apply { writeText("") }
        val h = home("two")
        val aWorker = worker("a", 2, fail, "model-a")
        scoring(h, aWorker, "model-a") { assertFails { it.score("k", listOf(book)) } }
        val a = stages(h).single(); val a1 = namespaces(h).single()
        scoring(h, worker("b", 2, fail, "model-b"), "model-b") { assertFails { it.score("k", listOf(book)) } }
        val b1 = namespaces(h).single { it != a1 }
        assertEquals(2, stages(h).size, "each namespace has its own stage")
        assertNotEquals(a1, b1)
        // The stage is a dot directory in the constellations root: no lister of membership takes it for a book or a constellation.
        File(h, "constellations/c.members").writeText("$book\n")
        fail.delete()
        scoring(h, aWorker, "model-a") { nodes ->
            assertEquals("c", nodes.constellationOf(book)); assertEquals(listOf(book), nodes.members("c"))
            assertEquals(listOf("c.members"), nodes.root.listFiles { f -> f.isFile && f.name.endsWith(".members") }.orEmpty().map { it.name })
            // The book's sections change: its ns-a stage is stale and is removed, ns-b's is another model's and stays.
            File(h, "constellations/books/$book.sections.jsonl").appendText("")
            File(h, "constellations/books/$book.sections.jsonl").setLastModified(1_000_000L)
            nodes.score("k", listOf(book))
        }
        assertEquals(listOf(true), stages(h).map { it.name.startsWith(".$book.$b1.") }, "a's stale stage went, b's stayed: ${stages(h).map { it.name }}")
        assertFalse(a.exists())
    }

    @Test fun aBookThatFailsDoesNotEndTheRunOfTheBooksAfterIt(): Unit = runBlocking {
        val none = File(directory.toFile(), "never")
        val h = home("run", "bad.pdf", 2)
        home("run", "good.pdf", 4)
        // bad.pdf names three sections and its sections file holds two: the run's own count check fails it, and only it.
        val badJson = File(h, "constellations/books/bad.pdf.json")
        badJson.writeText(jsonOf(reifyMap(badJson.readText()) + mapOf("headings" to listOf("h0", "h1", "h2"), "sections" to (0 until 3).map { "urn:sha256:$it" })))
        var failure: Throwable? = null
        scoring(h, worker("run", 1000, none)) { nodes ->
            failure = runCatching { nodes.score("k", listOf("bad.pdf", "good.pdf")) }.exceptionOrNull()
            val rows = nodes.scoring().associateBy { it["book"] }
            assertEquals(4, rows.getValue("good.pdf")["tabled"], "the book after the failed one is scored: ${rows.getValue("good.pdf")} / ${failure?.message}")
            assertNotNull(rows.getValue("bad.pdf")["error"], "the failed book says why")
        }
        assertNotNull(failure, "the run still reports its first failure")
        assertTrue(File(h, "constellations/books/good.pdf.decision.json").isFile)
        assertFalse(File(h, "constellations/books/bad.pdf.decision.json").isFile)
    }
}
