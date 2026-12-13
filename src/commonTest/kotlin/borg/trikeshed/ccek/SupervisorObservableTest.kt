package borg.trikeshed.ccek

import kotlin.test.Test
import kotlin.test.assertEquals

/** MutableObservable and RealSupervisorJob: the observer slots CCEK's supervision rides on. */
class SupervisorObservableTest {
    @Test
    fun observeDeliversCurrentThenUpdates() {
        val observable = MutableObservable(1)
        val seen = ArrayList<Int>()
        val token = observable.observe { seen += it }
        assertEquals(listOf(1), seen)
        observable.update(2)
        observable.update(3)
        assertEquals(listOf(1, 2, 3), seen)
        token.cancel()
        observable.update(4)
        assertEquals(listOf(1, 2, 3), seen)
    }

    @Test
    fun cancelledTokenIsRemovedOnce() {
        val observable = MutableObservable("a")
        var calls = 0
        val token = observable.observe { calls++ }
        token.cancel()
        token.cancel()
        observable.update("b")
        assertEquals(1, calls, "only the initial delivery reached the observer")
    }

    @Test
    fun slotMirrorsTheSourceUntilTheSupervisorDrains() {
        val source = MutableObservable(1)
        val job = RealSupervisorJob("slot")
        val view = job.slot(source)
        assertEquals(1, view.value)
        assertEquals(1, job.fanoutSubscribers)
        source.update(2)
        assertEquals(2, view.value)
        job.drain()
        assertEquals(0, job.fanoutSubscribers)
        source.update(3)
        assertEquals(2, view.value, "the slot token was released when the supervisor completed")
    }

    @Test
    fun heldTokenIsReleasedOnCompletion() {
        val job = RealSupervisorJob("hold")
        var releases = 0
        val token = object : CancelToken {
            override fun cancel() {
                releases++
            }
        }
        job.hold(token)
        assertEquals(0, releases)
        job.drain()
        assertEquals(1, releases)
    }

    @Test
    fun holdAfterCompletionReleasesImmediately() {
        val job = RealSupervisorJob("late-hold")
        job.drain()
        var releases = 0
        job.hold(object : CancelToken {
            override fun cancel() {
                releases++
            }
        })
        assertEquals(1, releases)
    }
}
