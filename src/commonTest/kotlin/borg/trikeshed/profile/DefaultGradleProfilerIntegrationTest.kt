package borg.trikeshed.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/** A profiling session is its own: its id is not shared with the next session, and stopping it twice is refused. */
class DefaultGradleProfilerIntegrationTest {
    @Test
    fun eachSessionHasItsOwnId() {
        val profiler = DefaultGradleProfilerIntegration()
        val a = profiler.startProfiling()
        val b = profiler.startProfiling()
        assertEquals(false, '$' in a, "the id is a value, not a template: $a")
        assertNotEquals(a, b, "two sessions started one after the other")
        assertEquals(a, profiler.stopProfiling(a).id)
        assertEquals(b, profiler.stopProfiling(b).id)
    }

    @Test
    fun aSessionStopsOnce() {
        val profiler = DefaultGradleProfilerIntegration()
        val id = profiler.startProfiling()
        profiler.stopProfiling(id)
        assertFailsWith<IllegalArgumentException> { profiler.stopProfiling(id) }
    }
}
