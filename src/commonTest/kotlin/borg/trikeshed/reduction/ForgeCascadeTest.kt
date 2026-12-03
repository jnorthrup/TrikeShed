package borg.trikeshed.reduction

import borg.trikeshed.lib.*
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The Forge side of `reduction`: `LcncReductions.forgeCascade` and the `MultiMetricAccumulator` it folds into, with the merger a rereduce uses.
 * The oracle for the merger is the law of a rereduce: folding the parts of a list of rows and merging the parts equals folding the whole list.
 */
class ForgeCascadeTest {
    private fun row(vararg kv: Pair<String, Any>): Map<String, Any> = mapOf(*kv)

    private fun cascade(keys: List<String>, metrics: List<Pair<String, BuiltinReducer>>, rows: List<Map<String, Any>>) =
        LcncReductions.forgeCascade(keys, metrics).execute(SeriesCarrier(rows.toSeries()))

    private fun fold(metrics: List<Pair<String, BuiltinReducer>>, rows: List<Map<String, Any>>): MultiMetricAccumulator {
        val folder = LcncValueAlg.forgeMultiMetricReducer(metrics)
        return rows.fold(LcncValueAlg.emptyMultiMetricAccumulator()) { acc, r -> folder.fold(acc, r) }
    }

    private fun merge(vararg parts: MultiMetricAccumulator) = LcncValueAlg.forgeMerger().merge(parts.toList().toSeries())

    /** What a reader of an accumulator sees: its builders as text, since a StringBuilder has no equals. */
    private fun view(acc: MultiMetricAccumulator): List<Any?> =
        listOf(acc.sums, acc.counts, acc.mins, acc.maxs, acc.concatBuffers.mapValues { it.value.toString() }, acc.firstValues, acc.lastValues)

    @Test
    fun aCascadeGroupsByItsKeyColumnsInTheOrderItFirstSawThemAndReducesEachMetric() {
        val rows = listOf(
            row("region" to "US", "product" to "A", "sales" to 100.0, "count" to 1),
            row("region" to "US", "product" to "A", "sales" to 200.0, "count" to 1),
            row("region" to "EU", "product" to "B", "sales" to 150.0, "count" to 1),
            row("region" to "US", "product" to "B", "sales" to 50.0, "count" to 1),
        )
        val out = cascade(listOf("region", "product"), listOf("sales" to BuiltinReducer.SUM, "count" to BuiltinReducer.COUNT), rows)
        assertEquals(listOf(listOf("US", "A"), listOf("EU", "B"), listOf("US", "B")), out.map { it.key })
        assertEquals(listOf(300.0, 150.0, 50.0), out.map { it.accumulator.sums["sales"] })
        assertEquals(listOf(2, 1, 1), out.map { it.accumulator.counts["count"] })
    }

    @Test
    fun everyReducerTheAccumulatorBuildsAnswersWhatItsNameSays() {
        val metrics = listOf("v" to BuiltinReducer.SUM, "v" to BuiltinReducer.COUNT, "v" to BuiltinReducer.MIN, "v" to BuiltinReducer.MAX,
            "v" to BuiltinReducer.CONCAT, "v" to BuiltinReducer.FIRST, "v" to BuiltinReducer.LAST)
        val acc = fold(metrics, listOf(row("v" to 4), row("v" to 6), row("v" to 2)))
        assertEquals(12.0, acc.sums["v"])
        assertEquals(3, acc.counts["v"])
        assertEquals(2.0, acc.mins["v"])
        assertEquals(6.0, acc.maxs["v"])
        assertEquals("462", acc.concatBuffers["v"].toString())
        assertEquals(4, acc.firstValues["v"])
        assertEquals(2, acc.lastValues["v"])
    }

