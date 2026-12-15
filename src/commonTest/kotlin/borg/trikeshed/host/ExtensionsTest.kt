package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExtensionsTest {
    @Test
    fun beforeRunsInOrderAndMayAnswer() {
        val log = mutableListOf<String>()
        val point = Extensible<Int, String>("test.point") { n -> log += "orig $n"; "r$n" }
        point.before(1) { log += "b1" }
        point.before(-1) { log += "b-1" }
        point.before { log += "b0"; it.result = "answered" }
        assertEquals("answered", point.call(3))
        assertEquals(listOf("b-1", "b0", "b1"), log)
    }

    @Test
    fun aBeforeMayChangeTheArgument() {
        val point = Extensible<Int, Int>("test.double") { n -> n * 2 }
        point.before { it.arg = it.arg + 1 }
        assertEquals(8, point.call(3))
    }

    @Test
    fun afterSeesTheExceptionAndMayClearIt() {
        val point = Extensible<Int, String>("test.fails") { error("boom") }
        var seen: Throwable? = null
        point.after {
            seen = it.exception
            it.exception = null
            it.result = "recovered"
        }
        assertEquals("recovered", point.call(1))
        assertTrue(seen is IllegalStateException)
    }

    @Test
    fun anUnclearedExceptionIsRethrown() {
        val point = Extensible<Int, String>("test.fails") { error("boom") }
        assertFailsWith<IllegalStateException> { point.call(1) }
    }

    @Test
    fun anExtensionExceptionStopsTheExtensionsBehindIt() {
        val log = mutableListOf<String>()
        val point = Extensible<Int, String>("test.point") { "r" }
        point.before { throw IllegalArgumentException("stop") }
        point.before { log += "never" }
        point.after { log += "never after" }
        assertFailsWith<IllegalArgumentException> { point.call(0) }
        assertFalse("never" in log)
        assertFalse("never after" in log)
    }

    @Test
    fun wrapSurroundsEverythingLowestOrderOutermost() {
        val log = mutableListOf<String>()
        val point = Extensible<Int, String>("test.point") { _ -> log += "orig"; "r" }
        point.before { log += "before" }
        point.after { log += "after" }
        point.wrap(1) { _, proceed -> log += "w1 in"; val r = proceed(); log += "w1 out"; r }
        point.wrap(-1) { _, proceed -> log += "w-1 in"; val r = proceed(); log += "w-1 out"; r }
        assertEquals("r", point.call(0))
        assertEquals(listOf("w-1 in", "w1 in", "before", "orig", "after", "w1 out", "w-1 out"), log)
    }

    @Test
    fun wrapMayRepeatOrSkip() {
        var n = 0
        val point = Extensible<Int, Int>("test.count") { n += it; n }
        point.wrap { _, proceed -> proceed(); proceed() }
        assertEquals(2, point.call(1))
    }

    @Test
    fun extrasAreSharedInOneCallAndGoneInTheNext() {
        val point = Extensible<Int, Int>("test.extras") { it }
        point.before { it.extras["seen"] = (it.extras["seen"] as? Int ?: 0) + 1 }
        point.after { it.extras["seen"] = (it.extras["seen"] as? Int ?: 0) + 1 }
        point.call(0)
        point.call(0)
        val atStart = mutableListOf<Any?>()
        point.wrap { call, proceed -> atStart += call.extras["seen"]; proceed() }
        point.call(0)
        assertEquals(listOf<Any?>(null), atStart) // a fresh call starts empty
    }
}
