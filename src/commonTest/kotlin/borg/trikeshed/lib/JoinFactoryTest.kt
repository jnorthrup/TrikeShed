package borg.trikeshed.lib

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The `⋈` forms PRELOAD.md states: named, literal, converted, indexed and zipped. */
class JoinFactoryTest {
    @Test
    fun namedLiteralAndConvertedFormsBuildTheSameJoin() {
        for (join in s_[`⋈`("name", 42), `⋈`["name", 42], `⋈`("name" to 42)].view) {
            assertEquals("name", join.a)
            assertEquals(42, join.b)
        }
    }

    @Test
    fun indexedFormIsALazySeriesOfItsDomain() {
        var calls = 0
        val indexed = `⋈`(4) { i -> calls++; i * i }
        assertEquals(0, calls)
        assertEquals(4, indexed.size)
        assertEquals(9, indexed[3])
        assertEquals(1, calls)
    }

    @Test
    fun zipPairsByPositionAndRefusesUnequalSizes() {
        val indexed = `⋈`(4) { i -> i * i }
        val zipped = `⋈`.zip(indexed, indexed)
        assertEquals(4, zipped.size)
        assertEquals(4, zipped[2].a)
        assertEquals(4, zipped[2].b)
        assertFailsWith<IllegalArgumentException> { `⋈`.zip(indexed, `⋈`(3) { i -> i }) }
    }
}