    @Test
    fun aRowWithoutTheColumnIsNeitherAMinimumNorAMaximumNorTextToConcatenate() {
        val metrics = listOf("v" to BuiltinReducer.MIN, "v" to BuiltinReducer.MAX, "v" to BuiltinReducer.CONCAT)
        val positive = fold(metrics, listOf(row("k" to "a", "v" to 5), row("k" to "a"), row("k" to "a", "v" to 7)))
        assertEquals(5.0, positive.mins["v"], "the minimum of 5 and 7")
        assertEquals(7.0, positive.maxs["v"])
        assertEquals("57", positive.concatBuffers["v"].toString(), "the text of the rows that have the column")
        val negative = fold(metrics, listOf(row("k" to "a"), row("k" to "a", "v" to -5), row("k" to "a", "v" to -7)))
        assertEquals(-7.0, negative.mins["v"])
        assertEquals(-5.0, negative.maxs["v"], "the maximum of -5 and -7 is not 0")
        val none = fold(metrics, listOf(row("k" to "a"), row("k" to "a")))
        assertEquals(emptyMap(), none.mins, "no value, no minimum")
        assertEquals(emptyMap(), none.maxs)
        assertEquals(emptyMap(), none.concatBuffers)
    }

    @Test
    fun aValueThatIsNotANumberIsNotAMinimumOrAMaximum() {
        val acc = fold(listOf("v" to BuiltinReducer.MIN, "v" to BuiltinReducer.MAX), listOf(row("v" to 5), row("v" to "abc"), row("v" to 7)))
        assertEquals(5.0, acc.mins["v"])
        assertEquals(7.0, acc.maxs["v"])
    }

    @Test
    fun aKeyColumnThatIsNotTextStillMakesAGroupOfItsOwnAndAMissingOneIsTheEmptyText() {
        val metrics = listOf("v" to BuiltinReducer.SUM)
        val numbers = cascade(listOf("k"), metrics, listOf(row("k" to 1, "v" to 10), row("k" to 2, "v" to 20), row("k" to 1, "v" to 5)))
        assertEquals(listOf(listOf("1"), listOf("2")), numbers.map { it.key })
        assertEquals(listOf(15.0, 20.0), numbers.map { it.accumulator.sums["v"] })
        val flags = cascade(listOf("k"), metrics, listOf(row("k" to true, "v" to 1), row("k" to false, "v" to 2)))
        assertEquals(listOf(listOf("true"), listOf("false")), flags.map { it.key })
        val missing = cascade(listOf("k"), metrics, listOf(row("v" to 1), row("k" to "x", "v" to 2), row("v" to 4)))
        assertEquals(listOf(listOf(""), listOf("x")), missing.map { it.key })
        assertEquals(listOf(5.0, 2.0), missing.map { it.accumulator.sums["v"] })
    }

    @Test
    fun theSumOfAGroupDoesNotDependOnTheOrderOfItsRows() {
        val values = listOf(0.1, 0.2, 0.3, 1e16, -1e16, 0.7, 0.05)
        val sums = (0 until 50).map { seed ->
            cascade(listOf("k"), listOf("v" to BuiltinReducer.SUM), values.shuffled(Random(seed)).map { row("k" to "a", "v" to it) }).single().accumulator.sums["v"]
        }.toSet()
        assertEquals(1, sums.size, "the sums of 50 shuffles: $sums")
    }

    @Test
    fun foldingThePartsAndMergingThemIsFoldingTheWhole() {
        val metrics = listOf("a" to BuiltinReducer.SUM, "a" to BuiltinReducer.COUNT, "a" to BuiltinReducer.MIN, "a" to BuiltinReducer.MAX,
            "a" to BuiltinReducer.FIRST, "a" to BuiltinReducer.LAST, "c" to BuiltinReducer.CONCAT, "c" to BuiltinReducer.FIRST, "c" to BuiltinReducer.LAST)
        val numbers = listOf(0.1, 0.2, 0.3, 1e16, -1e16, 3.75, -2.5, 1.0, 0.05)
        val texts = listOf("", "x", "yz", "q")
        for (seed in 0 until 300) {
            val random = Random(seed)
            val rows = List(random.nextInt(0, 14)) {
                buildMap<String, Any> {
                    if (random.nextInt(4) > 0) put("a", numbers[random.nextInt(numbers.size)])
                    if (random.nextInt(4) > 0) put("c", texts[random.nextInt(texts.size)])
                }
            }
            val cuts = (0 until random.nextInt(0, 4)).map { random.nextInt(0, rows.size + 1) }.sorted()
            val bounds = listOf(0) + cuts + listOf(rows.size)
            val parts = (0 until bounds.size - 1).map { fold(metrics, rows.subList(bounds[it], bounds[it + 1])) }
            assertEquals(view(fold(metrics, rows)), view(merge(*parts.toTypedArray())), "seed $seed, cuts $cuts, rows $rows")
        }
    }

