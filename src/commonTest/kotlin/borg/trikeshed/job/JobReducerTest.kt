package borg.trikeshed.job

import borg.trikeshed.parse.confix.confixDoc
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The job reducer against the invariants the README states for it (3.1): an idempotency key is first-wins, a stale expectedRevision is rejected,
 * a failed step changes nothing and does not advance the committed sequence, and the lifecycle is derived (blocked when a dependency failed,
 * ready when every dependency is closed). Plus what its own comments promise: a rejected request still consumes its key, an update keeps the
 * lifecycle, a state head is a compare-and-replace, and the same stream of commands yields the same facts.
 */
class JobReducerTest {
    private fun id(name: String) = JobId.of(name)

    private fun submit(job: String, key: String, deps: List<String> = emptyList(), expected: Long? = null) =
        JobCommand.Submit(id(job), key, deps.map(::id), expected)

    private fun JobReducer.accept(command: JobCommand): JobReducer.Result =
        reduce(command).also { assertTrue(it.accepted, "$command was rejected: ${it.event}") }

    @Test
    fun theFirstCommandOfAKeyWinsAndALaterOneIsRejectedWithNoEffect() {
        val r = JobReducer()
        val first = r.accept(submit("a", "k1"))
        val before = r.snapshot(id("a"))
        val again = r.reduce(submit("a", "k1"))
        assertFalse(again.accepted)
        assertEquals("duplicate idempotencyKey: k1", (again.event as JobEvent.Rejected).reason)
        assertEquals(0L, again.event.sequence)
        assertNull(again.snapshot)
        assertNull(again.fact)
        assertEquals(before, r.snapshot(id("a")))
        assertEquals(1, r.facts(id("a")).size)
        // the same key on another job is the same key
        assertFalse(r.reduce(submit("b", "k1")).accepted)
        assertNull(r.snapshot(id("b")))
        assertEquals(1L, (first.event as JobEvent.Accepted).sequence)
    }

    @Test
    fun aRejectedRequestStillConsumesItsKey() {
        val r = JobReducer()
        r.accept(submit("a", "k1"))
        assertFalse(r.reduce(JobCommand.Start(id("a"), "k2", expectedRevision = 7)).accepted)
        // the corrected retry under the same key is a duplicate: the log replays to the same state only if refusals consume keys
        val retry = r.reduce(JobCommand.Start(id("a"), "k2", expectedRevision = 1))
        assertFalse(retry.accepted)
        assertEquals("duplicate idempotencyKey: k2", (retry.event as JobEvent.Rejected).reason)
        assertTrue(r.reduce(JobCommand.Start(id("a"), "k3", expectedRevision = 1)).accepted)
    }

    @Test
    fun aStaleOrFutureExpectedRevisionIsRejectedAndTheRevisionGoesUpByOnePerAcceptedCommand() {
        val r = JobReducer()
        assertEquals(1L, r.accept(submit("a", "k1")).snapshot!!.revision)
        assertEquals(2L, r.accept(JobCommand.Start(id("a"), "k2", 1)).snapshot!!.revision)
        for ((i, wrong) in listOf(0L, 1L, 3L, 99L, -1L).withIndex()) {
            val result = r.reduce(JobCommand.Progress(id("a"), "w$i", wrong, 0.5))
            assertFalse(result.accepted, "expected revision $wrong, actual 2")
            assertEquals("stale expectedRevision: expected $wrong, actual 2", (result.event as JobEvent.Rejected).reason)
        }
        assertEquals(2L, r.snapshot(id("a"))!!.revision)
        assertEquals(3L, r.accept(JobCommand.Progress(id("a"), "k3", 2, 0.5)).snapshot!!.revision)
        // another job has its own revision
        assertEquals(1L, r.accept(submit("b", "k4", expected = 0)).snapshot!!.revision)
        assertFalse(r.reduce(submit("b", "k5", expected = 0)).accepted)
    }

