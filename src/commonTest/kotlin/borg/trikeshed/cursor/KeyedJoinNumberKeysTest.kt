package borg.trikeshed.cursor

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `join` keys integral numbers as Long and fractions as Double, "so `1` and `1.0` meet" (its doc comment): a number meets the numbers equal to
 * it and no others. On Kotlin/JS `is Int` is true of a fraction, and the key of 0.5 was the Long 0, so it met every row keyed 0.
 */
class KeyedJoinNumberKeysTest {
    private fun rows(vararg keys: Any?): Cursor =
        keys.mapIndexed { i, k -> cellsToRowVec(listOf<Any?>(k, "r$i").toSeries(), listOf<CharSequence>("k", "v").toSeries()) }.toSeries()

    private fun pairs(joined: Cursor): List<Pair<Any?, Any?>> =
        (0 until joined.size).map { i -> val cells = joined[i].values; cells[1] to cells[3] }

    private fun meet(left: Cursor, right: Cursor) = pairs(join(left, right, intArrayOf(0) j intArrayOf(0)))

    @Test
    fun aFractionMeetsTheNumbersEqualToItAndNoWholeNumberItWouldBeCutTo() {
        val left = rows(0.5, 0, 1.5, 2.0, -0.5, 4294967296.5)
        val right = rows(0, 0.5, 1.5, 2, -0.5, 4294967296.0, 4294967296.5)
        assertEquals(listOf("r0" to "r1", "r1" to "r0", "r2" to "r2", "r3" to "r3", "r4" to "r4", "r5" to "r6"), meet(left, right))
    }

    @Test
    fun aWholeNumberMeetsItselfWhateverTypeItIsWrittenIn() {
        val left = rows(1, 2L, 3.0, 10_000_000_000L, 1e10, -4)
        val right = rows(1.0, 2, 3L, 1e10, 10_000_000_000L, -4.0)
        assertEquals(listOf("r0" to "r0", "r1" to "r1", "r2" to "r2", "r3" to "r3", "r3" to "r4", "r4" to "r3", "r4" to "r4", "r5" to "r5"), meet(left, right))
    }

    @Test
    fun aNumberBeyondTheLongRangeMeetsNoLongAndNoOtherNumber() {
        // Double.toLong saturates: 1e300, 1e19 and 2^63 as a double were all the key Long.MAX_VALUE, so they met each other and it, on every target
        val left = rows(1e300, 1e19, 9.223372036854775807E18, -1e300, Double.NaN, Double.POSITIVE_INFINITY)
        val right = rows(Long.MAX_VALUE, Long.MIN_VALUE, 0, 1e19, 1e300, 9.223372036854775807E18, -1e300)
        assertEquals(listOf("r0" to "r4", "r1" to "r3", "r2" to "r5", "r3" to "r6"), meet(left, right), "each meets its own value; NaN and +Infinity meet nothing here")
    }

    @Test
    fun aNumberInAFractionOfAnotherKeyColumnIsKeyedByItsOwnValueToo() {
        val two = { a: Any?, b: Any?, v: String -> cellsToRowVec(listOf<Any?>(a, b, v).toSeries(), listOf<CharSequence>("a", "b", "v").toSeries()) }
        val left: Cursor = listOf(two(1, 0.5, "l0"), two(1, 0, "l1")).toSeries()
        val right: Cursor = listOf(two(1, 0, "r0"), two(1, 0.5, "r1")).toSeries()
        val joined = join(left, right, intArrayOf(0, 1) j intArrayOf(0, 1))
        assertEquals(listOf("l0" to "r1", "l1" to "r0"), (0 until joined.size).map { i -> val cells = joined[i].values; cells[2] to cells[5] })
    }
}