    @Test
    fun aSumMergedFromPartsIsTheSumOfTheWholeEvenWhenOneFoldAbsorbsWhatTheOtherKept() {
        // rows 1.0, 1.0, 1e16 | -1e16: the whole sorts to -1e16, 1, 1, 1e16 and loses both ones; the first part alone keeps them (2 + 1e16)
        val metrics = listOf("v" to BuiltinReducer.SUM)
        val first = fold(metrics, listOf(row("v" to 1.0), row("v" to 1.0), row("v" to 1e16)))
        val second = fold(metrics, listOf(row("v" to -1e16)))
        val whole = fold(metrics, listOf(row("v" to 1.0), row("v" to 1.0), row("v" to 1e16), row("v" to -1e16)))
        assertEquals(whole.sums["v"], merge(first, second).sums["v"])
        assertEquals(whole.sums["v"], merge(second, first).sums["v"], "in the other order too")
    }

    @Test
    fun mergingTwoPartsKeepsTheFirstOfTheEarlierAndTheLastOfTheLater() {
        val metrics = listOf("v" to BuiltinReducer.FIRST, "v" to BuiltinReducer.LAST)
        val earlier = fold(metrics, listOf(row("v" to 1), row("v" to 2)))
        val later = fold(metrics, listOf(row("v" to 3), row("v" to 4)))
        val merged = merge(earlier, later)
        assertEquals(1, merged.firstValues["v"])
        assertEquals(4, merged.lastValues["v"])
    }

    @Test
    fun mergeLeavesTheAccumulatorsItWasGivenAsTheyWere() {
        val metrics = listOf("v" to BuiltinReducer.CONCAT, "v" to BuiltinReducer.SUM, "v" to BuiltinReducer.FIRST)
        val first = fold(metrics, listOf(row("v" to "x")))
        val second = fold(metrics, listOf(row("v" to "y")))
        val before = view(first)
        assertEquals("xy", merge(first, second).concatBuffers["v"].toString())
        assertEquals(before, view(first), "the first part after the merge")
        assertEquals("x", first.concatBuffers["v"].toString())
        assertEquals("xy", merge(first, second).concatBuffers["v"].toString(), "the same merge again")
    }

    @Test
    fun withLeavesTheAccumulatorItWasCalledOnAsItWas() {
        val one = LcncValueAlg.emptyMultiMetricAccumulator().with("v", BuiltinReducer.CONCAT, "x")
        val two = one.with("v", BuiltinReducer.CONCAT, "y")
        assertEquals("x", one.concatBuffers["v"].toString())
        assertEquals("xy", two.concatBuffers["v"].toString())
    }

    @Test
    fun partsThatCountedDifferentColumnsMergeToBothAndAColumnOnOneSideIsKept() {
        val metrics = listOf("x" to BuiltinReducer.MIN, "x" to BuiltinReducer.MAX, "x" to BuiltinReducer.CONCAT, "y" to BuiltinReducer.MIN, "y" to BuiltinReducer.CONCAT)
        val onlyX = fold(metrics, listOf(row("x" to 3), row("x" to 5)))
        val onlyY = fold(metrics, listOf(row("y" to 9)))
        for (merged in listOf(merge(onlyX, onlyY), merge(onlyY, onlyX))) {
            assertEquals(mapOf("x" to 3.0, "y" to 9.0), merged.mins)
            assertEquals(mapOf("x" to 5.0), merged.maxs)
            assertEquals(mapOf("x" to "35", "y" to "9"), merged.concatBuffers.mapValues { it.value.toString() })
        }
    }

