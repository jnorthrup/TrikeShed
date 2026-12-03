package borg.trikeshed.dag

import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [CasBackedCausalGraph]: "every causal node is a Confix doc `{kind: "causal-node", causalKey, deps: [CID...], payload}`", the root moves on every edit, and
 * [CasBackedCausalGraph.traverse] lists the nodes reachable through `deps` from a start node: the node first, then its dependencies in the order they were given, each node once.
 */
class CasBackedCausalGraphTest {
    private fun graph() = CasBackedCausalGraph(CasStore.inMemory())

    @Test
    fun aNodeWithNoDependenciesTraversesToItself() {
        val g = graph()
        val a = g.submitNode("a", emptyList(), "{\"n\":1}")
        assertEquals(listOf(a), g.traverse(a))
    }

    @Test
    fun aChainTraversesFromItsHeadToItsRoot() {
        val g = graph()
        val a = g.submitNode("a", emptyList(), "{\"n\":1}")
        val b = g.submitNode("b", listOf(a), "{\"n\":2}")
        val c = g.submitNode("c", listOf(b), "{\"n\":3}")
        assertEquals(listOf(c, b, a), g.traverse(c))
        assertEquals(listOf(b, a), g.traverse(b))
        assertEquals(listOf(a), g.traverse(a))
    }

    @Test
    fun aDependencyTwoNodesShareIsVisitedOnce() {
        val g = graph()
        val a = g.submitNode("a", emptyList(), "{\"n\":1}")
        val b = g.submitNode("b", listOf(a), "{\"n\":2}")
        val c = g.submitNode("c", listOf(a), "{\"n\":3}")
        val d = g.submitNode("d", listOf(b, c), "{\"n\":4}")
        assertEquals(listOf(d, b, a, c), g.traverse(d), "preorder, the dependencies in the order they were given, a once")
    }

    @Test
    fun aDependencyThatIsNotInTheStoreIsLeftOutAndTheOthersAreStillFollowed() {
        val g = graph()
        val a = g.submitNode("a", emptyList(), "{\"n\":1}")
        val missing = ContentId.of("never stored".encodeToByteArray())
        val x = g.submitNode("x", listOf(missing, a), "{\"n\":2}")
        assertEquals(listOf(x, a), g.traverse(x))
    }

    @Test
    fun aDependencyThatIsNotAContentIdOrNotACausalNodeIsLeftOutAndTheOthersAreStillFollowed() {
        val g = graph()
        val a = g.submitNode("a", emptyList(), "{\"n\":1}")
        val other = g.casStore.put("{\"kind\":\"manifest\"}".encodeToByteArray())
        val x = g.casStore.put("{\"kind\":\"causal-node\",\"causalKey\":\"x\",\"deps\":[\"not a content id\",\"${other.value}\",\"${a.value}\"],\"payload\":{}}".encodeToByteArray())
        assertEquals(listOf(x, a), g.traverse(x))
    }

    @Test
    fun theRootIsTheLastNodeSubmittedOrRetractedAndARetractionNamesWhatItRetracts() {
        val g = graph()
        val a = g.submitNode("a", emptyList(), "{\"n\":1}")
        assertEquals(a, g.rootCid)
        val b = g.submitNode("b", listOf(a), "{\"n\":2}")
        assertEquals(b, g.rootCid)
        val tombstone = g.retractNode("a", a)
        assertEquals(tombstone, g.rootCid)
        val text = g.casStore.get(tombstone)!!.decodeToString()
        assertTrue("\"retracts\":\"${a.value}\"" in text, text)
        assertEquals(listOf(tombstone), g.traverse(tombstone), "a retraction depends on nothing")
        assertEquals(listOf(b, a), g.traverse(b), "what was retracted is still in the store and still reachable from its dependents")
    }
}
