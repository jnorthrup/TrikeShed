package borg.trikeshed.lib

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Series operations against the List they stand in for. */
class SeriesOpsTest {
    private val random = Random(20261127)

    @Test
    fun binarySearchOfASortedIntSeriesAnswersAsTheStdlibDoes() {
        repeat(500) {
            val sorted = List(random.nextInt(0, 40)) { random.nextInt(-20, 20) }.distinct().sorted()
            val series = sorted.toSeries()
            for (probe in -22..22) assertEquals(sorted.binarySearch(probe), series.binarySearch(probe), "$sorted $probe")
        }
    }

    @Test
    fun binarySearchWithRepeatedValuesLandsOnAnEqualOneOrOnTheInsertionPoint() {
        repeat(500) {
            val sorted = List(random.nextInt(0, 40)) { random.nextInt(-5, 5) }.sorted()
            val series = sorted.toSeries()
            for (probe in -7..7) {
                val at = series.binarySearch(probe)
                if (probe in sorted) assertEquals(probe, sorted[at], "$sorted $probe -> $at")
                else assertEquals(sorted.count { it < probe }, -at - 1, "$sorted $probe -> $at")
            }
        }
    }

    @Test
    fun getOrNullIsNullOutsideTheBoundsOnBothSides() {
        val series = _l["a", "b", "c"].toSeries()
        assertEquals("a", series.getOrNull(0))
        assertEquals("c", series.getOrNull(2))
        assertNull(series.getOrNull(3))
        assertNull(series.getOrNull(Int.MAX_VALUE))
        assertNull(series.getOrNull(-1))
        assertNull(series.getOrNull(Int.MIN_VALUE))
        assertNull(emptyList<String>().toSeries().getOrNull(0))
    }

    @Test
    fun aRangeDividedIntoPartsIsCoveredOnceInOrderWhereverItStarts() {
        for (first in _l[0, 1, 5, -7, 100]) for (size in 1..40) for (parts in 1..size.coerceAtMost(9)) {
            val range = first until first + size
            val split = (range / parts).toList()
            assertEquals(parts, split.size, "$range / $parts")
            assertEquals(range.toList(), split.flatMap { it.toList() }, "$range / $parts")
            assertEquals(List(parts - 1) { size / parts }, split.dropLast(1).map { it.count() }, "$range / $parts")
        }
        assertEquals(_l["0..3", "4..7", "8..11"], (0..11).div(3).toList().map { it.toString() }, "the doc comment's own example")
    }

    @Test
    fun aSeriesDividedIntoPartsIsCoveredOnceInOrderAndTheLastTakesTheRemainder() {
        for (size in 0..40) for (parts in 1..9) {
            val series = List(size) { it * 3 }.toSeries()
            val split = (series / parts).toList().map { it.toList() }
            assertEquals(parts, split.size, "$size / $parts")
            assertEquals(series.toList(), split.flatten(), "$size / $parts")
            assertEquals(List(parts - 1) { size / parts }, split.dropLast(1).map { it.size }, "$size / $parts")
        }
    }

    @Test
    fun takeDropAndReversedAreTheListOnes() {
        val list = List(7) { it * it }
        val series = list.toSeries()
        for (n in 0..10) {
            assertEquals(list.take(n), series.take(n).toList(), "take $n")
            assertEquals(list.drop(n), series.drop(n).toList(), "drop $n")
            assertEquals(list.dropLast(n), series.dropLast(n).toList(), "dropLast $n")
        }
        assertEquals(list.reversed(), series.reversed().toList())
        assertEquals(list.zipWithNext().map { it.first to it.second }, series.zipWithNext().toList().map { it.a to it.b })
    }

    @Test
    fun aKillbagRemovesTheIndicesItNamesAndIgnoresTheOthers() {
        repeat(300) {
            val list = List(random.nextInt(0, 12)) { random.nextInt(100) }
            val bag = List(random.nextInt(0, 6)) { random.nextInt(-2, 15) }
            assertEquals(list.filterIndexed { i, _ -> i !in bag }, (list.toSeries() - bag.toSeries()).toList(), "$list - $bag")
        }
    }
}
