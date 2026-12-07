package borg.trikeshed.cas

import borg.trikeshed.lib.*
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The definition of the overlap of two spines: every pair of lines is graded by [LineCas.matchGrade] and the grades are counted.
 * O(n x m) and read from the grading alone, so it is the oracle of every faster count (`LineCas.overlapCounts`, `LineCasIndex.linkDensity`).
 */
internal fun naiveOverlap(a: LineSpine, b: LineSpine): OverlapCounts {
    var linked = 0
    var partial = 0
    var content = 0
    for (i in 0 until a.size) for (j in 0 until b.size) when (LineCas.matchGrade(a[i], b[j])) {
        MatchGrade.LINKED -> linked++
        MatchGrade.PARTIAL_PREV, MatchGrade.PARTIAL_NEXT -> partial++
        MatchGrade.CONTENT_ONLY -> content++
        null -> Unit
    }
    return OverlapCounts(linked, partial, content)
}

/** `LineCas.overlapCounts` against the definition above, in the cost the route `/api/graal/strength` meets (two posted documents of any size). */
class LineCasOverlapTest {
    private val vocab = listOf("import a.b", "}", "{", "fun f()", "return x", "val y = 1", "// c", "end")

    /** Nodes of a few contents and a few stamp halves, so that lines repeat and every grade turns up. */
    private fun nodesOf(random: Random, n: Int): LineSpine {
        val contents = listOf("x", "y", "z", "}").map(LineCas::contentOf)
        val halves = listOf("00", "aa", "bb")
        val nodes = List(n) { i ->
            LineNode(contents[random.nextInt(contents.size)], NeighborStamp(halves[random.nextInt(halves.size)] + halves[random.nextInt(halves.size)]), i)
        }
        return n j { i: Int -> nodes[i] }
    }

    private fun textOf(random: Random): LineSpine = LineCas.spine(buildString { repeat(random.nextInt(0, 30)) { append(vocab[random.nextInt(vocab.size)]).append('\n') } })

    @Test
    fun theOverlapOfTwoSpinesIsTheCountOfEveryPairGraded() {
        val random = Random(20261202)
        repeat(300) {
            val a = nodesOf(random, random.nextInt(0, 40))
            val b = nodesOf(random, random.nextInt(0, 40))
            assertEquals(naiveOverlap(a, b), LineCas.overlapCounts(a, b), "nodes of ${a.size} and ${b.size} lines")
        }
        repeat(200) {
            val a = textOf(random)
            val b = textOf(random)
            assertEquals(naiveOverlap(a, b), LineCas.overlapCounts(a, b), "texts of ${a.size} and ${b.size} lines")
        }
    }

    @Test
    fun theOverlapReadsEachLineOfEachSpineOnceAndNotOncePerPair() {
        val spine = LineCas.spine((0 until 200).joinToString("\n") { "line ${it % 50}" })
        var reads = 0
        val a: LineSpine = spine.size j { i: Int -> reads++; spine[i] }
        val b: LineSpine = spine.size j { i: Int -> reads++; spine[i] }
        LineCas.overlapCounts(a, b)
        // a spine is a function of its index: the lines of a posted document are rebuilt, a stamp and its checks, on every read
        assertEquals(a.size + b.size, reads, "reads of two spines of ${a.size} lines")
        reads = 0
        LineCas.proximity(a, b)
        assertEquals(a.size + b.size, reads, "reads for the proximity of two spines of ${a.size} lines")
    }

    @Test
    fun anOverlapOfExactlyTheLargestIntIsAnsweredAndNotRefused() {
        // 46,340 x 46,340 + 1 x 88,047 = 2,147,483,647 pairs, every one LINKED: the largest count an Int holds
        val brace = LineNode(LineCas.contentOf("}"), NeighborStamp("aabb"), 0)
        val other = LineNode(LineCas.contentOf("{"), NeighborStamp("aabb"), 0)
        val a: LineSpine = 46_341 j { i: Int -> if (i < 46_340) brace else other }
        val b: LineSpine = 134_387 j { i: Int -> if (i < 46_340) brace else other }
        assertEquals(OverlapCounts(Int.MAX_VALUE, 0, 0), LineCas.overlapCounts(a, b))
    }

    @Test
    fun anOverlapOfMoreThanAnIntOfPairsIsAnErrorAndNotAWrappedCount() {
        // 50,000 x 50,000 = 2,500,000,000 pairs of one content, past 2^31 = 2,147,483,648, graded each way in turn
        val brace = LineNode(LineCas.contentOf("}"), NeighborStamp("aabb"), 0)
        val spine: LineSpine = 50_000 j { _: Int -> brace }
        for ((grade, stamp) in listOf("LINKED" to "aabb", "PARTIAL" to "aacc", "CONTENT_ONLY" to "ccdd")) {
            val node = LineNode(LineCas.contentOf("}"), NeighborStamp(stamp), 0)
            val other: LineSpine = 50_000 j { _: Int -> node }
            val refused = assertFailsWith<ArithmeticException>("the $grade pairs") { LineCas.overlapCounts(spine, other) }
            assertTrue("2500000000" in refused.message.orEmpty(), "the message names the count of the $grade pairs: ${refused.message}")
        }
    }
}
