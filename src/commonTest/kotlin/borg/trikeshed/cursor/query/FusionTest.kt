package borg.trikeshed.cursor.query

import borg.trikeshed.cursor.*
import borg.trikeshed.lib.*
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Evoke's fusion (`cursor/query/Fusion.kt`). The values are worked out by hand from the formulas its doc comments give (RRF is `1 / (rrfK + rank)`, each
 * normalizer by its name), the order and the cuts by the rules it states, and a naive model written from the doc comment, one step per sentence, reads
 * random candidate sets the same way. The model was written after reading the code, so it can share a misreading the code and its comment share; the
 * hand-worked values are the independent part.
 */
class FusionTest {
    private fun close(expected: Double, actual: Double, what: String) =
        assertTrue(abs(expected - actual) <= 1e-12 * maxOf(1.0, abs(expected)), "$what: expected $expected, got $actual")

    private fun cand(source: String, id: Any?, raw: Double, rank: Int? = null, weight: Double = 1.0, normalizer: Normalizer? = null, direction: Direction = Direction.HIGHER_IS_BETTER) =
        Candidate(source, id, raw, rank, weight, normalizer, direction)

    private val r61 = 0.01639344262295082   // 1 / 61
    private val r62 = 0.016129032258064516  // 1 / 62
    private val r63 = 0.015873015873015872  // 1 / 63
    private val r65 = 0.015384615384615385  // 1 / 65

    @Test
    fun rrfScoresOneOverRrfKPlusRankAndSumsAcrossSources() {
        // the candidates arrive interleaved, and b's values overlap a's, so a source's positions are its own only if the sort groups by source first
        val hits = fuseCandidates(listOf(
            cand("a", 1, 9.0), cand("b", 2, 7.0), cand("a", 2, 5.0), cand("b", 3, 6.0), cand("a", 3, 1.0), cand("b", 4, 0.5),
        ))
        assertEquals(listOf(2, 3, 1, 4), hits.map { it.id })
        close(r61 + r62, hits[0].score, "id 2: rank 2 in a, rank 1 in b")
        close(r62 + r63, hits[1].score, "id 3: rank 3 in a, rank 2 in b")
        close(r61, hits[2].score, "id 1: rank 1 in a")
        close(r63, hits[3].score, "id 4: rank 3 in b")
        assertEquals(listOf("a", "b"), hits[0].sources)
        assertEquals(listOf(5.0, 7.0), hits[0].raw.toList())
        assertEquals(listOf(2, 1), hits[0].ranks.toList())
        assertEquals(2, hits[0].sourceCount)
        close(r62, hits[0].normalized[0], "normalized of id 2 in a")
        close(r61, hits[0].weighted[1], "weighted of id 2 in b")
    }

    @Test
    fun equalValuesInASourceRankByIdAscending() {
        val hits = fuseCandidates(listOf(cand("s", 2, 5.0), cand("s", 1, 5.0), cand("s", 3, 5.0)))
        assertEquals(listOf(1, 2, 3), hits.map { it.id })
        close(r61, hits[0].score, "id 1 is first of the equal values")
        close(r62, hits[1].score, "id 2")
        close(r63, hits[2].score, "id 3")
    }

    @Test
    fun whenTheWeightedScoresOfADuplicateTieTheLowerRankSurvives() {
        // SCORE with the identity: the same raw value twice under one id; the first carries the given rank 3, the second takes position 2
        val hits = fuseCandidates(listOf(cand("s", 1, 5.0, rank = 3), cand("s", 1, 5.0)), k = 10, method = FusionMethod.SCORE)
        assertEquals(listOf(2), hits.single().ranks.toList())
        assertEquals(5.0, hits.single().score)
    }

