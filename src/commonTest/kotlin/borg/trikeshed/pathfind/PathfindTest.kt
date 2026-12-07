package borg.trikeshed.pathfind

import borg.trikeshed.graph.query.AdjacencyListGraph
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `dijkstra` and `aStar` of PathfindAlgo.kt: the shortest paths worked out by hand on small graphs, the shortest distances of Floyd-Warshall on random graphs
 * (a model that shares nothing with the search), a heuristic that steers (counted by the weights the search asks for), and what the search refuses.
 */
class PathfindTest {
    private val inf = Double.POSITIVE_INFINITY

    private fun graphOf(vararg edges: Triple<Int, Int, Double>) =
        AdjacencyListGraph<Int, Double>().also { g -> for ((a, b, w) in edges) g.addEdge(a, b, w) }

    private fun e(a: Int, b: Int, w: Double) = Triple(a, b, w)

    @Test
    fun theShortestPathIsTheOneOfLeastCostNotOfFewestEdges() {
        // 0->1 1, 0->2 4, 1->2 2, 1->3 6, 2->3 3: to 3 by 0,1,2,3 costs 6; by 0,1,3 and by 0,2,3 it costs 7; to 2 by 0,1,2 costs 3 and the direct edge 4
        val g = graphOf(e(0, 1, 1.0), e(0, 2, 4.0), e(1, 2, 2.0), e(1, 3, 6.0), e(2, 3, 3.0))
        assertEquals(PathResult(listOf(0, 1, 2, 3), 6.0), g.dijkstra(0, 3) { it })
        assertEquals(PathResult(listOf(0, 1, 2), 3.0), g.dijkstra(0, 2) { it })
        assertEquals(PathResult(listOf(1, 2, 3), 5.0), g.dijkstra(1, 3) { it })
        assertEquals(PathResult(listOf(0, 1, 2, 3), 6.0), g.aStar(0, 3, { it }) { 0.0 })
    }

    @Test
    fun aBetterPathFoundLaterReplacesTheFirstOne() {
        val g = graphOf(e(0, 1, 10.0), e(0, 2, 1.0), e(2, 1, 1.0))
        assertEquals(PathResult(listOf(0, 2, 1), 2.0), g.dijkstra(0, 1) { it })
    }

    @Test
    fun anEdgeAddedAgainReplacesItsWeight() {
        val g = graphOf(e(0, 1, 5.0), e(0, 1, 2.0))
        assertEquals(PathResult(listOf(0, 1), 2.0), g.dijkstra(0, 1) { it })
    }

    @Test
    fun theWeightIsWhatTheFunctionReadsFromTheEdge() {
        val g = AdjacencyListGraph<Int, String>().also { it.addEdge(0, 1, "ab"); it.addEdge(1, 2, "c"); it.addEdge(0, 2, "defg") }
        assertEquals(PathResult(listOf(0, 1, 2), 3.0), g.dijkstra(0, 2) { it.length.toDouble() })
        assertEquals(PathResult(listOf(0, 2), 4.0), g.dijkstra(0, 2) { 4.0 / it.length * it.length })
    }

    @Test
    fun aNodeIsItsOwnPathAtCostZero() {
        val g = graphOf(e(0, 1, 1.0), e(1, 0, 1.0))
        assertEquals(PathResult(listOf(0), 0.0), g.dijkstra(0, 0) { it })
        assertEquals(PathResult(listOf(1), 0.0), g.aStar(1, 1, { it }) { 0.0 })
    }

    @Test
    fun noPathIsNullWhetherTheEdgesPointTheOtherWayOrTheNodeIsNotThere() {
        val g = graphOf(e(0, 1, 1.0), e(1, 2, 1.0))
        assertNull(g.dijkstra(2, 0) { it }, "edges point the other way")
        assertNull(g.dijkstra(0, 9) { it }, "an end that is not a node")
        assertNull(g.dijkstra(9, 0) { it }, "a start that is not a node")
        assertNull(g.aStar(2, 0, { it }) { 0.0 })
        assertNull(AdjacencyListGraph<Int, Double>().dijkstra(0, 1) { it }, "an empty graph")
    }