    @Test
    fun aRowWithoutTheColumnAddsNothingToASum() {
        val acc = fold(listOf("v" to BuiltinReducer.SUM), listOf(row("v" to 4), row("k" to "a"), row("v" to 6), row("v" to "abc")))
        assertEquals(10.0, acc.sums["v"])
    }

    @Test
    fun aReducerTheAccumulatorDoesNotBuildIsRefusedNotAnsweredWithNothing() {
        val acc = LcncValueAlg.emptyMultiMetricAccumulator()
        for (reducer in listOf(BuiltinReducer.AVG, BuiltinReducer.STDDEV, BuiltinReducer.PERCENTILE_50, BuiltinReducer.PERCENTILE_95,
            BuiltinReducer.PERCENTILE_99, BuiltinReducer.PAIR_BEFORE_AFTER, BuiltinReducer.EIGSORT_BY_DEPTH)) {
            assertFailsWith<IllegalArgumentException>("$reducer") { acc.with("v", reducer, 4) }
        }
    }

    @Test
    fun partsBuiltByHandWithOnlyTheirSumsMergeToTheSumOfThem() {
        val x = MultiMetricAccumulator(sums = mapOf("x" to 5.0))
        val xy = MultiMetricAccumulator(sums = mapOf("x" to 7.0, "y" to 1.5))
        assertEquals(mapOf("x" to 12.0, "y" to 1.5), merge(x, xy).sums)
        assertEquals(mapOf("x" to 12.0, "y" to 1.5), merge(xy, x).sums)
    }

    @Test
    fun theCrmsFieldsOfPartsAreCarriedThroughAMerge() {
        val low = ConflictCell(callsiteHash = 1, depth = 1)
        val high = ConflictCell(callsiteHash = 2, depth = 5)
        val merged = merge(
            MultiMetricAccumulator(beforeAfterPairs = listOf("a" to "b"), depthSortedCells = listOf(low)),
            MultiMetricAccumulator(beforeAfterPairs = listOf("c" to "d"), depthSortedCells = listOf(high)),
        )
        assertEquals(listOf<Pair<Any?, Any?>>("a" to "b", "c" to "d"), merged.beforeAfterPairs)
        assertEquals(listOf(high, low), merged.depthSortedCells, "deepest first")
    }

    @Test
    fun mergingNoPartsIsTheEmptyAccumulatorAndMergingOneIsThatOne() {
        assertEquals(view(LcncValueAlg.emptyMultiMetricAccumulator()), view(merge()))
        val one = fold(listOf("v" to BuiltinReducer.SUM, "v" to BuiltinReducer.CONCAT), listOf(row("v" to 3), row("v" to 4)))
        assertEquals(view(one), view(merge(one)))
    }

    @Test
    fun theCheckpointsOfACascadeHoldItsThreePhasesAndItsOutputIsWhatExecuteAnswers() {
        val reduction = LcncReductions.forgeCascade(listOf("k"), listOf("v" to BuiltinReducer.SUM))
        val rows = listOf(row("k" to "a", "v" to 1), row("k" to "b", "v" to 2), row("k" to "a", "v" to 4))
        val result = reduction.executeWithCheckpoints(SeriesCarrier(rows.toSeries()))
        assertEquals(setOf(ReductionPhase.MAP, ReductionPhase.REDUCE, ReductionPhase.REREDUCE), result.stageOutputs.keys)
        assertEquals(listOf(listOf("a"), listOf("b")), result.output.map { it.key })
        assertEquals(listOf(5.0, 2.0), result.output.map { it.accumulator.sums["v"] })
        assertTrue(result.output.size == reduction.execute(SeriesCarrier(rows.toSeries())).size)
    }
}