    @Test
    fun theLifecycleIsBlockedWhenADependencyFailedReadyWhenEveryDependencyIsClosedElseSubmitted() {
        val r = JobReducer()
        r.accept(submit("a", "a1")); r.accept(JobCommand.Start(id("a"), "a2", 1)); r.accept(JobCommand.Complete(id("a"), "a3", 2))
        assertEquals("closed", r.snapshot(id("a"))!!.lifecycle)
        r.accept(submit("x", "x1")); r.accept(JobCommand.Start(id("x"), "x2", 1)); r.accept(JobCommand.Fail(id("x"), "x3", 2, "boom"))
        assertEquals("failed", r.snapshot(id("x"))!!.lifecycle)
        r.accept(submit("p", "p1")) // submitted, not closed
        assertEquals("ready", r.accept(submit("b", "b1", listOf("a"))).snapshot!!.lifecycle)
        assertEquals("submitted", r.accept(submit("c", "c1", listOf("a", "p"))).snapshot!!.lifecycle)
        assertEquals("blocked", r.accept(submit("d", "d1", listOf("a", "x"))).snapshot!!.lifecycle)
        assertEquals("submitted", r.accept(submit("e", "e1")).snapshot!!.lifecycle)
        assertEquals("submitted", r.accept(submit("f", "f1", listOf("unknown"))).snapshot!!.lifecycle)
        assertEquals(listOf(id("a"), id("p")), r.snapshot(id("c"))!!.dependencies)
    }

    @Test
    fun theOperationsMapToTheLifecyclesTheReadmeNames() {
        val r = JobReducer()
        var revision = 0L
        var n = 0
        fun step(command: (Long, String) -> JobCommand): String { val key = "k${n++}"; val s = r.accept(command(revision, key)).snapshot!!; revision = s.revision; return s.lifecycle }
        assertEquals("submitted", step { _, k -> submit("a", k) })
        assertEquals("active", step { rev, k -> JobCommand.Start(id("a"), k, rev) })
        assertEquals("active", step { rev, k -> JobCommand.Progress(id("a"), k, rev, 0.4) })
        assertEquals("blocked", step { rev, k -> JobCommand.Block(id("a"), k, rev, "waiting") })
        assertEquals("failed", step { rev, k -> JobCommand.Fail(id("a"), k, rev, "boom") })
        assertEquals("submitted", step { rev, k -> JobCommand.Retry(id("a"), k, rev) })
        assertEquals("closed", step { rev, k -> JobCommand.Complete(id("a"), k, rev) })
        assertEquals("moved", step { rev, k -> JobCommand.Move(id("a"), k, rev, borg.trikeshed.kanban.KanbanColumnId("done")) })
        assertEquals("acknowledged", step { rev, k -> JobCommand.Acknowledge(id("a"), k, rev) })
        assertEquals("retracted", step { rev, k -> JobCommand.Retract(id("a"), k, rev) })
        assertEquals("cancelled", step { rev, k -> JobCommand.Cancel(id("a"), k, rev) })
    }

    @Test
    fun theAttemptCountStartsAtOneAndEachRetryAddsOne() {
        val r = JobReducer()
        assertEquals(1, r.accept(submit("a", "k1")).snapshot!!.attemptCount)
        r.accept(JobCommand.Start(id("a"), "k2", 1)); r.accept(JobCommand.Fail(id("a"), "k3", 2, "x"))
        assertEquals(2, r.accept(JobCommand.Retry(id("a"), "k4", 3)).snapshot!!.attemptCount)
        r.accept(JobCommand.Start(id("a"), "k5", 4)); r.accept(JobCommand.Fail(id("a"), "k6", 5, "x"))
        assertEquals(3, r.accept(JobCommand.Retry(id("a"), "k7", 6)).snapshot!!.attemptCount)
        assertEquals(3, r.accept(JobCommand.Start(id("a"), "k8", 7)).snapshot!!.attemptCount, "an ordinary command keeps the count")
        // another job counts its own attempts
        assertEquals(1, r.accept(submit("b", "k9")).snapshot!!.attemptCount)
    }

