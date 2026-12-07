package borg.trikeshed.graph.query

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `AdjacencyListGraph` of GraphQuery.kt: what each operation answers by hand, and 300 seeds of 40 operations against an adjacency-map model. */
class AdjacencyListGraphTest {
    @Test
    fun anEdgeAddsItsTwoNodesAndIsSeenFromBothEnds() {
        val g = AdjacencyListGraph<String, Int>()
        g.addEdge("a", "b", 7)
        assertEquals(setOf("a", "b"), g.nodes)
        assertEquals(mapOf("b" to 7), g.outEdges("a"))
        assertEquals(mapOf("a" to 7), g.inEdges("b"))
        assertEquals(emptyMap(), g.outEdges("b"))
        assertEquals(emptyMap(), g.inEdges("a"))
        assertEquals(emptyMap(), g.outEdges("nowhere"), "a node that is not there has no edges")
    }

    @Test
    fun addNodeAnswersWhetherItWasNew() {
        val g = AdjacencyListGraph<Int, Int>()
        assertTrue(g.addNode(1))
        assertFalse(g.addNode(1))
        g.addEdge(1, 2, 0)
        assertFalse(g.addNode(2), "an edge made it a node")
        assertEquals(setOf(1, 2), g.nodes)
    }

    @Test
    fun removeNodeTakesItsEdgesInAndOutAndAnswersWhetherItWasThere() {
        val g = AdjacencyListGraph<Int, Int>()
        g.addEdge(1, 2, 12); g.addEdge(2, 3, 23); g.addEdge(3, 1, 31); g.addEdge(2, 2, 22)
        assertTrue(g.removeNode(2))
        assertEquals(setOf(1, 3), g.nodes)
        assertEquals(emptyMap(), g.outEdges(1))
        assertEquals(mapOf(1 to 31), g.outEdges(3))
        assertEquals(mapOf(3 to 31), g.inEdges(1))
        assertEquals(emptyMap(), g.inEdges(3))
        assertFalse(g.removeNode(2))
        assertFalse(g.removeNode(99))
    }

    @Test
    fun removeEdgeAnswersWhetherItWasThereAndKeepsTheNodes() {
        val g = AdjacencyListGraph<Int, Int>()
        g.addEdge(1, 2, 5)
        assertFalse(g.removeEdge(2, 1), "edges point one way")
        assertTrue(g.removeEdge(1, 2))
        assertFalse(g.removeEdge(1, 2))
        assertEquals(setOf(1, 2), g.nodes)
        assertEquals(emptyMap(), g.outEdges(1))
        assertEquals(emptyMap(), g.inEdges(2))
    }

    @Test
    fun anEdgeAddedAgainReplacesItsValueOnBothSides() {
        val g = AdjacencyListGraph<Int, Int>()
        g.addEdge(1, 2, 5); g.addEdge(1, 2, 9)
        assertEquals(mapOf(2 to 9), g.outEdges(1))
        assertEquals(mapOf(1 to 9), g.inEdges(2))
    }

    @Test
    fun anySequenceOfOperationsAgreesWithAnAdjacencyMapModel() {
        for (seed in 0 until 300) {
            val random = Random(seed)
            val g = AdjacencyListGraph<Int, Int>()
            val nodes = LinkedHashSet<Int>()
            val out = HashMap<Int, LinkedHashMap<Int, Int>>()
            for (step in 0 until 40) {
                val a = random.nextInt(6)
                val b = random.nextInt(6)
                val where = "seed $seed step $step"
                when (random.nextInt(5)) {
                    0 -> { val added = nodes.add(a); if (added) out[a] = LinkedHashMap(); assertEquals(added, g.addNode(a), "addNode($a): $where") }
                    1 -> {
                        val there = nodes.remove(a)
                        if (there) { out.remove(a); out.values.forEach { it.remove(a) } }
                        assertEquals(there, g.removeNode(a), "removeNode($a): $where")
                    }
                    2 -> {
                        val value = random.nextInt(100)
                        g.addEdge(a, b, value)
                        for (x in listOf(a, b)) if (nodes.add(x)) out[x] = LinkedHashMap()
                        out.getValue(a)[b] = value
                    }
                    3 -> assertEquals(out[a]?.remove(b) != null, g.removeEdge(a, b), "removeEdge($a, $b): $where")
                    else -> {}
                }
                assertEquals(nodes, g.nodes, "nodes: $where")
                val into = HashMap<Int, HashMap<Int, Int>>()
                for ((from, edges) in out) for ((to, value) in edges) into.getOrPut(to) { HashMap() }[from] = value
                for (x in 0 until 6) {
                    assertEquals(out[x] ?: emptyMap<Int, Int>(), g.outEdges(x), "outEdges($x): $where")
                    assertEquals(into[x] ?: emptyMap<Int, Int>(), g.inEdges(x), "inEdges($x): $where")
                }
            }
        }
    }
}
