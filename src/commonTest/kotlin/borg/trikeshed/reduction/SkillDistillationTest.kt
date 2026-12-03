package borg.trikeshed.reduction

import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.kanban.SessionCause
import borg.trikeshed.lib.*
import borg.trikeshed.memory.MemoryStore
import borg.trikeshed.memory.content
import borg.trikeshed.memory.description
import borg.trikeshed.memory.memoryFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The trajectory-to-skill distillation of `SkillDistillation.kt` against the protocol its header describes (paper section 2.3): a successful
 * attempt creates or extends a skill, a failed one only adds a warning note to a file of its own, an ambiguous one writes nothing, and a
 * retrieval for task i must see no entry from task i or later (the leak-free guard, over the sequence the store files each write at).
 */
class SkillDistillationTest {
    private val noCauses: Series<SessionCause> = emptyList<SessionCause>().toSeries()

    private fun newCas() = CasStore.inMemory()
    private fun newStore(cas: CasStore = newCas()) = MemoryStore(cas, CouchStoreFactory.casBacked(cas))
    private fun verdict(outcome: TrajectoryOutcome, fingerprint: String = "fp", attempts: Int = 1, frozen: Boolean = false) =
        TrajectoryVerdict(fingerprint, attempts, outcome, frozen, depsSatisfied = true)

    private fun text(store: MemoryStore, path: String): String? = store.get(path)?.content?.decodeToString()
    private fun steps(markdown: String): List<String> = markdown.lines().filter { Regex("""\d+\. .*""").matches(it) }.map { it.substringAfter(". ") }
    private fun sequenceOf(store: MemoryStore, path: String): Long? = store.couch.get(path)?.fields?.find { it.name == "sequence" }?.value?.toString()?.toLongOrNull()
    private fun fieldOf(store: MemoryStore, path: String, name: String): String? = store.couch.get(path)?.fields?.find { it.name == name }?.value?.toString()

    @Test
    fun theGateOfAVerdictIsReadFromItsOutcome() {
        assertEquals(OutcomeGate.Successful, OutcomeGate.fromVerdict(verdict(TrajectoryOutcome.Landed)))
        assertEquals(OutcomeGate.Ambiguous, OutcomeGate.fromVerdict(verdict(TrajectoryOutcome.NoPatch, attempts = 2)))
        assertEquals(OutcomeGate.Failed("frozen after 3 attempts: no patch"), OutcomeGate.fromVerdict(verdict(TrajectoryOutcome.NoPatch, attempts = 3, frozen = true)))
        assertEquals(OutcomeGate.Failed("deletion-dominant: src/a.kt"), OutcomeGate.fromVerdict(verdict(TrajectoryOutcome.DeletionDominant("src/a.kt"))))
        assertEquals(OutcomeGate.Failed("stub: no-op"), OutcomeGate.fromVerdict(verdict(TrajectoryOutcome.Stub("no-op"))))
        assertEquals(OutcomeGate.Failed("gate red: a; b"), OutcomeGate.fromVerdict(verdict(TrajectoryOutcome.GateRed(listOf("a", "b")))))
    }

    @Test
    fun aSkillFileIsMarkdownWithTheFrontmatterOfThePaper() {
        val skill = SkillFile("build", listOf("one", "two"), emptyList(), OutcomeGate.Successful, "fp1", "sess")
        assertEquals(
            "---\nname: build\ndescription: build procedure\nmetadata:\n  type: skill\n  gate: successful\n  fingerprint: fp1\n  source: sess\n---\n\n# Procedure\n1. one\n2. two\n",
            skill.toMarkdown("/memories/skills/build.md"),
        )
        val note = SkillFile("build", emptyList(), listOf("w1", "w2"), OutcomeGate.Failed("why"), "fp2", null)
        assertEquals(
            "---\nname: build-warnings\ndescription: build procedure with warnings\nmetadata:\n  type: skill\n  gate: failed\n  fingerprint: fp2\n---\n\n# Procedure\n(no steps recorded)\n\n# Warnings\n- w1\n- w2\n",
            note.toMarkdown("/memories/skills/build-warnings.md"),
        )
        assertTrue("  gate: ambiguous\n" in SkillFile("g", emptyList(), emptyList(), OutcomeGate.Ambiguous, "f", null).toMarkdown("/x/g.md"))
    }

