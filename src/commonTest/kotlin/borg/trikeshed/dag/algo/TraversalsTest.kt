package borg.trikeshed.dag.algo

import borg.trikeshed.graph.query.AdjacencyListGraph
import borg.trikeshed.graph.query.Graph
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `bfs`, `dfs` and `transitiveClosure` of Traversals.kt: the orders worked out by hand on two small graphs, models written without the file's own shape
 * (levels for the breadth-first order, an explicit stack of iterators for the depth-first one, a fixpoint for the closure) over random graphs, the
 * laziness of a Sequence counted in calls to `outEdges`, and a chain deeper than a recursive search could be.
 */
class TraversalsTest {
    // 1 -> 2, 1 -> 3, 2 -> 4, 3 -> 4, 4 -> 5, 5 -> 1 (a cycle through every node but 6), 6 -> 3, and 7 alone
    private val g = AdjacencyListGraph<Int, Unit>().also {
        it.addEdge(1, 2, Unit); it.addEdge(1, 3, Unit); it.addEdge(2, 4, Unit); it.addEdge(3, 4, Unit); it.addEdge(4, 5, Unit); it.addEdge(5, 1, Unit); it.addEdge(6, 3, Unit); it.addNode(7)
    }

    @Test
    fun breadthFirstTakesTheNodesByDistanceAndEachLevelInTheOrderItsParentsFoundThem() {
        assertEquals(listOf(1, 2, 3, 4, 5), g.bfs(1).toList())
        assertEquals(listOf(3, 4, 5, 1, 2), g.bfs(3).toList())
        assertEquals(listOf(6, 3, 4, 5, 1, 2), g.bfs(6).toList())
        assertEquals(listOf(7), g.bfs(7).toList())
    }

    @Test
    fun depthFirstGoesDownTheFirstEdgeBeforeTheSecond() {
        assertEquals(listOf(1, 2, 4, 5, 3), g.dfs(1).toList())
        assertEquals(listOf(3, 4, 5, 1, 2), g.dfs(3).toList())
        assertEquals(listOf(6, 3, 4, 5, 1, 2), g.dfs(6).toList())
        assertEquals(listOf(7), g.dfs(7).toList())
    }

    @Test
    fun severalStartsAreTakenInOrderAndANodeIsTakenOnce() {
        assertEquals(listOf(7, 6, 3, 4, 5, 1, 2), g.bfs(7, 6).toList())
        assertEquals(listOf(7, 6, 3, 4, 5, 1, 2), g.dfs(7, 6).toList())
        assertEquals(listOf(3, 6, 4, 5, 1, 2), g.bfs(3, 6, 3).toList(), "the starts come first, in the order given, each once")
        assertEquals(listOf(3, 4, 5, 1, 2, 6), g.dfs(3, 6, 3).toList(), "depth first reaches 1 and 2 from 3 before the second start")
    }

    @Test
    fun noStartIsAnEmptySequenceAndAStartThatIsNotANodeIsItselfAlone() {
        assertEquals(emptyList(), g.bfs().toList())
        assertEquals(emptyList(), g.dfs().toList())
        assertEquals(listOf(99), g.bfs(99).toList())
        assertEquals(listOf(99), g.dfs(99).toList())
        assertEquals(listOf(99, 7), g.bfs(99, 7).toList())
    }

    @Test
    fun theTransitiveClosureIsTheStartAndEveryNodeReachableFromIt() {
        assertEquals(setOf(1, 2, 3, 4, 5), g.transitiveClosure(1))
        assertEquals(setOf(6, 3, 4, 5, 1, 2), g.transitiveClosure(6))
        assertEquals(setOf(7), g.transitiveClosure(7), "a node with no edge reaches itself")
        assertEquals(setOf(99), g.transitiveClosure(99), "and so does a node the graph does not have")
        val acyclic = AdjacencyListGraph<Int, Unit>().also { it.addEdge(1, 2, Unit); it.addEdge(2, 3, Unit) }
        assertEquals(setOf(2, 3), acyclic.transitiveClosure(2))
        assertEquals(setOf(1, 2), AdjacencyListGraph<Int, Unit>().also { it.addEdge(1, 2, Unit); it.addEdge(2, 1, Unit) }.transitiveClosure(1))
    }

    @Test
    fun aSelfLoopIsNotTakenTwice() {
        val loop = AdjacencyListGraph<Int, Unit>().also { it.addEdge(1, 1, Unit); it.addEdge(1, 2, Unit) }
        assertEquals(listOf(1, 2), loop.bfs(1).toList())
        assertEquals(listOf(1, 2), loop.dfs(1).toList())
        assertEquals(setOf(1, 2), loop.transitiveClosure(1))
    }

