package borg.trikeshed.parse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** The traversal limits that decide whether a value is shown or stored: each one's name, and what the clock may not do. */
class ValueBudgetTest {
    private fun nested(depth: Int): Any? {
        var value: Any? = 1
        repeat(depth) { value = listOf(value) }
        return value
    }

    /** A one-element list whose traversal stalls once, as a descheduled thread or a collection pause does. */
    private fun stalledFor(millis: Int) = object : AbstractList<Any?>() {
        override val size = 1
        override fun get(index: Int): Any? {
            val started = TimeSource.Monotonic.markNow()
            while (started.elapsedNow() < millis.milliseconds) { /* wait */ }
            return 1
        }
    }

    @Test
    fun eachLimitIsNamed() {
        // a number counts 32 characters, a null or Boolean 5, a string its length, and a container key is visited like a value
        assertNull(ValueBudget(maxNodes = 10, maxChars = 200, maxDepth = 3).violation(mapOf("a" to listOf(1, 2, "x"))))
        assertEquals("work_limit", ValueBudget(maxNodes = 10).violation(List(20) { null }))
        assertEquals("depth_limit", ValueBudget(maxDepth = 3).violation(nested(5)))
        assertEquals("payload_limit", ValueBudget(maxChars = 50).violation(listOf("x".repeat(51))))
        assertEquals("payload_limit", ValueBudget(maxChars = 5).violation(mapOf("abcdefghij" to 1)))
        assertEquals("unsupported_value", ValueBudget().violation(object {}))
    }

    @Test
    fun aStallOfOneHundredAndTwentyMillisecondsDoesNotMakeASmallValueInvalid() {
        assertNull(ValueBudget().violation(stalledFor(120)))
    }

    @Test
    fun anExplicitClockStillStopsASlowTraversal() {
        assertEquals("time_limit", ValueBudget(maxMillis = 10).violation(stalledFor(60)))
    }
}