    @Test
    fun eachNormalizerOfScoreFusionHasItsFormula() {
        val raws = listOf(10.0, 20.0, 30.0, 40.0)
        val sd = sqrt(125.0) // the mean is 25 and the variance (225 + 25 + 25 + 225) / 4 = 125
        val expected = mapOf(
            null to listOf(10.0, 20.0, 30.0, 40.0),                              // the default for a higher-is-better source is IDENTITY
            Normalizer.IDENTITY to listOf(10.0, 20.0, 30.0, 40.0),
            Normalizer.NEGATIVE_DISTANCE to listOf(-10.0, -20.0, -30.0, -40.0),
            Normalizer.INVERSE_DISTANCE to listOf(1.0 / 11, 1.0 / 21, 1.0 / 31, 1.0 / 41), // epsilon 1.0: 1 / max(1, raw + 1)
            Normalizer.MINMAX to listOf(0.0, 1.0 / 3, 2.0 / 3, 1.0),
            Normalizer.ZSCORE to listOf(-15.0 / sd, -5.0 / sd, 5.0 / sd, 15.0 / sd),
            Normalizer.RANK to listOf(0.25, 1.0 / 3, 0.5, 1.0), // the best (40) is rank 1
        )
        for ((normalizer, want) in expected) {
            val hits = fuseCandidates(raws.mapIndexed { i, v -> cand("s", i + 1, v, normalizer = normalizer) }, k = 10, method = FusionMethod.SCORE, epsilon = 1.0)
            val byId = hits.associateBy { it.id }
            for (i in 0 until 4) close(want[i], byId.getValue(i + 1).normalized[0], "$normalizer of ${raws[i]}")
            assertEquals((0 until 4).sortedByDescending { want[it] }.map { it + 1 }, hits.map { it.id }, "$normalizer: the result is in descending order of the hand-worked values")
        }
    }

    @Test
    fun aSourceOfOneValueNormalizesToOneUnderMinmaxAndZeroUnderZscore() {
        val same = listOf(cand("s", 1, 5.0), cand("s", 2, 5.0), cand("s", 3, 5.0))
        val minmax = fuseCandidates(same.map { it.copy(normalizer = Normalizer.MINMAX) }, k = 10, method = FusionMethod.SCORE)
        assertEquals(listOf(1.0, 1.0, 1.0), minmax.map { it.score }, "max == min: 1")
        for (direction in Direction.entries) {
            val zscore = fuseCandidates(same.map { it.copy(normalizer = Normalizer.ZSCORE, direction = direction) }, k = 10, method = FusionMethod.SCORE)
            assertEquals(listOf(0.0, 0.0, 0.0), zscore.map { it.score }, "standard deviation 0: 0 ($direction)")
        }
    }

    @Test
    fun aLowerIsBetterSourceRanksAscendingAndTheDirectionAwareNormalizersFlip() {
        val lower = Direction.LOWER_IS_BETTER
        val raws = listOf(10.0, 20.0, 30.0, 40.0)
        val sd = sqrt(125.0)
        val expected = mapOf(
            null to listOf(-10.0, -20.0, -30.0, -40.0),                          // the default for a lower-is-better source is NEGATIVE_DISTANCE
            Normalizer.IDENTITY to listOf(-10.0, -20.0, -30.0, -40.0),
            Normalizer.MINMAX to listOf(1.0, 2.0 / 3, 1.0 / 3, 0.0),
            Normalizer.ZSCORE to listOf(15.0 / sd, 5.0 / sd, -5.0 / sd, -15.0 / sd),
            Normalizer.RANK to listOf(1.0, 0.5, 1.0 / 3, 0.25),                  // the smallest (10) is rank 1
        )
        for ((normalizer, want) in expected) {
            val hits = fuseCandidates(raws.mapIndexed { i, v -> cand("s", i + 1, v, normalizer = normalizer, direction = lower) }, k = 10, method = FusionMethod.SCORE)
            val byId = hits.associateBy { it.id }
            for (i in 0 until 4) close(want[i], byId.getValue(i + 1).normalized[0], "$normalizer lower, raw ${raws[i]}")
            assertEquals(listOf(1, 2, 3, 4), (1..4).map { byId.getValue(it).ranks[0] }, "$normalizer: ascending raw, the best first")
        }
        // within one source the lower-is-better candidates rank before the higher-is-better ones
        val mixed = fuseCandidates(listOf(cand("m", 1, 5.0), cand("m", 2, 1.0, direction = lower)))
        assertEquals(1, mixed.single { it.id == 2 }.ranks[0])
        assertEquals(2, mixed.single { it.id == 1 }.ranks[0])
    }

    @Test
    fun aWeightMultipliesTheWeightedScoreAndNotTheNormalizedOne() {
        val hits = fuseCandidates(listOf(cand("a", 1, 1.0, weight = 2.5), cand("b", 1, 1.0, weight = 0.5)))
        close(2.5 * r61 + 0.5 * r61, hits.single().score, "the sum of the weighted scores")
        close(r61, hits.single().normalized[0], "normalized is not weighted")
        close(2.5 * r61, hits.single().weighted[0], "weighted in a")
        close(0.5 * r61, hits.single().weighted[1], "weighted in b")
    }

