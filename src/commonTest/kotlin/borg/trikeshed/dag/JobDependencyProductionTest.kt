package borg.trikeshed.dag

import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.job.ContentId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [JobDependencyProduction] over job facts shaped as `JobSupervisorElement` asserts them:
 * `FactId("job-board", jobId)` with `jobId`, `revision`, `lifecycle` and a `dependencies` list of job ids.
 * Its doc: a submitted job starts when it has no dependency or when every dependency is closed, and a failed dependency blocks it.
 */
class JobDependencyProductionTest {
    private val board = BlackboardContext("job-board")
    private fun cid(tag: String) = ContentId.of(tag.encodeToByteArray())

    private fun fields(id: String, lifecycle: String, deps: List<String>, revision: Long) =
        mapOf<String, Any?>("jobId" to id, "revision" to revision, "lifecycle" to lifecycle, "dependencies" to deps)

    private suspend fun ReteNetwork.put(id: String, lifecycle: String, revision: Long, deps: List<String> = emptyList()) =
        assert(FactId("job-board", id), fields(id, lifecycle, deps, revision), cid("$id-$lifecycle-$revision"), board)

    private suspend fun ReteNetwork.move(id: String, lifecycle: String, revision: Long, deps: List<String> = emptyList()) =
        modify(FactId("job-board", id), fields(id, lifecycle, deps, revision), cid("$id-$lifecycle-$revision"))

    @Test
    fun aSubmittedJobWithNoDependencyStarts() = runTest {
        val net = ReteNetwork()
        net.put("a", "submitted", 1)
        val next = assertNotNull(net.agenda.popNext())
        assertEquals(JobDependencyProduction.START_RULE, next.ruleId)
        assertEquals("a", next.bindings["jobId"])
        assertEquals(1L, next.sequence)
        assertNull(net.agenda.popNext())
    }

    @Test
    fun aJobStartsWhenItsDependencyCloses() = runTest {
        val net = ReteNetwork()
        net.put("a", "active", 2)
        net.put("b", "submitted", 1, listOf("a"))
        assertNull(net.agenda.popNext(), "a is still active")

        net.move("a", "closed", 3)
        val next = assertNotNull(net.agenda.popNext(), "a is closed: b starts")
        assertEquals(JobDependencyProduction.START_RULE, next.ruleId)
        assertEquals("b", next.bindings["jobId"])
        assertEquals(1L, next.sequence, "the revision b has, which Start is expected at")
        assertTrue(cid("b-submitted-1") in next.supportCids && cid("a-closed-3") in next.supportCids, "the facts that decided it")
        assertNull(net.agenda.popNext())
    }

    @Test
    fun aFailedDependencyBlocksTheJob() = runTest {
        val net = ReteNetwork()
        net.put("a", "active", 2)
        net.put("b", "submitted", 1, listOf("a"))
        net.move("a", "failed", 3)
        val next = assertNotNull(net.agenda.popNext(), "a failed: b is blocked")
        assertEquals(JobDependencyProduction.BLOCK_RULE, next.ruleId)
        assertEquals("b", next.bindings["jobId"])
        assertNull(net.agenda.popNext())

        // as the reducer blocks a submit whose dependency has failed, whether or not another dependency is known yet
        val partial = ReteNetwork()
        partial.put("a", "failed", 3)
        partial.put("b", "submitted", 1, listOf("a", "c"))
        assertEquals(JobDependencyProduction.BLOCK_RULE, assertNotNull(partial.agenda.popNext(), "c is unknown, a failed").ruleId)
    }

    @Test
    fun aJobWaitsForEveryDependencyAndOneFailureBlocksIt() = runTest {
        val net = ReteNetwork()
        net.put("a", "active", 2)
        net.put("c", "active", 2)
        net.put("b", "submitted", 1, listOf("a", "c"))
        net.move("a", "closed", 3)
        assertNull(net.agenda.popNext(), "c is still active")
        net.move("c", "closed", 3)
        assertEquals(JobDependencyProduction.START_RULE, assertNotNull(net.agenda.popNext(), "both closed: b starts").ruleId)

        val failing = ReteNetwork()
        failing.put("a", "closed", 3)
        failing.put("c", "active", 2)
        failing.put("b", "submitted", 1, listOf("a", "c"))
        failing.move("c", "failed", 3)
        assertEquals(JobDependencyProduction.BLOCK_RULE, assertNotNull(failing.agenda.popNext(), "one failed: b is blocked").ruleId)
    }

    @Test
    fun aDependencyThatIsNotThereYetKeepsTheJobWaiting() = runTest {
        val net = ReteNetwork()
        net.put("b", "submitted", 1, listOf("a"))
        assertNull(net.agenda.popNext(), "a is unknown")
        net.put("a", "closed", 3)
        assertEquals(JobDependencyProduction.START_RULE, assertNotNull(net.agenda.popNext(), "a arrived closed").ruleId)
    }

    @Test
    fun aDependencyIsAJobOfTheSameBoard() = runTest {
        val net = ReteNetwork()
        val other = BlackboardContext("other-board")
        net.assert(FactId("other-board", "a"), fields("a", "closed", emptyList(), 3), cid("a-closed-3"), other)
        net.put("b", "submitted", 1, listOf("a"))
        assertNull(net.agenda.popNext(), "a closed job of another board is not b's dependency")
    }

    @Test
    fun theSameFactsStartAJobOnce() = runTest {
        val net = ReteNetwork()
        net.put("a", "closed", 3)
        net.put("b", "submitted", 1, listOf("a"))
        assertNotNull(net.agenda.popNext())
        net.put("z", "active", 1)
        assertNull(net.agenda.popNext(), "the rules ran again over the same facts: one firing")
    }

    @Test
    fun theRuleVersionIsOneIdNotADigestForEveryActivation() = runTest {
        // every op of a board with submitted jobs evaluates all of them, and a digest of a constant for each was the cost of 4,000 jobs (C98)
        val net = ReteNetwork()
        net.put("a", "submitted", 1)
        net.put("b", "submitted", 1)
        val first = assertNotNull(net.agenda.popNext())
        val second = assertNotNull(net.agenda.popNext())
        assertEquals(JobDependencyProduction.START_RULE, first.ruleId)
        assertTrue(first.ruleVersionCid === second.ruleVersionCid, "one id for the rule, taken once")
        net.put("c", "active", 1)
        net.put("d", "submitted", 1, listOf("c"))
        net.move("c", "failed", 2)
        val blocked = assertNotNull(net.agenda.popNext())
        assertEquals(JobDependencyProduction.BLOCK_RULE, blocked.ruleId)
        net.put("e", "active", 1)
        net.put("f", "submitted", 1, listOf("e"))
        net.move("e", "failed", 2)
        assertTrue(blocked.ruleVersionCid === assertNotNull(net.agenda.popNext()).ruleVersionCid)
    }
}