    @Test
    fun anUpdateKeepsTheLifecycleTheDependenciesAndTheCountAndMovesTheRevision() {
        val r = JobReducer()
        r.accept(submit("dep", "d1")); r.accept(JobCommand.Start(id("dep"), "d2", 1)); r.accept(JobCommand.Complete(id("dep"), "d3", 2))
        r.accept(submit("a", "k1", listOf("dep"))); r.accept(JobCommand.Start(id("a"), "k2", 1))
        val before = r.snapshot(id("a"))!!
        val updated = r.accept(JobCommand.Update(id("a"), "k3", 2, title = "t", priority = 3)).snapshot!!
        assertEquals(before.copy(revision = 3), updated)
        assertEquals("active", updated.lifecycle)
        assertEquals(3, r.facts(id("a")).size)
        // an update of a job nobody submitted is refused, and is not a submission
        val unknown = r.reduce(JobCommand.Update(id("nobody"), "k4", 0, title = "t"))
        assertFalse(unknown.accepted)
        assertEquals("update of unknown job: nobody", (unknown.event as JobEvent.Rejected).reason)
        assertNull(r.snapshot(id("nobody")))
    }

    @Test
    fun aStateHeadIsACompareAndReplaceOnAnActiveJob() {
        val r = JobReducer()
        val one = ContentId.of("one".encodeToByteArray()).value
        val two = ContentId.of("two".encodeToByteArray()).value
        fun state(key: String, revision: Long, prior: String?, next: String) = JobCommand.State(id("a"), key, revision, prior, next)
        fun refusal(command: JobCommand) = (r.reduce(command).also { assertFalse(it.accepted, "$command") }.event as JobEvent.Rejected).reason
        assertEquals("state of unknown job: a", refusal(state("s0", 0, null, one)))
        r.accept(submit("a", "k1"))                                                       // revision 1
        assertEquals("state requires active job: a is submitted", refusal(state("s1", 1, null, one)))
        r.accept(JobCommand.Start(id("a"), "k2", 1))                                      // revision 2
        assertEquals("state prior head mismatch for a", refusal(state("s2", 2, one, two)))
        assertEquals("invalid state ContentId for a", refusal(state("s3", 2, null, "not a cid")))
        assertEquals("stale expectedRevision: expected 1, actual 2", refusal(state("s3b", 1, null, one)))
        val set = r.accept(state("s4", 2, null, one)).snapshot!!                          // revision 3
        assertEquals(one, set.stateCid)
        assertEquals("active", set.lifecycle)
        assertEquals("state prior head mismatch for a", refusal(state("s5", 3, null, two)))
        assertEquals(two, r.accept(state("s6", 3, one, two)).snapshot!!.stateCid)         // revision 4
        // the head survives the next lifecycle change
        assertEquals(two, r.accept(JobCommand.Progress(id("a"), "k3", 4, 0.1)).snapshot!!.stateCid) // revision 5
        // a probe consumes nothing: the same State command is still acceptable after it
        val probe = JobCommand.State(id("a"), "s7", 5, two, one)
        assertNull(r.stateRejection(probe))
        assertNull(r.stateRejection(probe))
        assertTrue(r.reduce(probe).accepted)
        assertEquals("duplicate idempotencyKey: s7", r.stateRejection(probe))
    }

