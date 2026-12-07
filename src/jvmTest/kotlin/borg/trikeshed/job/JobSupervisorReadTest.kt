package borg.trikeshed.job

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [JobSupervisorElement] is written by its reactor coroutine and read from other threads: `lcnc/TribunalInstance` and `CouncilCaseRegistry` call
 * `snapshot`, `snapshots` and `snapshotCid`, and its own Rete consumer reads `snapshots`. A read must not meet a map in the middle of a write.
 */
class JobSupervisorReadTest {
    @Test
    fun readersOnOtherThreadsMeetNoMapMidWriteWhileTheReactorAdmitsJobs() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val nexus = JobSupervisorElement.open(scope, capacity = 64)
            val committed = AtomicInteger()
            scope.launch { for (event in nexus.committed) committed.incrementAndGet() } // the client takes what is committed, or the reactor waits for it
            val n = 3_000
            val stop = AtomicBoolean(false)
            val thrown = ConcurrentLinkedQueue<String>()
            val readers = List(3) {
                thread(isDaemon = true) {
                    while (!stop.get()) {
                        try {
                            nexus.snapshots().size
                            nexus.snapshot("j0")
                            nexus.snapshotCid("j1")
                            nexus.receipt("k2")
                            nexus.facts("j3").toList()
                        } catch (failure: Throwable) {
                            thrown.add(failure.toString())
                        }
                        Thread.sleep(0, 100_000) // a poller, not a spin: a monitor is not fair, and a reader that never lets go starves the reactor
                    }
                }
            }
            for (i in 0 until n) nexus.submit(JobCommand.Submit(JobId.of("j$i"), "k$i"))
            val t0 = System.nanoTime()
            while (committed.get() < n && System.nanoTime() - t0 < 60_000_000_000L) delay(10)
            stop.set(true)
            readers.forEach { it.join() }
            assertEquals(emptyList<String>(), thrown.distinct().take(4), "reads that threw while the reactor wrote (${thrown.size} in all)")
            val t1 = System.nanoTime()
            while (nexus.snapshots().size < n && System.nanoTime() - t1 < 30_000_000_000L) delay(10)
            assertEquals(n, nexus.snapshots().size, "a snapshot for every job")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun theFactsOfAJobAreACopyThatTheReactorDoesNotGoOnAppendingTo() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val nexus = JobSupervisorElement.open(scope, capacity = 8)
            scope.launch { for (event in nexus.committed) { } }
            val a = JobId.of("a")
            suspend fun until(what: String, done: () -> Boolean) {
                val t0 = System.nanoTime()
                while (!done() && System.nanoTime() - t0 < 30_000_000_000L) delay(10)
                assertTrue(done(), what)
            }
            nexus.submit(JobCommand.Submit(a, "k-a"))
            until("the Rete loop starts the job") { nexus.snapshot(a)?.lifecycle == "active" }
            val held = nexus.facts("a")
            val before = held.size
            nexus.submit(JobCommand.Complete(a, "k-a-done", nexus.snapshot(a)!!.revision))
            until("the job closes") { nexus.snapshot(a)?.lifecycle == "closed" }
            until("the closing is among its facts") { nexus.facts("a").size > before }
            assertEquals(before, held.size, "the list a caller holds is not the one the reactor keeps")
        } finally {
            scope.cancel()
        }
    }
}