    @Test
    fun aSuccessfulAttemptWritesTheSkillAndAnswersTheContentIdOfWhatItWrote() {
        val store = newStore()
        val cid = distillAttempt(store, verdict(TrajectoryOutcome.Landed, "fpA", 2), noCauses, "build", sessionId = "sess-1")
        val written = store.get("/memories/skills/build.md")!!
        assertEquals(ContentId.of(written.content).value, cid)
        assertEquals(listOf("Attempt fpA succeeded after 2 attempts."), steps(written.content.decodeToString()))
        assertTrue("  source: sess-1\n" in written.content.decodeToString())
        assertEquals("build procedure", written.description)
        assertEquals("skill", fieldOf(store, "/memories/skills/build.md", "kind"))
        assertEquals("distiller", fieldOf(store, "/memories/skills/build.md", "agentId"), "the default writer")
        distillAttempt(store, verdict(TrajectoryOutcome.Landed, "fpB"), noCauses, "other", agentId = "agent-7")
        assertEquals("agent-7", fieldOf(store, "/memories/skills/other.md", "agentId"), "the writer it was given")
    }

    @Test
    fun aSecondSuccessExtendsTheSkillWithItsStepAfterTheStepsItHad() {
        val store = newStore()
        distillAttempt(store, verdict(TrajectoryOutcome.Landed, "fpA", 2), noCauses, "build")
        distillAttempt(store, verdict(TrajectoryOutcome.Landed, "fpB", 3), noCauses, "build")
        distillAttempt(store, verdict(TrajectoryOutcome.Landed, "fpC", 1), noCauses, "build")
        assertEquals(
            listOf("Attempt fpA succeeded after 2 attempts.", "Attempt fpB succeeded after 3 attempts.", "Attempt fpC succeeded after 1 attempts."),
            steps(text(store, "/memories/skills/build.md")!!),
        )
        assertTrue("  fingerprint: fpC\n" in text(store, "/memories/skills/build.md")!!, "the front matter names the latest attempt")
    }

    @Test
    fun aFailedAttemptWritesOnlyAWarningNoteAndNeverTouchesTheSkill() {
        val store = newStore()
        distillAttempt(store, verdict(TrajectoryOutcome.Landed, "fpA", 1), noCauses, "build")
        val skillBefore = text(store, "/memories/skills/build.md")
        distillAttempt(store, verdict(TrajectoryOutcome.GateRed(listOf("a", "b")), "fpC", 4), noCauses, "build")
        val cid = distillAttempt(store, verdict(TrajectoryOutcome.Stub("no-op"), "fpD", 1), noCauses, "build")
        assertEquals(skillBefore, text(store, "/memories/skills/build.md"), "the positive procedure is as it was")
        val note = text(store, "/memories/skills/build-warnings.md")!!
        assertEquals(ContentId.of(store.get("/memories/skills/build-warnings.md")!!.content).value, cid, "the content id of the note it wrote")
        val warnings = note.lines().filter { it.startsWith("- ") }.map { it.removePrefix("- ") }
        assertEquals(listOf("[fpC] gate red: a; b after 4 attempts", "[fpD] stub: no-op after 1 attempts"), warnings, "in the order they came")
        assertEquals(emptyList(), steps(note), "a warning note has no procedure")
        assertEquals("note", fieldOf(store, "/memories/skills/build-warnings.md", "kind"))
    }

    @Test
    fun anAmbiguousAttemptWritesNothingAndAnswersNull() {
        val store = newStore()
        assertNull(distillAttempt(store, verdict(TrajectoryOutcome.NoPatch, "fp", 2), noCauses, "build"))
        assertEquals(0, store.listPaths().size)
        distillAttempt(store, verdict(TrajectoryOutcome.Landed), noCauses, "build")
        assertNull(distillAttempt(store, verdict(TrajectoryOutcome.NoPatch), noCauses, "build"))
        assertEquals(1, store.listPaths().size)
    }

    @Test
    fun eachGoalFamilyHasASkillAndANoteOfItsOwn() {
        val store = newStore()
        distillAttempt(store, verdict(TrajectoryOutcome.Landed, "fpA"), noCauses, "build")
        distillAttempt(store, verdict(TrajectoryOutcome.Landed, "fpB"), noCauses, "deploy")
        distillAttempt(store, verdict(TrajectoryOutcome.Stub("no-op"), "fpC"), noCauses, "deploy")
        val paths = store.listPaths().let { s -> (0 until s.size).map { s[it] } }.toSet()
        assertEquals(setOf("/memories/skills/build.md", "/memories/skills/deploy.md", "/memories/skills/deploy-warnings.md"), paths)
        assertEquals(listOf("Attempt fpA succeeded after 1 attempts."), steps(text(store, "/memories/skills/build.md")!!))
        assertEquals(listOf("Attempt fpB succeeded after 1 attempts."), steps(text(store, "/memories/skills/deploy.md")!!))
    }