    @Test
    fun candidatesWithoutAnIdOrWithANonFiniteValueAreDroppedBeforeAnyPositionIsGiven() {
        val hits = fuseCandidates(listOf(
            cand("a", 1, 10.0), cand("a", null, 99.0), cand("a", 5, Double.NaN), cand("a", 6, Double.POSITIVE_INFINITY), cand("a", 7, Double.NEGATIVE_INFINITY), cand("a", 2, 5.0),
        ))
        assertEquals(listOf(1, 2), hits.map { it.id })
        close(r61, hits[0].score, "id 1 is first: the dropped ones took no position")
        close(r62, hits[1].score, "id 2 is second")
        assertEquals(emptyList(), fuseCandidates(emptyList()))
        assertEquals(emptyList(), fuseCandidates(listOf(cand("a", null, 1.0), cand("a", 1, Double.NaN))))
    }

    @Test
    fun aNegativeRankDropsItsCandidateAfterItHasShapedThePositionsAndTheStatistics() {
        val candidates = listOf(cand("s", 1, 10.0), cand("s", 2, 100.0, rank = -1), cand("s", 3, 30.0))
        val rrf = fuseCandidates(candidates)
        assertEquals(listOf(3, 1), rrf.map { it.id }, "id 2 is gone")
        close(r62, rrf[0].score, "id 3 is the second of the three by value, so rank 2")
        close(r63, rrf[1].score, "id 1 is the third")
        val minmax = fuseCandidates(candidates.map { it.copy(normalizer = Normalizer.MINMAX) }, k = 10, method = FusionMethod.SCORE)
        close(20.0 / 90.0, minmax.single { it.id == 3 }.score, "the dropped 100 is still the maximum")
        close(0.0, minmax.single { it.id == 1 }.score, "id 1 is the minimum")
    }

    @Test
    fun aGivenRankReplacesThePositionAndZeroOrNullDerivesIt() {
        val hits = fuseCandidates(listOf(cand("s", 1, 9.0, rank = 5), cand("s", 2, 5.0, rank = 0), cand("s", 3, 1.0)))
        val byId = hits.associateBy { it.id }
        close(r65, byId.getValue(1).score, "rank 5 given")
        close(r62, byId.getValue(2).score, "rank 0 derives position 2")
        close(r63, byId.getValue(3).score, "no rank derives position 3")
    }

    @Test
    fun theBestCandidatePerSourceAndIdSurvivesAndTheDuplicateStillTookAPosition() {
        // by value in source a: 9.0 (id 1) is position 1, 7.0 (id 1 again) position 2, 5.0 (id 2) position 3
        val hits = fuseCandidates(listOf(cand("a", 1, 9.0), cand("a", 1, 7.0), cand("a", 2, 5.0)))
        assertEquals(listOf(1, 2), hits.map { it.id })
        close(r61, hits[0].score, "id 1 keeps its better candidate (rank 1, raw 9)")
        assertEquals(listOf(9.0), hits[0].raw.toList())
        assertEquals(listOf(1), hits[0].ranks.toList())
        close(r63, hits[1].score, "id 2 is third: the duplicate of id 1 took position 2")
    }

    @Test
    fun sourcesGroupByIdInNameOrderAndAnEmptySourceNameIsSource() {
        val hits = fuseCandidates(listOf(cand("b", 1, 2.0), cand("", 1, 3.0), cand("a", 1, 1.0)))
        assertEquals(listOf("a", "b", "source"), hits.single().sources)
        assertEquals(listOf(1.0, 2.0, 3.0), hits.single().raw.toList())
    }

    @Test
    fun theResultIsOrderedByScoreThenIdNumbersNumericallyAndTextLexically() {
        val numbers = fuseCandidates(listOf(cand("a", 10, 1.0), cand("b", 9, 1.0)))
        assertEquals(listOf(9, 10), numbers.map { it.id }, "equal scores: 9 before 10 as numbers")
        val text = fuseCandidates(listOf(cand("a", "10", 1.0), cand("b", "9", 1.0)))
        assertEquals(listOf("10", "9"), text.map { it.id }, "equal scores: \"10\" before \"9\" as text")
        val unequal = fuseCandidates(listOf(cand("a", 1, 1.0), cand("a", 2, 0.5), cand("b", 2, 1.0)))
        assertEquals(listOf(2, 1), unequal.map { it.id }, "the higher score first whatever the id")
    }

