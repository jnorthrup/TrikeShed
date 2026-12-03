package borg.trikeshed.reduction

import borg.trikeshed.context.nuid.Capability
import borg.trikeshed.job.JobSnapshot
import borg.trikeshed.kanban.SessionCause
import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The trajectory reduction: the verdict a task's causes lead to (what landed, what failed and how, whether the last three attempts were alike,
 * whether the jobs it depends on are done), through the reduction itself, through `verdictFor` (the entry the CLI calls) and through the registry.
 * The fingerprint is the first twelve hex digits of the SHA-1 of title + head sha, checked against the SHA-1 vectors of "" and "abc".
 */
class TrajectoryReductionTest {
    private fun applied(at: Long = 1L) = SessionCause.DrainApplied("commit", 0, at)
    private fun failed(reason: String, at: Long = 1L) = SessionCause.DrainFailed(reason, at)
    private fun series(causes: List<SessionCause>): Series<SessionCause> = causes.toSeries()

    private fun reduce(
        causes: List<SessionCause>,
        depJobIds: List<String> = emptyList(),
        deps: List<JobSnapshot> = emptyList(),
        title: String = "t",
        headSha: String = "h",
    ): TrajectoryVerdict =
        TrajectoryReduction().execute(TrajectoryCarrier(TrajectoryPayload(title, headSha, series(causes), depJobIds, deps.toSeries())))

    private fun outcome(vararg causes: SessionCause): TrajectoryOutcome = reduce(causes.toList()).outcome

    @Test
    fun theFingerprintIsTheFirstTwelveHexDigitsOfTheSha1OfTheTitleAndTheHeadSha() {
        assertEquals("da39a3ee5e6b", reduce(emptyList(), title = "", headSha = "").taskFingerprint)
        assertEquals("a9993e364706", reduce(emptyList(), title = "ab", headSha = "c").taskFingerprint)
        assertEquals("a9993e364706", reduce(emptyList(), title = "a", headSha = "bc").taskFingerprint, "the two are joined: only the text matters")
    }

    @Test
    fun noCausesIsNoPatchOneAttemptAtNothingAndNotFrozen() {
        val verdict = reduce(emptyList())
        assertEquals(TrajectoryOutcome.NoPatch, verdict.outcome)
        assertEquals(0, verdict.attemptCount)
        assertFalse(verdict.frozen)
        assertTrue(verdict.depsSatisfied)
    }

    @Test
    fun aDrainThatAppliedLandsAndAWorkItemDrainedLandsToo() {
        assertEquals(TrajectoryOutcome.Landed, outcome(applied()))
        assertEquals(TrajectoryOutcome.Landed, outcome(SessionCause.WorkDrained("w", "s", "sha", "task", null, 1L)))
    }

    @Test
    fun theLastCauseThatSaysSomethingDecidesTheOutcome() {
        assertEquals(TrajectoryOutcome.Landed, outcome(failed("boom"), failed("boom"), applied()))
        assertEquals(TrajectoryOutcome.GateRed(listOf("boom")), outcome(applied(), failed("boom")), "a failure after a landing is the outcome")
        assertEquals(TrajectoryOutcome.NoPatch, outcome(applied(), failed("no patch")))
    }

    @Test
    fun aFailureIsReadFromItsReasonAndASessionFailureIsReadTheSameWay() {
        val readings = listOf(
            "no patch" to TrajectoryOutcome.NoPatch,
            "session ended without a client" to TrajectoryOutcome.NoPatch,
            "deletion-dominant: src/a/b.kt" to TrajectoryOutcome.DeletionDominant("src/a/b.kt"),
            "deletion-dominant" to TrajectoryOutcome.DeletionDominant(""),
            "NotImplementedError in Foo" to TrajectoryOutcome.Stub("NotImplementedError in Foo"),
            "a no-op patch" to TrajectoryOutcome.Stub("a no-op patch"),
            "gate red: 3 tests" to TrajectoryOutcome.GateRed(listOf("gate red: 3 tests")),
            "compile FAILED" to TrajectoryOutcome.GateRed(listOf("compile FAILED")),
            "something else entirely" to TrajectoryOutcome.GateRed(listOf("something else entirely")),
        )
        for ((reason, expected) in readings) {
            assertEquals(expected, outcome(failed(reason)), "a drain failed: $reason")
            assertEquals(expected, outcome(SessionCause.SessionFailed(reason, 1L)), "a session failed: $reason")
        }
    }

