package borg.trikeshed.graph.query

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `GraphQuery` of GraphQuery.kt: what each step reaches, worked out by hand on one small graph, and 300 seeds of chains of steps against a set model.
 * The result of a query is its [GraphQuery.nodes].
 */
class GraphQueryTest {
    // 1 -> 2 (10), 1 -> 3 (20), 2 -> 3 (10), 3 -> 4 (30), 4 -> 1 (40); 5 has no edge
    private val g = AdjacencyListGraph<Int, Int>().also {
        it.addEdge(1, 2, 10); it.addEdge(1, 3, 20); it.addEdge(2, 3, 10); it.addEdge(3, 4, 30); it.addEdge(4, 1, 40); it.addNode(5)
    }

    private fun from(vararg nodes: Int) = GraphQuery(g, nodes.toSet())

    @Test
    fun aQueryHoldsTheNodesItWasGiven() {
        assertEquals(setOf(1, 2), from(1, 2).nodes)
        assertEquals(emptySet(), from().nodes)
    }

    @Test
    fun outFollowsEveryEdgeLeavingTheCurrentNodesAndAReachedNodeIsHeldOnce() {
        assertEquals(setOf(2, 3), from(1).out().nodes)
        assertEquals(setOf(2, 3), from(1, 2).out().nodes, "3 is reached from both and held once")
        assertEquals(setOf(4), from(3).out().nodes)
        assertEquals(emptySet(), from(5).out().nodes)
        assertEquals(setOf(3, 4), from(1).out().out().nodes)
        assertEquals(setOf(1, 2, 3), from(1).out().out().out().out().nodes, "four steps around the cycle")
    }

    @Test
    fun inFollowsEveryEdgeArrivingAtTheCurrentNodes() {
        assertEquals(setOf(1, 2), from(3).`in`().nodes)
        assertEquals(setOf(4), from(1).`in`().nodes)
        assertEquals(setOf(1, 2), from(2, 3).`in`().nodes)
        assertEquals(emptySet(), from(5).`in`().nodes)
        assertEquals(setOf(3), from(1).`in`().`in`().nodes)
        assertEquals(setOf(1, 2), from(1).`in`().`in`().`in`().nodes)
    }

    @Test
    fun outEKeepsTheTargetsOfTheEdgesWhoseValueTheTestAccepts() {
        assertEquals(setOf(2, 3), from(1, 2).outE { it == 10 }.nodes, "1->2 and 2->3 are 10, 1->3 is 20")
        assertEquals(setOf(3), from(1).outE { it == 20 }.nodes)
        assertEquals(emptySet(), from(1).outE { false }.nodes)
        assertEquals(setOf(2, 3), from(1).outE { true }.nodes)
        assertEquals(setOf(4, 1), from(3, 4).outE { it > 25 }.nodes)
    }

    @Test
    fun filterKeepsTheCurrentNodesTheTestAccepts() {
        assertEquals(setOf(3, 4, 5), from(1, 2, 3, 4, 5).filter { it > 2 }.nodes)
        assertEquals(emptySet(), from(1, 2).filter { false }.nodes)
        assertEquals(setOf(1, 2), from(1, 2).filter { true }.nodes)
        assertEquals(setOf(3, 4), from(1).out().out().filter { it > 2 }.nodes)
    }

    @Test
    fun aStepOnNothingReachesNothingAndANodeThatIsNotInTheGraphHasNoEdges() {
        assertEquals(emptySet(), from().out().nodes)
        assertEquals(emptySet(), from().`in`().nodes)
        assertEquals(emptySet(), from().outE { true }.nodes)
        assertEquals(emptySet(), from().filter { true }.nodes)
        assertEquals(emptySet(), from(99).out().nodes)
        assertEquals(emptySet(), from(99).`in`().nodes)
        assertEquals(emptySet(), from(99).outE { true }.nodes)
        assertEquals(setOf(2, 3), from(99, 1).out().nodes)
    }

    @Test
    fun aStepLeavesTheQueryItWasTakenFromAsItWas() {
        val q = from(1)
        q.out(); q.`in`(); q.filter { false }; q.outE { true }
        assertEquals(setOf(1), q.nodes)
    }

    @Test
    fun anyChainOfStepsReachesWhatASetModelOfTheGraphReaches() {
        for (seed in 0 until 300) {
            val random = Random(seed)
            val graph = AdjacencyListGraph<Int, Int>()
            val out = HashMap<Int, HashMap<Int, Int>>()
            val into = HashMap<Int, HashMap<Int, Int>>()
            repeat(random.nextInt(0, 14)) {
                val a = random.nextInt(6)
                val b = random.nextInt(6)
                val value = random.nextInt(4)
                graph.addEdge(a, b, value)
                out.getOrPut(a) { HashMap() }[b] = value
                into.getOrPut(b) { HashMap() }[a] = value
            }
            var model: Set<Int> = (0 until random.nextInt(0, 5)).map { random.nextInt(8) }.toSet() // may hold nodes the graph does not
            var query = GraphQuery(graph, model)
            repeat(random.nextInt(1, 5)) { step ->
                val mod = random.nextInt(2, 4)
                val kind: String
                when (random.nextInt(4)) {
                    0 -> { kind = "filter"; query = query.filter { it % mod == 0 }; model = model.filter { it % mod == 0 }.toSet() }
                    1 -> { kind = "out"; query = query.out(); model = model.flatMap { out[it]?.keys ?: emptySet() }.toSet() }
                    2 -> { kind = "in"; query = query.`in`(); model = model.flatMap { into[it]?.keys ?: emptySet() }.toSet() }
                    else -> {
                        kind = "outE"
                        query = query.outE { it % mod == 0 }
                        model = model.flatMap { n -> out[n]?.filter { (_, value) -> value % mod == 0 }?.keys ?: emptySet() }.toSet()
                    }
                }
                assertEquals(model, query.nodes, "seed $seed step $step ($kind)")
            }
        }
    }
}