    @Test
    fun aTrajectoryIsRenderedAsItsHeaderAndItsCausesInOrder() {
        val causes = listOf<SessionCause>(
            SessionCause.DrainApplied("abc", 0, 1L), SessionCause.DrainFailed("no patch", 2L), SessionCause.SessionFailed("boom", 3L),
            SessionCause.PatchArrived(10L, 4L), SessionCause.WorkQueued("w1", "tier", "title", "spec", null, 0.5, 5L),
            SessionCause.WorkDispatched("w1", "s1", 1, 6L), SessionCause.WorkDrained("w1", "s1", "sha1", "task", null, 7L),
        ).toSeries()
        assertEquals(
            "# Task: fpA\nAttempts: 2\nOutcome: NoPatch\nFrozen: false\n\n## Cause Sequence\n" +
                "- DrainApplied: commit=abc, rejects=0\n- DrainFailed: reason=no patch\n- SessionFailed: reason=boom\n- PatchArrived: bytes=10\n" +
                "- WorkQueued: workId=w1\n- WorkDispatched: workId=w1\n- WorkDrained: workId=w1, commit=sha1\n",
            renderTrajectory("fpA", causes, verdict(TrajectoryOutcome.NoPatch, "fpA", 2)),
        )
        assertEquals(
            "# Task: fpB\nAttempts: 3\nOutcome: NoPatch\nFrozen: true\n\n## Cause Sequence\n",
            renderTrajectory("fpB", noCauses, verdict(TrajectoryOutcome.NoPatch, "fpB", 3, frozen = true)),
        )
    }

    @Test
    fun anEmptyStoreHasNothingToLeakAndAFullOneLeaksFromTheTaskThatFiledItsLastWriteOn() {
        assertTrue(LeakFreeGuard(newStore()).isSafe(0))
        assertTrue(LeakFreeGuard(newStore()).isSafe(Long.MIN_VALUE))
        val store = newStore()
        for (i in 1..3) store.put(memoryFile("/m/$i.md", "d$i", "text $i"))
        assertEquals(listOf<Long?>(1, 2, 3), (1..3).map { sequenceOf(store, "/m/$it.md") })
        val guard = LeakFreeGuard(store)
        assertTrue(guard.isSafe(4), "every entry is from an earlier task than 4")
        assertTrue(guard.isSafe(Long.MAX_VALUE))
        assertFalse(guard.isSafe(3), "the entry filed at 3 is the current task's")
        assertFalse(guard.isSafe(2))
        assertFalse(guard.isSafe(1))
        assertFalse(guard.isSafe(0), "the entries are all from the future of task 0")
    }

    @Test
    fun aRewrittenFileIsFiledAgainAtTheNextSequenceAndAnUnchangedOneIsNot() {
        val store = newStore()
        for (i in 1..3) store.put(memoryFile("/m/$i.md", "d$i", "text $i"))
        store.put(memoryFile("/m/2.md", "d2", "text 2"))
        assertEquals(2L, sequenceOf(store, "/m/2.md"), "the same file again is not a new write")
        store.put(memoryFile("/m/2.md", "d2", "text 2 changed"))
        assertEquals(4L, sequenceOf(store, "/m/2.md"))
        assertTrue(LeakFreeGuard(store).isSafe(5))
        assertFalse(LeakFreeGuard(store).isSafe(4), "the rewritten file now stands at 4")
    }

    @Test
    fun aStoreOpenedOverTheFilesOfAnEarlierOneContinuesTheirSequence() {
        val cas = newCas()
        val first = newStore(cas)
        for (i in 1..3) first.put(memoryFile("/m/$i.md", "d$i", "text $i"))
        first.put(memoryFile("/m/2.md", "d2", "text 2 changed"))
        assertEquals(listOf<Long?>(1, 4, 3), (1..3).map { sequenceOf(first, "/m/$it.md") }, "the highest is not the last one met, and not the number of files")
        val reopened = MemoryStore(cas, first.couch)
        reopened.put(memoryFile("/m/5.md", "d5", "text 5"))
        assertEquals(5L, sequenceOf(reopened, "/m/5.md"), "above the highest it found, not 1 again")
        assertTrue(LeakFreeGuard(reopened).isSafe(6))
        assertFalse(LeakFreeGuard(reopened).isSafe(5), "the entry just written is the current task's, whatever store wrote it")
        assertNotEquals(sequenceOf(reopened, "/m/1.md"), sequenceOf(reopened, "/m/5.md"))
    }
}