    @Test
    fun aFrameIsReducedLikeACommandWithItsCausalKeyAndTheDependenciesAreCarriedOver() {
        val r = JobReducer()
        r.accept(submit("a", "f0", listOf("b", "c")))
        val stale = r.reduce(JobFrame(confixDoc("""{"operation":"start","jobId":"a","idempotencyKey":"f1","expectedRevision":5}""")))
        assertFalse(stale.accepted)
        assertEquals("stale expectedRevision: expected 5, actual 1", (stale.event as JobEvent.Rejected).reason)
        val start = r.reduce(JobFrame(confixDoc("""{"operation":"start","jobId":"a","idempotencyKey":"f2","expectedRevision":1,"causalKey":"ck-2"}""")))
        assertTrue(start.accepted)
        assertEquals("active", start.snapshot!!.lifecycle)
        assertEquals("ck-2", start.snapshot!!.causalKey)
        assertEquals(2L, start.snapshot!!.revision)
        assertEquals(listOf(id("b"), id("c")), start.snapshot!!.dependencies, "dependencies carry over when a frame names none")
        // its fact is the id of the frame's own canonical bytes
        assertEquals(ContentId.of(CanonicalCbor.encode(JobFrame(confixDoc("""{"operation":"start","jobId":"a","idempotencyKey":"f2","expectedRevision":1,"causalKey":"ck-2"}""")).doc)), start.fact!!.cid)
        assertFalse(r.reduce(JobFrame(confixDoc("""{"operation":"start","jobId":"a","idempotencyKey":"f2","expectedRevision":2}"""))).accepted, "the key is taken")
    }

    private val jobs = listOf("a", "b", "c", "d")

    /**
     * One random command over four jobs, made from what the reducer holds now: the current revision most of the time, a wrong one otherwise,
     * a repeated key now and then, dependencies on the other jobs.
     */
    private fun next(random: Random, r: JobReducer, i: Int): JobCommand {
        val job = jobs[random.nextInt(jobs.size)]
        val key = if (i > 3 && random.nextInt(8) == 0) "k${random.nextInt(i)}" else "k$i"
        val current = r.snapshot(id(job))?.revision ?: 0L
        val rev = when (random.nextInt(6)) { 0 -> current + random.nextInt(1, 4); 1 -> maxOf(0L, current - 1); else -> current }
        return when (random.nextInt(14)) {
            0, 1 -> submit(job, key, jobs.filter { it != job && random.nextInt(3) == 0 }, if (random.nextBoolean()) null else rev)
            2, 3 -> JobCommand.Start(id(job), key, rev)
            4 -> JobCommand.Complete(id(job), key, rev)
            5 -> JobCommand.Fail(id(job), key, rev, "r")
            6 -> JobCommand.Retry(id(job), key, rev)
            7 -> JobCommand.Progress(id(job), key, rev, 0.5)
            8 -> JobCommand.Block(id(job), key, rev, "b")
            9 -> JobCommand.Update(id(job), key, rev, title = "t")
            10 -> JobCommand.Acknowledge(id(job), key, rev, receipt = random.nextBoolean())
            11 -> JobCommand.Move(id(job), key, rev, borg.trikeshed.kanban.KanbanColumnId("c${random.nextInt(3)}"))
            12 -> JobCommand.Retract(id(job), key, rev)
            else -> JobCommand.Cancel(id(job), key, rev)
        }
    }

    private fun drive(seed: Int, length: Int, r: JobReducer): List<Pair<JobCommand, JobReducer.Result>> {
        val random = Random(seed)
        return List(length) { i -> next(random, r, i).let { it to r.reduce(it) } }
    }

    /** The lifecycle the README's table and its dependency rule give: the table is written here, not read from the reducer. */
    private fun lifecycle(operation: String, deps: List<JobId>, lifecycleOf: (JobId) -> String?): String {
        if (deps.any { lifecycleOf(it) == "failed" }) return "blocked"
        return when (operation) {
            "submit" -> if (deps.isNotEmpty() && deps.all { lifecycleOf(it) == "closed" }) "ready" else "submitted"
            "start", "progress" -> "active"
            "complete" -> "closed"
            "fail" -> "failed"
            "retry" -> "submitted"
            "block" -> "blocked"
            "cancel" -> "cancelled"
            "move" -> "moved"
            "acknowledge" -> "acknowledged"
            "retract" -> "retracted"
            else -> error(operation)
        }
    }

