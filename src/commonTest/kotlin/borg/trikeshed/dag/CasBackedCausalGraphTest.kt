package borg.trikeshed.dag

import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.parse.reifyStrict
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
    fun aDependencyListThatIsNotAnArrayFollowsNothing() {
        val g = graph()
        val a = g.submitNode("a", emptyList(), "{\"n\":1}")
        val asObject = g.casStore.put("{\"kind\":\"causal-node\",\"causalKey\":\"o\",\"deps\":{\"k\":\"${a.value}\"},\"payload\":{}}".encodeToByteArray())
        val asText = g.casStore.put("{\"kind\":\"causal-node\",\"causalKey\":\"t\",\"deps\":\"${a.value}\",\"payload\":{}}".encodeToByteArray())
        assertEquals(listOf(asObject), g.traverse(asObject))
        assertEquals(listOf(asText), g.traverse(asText))
    }

    @Test
    fun everyNodeIsAStrictJsonDocumentOfTheShapeTheClassDocSays() {
        val g = graph()
        val a = g.submitNode("a", emptyList(), "{\"n\":1}")
        val b = g.submitNode("b", listOf(a), "{\"n\":2}")
        val c = g.submitNode("c", listOf(a, b), "{\"n\":3}")
        val tombstone = g.retractNode("a", a)
        for ((key, id, deps) in listOf(Triple("a", a, listOf<ContentId>()), Triple("b", b, listOf(a)), Triple("c", c, listOf(a, b)))) {
            val doc = reifyStrict(g.casStore.get(id)!!.decodeToString()) as Map<*, *>
            assertEquals(listOf("kind", "causalKey", "deps", "payload"), doc.keys.toList(), key)
            assertEquals("causal-node", doc["kind"], key)
            assertEquals(key, doc["causalKey"])
            assertEquals(deps.map { it.value }, doc["deps"] as List<*>, key)
        }
        val dead = reifyStrict(g.casStore.get(tombstone)!!.decodeToString()) as Map<*, *>
        assertEquals(true, dead["tombstone"])
        assertEquals(a.value, dead["retracts"])
    }

    @Test
    fun aKeyThatNeedsEscapingIsStoredAsJsonTheStrictReaderAcceptsAndReadsBack() {
        for (key in listOf("quo\"te", "back\\slash", "tab\there", "line\nfeed", "\u0001control", "é水😀", "")) {
            val g = graph()
            val a = g.submitNode("a", emptyList(), "{\"n\":1}")
            val id = g.submitNode(key, listOf(a), "{\"n\":2}")
            val doc = reifyStrict(g.casStore.get(id)!!.decodeToString()) as Map<*, *>
            assertEquals(key, doc["causalKey"], "submit: ${key.length} chars")
            val tombstone = g.retractNode(key, id)
            val dead = reifyStrict(g.casStore.get(tombstone)!!.decodeToString()) as Map<*, *>
            assertEquals(key, dead["causalKey"], "retract: ${key.length} chars")
            assertEquals(listOf(id, a), g.traverse(id), "traverse: ${key.length} chars")
        }
    }

    @Test
    fun aKeyCannotAddMembersToTheDocument() {
        val key = "k\",\"deps\":[\"injected\"],\"x\":\""
        val g = graph()
        val a = g.submitNode("a", emptyList(), "{\"n\":1}")
        val id = g.submitNode(key, listOf(a), "{\"n\":2}")
        val doc = reifyStrict(g.casStore.get(id)!!.decodeToString()) as Map<*, *>
        assertEquals(listOf("kind", "causalKey", "deps", "payload"), doc.keys.toList())
        assertEquals(key, doc["causalKey"])
        assertEquals(listOf(a.value), doc["deps"] as List<*>)
        val dead = reifyStrict(g.casStore.get(g.retractNode(key, id))!!.decodeToString()) as Map<*, *>
        assertEquals(listOf("kind", "causalKey", "tombstone", "retracts"), dead.keys.toList())
        assertEquals(key, dead["causalKey"])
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
