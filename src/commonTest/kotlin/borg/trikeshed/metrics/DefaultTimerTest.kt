package borg.trikeshed.metrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A [DefaultTimer]'s total is the sum of what it recorded, whatever the sum's size. A total is a Double of seconds, and a Double's
 * text is in exponent form below a millisecond and from ten million seconds up (on the JVM; other targets differ in where), so a total
 * read through that text failed at both ends, and a timer with it could not be exported.
 */
class DefaultTimerTest {
    @Test fun aRecordingOfAnySizeIsReadBackAsItWas() {
        for (recorded in listOf(1.nanoseconds, 50.microseconds, 999.microseconds, 1.milliseconds, 3.seconds, 9_999_999.seconds, 10_000_000.seconds)) {
            val timer = DefaultTimer("t")
            timer.record(recorded)
            assertEquals(recorded, timer.getTotalTime(), "one recording of $recorded")
            assertEquals(1L, timer.getCount())
        }
    }

    @Test fun theTotalIsTheSumOfEveryRecording() {
        val small = DefaultTimer("small")
        repeat(1000) { small.record(10.microseconds) }
        assertEquals(10.milliseconds, small.getTotalTime(), "a thousand recordings of 10 microseconds")
        assertEquals(1000L, small.getCount())
        val large = DefaultTimer("large")
        large.record(10_000_000.seconds)
        large.record(10_000_000.seconds)
        assertEquals(20_000_000.seconds, large.getTotalTime(), "two recordings of 10,000,000 seconds")
    }

    @Test fun aTimerThatRecordedNothingTotalsZero() {
        assertEquals(Duration.ZERO, DefaultTimer("t").getTotalTime())
    }
}