    @Test
    fun kCutsTheResultAndIsClampedAtZero() {
        val candidates = listOf(cand("s", 1, 4.0), cand("s", 2, 3.0), cand("s", 3, 2.0), cand("s", 4, 1.0))
        assertEquals(listOf(1, 2), fuseCandidates(candidates, k = 2).map { it.id })
        assertEquals(emptyList(), fuseCandidates(candidates, k = 0))
        assertEquals(emptyList(), fuseCandidates(candidates, k = -3))
        assertEquals(4, fuseCandidates(candidates, k = 100).size)
    }

    @Test
    fun rrfKAndEpsilonAreClampedAtTheirFloors() {
        val one = listOf(cand("s", 1, 1.0))
        for (rrfK in listOf(0.0, -5.0)) close(1.0 / (1e-6 + 1.0), fuseCandidates(one, rrfK = rrfK).single().score, "rrfK $rrfK clamps to 1e-6")
        for (epsilon in listOf(0.0, -1.0)) {
            val zero = listOf(cand("s", 1, 0.0, normalizer = Normalizer.INVERSE_DISTANCE))
            close(1e12, fuseCandidates(zero, method = FusionMethod.SCORE, epsilon = epsilon).single().score, "epsilon $epsilon clamps to 1e-12")
        }
    }

    @Test
    fun evokeFusionIsAWeightedSumOfRawScoresWithTheMinimumDocIdAndNoPerSideDedup() {
        val left = listOf(ScoredId("a", 1.0, 5), ScoredId("b", 2.0, 3))
        val right = listOf(ScoredId("b", 4.0, 7), ScoredId("c", 1.0, 1), ScoredId("c", 1.0, 2))
        val all = evokeFusion(left, 0.5, right, 2.0)
        assertEquals(listOf("b", "c", "a"), all.map { it.id })
        assertEquals(listOf(9.0, 4.0, 0.5), all.map { it.score }, "b: 2 * 0.5 + 4 * 2; c is on the right twice and summed twice: (1 + 1) * 2; a: 1 * 0.5")
        assertEquals(listOf(3, 1, 5), all.map { it.docId })
        assertEquals(listOf("b", "c"), evokeFusion(left, 0.5, right, 2.0, k = 2).map { it.id })
        assertEquals(3, evokeFusion(left, 0.5, right, 2.0).size, "k defaults to the larger side's size: 3")
        assertEquals(2, evokeFusion(right.take(1), 1.0, left, 1.0).size, "the larger side here is 2 of the 3 distinct ids a, b: the sums are cut to it")
        assertEquals(listOf("a", "b"), evokeFusion(listOf(ScoredId("b", 1.0), ScoredId("a", 1.0)), 1.0, emptyList(), 1.0).map { it.id }, "equal scores by id")
    }

    @Test
    fun weightedSumOfManySourcesTakesTheTopKOrAll() {
        val sources = listOf(
            2.0 j listOf(ScoredId("x", 1.0, 4), ScoredId("y", 0.5, 2)),
            1.0 j listOf(ScoredId("y", 3.0, 9), ScoredId("z", 0.1, 1)),
            0.0 j listOf(ScoredId("z", 1000.0, 0)),
        )
        val all = weightedSum(sources, k = null)
        assertEquals(listOf("y", "x", "z"), all.map { it.id })
        assertEquals(listOf(4.0, 2.0, 0.1), all.map { it.score })
        assertEquals(listOf(2, 4, 0), all.map { it.docId }, "the zero-weight source still contributes its doc id to the minimum")
        assertEquals(listOf("y"), weightedSum(sources, k = 1).map { it.id })
        assertEquals(emptyList(), weightedSum(sources, k = 0))
        assertEquals(emptyList(), weightedSum(sources, k = -2))
        assertEquals(emptyList(), evokeFusion(listOf(ScoredId("a", 1.0)), 1.0, listOf(ScoredId("b", 1.0)), 1.0, k = -1))
    }