    @Test
    fun zeroWeightsAndZeroWeightCyclesAreAllowedAndTheSearchEnds() {
        val g = graphOf(e(0, 1, 0.0), e(1, 0, 0.0), e(1, 2, 1.0), e(2, 2, 0.0), e(2, 3, 0.0))
        assertEquals(PathResult(listOf(0, 1, 2, 3), 1.0), g.dijkstra(0, 3) { it })
    }

    @Test
    fun anInfiniteWeightIsAnEdgeNoSearchTakes() {
        val g = graphOf(e(0, 1, inf), e(0, 2, 3.0), e(2, 1, 4.0))
        assertEquals(PathResult(listOf(0, 2, 1), 7.0), g.dijkstra(0, 1) { it })
        assertNull(graphOf(e(0, 1, inf)).dijkstra(0, 1) { it })
    }

    @Test
    fun aHeuristicSteersTheSearchSoItAsksForFewerWeightsAndAnswersTheSame() {
        // the chain 0,1,2,3 and a bush 10,11,12,13 off node 0, each edge 1: the exact distance to 3 is 3, 2, 1, 0 along the chain
        val g = graphOf(e(0, 1, 1.0), e(1, 2, 1.0), e(2, 3, 1.0), e(0, 10, 1.0), e(10, 11, 1.0), e(11, 12, 1.0), e(12, 13, 1.0))
        var plain = 0
        val dijkstra = g.dijkstra(0, 3) { plain++; it }
        var steered = 0
        val exact = mapOf(0 to 3.0, 1 to 2.0, 2 to 1.0, 3 to 0.0)
        val aStar = g.aStar(0, 3, { steered++; it }) { exact[it] ?: 100.0 } // from a bush node the end is unreachable, so any value is admissible
        assertEquals(PathResult(listOf(0, 1, 2, 3), 3.0), dijkstra)
        assertEquals(dijkstra, aStar)
        assertEquals(4, steered, "A* with the exact heuristic asks for 0->1, 0->10, 1->2 and 2->3 and nothing else")
        assertTrue(plain > steered, "Dijkstra asked for $plain weights")
    }

    @Test
    fun anyRandomGraphGivesTheFloydWarshallDistanceAndAPathThatCostsIt() {
        for (seed in 0 until 300) {
            val random = Random(seed)
            val n = random.nextInt(1, 8)
            val g = AdjacencyListGraph<Int, Double>()
            val w = Array(n) { DoubleArray(n) { inf } }
            for (v in 0 until n) if (random.nextInt(5) > 0) g.addNode(v)
            repeat(random.nextInt(0, n * n)) {
                val a = random.nextInt(n)
                val b = random.nextInt(n)
                val weight = listOf(0.0, 1.0, 2.0, 3.0, 5.0, 0.5)[random.nextInt(6)]
                g.addEdge(a, b, weight)
                w[a][b] = weight
            }
            val d = Array(n) { a -> DoubleArray(n) { b -> if (a == b) 0.0 else w[a][b] } }
            for (k in 0 until n) for (a in 0 until n) for (b in 0 until n) if (d[a][k] + d[k][b] < d[a][b]) d[a][b] = d[a][k] + d[k][b]
            for (query in 0 until 4) {
                val s = random.nextInt(n)
                val t = random.nextInt(n)
                val where = "seed $seed, $s to $t"
                val share = DoubleArray(n) { random.nextInt(0, 5) / 4.0 } // 0, a quarter, a half, three quarters or all of a node's distance
                val results = listOf(
                    "dijkstra" to g.dijkstra(s, t) { it },
                    "A* with the exact distance" to g.aStar(s, t, { it }) { v -> if (d[v][t] != inf) d[v][t] else 0.0 },
                    "A* with half of it" to g.aStar(s, t, { it }) { v -> if (d[v][t] != inf) d[v][t] / 2 else 0.0 },
                    // admissible and not consistent: a node's own share of its distance, so a neighbour can be far lower than the step to it allows
                    "A* with a share of it per node" to g.aStar(s, t, { it }) { v -> if (d[v][t] != inf) d[v][t] * share[v] else 0.0 },
                )
                for ((name, result) in results) {
                    if (d[s][t] == inf) { assertNull(result, "$name: no path, $where"); continue }
                    assertTrue(result != null, "$name: a path exists, $where")
                    assertEquals(d[s][t], result.cost, "$name: cost, $where")
                    assertEquals(s, result.path.first(), "$name: starts at the start, $where")
                    assertEquals(t, result.path.last(), "$name: ends at the end, $where")
                    var sum = 0.0
                    for (i in 0 until result.path.size - 1) {
                        val step = w[result.path[i]][result.path[i + 1]]
                        assertTrue(step != inf, "$name: every step is an edge of the graph, $where")
                        sum += step
                    }
                    assertEquals(result.cost, sum, "$name: the path costs what is reported, $where")
                }
            }
        }
    }