    @Test
    fun theCausesThatSayNothingLeaveTheOutcomeAsItWas() {
        val quiet = listOf(
            SessionCause.PatchArrived(10L, 1L),
            SessionCause.WorkQueued("w", "tier", "title", "spec", null, 0.5, 1L),
            SessionCause.WorkDispatched("w", "s", 1, 1L),
        )
        for (cause in quiet) {
            assertEquals(TrajectoryOutcome.NoPatch, outcome(cause), cause::class.simpleName)
            assertEquals(TrajectoryOutcome.Landed, outcome(applied(), cause), "after a landing: ${cause::class.simpleName}")
            assertEquals(TrajectoryOutcome.GateRed(listOf("boom")), outcome(failed("boom"), cause), "after a failure: ${cause::class.simpleName}")
        }
    }

    @Test
    fun onlyTheSevenKindsOfCauseAreAnAttemptAndTheRestAreNotCounted() {
        val counted = listOf(
            applied(), failed("x"), SessionCause.SessionFailed("x", 1L), SessionCause.PatchArrived(1L, 1L),
            SessionCause.WorkQueued("w", "tier", "title", "spec", null, 0.5, 1L), SessionCause.WorkDispatched("w", "s", 1, 1L),
            SessionCause.WorkDrained("w", "s", "sha", "task", null, 1L),
        )
        val ignored = listOf(SessionCause.HumanAnswered("hi", 1L), SessionCause.StateObserved("a", "b", 1L), SessionCause.PredicateFlipped("p", true, 1L), SessionCause.SessionArchived(1L))
        assertEquals(7, reduce(counted).attemptCount)
        assertEquals(0, reduce(ignored).attemptCount)
        assertEquals(7, reduce(ignored + counted + ignored).attemptCount)
        assertEquals(TrajectoryOutcome.Landed, reduce(counted.take(1) + ignored).outcome, "a cause that is not counted does not change the outcome either")
    }

    @Test
    fun theLastThreeAttemptsAlikeFreezeTheTaskAndFewerOrUnlikeDoNot() {
        assertTrue(reduce(listOf(failed("no patch"), failed("no patch"), failed("no patch"))).frozen)
        assertFalse(reduce(listOf(failed("no patch"), failed("no patch"))).frozen, "two are not three")
        assertFalse(reduce(listOf(failed("no patch"), failed("no patch"), applied())).frozen, "the last one is unlike the two before it")
        assertFalse(reduce(listOf(applied(), failed("no patch"), failed("no patch"))).frozen, "the first of the three is unlike the other two")
        assertFalse(reduce(listOf(failed("no patch"), applied(), failed("no patch"))).frozen)
        assertTrue(reduce(listOf(applied(), failed("boom"), failed("a"), failed("b"))).frozen, "the last three of four: three gate-reds, whatever their reasons")
        assertFalse(reduce(listOf(failed("boom"), failed("boom"), failed("boom"), applied())).frozen, "an old run of three does not freeze a task that moved on")
    }