    @Test
    fun theFuseStageReadsACandidateTableAndWritesTheHitTable() {
        val columns = listOf("source_name", "id", "raw_value", "source_rank", "weight", "normalizer", "direction")
        val table = rowsCursor(columns, listOf(
            mapOf("source_name" to "a", "id" to 1L, "raw_value" to 9.0, "source_rank" to null, "weight" to 1.0, "normalizer" to null, "direction" to null),
            mapOf("source_name" to "a", "id" to 2L, "raw_value" to 5.0, "source_rank" to null, "weight" to 1.0, "normalizer" to null, "direction" to null),
            mapOf("source_name" to "b", "id" to 2L, "raw_value" to 0.9, "source_rank" to null, "weight" to 2.0, "normalizer" to null, "direction" to null),
        ))
        val out = table.fuse(QueryK.Fuse(k = 10))
        assertEquals(listOf("id", "score", "source_count", "source_names", "raw_values", "normalized_scores", "weighted_scores", "ranks"), (0 until out.names.size).map { out.names[it].toString() })
        assertEquals(2, out.size)
        assertEquals(2L, out[0].values[0], "id 2 first: 1/62 + 2/61")
        close(r62 + 2 * r61, out[0].values[1] as Double, "its score")
        assertEquals(2L, out[0].values[2], "source_count")
        assertEquals(1L, out[1].values[0])
        assertEquals(1L, out[1].values[2])
        assertEquals(1, table.fuse(QueryK.Fuse(k = 1)).size, "the stage's k")
        // the optional columns and the spelling of the enums
        val spelled = rowsCursor(listOf("source_name", "id", "raw_value", "normalizer", "direction"), listOf(
            mapOf("source_name" to "s", "id" to 1L, "raw_value" to 10.0, "normalizer" to "minmax", "direction" to "lower_is_better"),
            mapOf("source_name" to "s", "id" to 2L, "raw_value" to 30.0, "normalizer" to "minmax", "direction" to "lower_is_better"),
        )).fuse(QueryK.Fuse(k = 10, method = FusionMethod.SCORE))
        assertEquals(1L, spelled[0].values[0])
        close(1.0, spelled[0].values[1] as Double, "lower is better, minmax: the smallest scores 1")
        close(0.0, spelled[1].values[1] as Double, "and the largest 0")
        val none = rowsCursor(columns, emptyList()).fuse(QueryK.Fuse())
        assertEquals(0, none.size)
        assertEquals(8, none.names.size)
    }

    @Test
    fun anySetOfCandidatesFusesAsTheNaiveModelDoes() {
        for (seed in 0 until 400) {
            val rnd = Random(seed)
            val method = if (rnd.nextBoolean()) FusionMethod.RRF else FusionMethod.SCORE
            val cands = ArrayList<Candidate>()
            for (source in listOf("a", "b", "c", "").shuffled(rnd).take(rnd.nextInt(1, 4))) repeat(rnd.nextInt(0, 7)) {
                cands += cand(
                    source, if (rnd.nextInt(12) == 0) null else rnd.nextInt(0, 6),
                    when (rnd.nextInt(14)) { 0 -> Double.NaN; 1 -> Double.POSITIVE_INFINITY; else -> listOf(0.0, 0.5, 1.0, 1.0, 2.5, 3.0, 7.0)[rnd.nextInt(7)] },
                    when (rnd.nextInt(8)) { 0 -> 0; 1 -> -1; 2 -> rnd.nextInt(1, 5); else -> null },
                    listOf(1.0, 0.5, 2.0)[rnd.nextInt(3)],
                    if (rnd.nextInt(3) == 0) null else Normalizer.entries[rnd.nextInt(Normalizer.entries.size)],
                    if (rnd.nextInt(3) == 0) Direction.LOWER_IS_BETTER else Direction.HIGHER_IS_BETTER,
                )
            }
            val k = listOf(0, 1, 3, 10)[rnd.nextInt(4)]
            val rrfK = listOf(60.0, 1.0, 0.0)[rnd.nextInt(3)]
            val eps = listOf(1e-6, 0.0, 0.5)[rnd.nextInt(3)]
            val got = fuseCandidates(cands, k, method, rrfK, eps)
            val want = Model.fuse(cands, k, method, rrfK, eps)
            val where = "seed $seed"
            assertEquals(want.map { it.id }, got.map { it.id }, "ids: $where")
            for (i in got.indices) {
                close(want[i].score, got[i].score, "score $i: $where")
                assertEquals(want[i].sources, got[i].sources, "sources $i: $where")
                assertEquals(want[i].raw, got[i].raw.toList(), "raw $i: $where")
                assertEquals(want[i].ranks, got[i].ranks.toList(), "ranks $i: $where")
            }
        }
    }

    /** `fuseCandidates` read from its doc comment, one step per sentence and sharing nothing with it. */
    private object Model {
        class Row(val c: Candidate, val source: String, val id: Int) { var rank = 0; var normalized = 0.0; var weighted = 0.0 }
        class Hit(val id: Int, val score: Double, val sources: List<String>, val raw: List<Double>, val ranks: List<Int>)