    private class Counting(val inner: AdjacencyListGraph<Int, Unit>) : Graph<Int, Unit> {
        var calls = 0
        override val nodes: Set<Int> get() = inner.nodes
        override fun outEdges(node: Int): Map<Int, Unit> { calls++; return inner.outEdges(node) }
        override fun inEdges(node: Int): Map<Int, Unit> = inner.inEdges(node)
    }

    @Test
    fun aSequenceExpandsOnlyWhatWasTakenOfIt() {
        for ((name, make) in listOf<Pair<String, (Graph<Int, Unit>) -> Sequence<Int>>>("bfs" to { it.bfs(1) }, "dfs" to { it.dfs(1) })) {
            val whole = make(g).toList()
            for (k in 1..whole.size) {
                val counting = Counting(g.copy())
                assertEquals(whole.take(k), make(counting).take(k).toList(), "$name: the first $k")
                assertEquals(k - 1, counting.calls, "$name: after the $k-th node the $k-th minus one have been expanded and no other")
            }
        }
    }

    @Test
    fun aChainOfTwentyThousandNodesIsTraversedWhateverTheTarget() {
        val n = 20_000
        val chain = AdjacencyListGraph<Int, Unit>()
        for (i in 0 until n - 1) chain.addEdge(i, i + 1, Unit)
        assertEquals((0 until n).toList(), chain.bfs(0).toList())
        assertEquals((0 until n).toList(), chain.dfs(0).toList())
        assertEquals(n, chain.transitiveClosure(0).size)
    }

    @Test
    fun anyRandomGraphGivesTheOrdersOfTheModels() {
        for (seed in 0 until 300) {
            val random = Random(seed)
            val n = random.nextInt(1, 8)
            val graph = AdjacencyListGraph<Int, Unit>()
            val adj = LinkedHashMap<Int, ArrayList<Int>>()
            repeat(random.nextInt(0, 2 * n)) {
                val a = random.nextInt(n)
                val b = random.nextInt(n)
                graph.addEdge(a, b, Unit)
                val out = adj.getOrPut(a) { ArrayList() }
                if (b !in out) out += b
                adj.getOrPut(b) { ArrayList() }
            }
            repeat(random.nextInt(0, 3)) { val x = random.nextInt(n); graph.addNode(x); adj.getOrPut(x) { ArrayList() } }
            val starts = Array(random.nextInt(0, 4)) { random.nextInt(n + 2) } // may name a node the graph does not have, and repeat one
            val where = "seed $seed, starts ${starts.toList()}, edges $adj"
            assertEquals(levelOrder(adj, starts), graph.bfs(*starts).toList(), "bfs: $where")
            assertEquals(preOrder(adj, starts), graph.dfs(*starts).toList(), "dfs: $where")
            val start = random.nextInt(n + 2)
            assertEquals(fixpoint(adj, start), graph.transitiveClosure(start), "transitiveClosure of $start: $where")
        }
    }

    /** Breadth first as levels: the starts, then the unseen out-neighbours of each node of a level in the level's order. */
    private fun levelOrder(adj: Map<Int, List<Int>>, starts: Array<Int>): List<Int> {
        val seen = LinkedHashSet<Int>()
        var level = ArrayList<Int>()
        for (s in starts) if (seen.add(s)) level += s
        val out = ArrayList<Int>(level)
        while (level.isNotEmpty()) {
            val next = ArrayList<Int>()
            for (v in level) for (w in adj[v] ?: emptyList()) if (seen.add(w)) next += w
            out += next
            level = next
        }
        return out
    }

    /** Depth first as pre-order over an explicit stack of iterators, no recursion. */
    private fun preOrder(adj: Map<Int, List<Int>>, starts: Array<Int>): List<Int> {
        val seen = HashSet<Int>()
        val out = ArrayList<Int>()
        for (s in starts) {
            if (!seen.add(s)) continue
            out += s
            val stack = ArrayDeque<Iterator<Int>>()
            stack.addLast((adj[s] ?: emptyList()).iterator())
            while (stack.isNotEmpty()) {
                val top = stack.last()
                if (!top.hasNext()) { stack.removeLast(); continue }
                val w = top.next()
                if (seen.add(w)) { out += w; stack.addLast((adj[w] ?: emptyList()).iterator()) }
            }
        }
        return out
    }

    /** The closure to a fixpoint: the set grows by the out-neighbours of its members until it does not. */
    private fun fixpoint(adj: Map<Int, List<Int>>, start: Int): Set<Int> {
        val reach = HashSet<Int>()
        reach += start
        var changed = true
        while (changed) {
            changed = false
            for (v in reach.toList()) for (w in adj[v] ?: emptyList()) if (reach.add(w)) changed = true
        }
        return reach
    }

    private fun AdjacencyListGraph<Int, Unit>.copy() = AdjacencyListGraph<Int, Unit>().also { c ->
        for (v in nodes) { c.addNode(v); for (w in outEdges(v).keys) c.addEdge(v, w, Unit) }
    }
}