    @Test
    fun aTaskWithNoDependenciesHasThemSatisfiedAndOneWithDependenciesNeedsEachOfThemClosed() {
        fun snapshot(id: String, lifecycle: String) = JobSnapshot(id, 1L, "k", lifecycle)
        assertTrue(reduce(emptyList(), emptyList(), listOf(snapshot("j", "active"))).depsSatisfied, "no dependency named, one job in the way")
        assertTrue(reduce(emptyList(), listOf("j1"), listOf(snapshot("j1", "closed"))).depsSatisfied, "closed is the lifecycle of a job that completed")
        assertTrue(reduce(emptyList(), listOf("j1", "j2"), listOf(snapshot("j2", "closed"), snapshot("j1", "closed"), snapshot("j3", "active"))).depsSatisfied)
        for (lifecycle in listOf("submitted", "ready", "active", "blocked", "failed", "cancelled")) {
            assertFalse(reduce(emptyList(), listOf("j1"), listOf(snapshot("j1", lifecycle))).depsSatisfied, lifecycle)
        }
        assertFalse(reduce(emptyList(), listOf("j1", "j2"), listOf(snapshot("j1", "closed"))).depsSatisfied, "j2 has no snapshot")
        assertFalse(reduce(emptyList(), listOf("j1")).depsSatisfied, "no snapshot at all")
        assertFalse(reduce(emptyList(), listOf("j1"), listOf(snapshot("other", "closed"))).depsSatisfied, "a closed job that is not the dependency")
    }

    @Test
    fun verdictForReadsItsCausesAsTheReductionDoes() {
        val causes = listOf(failed("gate red: tests FAILED", 1L), failed("gate red: tests FAILED", 2L), failed("gate red: tests FAILED", 3L))
        val viaCli = verdictFor(causes, "my-task", 3, emptyList())
        val direct = reduce(causes)
        assertEquals(direct.outcome, viaCli.outcome)
        assertEquals(direct.frozen, viaCli.frozen)
        assertEquals(TrajectoryOutcome.GateRed(listOf("gate red: tests FAILED")), viaCli.outcome)
        assertTrue(viaCli.frozen)
        assertEquals(TrajectoryOutcome.Landed, verdictFor(listOf(failed("boom"), applied()), "t", 2, emptyList()).outcome)
        assertEquals(TrajectoryOutcome.Stub("NotImplementedError"), verdictFor(listOf(failed("NotImplementedError")), "t", 1, emptyList()).outcome)
        assertEquals(TrajectoryOutcome.NoPatch, verdictFor(emptyList(), "t", 0, emptyList()).outcome)
    }

    @Test
    fun verdictForReportsTheAttemptCountAndTheFingerprintItWasGiven() {
        val verdict = verdictFor(listOf(applied()), "my-task", 7, emptyList())
        assertEquals(7, verdict.attemptCount, "the caller's count, not the length of the list")
        assertEquals("my-task", verdict.taskFingerprint, "the CLI prints this as the task's name")
    }


    @Test
    fun theRegistryRunsATrajectoryPayloadAndAnythingElseIsAnEmptyTrajectory() {
        val payload = TrajectoryPayload("ab", "c", series(listOf(applied())))
        val verdict = ReducerRegistry.runFor(Capability.Trajectory, payload) as TrajectoryVerdict
        assertEquals(TrajectoryOutcome.Landed, verdict.outcome)
        assertEquals("a9993e364706", verdict.taskFingerprint)
        assertEquals(1, verdict.attemptCount)

        val none = ReducerRegistry.runFor(Capability.Trajectory, null) as TrajectoryVerdict
        assertEquals(TrajectoryVerdict("da39a3ee5e6b", 0, TrajectoryOutcome.NoPatch, frozen = false, depsSatisfied = true), none)
        assertEquals(none, ReducerRegistry.runFor(Capability.Trajectory, "not a payload"))
    }

    @Test
    fun theCategoryOfACapabilityIsItsRegistryKeyAndAFamilyWithNoReductionHasNone() {
        assertEquals("process", Capability.Process("x").category)
        assertEquals("cas", Capability.Cas("x").category)
        assertEquals("wireproto", Capability.Wireproto("x").category)
        assertEquals("trajectory", Capability.Trajectory.category)
        assertEquals("sctp", Capability.Sctp.category)
        assertEquals("modelmux", Capability.Model.category)
        assertEquals("blackboard", Capability.BlackBoard.category)
        assertTrue(ReducerRegistry.registry.keys.containsAll(setOf("process", "cas", "wireproto", "trajectory")), "a formula registered by another test may add keys, none removes these")
        assertEquals(null, ReducerRegistry.runFor(Capability.Sctp, null), "no reduction is registered for it")
    }

}