        fun fuse(cands: List<Candidate>, k: Int, method: FusionMethod, rrfK: Double, epsilon: Double): List<Hit> {
            val rrf = maxOf(rrfK, 1e-6)
            val eps = maxOf(epsilon, 1e-12)
            // candidates that lack an id or carry a non-finite value are dropped first
            val rows = cands.filter { it.id != null && it.raw.isFinite() }.map { Row(it, it.source.ifEmpty { "source" }, it.id as Int) }
            // each source is ordered best first and positions give the missing ranks while min/max/mean/stddev accumulate over every candidate
            val stats = HashMap<String, List<Double>>()
            for ((source, rs) in rows.groupBy { it.source }) {
                val ordered = rs.sortedWith { a, b ->
                    val la = a.c.direction == Direction.LOWER_IS_BETTER
                    val lb = b.c.direction == Direction.LOWER_IS_BETTER
                    if (la != lb) return@sortedWith if (la) -1 else 1
                    val byValue = if (la) a.c.raw.compareTo(b.c.raw) else b.c.raw.compareTo(a.c.raw)
                    if (byValue != 0) byValue else a.id.compareTo(b.id)
                }
                ordered.forEachIndexed { i, r -> r.rank = if (r.c.rank == null || r.c.rank == 0) i + 1 else r.c.rank }
                val values = rs.map { it.c.raw }
                val mean = values.sum() / values.size
                var variance = values.sumOf { it * it } / values.size - mean * mean
                if (variance < 0.0 && variance > -1e-12) variance = 0.0
                stats[source] = listOf(values.min(), values.max(), mean, if (variance <= 0.0) 0.0 else sqrt(variance))
            }
            // a negative rank then drops its candidate
            val live = rows.filter { it.rank > 0 }
            // RRF scores 1 / (rrfK + rank), SCORE applies the normalizer (identity and minmax/zscore are direction-aware); weights multiply
            for (r in live) {
                val (mn, mx, mean, sd) = stats.getValue(r.source)
                val lower = r.c.direction == Direction.LOWER_IS_BETTER
                val normalizer = r.c.normalizer ?: if (lower) Normalizer.NEGATIVE_DISTANCE else Normalizer.IDENTITY
                r.normalized = if (method == FusionMethod.RRF) 1.0 / (rrf + r.rank) else when (normalizer) {
                    Normalizer.IDENTITY -> if (lower) -r.c.raw else r.c.raw
                    Normalizer.NEGATIVE_DISTANCE -> -r.c.raw
                    Normalizer.INVERSE_DISTANCE -> 1.0 / maxOf(eps, r.c.raw + eps)
                    Normalizer.MINMAX -> if (mx == mn) 1.0 else if (lower) (mx - r.c.raw) / (mx - mn) else (r.c.raw - mn) / (mx - mn)
                    Normalizer.ZSCORE -> if (sd == 0.0) 0.0 else if (lower) (mean - r.c.raw) / sd else (r.c.raw - mean) / sd
                    Normalizer.RANK -> 1.0 / maxOf(r.rank.toDouble(), 1.0)
                }
                r.weighted = r.normalized * r.c.weight
            }
            // the best candidate per (source, id) survives
            val best = live.groupBy { it.source to it.id }.map { (_, group) ->
                group.sortedWith { a, b ->
                    val byWeighted = b.weighted.compareTo(a.weighted)
                    if (byWeighted != 0) return@sortedWith byWeighted
                    val byRank = a.rank.compareTo(b.rank)
                    if (byRank != 0) return@sortedWith byRank
                    val la = a.c.direction == Direction.LOWER_IS_BETTER
                    val lb = b.c.direction == Direction.LOWER_IS_BETTER
                    if (la != lb) return@sortedWith if (la) -1 else 1
                    if (la) a.c.raw.compareTo(b.c.raw) else b.c.raw.compareTo(a.c.raw)
                }.first()
            }
            // rows group by id with their sources in name order; the result is ordered by score descending then id, and cut to k
            val hits = best.groupBy { it.id }.map { (id, group) ->
                val inOrder = group.sortedBy { it.source }
                Hit(id, inOrder.sumOf { it.weighted }, inOrder.map { it.source }, inOrder.map { it.c.raw }, inOrder.map { it.rank })
            }.sortedWith { a, b -> val c = b.score.compareTo(a.score); if (c != 0) c else a.id.compareTo(b.id) }
            return hits.take(maxOf(k, 0))
        }
    }
}
