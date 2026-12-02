package borg.trikeshed.job

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The supervisor with its Rete network, end to end: a submitted job with no dependency is started, and a submitted job that waits
 * on another follows it: started when the dependency closes, blocked when it fails. Time is the test scheduler's.
 */
class JobSupervisorDependencyTest {
    private suspend fun JobSupervisorElement.reaches(id: String, lifecycle: String) {
        repeat(300) {
            if (snapshot(id)?.lifecycle == lifecycle) return
            delay(10)
        }
        assertEquals(lifecycle, snapshot(id)?.lifecycle, "job $id")
    }

    private suspend fun JobSupervisorElement.parentAndChild(): Pair<JobId, JobId> {
        val parent = JobId.of("parent")
        val child = JobId.of("child")
        submit(JobCommand.Submit(parent, "submit-parent"))
        reaches("parent", "active") // no dependency: started at once, revision 2
        submit(JobCommand.Submit(child, "submit-child", dependencies = listOf(parent)))
        reaches("child", "submitted")
        delay(1_000)
        assertEquals("submitted", snapshot("child")?.lifecycle, "the parent is not closed: the child waits")
        return parent to child
    }

    @Test
    fun aJobThatWaitsStartsWhenItsDependencyCloses() = runTest {
        val nexus = JobSupervisorElement.open(backgroundScope, capacity = 8)
        val (parent, _) = nexus.parentAndChild()
        nexus.submit(JobCommand.Complete(parent, "complete-parent", expectedRevision = 2))
        nexus.reaches("parent", "closed")
        nexus.reaches("child", "active")
    }

    @Test
    fun aJobThatWaitsIsBlockedWhenItsDependencyFails() = runTest {
        val nexus = JobSupervisorElement.open(backgroundScope, capacity = 8)
        val (parent, _) = nexus.parentAndChild()
        nexus.submit(JobCommand.Fail(parent, "fail-parent", expectedRevision = 2, reason = "boom"))
        nexus.reaches("parent", "failed")
        nexus.reaches("child", "blocked")
    }
}