    @Test
    fun theHeapPollsInSortedOrderWhateverTheMixOfAddsAndPolls() {
        // PriorityQueue is internal to the file under test; its model is a sorted list
        for (seed in 0 until 300) {
            val random = Random(seed)
            val heap = PriorityQueue<Int>(compareBy { it })
            val model = ArrayList<Int>()
            for (step in 0 until 80) {
                val where = "seed $seed step $step"
                if (random.nextInt(3) > 0) {
                    val x = random.nextInt(0, 20)
                    heap.add(x)
                    model.add(x)
                    model.sort()
                } else {
                    val want = if (model.isEmpty()) null else model.removeAt(0)
                    assertEquals(want, heap.poll(), "poll: $where")
                }
                assertEquals(model.isEmpty(), heap.isEmpty(), "isEmpty: $where")
                assertEquals(model.isNotEmpty(), heap.isNotEmpty(), "isNotEmpty: $where")
            }
            while (model.isNotEmpty()) assertEquals(model.removeAt(0), heap.poll(), "drain: seed $seed")
            assertNull(heap.poll(), "an empty heap polls null: seed $seed")
        }
    }

    @Test
    fun aNegativeWeightTheSearchMeetsIsRefused() {
        val g = graphOf(e(0, 1, 1.0), e(1, 2, -1.0))
        assertFailsWith<IllegalArgumentException> { g.dijkstra(0, 2) { it } }
        assertFailsWith<IllegalArgumentException> { g.aStar(0, 2, { it }) { 0.0 } }
    }

    @Test
    fun aNegativeCycleIsRefusedWhereItWouldNeverEnd() {
        // 0->1 1, 1->0 -2, 0->2 5: each lap through 0 and 1 lowers the cost of both, so a search that took the weights would not return
        val g = graphOf(e(0, 1, 1.0), e(1, 0, -2.0), e(0, 2, 5.0))
        assertFailsWith<IllegalArgumentException> { g.dijkstra(0, 2) { it } }
        assertFailsWith<IllegalArgumentException> { g.aStar(0, 2, { it }) { 0.0 } }
    }

    @Test
    fun aNaNWeightTheSearchMeetsIsRefusedNotTakenForNoEdge() {
        // 0->1 is NaN, 0->2 and 2->1 cost 1 each: the search that skips the NaN edge answers [0, 2, 1] as if it were not there
        val g = graphOf(e(0, 1, Double.NaN), e(0, 2, 1.0), e(2, 1, 1.0))
        assertFailsWith<IllegalArgumentException> { g.dijkstra(0, 1) { it } }
    }
}
