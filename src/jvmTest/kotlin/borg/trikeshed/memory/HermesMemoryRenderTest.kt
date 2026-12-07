package borg.trikeshed.memory

import borg.trikeshed.common.File as MemoryFile
import borg.trikeshed.cursor.BudgetCoord
import borg.trikeshed.job.*
import borg.trikeshed.narsese.*
import kotlinx.coroutines.*
import kotlin.test.*

/**
 * The file the operator edits against the file the bag renders: a render writes MEMORY.md, so what was typed into it since the last render
 * has to reach the bag before the render replaces it. The daemon ingests once at boot and renders on every `GET /api/beliefs/render`, so the
 * sequences here are the ones it runs: edit, then render with no ingest between; delete, then render; ingest, then render.
 */
class HermesMemoryRenderTest {
    private val evaluator = ContentId.of("synthetic-memory-evaluator".encodeToByteArray())
    private val first = "Keep the exact synthetic passage."
    private val typed = "The operator typed this one after the render."

    private fun withMemory(block: suspend (bag: BeliefBagElement, root: MemoryFile, memory: HermesMemoryFiles) -> Unit) = runBlocking {
        withTimeout(10_000) {
            val directory = java.nio.file.Files.createTempDirectory("nars-memory-render-")
            val root = MemoryFile(directory.toString())
            val bag = BeliefBagElement(cas = CasStore.inMemory(), parentJob = currentCoroutineContext()[Job])
            bag.open()
            try {
                block(bag, root, HermesMemoryFiles(bag, root, evaluator))
            } finally {
                bag.drain()
                assertTrue(bag.worker?.isCompleted == true && bag.supervisor.isCompleted)
                directory.toFile().deleteRecursively()
            }
        }
    }

    /** An entry the bag holds with its gloss, as a session's own beliefs are; returns its angular coordinate. */
    private suspend fun held(bag: BeliefBagElement, memory: HermesMemoryFiles, entry: String): Long {
        val angular = HermesMemoryFiles.entryAngular(entry)
        val source = ContentId.of(entry.encodeToByteArray())
        bag.submit(BeliefIntake.Mint(
            SemanticSignal(angular, EvidenceCoord(1, 0), RelationKind.MATCH, source.value, provenanceCid = evaluator.value),
            BudgetCoord(.8f, .6f, .5f), source, EvidenceBasis.of(source),
        ))
        memory.gloss(angular, entry)
        return angular
    }

    @Test fun anEntryTypedAfterTheLastRenderReachesTheBagAndTheNextRender() = withMemory { bag, root, memory ->
        held(bag, memory, first)
        assertEquals(first, memory.renderTo().text)
        val file = root.resolve("MEMORY.md")
        file.writeText(first + BeliefRender.DELIM + typed)
        val rendered = memory.renderTo()
        val evidence = requireNotNull(bag.signalOf(HermesMemoryFiles.entryAngular(typed))) { "the typed entry reached the bag" }.evidence
        assertEquals(Nal.USER_UNIT, evidence.positive, "one user observation, counted once")
        assertEquals(0L, evidence.negative)
        assertEquals(listOf(first, typed).sorted(), BeliefRender.entriesOf(rendered.text).sorted())
        assertEquals(rendered.text, file.readText(), "the file is the render")
        assertEquals(rendered.cid, memory.renderTo().cid, "an unchanged file and bag render the same bytes")
        assertEquals(Nal.USER_UNIT, requireNotNull(bag.signalOf(HermesMemoryFiles.entryAngular(typed))).evidence.positive, "a second render does not count the edit again")
    }

    @Test fun anEntryDeletedAfterTheLastRenderStaysOutOfTheNextRender() = withMemory { bag, root, memory ->
        val angular = held(bag, memory, first)
        assertEquals(first, memory.renderTo().text)
        val before = SignalCodec.encode(requireNotNull(bag.signalOf(angular)))
        root.resolve("MEMORY.md").writeText("")
        assertEquals("", memory.renderTo().text, "a deleted entry is not rendered back")
        assertEquals("", root.resolve("MEMORY.md").readText())
        assertEquals(BudgetCoord.zero(), bag.budgetOf(angular), "deleting is an attention change")
        assertContentEquals(before, SignalCodec.encode(requireNotNull(bag.signalOf(angular))), "and no observation of the world")
    }

    @Test fun aFileTheDaemonNeverRenderedSurvivesItsFirstRender() = withMemory { bag, root, memory ->
        root.resolve("MEMORY.md").writeText(first + BeliefRender.DELIM + typed)
        val rendered = memory.renderTo()
        assertEquals(listOf(first, typed).sorted(), BeliefRender.entriesOf(rendered.text).sorted(), "with no stamp yet, the file is still the operator's")
        for (entry in listOf(first, typed))
            assertEquals(Nal.USER_UNIT, requireNotNull(bag.signalOf(HermesMemoryFiles.entryAngular(entry))) { entry }.evidence.positive)
    }

    @Test fun theRenderIngestsTheFileItIsRenderingNotTheDefaultOne() = withMemory { bag, root, memory ->
        root.resolve("MEMORY.md").writeText("A line of the default file that is not this render's.")
        root.resolve("OTHER.md").writeText(typed)
        val rendered = memory.renderTo("OTHER.md")
        assertEquals(listOf(typed), BeliefRender.entriesOf(rendered.text))
        assertEquals(typed, root.resolve("OTHER.md").readText())
        assertNull(bag.signalOf(HermesMemoryFiles.entryAngular("A line of the default file that is not this render's.")), "the other file was not read")
    }

    @Test fun anEditIngestedAtSessionStartIsNotCountedAgainByTheRenderThatFollows() = withMemory { bag, root, memory ->
        held(bag, memory, first)
        memory.renderTo()
        root.resolve("MEMORY.md").writeText(first + BeliefRender.DELIM + typed)
        assertEquals(1, memory.ingestUserEdits())
        val angular = HermesMemoryFiles.entryAngular(typed)
        assertEquals(Nal.USER_UNIT, requireNotNull(bag.signalOf(angular)).evidence.positive)
        val rendered = memory.renderTo()
        assertEquals(Nal.USER_UNIT, requireNotNull(bag.signalOf(angular)).evidence.positive, "the render's own ingest of the same edit adds no evidence")
        assertEquals(listOf(first, typed).sorted(), BeliefRender.entriesOf(rendered.text).sorted())
    }
}
