package borg.trikeshed.forge.server

import borg.trikeshed.common.File as MemoryFile
import borg.trikeshed.cursor.BudgetCoord
import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.memory.BeliefRender
import borg.trikeshed.memory.HermesMemoryFiles
import borg.trikeshed.narsese.*
import kotlinx.coroutines.*
import kotlin.test.*

/**
 * `GET /api/beliefs/render` writes MEMORY.md over what the operator put there. The loop its class comment draws is
 * "render, user edit, re-ingest, revise": an edit made after the last render has to reach the bag before the file is written again,
 * or the render erases it (a 78-byte entry typed into the file was 0 bytes after one GET, reproduced by gaps-serve on a scratch daemon;
 * `ingestUserEdits` ran once, at boot).
 */
class BeliefRenderRouteTest {
    private val evaluator = ContentId.of("synthetic-memory-evaluator".encodeToByteArray())
    private val kept = "Keep the exact synthetic passage."
    private val typed = "Typed by the operator after the last render."

    private fun runWire(body: suspend (BeliefBagElement, BeliefWire, MemoryFile) -> Unit): Unit = runBlocking {
        withTimeout(20_000) {
            val directory = java.nio.file.Files.createTempDirectory("beliefs-render-route-")
            val root = MemoryFile(directory.toString())
            val bag = BeliefBagElement(cas = CasStore.inMemory(), parentJob = currentCoroutineContext()[Job]); bag.open()
            val review = TurnReviewElement(bag); review.open()
            try {
                val files = HermesMemoryFiles(bag, root, evaluator)
                val source = ContentId.of(kept.encodeToByteArray())
                val angular = HermesMemoryFiles.entryAngular(kept)
                bag.submit(BeliefIntake.Mint(SemanticSignal(angular, EvidenceCoord(1, 0), RelationKind.MATCH, source.value, provenanceCid = evaluator.value),
                    BudgetCoord(.8f, .6f, .5f), source, EvidenceBasis.of(source)))
                files.gloss(angular, kept)
                body(bag, BeliefWire(bag, review, files), root)
            } finally {
                review.drain(); bag.drain()
                assertTrue(bag.worker?.isCompleted == true && bag.supervisor.isCompleted)
                directory.toFile().deleteRecursively()
            }
        }
    }

    private suspend fun render(wire: BeliefWire): String = assertNotNull(wire.route("GET", "/api/beliefs/render", "", null)).let { response ->
        assertEquals(200, response.status)
        response.body
    }

    @Test fun anEntryTypedAfterTheLastRenderSurvivesTheNextOne() = runWire { _, wire, root ->
        assertEquals(kept, render(wire))
        val file = root.resolve("MEMORY.md")
        file.writeText(file.readText() + BeliefRender.DELIM + typed)
        val second = render(wire)
        assertEquals(setOf(kept, typed), BeliefRender.entriesOf(second).toSet(), "the response")
        assertEquals(setOf(kept, typed), BeliefRender.entriesOf(file.readText()).toSet(), "the file")
        assertEquals(second, render(wire), "a render with nothing new is the same bytes")
    }

    @Test fun anEntryDeletedAfterTheLastRenderStaysDeleted() = runWire { _, wire, root ->
        assertEquals(kept, render(wire))
        val file = root.resolve("MEMORY.md")
        file.writeText("")
        assertEquals("", render(wire), "the response")
        assertEquals("", file.readText(), "the file")
    }
}