    @Test
    fun overRandomStreamsEveryAcceptedCommandAdvancesOneRevisionAndOneSequenceAndARefusalChangesNothing() {
        var accepted = 0
        var refused = 0
        val lifecycles = HashSet<String>()
        for (seed in 0 until 80) {
            val r = JobReducer()
            val random = Random(seed)
            val revisions = HashMap<JobId, Long>()
            val attempts = HashMap<JobId, Int>()
            var sequence = 0L
            val keysSeen = HashSet<String>()
            for (i in 0 until 150) {
                val command = next(random, r, i)
                val before = r.snapshot(command.jobId)
                val factsBefore = r.facts(command.jobId)
                val lifecycleBefore = jobs.associate { id(it) to r.snapshot(id(it))?.lifecycle }
                val result = r.reduce(command)
                val where = "seed $seed step $i, $command"
                val duplicate = command.idempotencyKey in keysSeen
                keysSeen += command.idempotencyKey
                if (duplicate) {
                    assertFalse(result.accepted, "a repeated key is never accepted: $where")
                    assertEquals("duplicate idempotencyKey: ${command.idempotencyKey}", (result.event as JobEvent.Rejected).reason, where)
                }
                if (!result.accepted) {
                    refused++
                    assertEquals(before, r.snapshot(command.jobId), "a refusal moved the snapshot: $where")
                    assertEquals(factsBefore, r.facts(command.jobId), "a refusal added a fact: $where")
                    assertEquals(0L, (result.event as JobEvent.Rejected).sequence, where)
                    assertNull(result.snapshot, where); assertNull(result.fact, where)
                    continue
                }
                accepted++
                val s = result.snapshot!!
                val op = command.operationName
                assertEquals((revisions[command.jobId] ?: 0L) + 1, s.revision, "revision: $where")
                revisions[command.jobId] = s.revision
                assertEquals(++sequence, (result.event as JobEvent.Accepted).sequence, "sequence: $where")
                assertEquals(s, r.snapshot(command.jobId), where)
                assertEquals(factsBefore + result.fact!!, r.facts(command.jobId), where)
                assertEquals(ContentId.of(CanonicalCbor.encode(command)), result.fact!!.cid, "a fact is the id of the command's canonical bytes: $where")
                val preserves = op == "update" || op == "state" || ((command as? JobCommand.Acknowledge)?.receipt == true && before != null)
                val deps = (command as? JobCommand.Submit)?.dependencies?.takeIf { it.isNotEmpty() } ?: before?.dependencies ?: emptyList()
                assertEquals(deps, s.dependencies, "dependencies: $where")
                if (preserves) {
                    assertEquals(before!!.lifecycle, s.lifecycle, "a preserving command keeps the lifecycle: $where")
                    assertEquals(before.attemptCount, s.attemptCount, where)
                } else {
                    assertEquals(lifecycle(op, deps) { lifecycleBefore[it] }, s.lifecycle, "lifecycle: $where")
                    val count = when (op) { "retry" -> (attempts[command.jobId] ?: 1) + 1; "submit" -> 1; else -> attempts[command.jobId] ?: 1 }
                    assertEquals(count, s.attemptCount, "attempt count: $where")
                }
                attempts[command.jobId] = s.attemptCount
                lifecycles += s.lifecycle
            }
        }
        assertTrue(accepted > 2000 && refused > 1000, "$accepted accepted and $refused refused: the streams must say something about both")
        assertEquals(setOf("submitted", "ready", "active", "blocked", "failed", "closed", "cancelled", "moved", "acknowledged", "retracted"), lifecycles, "every lifecycle was reached")
    }

    @Test
    fun theSameStreamIntoTwoReducersYieldsTheSameEventsFactsAndSnapshots() {
        for (seed in 0 until 30) {
            val a = JobReducer()
            val ra = drive(seed + 1000, 150, a)
            val b = JobReducer()
            val rb = ra.map { (command, _) -> b.reduce(command) }
            assertEquals(ra.map { it.second }, rb, "seed $seed")
            for (job in jobs) {
                assertEquals(a.snapshot(id(job)), b.snapshot(id(job)))
                assertEquals(a.facts(id(job)), b.facts(id(job)))
            }
            assertTrue(ra.count { it.second.accepted } > 20, "seed $seed")
        }
    }
}
