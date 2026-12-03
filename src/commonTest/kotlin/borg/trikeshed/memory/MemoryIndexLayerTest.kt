package borg.trikeshed.memory

import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.couch.Document
import borg.trikeshed.couch.Field
import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.Series
import borg.trikeshed.lib.get
import borg.trikeshed.lib.size
import borg.trikeshed.lib.toSeries
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ISAM routes of `MemoryIndexLayer` against a model recomputed from the documents the couch holds: the taxonomy
 * route groups live memory documents by their parent directory, the temporal route by their `sequence` field and the
 * provenance route by their `agentId`; a document without a `kind` field (a raw repository attachment) is in none of
 * them; an update moves a path from its old sequence to the new one, and a delete removes it from all three. The
 * repository route is separate: a reconciled prefix is replaced whole and read back by path prefix. `MemoryIndexRoute`
 * itself is checked against a map of lists over random add/remove/removePrefix sequences.
 */
class MemoryIndexLayerTest {
    private fun newStore(): MemoryStore {
        val cas = CasStore.inMemory()
        return MemoryStore(cas, CouchStoreFactory.casBacked(cas))
    }

    private fun <T> Series<T>.items(): List<T> = (0 until size).map { this[it] }

    /** One live document as the index sees it: its path, its kind (null for a raw attachment), sequence and agent. */
    private data class Doc(val path: String, val kind: String?, val seq: Long?, val agent: String)

    private fun expected(docs: List<Doc>): Map<IndexKind, Map<String, List<String>>> {
        fun group(by: (Doc) -> String?): Map<String, List<String>> {
            val out = LinkedHashMap<String, MutableList<String>>()
            for (d in docs) {
                if (d.kind == null) continue
                val key = by(d) ?: continue
                out.getOrPut(key) { mutableListOf() }.add(d.path)
            }
            return out
        }
        return mapOf(
            IndexKind.Taxonomy to group { it.path.substringBeforeLast('/', "/memories") },
            IndexKind.Temporal to group { it.seq?.toString() },
            IndexKind.Provenance to group { it.agent },
        )
    }

    private fun compareRoutes(layer: MemoryIndexLayer, docs: List<Doc>, where: String) {
        for ((kind, want) in expected(docs)) {
            val route = layer.route(kind)
            assertEquals(want.keys, route.keys.items().toSet(), "$where: keys of $kind")
            for ((key, paths) in want) assertEquals(paths, route.lookup(key).items(), "$where: lookup($key) of $kind")
            assertEquals(want.values.sumOf { it.size }, route.entryCount, "$where: entryCount of $kind")
        }
    }

    @Test
    fun theRoutesFollowTheDocumentsThroughPutUpdateDeleteAndRawAttachments() {
        val store = newStore()
        val layer = MemoryIndexLayer(store)
        try {
            val live = ArrayList<Doc>()
            fun put(path: String, content: String, agent: String = "system", kind: String = "declarative") {
                store.put(memoryFile(path, "d", content), agentId = agent, kind = kind)
                val doc = store.couch.get(path)!!
                val seq = doc.fields.find { it.name == "sequence" }?.value?.toString()?.toLongOrNull()
                live.removeAll { it.path == path }
                live.add(Doc(path, kind, seq, agent))
            }
            put("/memories/people/alice.md", "alice one")
            put("/memories/people/bob.md", "bob one", agent = "agent-7")
            put("/memories/skills/build.md", "build one", kind = "skill")
            compareRoutes(layer, live, "after three puts")
            assertEquals(setOf("/memories/people", "/memories/skills"), layer.route(IndexKind.Taxonomy).keys.items().toSet())
            assertEquals(setOf("/memories/people/alice.md", "/memories/people/bob.md"), layer.queryByPath("/memories/people").items().toSet())
            assertEquals(listOf("/memories/people/bob.md"), layer.queryByAgent("agent-7").items())

            // an update: the path leaves its old sequence and is filed under the new one, once
            put("/memories/people/alice.md", "alice two", agent = "agent-7")
            compareRoutes(layer, live, "after an update")
            val aliceSeqs = layer.route(IndexKind.Temporal).keys.items().filter { key ->
                layer.route(IndexKind.Temporal).lookup(key).items().contains("/memories/people/alice.md")
            }
            assertEquals(1, aliceSeqs.size, "the updated path is under exactly one sequence")
            assertEquals(2, layer.route(IndexKind.Provenance).lookup("agent-7").items().size)
            assertEquals(0, layer.route(IndexKind.Provenance).lookup("system").items().count { it == "/memories/people/alice.md" })

            // a raw attachment shares the couch but not the memory routes
            store.couch.put(Document("/repo/blob.bin", listOf(Field("agentId", "git"))))
            compareRoutes(layer, live, "after a raw attachment")
            assertEquals(0, layer.queryByAgent("git").size)

            // a memory document without a sequence is in the taxonomy and provenance routes and in no temporal key
            store.couch.put(Document("/memories/people/carol.md", listOf(Field("kind", "note"), Field("agentId", "system"))))
            live.add(Doc("/memories/people/carol.md", "note", null, "system"))
            compareRoutes(layer, live, "after a document without a sequence")
            assertTrue(layer.route(IndexKind.Temporal).keys.items().none { key ->
                layer.route(IndexKind.Temporal).lookup(key).items().contains("/memories/people/carol.md")
            })

            // a delete removes the path from every route
            store.delete("/memories/people/bob.md")
            live.removeAll { it.path == "/memories/people/bob.md" }
            compareRoutes(layer, live, "after a delete")
            assertEquals(0, layer.queryByAgent("agent-7").items().count { it == "/memories/people/bob.md" })

            // a sequence range reads the temporal route
            val seqs = layer.route(IndexKind.Temporal).keys.items().map { it.toLong() }.sorted()
            assertTrue(seqs.size >= 2)
            assertEquals(
                layer.route(IndexKind.Temporal).lookup(seqs[1].toString()).items().toSet(),
                layer.queryBySequence(seqs[1], seqs[1]).items().toSet(),
            )
            assertEquals(0, layer.queryBySequence(seqs.last() + 100, seqs.last() + 200).size)
        } finally {
            layer.close()
        }
    }

    @Test
    fun randomDocumentHistoriesKeepTheRoutesEqualToTheModel() {
        val store = newStore()
        val layer = MemoryIndexLayer(store)
        try {
            val r = Random(20261203)
            val paths = (0 until 6).map { "/memories/dir${it % 3}/f$it.md" }
            val agents = listOf("system", "agent-7", "distiller")
            val kinds = listOf("declarative", "skill", "note")
            val order = ArrayList<Doc>()
            var version = 0
            repeat(150) { step ->
                val path = paths[r.nextInt(paths.size)]
                when (r.nextInt(5)) {
                    0, 1, 2 -> {
                        version++
                        val agent = agents[r.nextInt(agents.size)]
                        val kind = kinds[r.nextInt(kinds.size)]
                        store.put(memoryFile(path, "d$version", "content $version"), agentId = agent, kind = kind)
                        val doc = store.couch.get(path)!!
                        val seq = doc.fields.find { it.name == "sequence" }?.value?.toString()?.toLongOrNull()
                        order.removeAll { it.path == path }
                        order.add(Doc(path, kind, seq, agent))
                    }
                    3 -> {
                        store.delete(path)
                        order.removeAll { it.path == path }
                    }
                    else -> store.couch.put(Document("/repo/blob$version.bin", listOf(Field("agentId", "git"))))
                }
                if (step % 15 == 0) compareRoutes(layer, order, "step $step")
            }
            compareRoutes(layer, order, "end")
        } finally {
            layer.close()
        }
    }

    @Test
    fun theRepositoryRouteIsReplacedByPrefix() {
        val layer = MemoryIndexLayer(newStore())
        try {
            fun entry(path: String, taxonomy: List<String>) =
                CouchIndexEntry(path, ContentId.of(path.encodeToByteArray()), taxonomy.toSeries(), 0)
            layer.replaceRepositoryBatch(
                "/repo",
                listOf(entry("/repo/a/x.kt", listOf("repo", "a")), entry("/repo/b/y.kt", listOf("repo", "b"))).toSeries(),
            )
            assertEquals(setOf("/repo/a/x.kt", "/repo/b/y.kt"), layer.queryRepositoryPath("/repo").items().toSet())
            assertEquals(listOf("/repo/a/x.kt"), layer.queryRepositoryPath("/repo/a").items())
            // a second reconciliation of one prefix drops what the first indexed under it
            layer.replaceRepositoryBatch("/repo/a", listOf(entry("/repo/a/z.kt", listOf("repo", "a"))).toSeries())
            assertEquals(setOf("/repo/b/y.kt", "/repo/a/z.kt"), layer.queryRepositoryPath("/repo").items().toSet())
            layer.replaceRepositoryBatch("/repo", emptyList<CouchIndexEntry>().toSeries())
            assertEquals(0, layer.queryRepositoryPath("/repo").size)
            assertNull(layer.route(IndexKind.RepositoryTaxonomy).lookup("repo/a").items().firstOrNull())
        } finally {
            layer.close()
        }
    }

    @Test
    fun theRouteAnswersLikeAMapOfLists() {
        val route = MemoryIndexRoute(IndexKind.Taxonomy)
        val model = LinkedHashMap<String, MutableList<String>>()
        val r = Random(20261204)
        val keys = listOf("k1", "k2", "k3")
        val paths = listOf("a", "b", "c", "d")
        repeat(3000) {
            when (r.nextInt(3)) {
                0 -> {
                    val k = keys[r.nextInt(keys.size)]
                    val p = paths[r.nextInt(paths.size)]
                    route.add(k, p)
                    val list = model.getOrPut(k) { mutableListOf() }
                    if (p !in list) list.add(p)
                }
                1 -> {
                    val p = paths[r.nextInt(paths.size)]
                    route.remove(p)
                    for (list in model.values) list.remove(p)
                    model.entries.removeAll { it.value.isEmpty() }
                }
                else -> {
                    val prefix = listOf("k", "a", "b")[r.nextInt(3)]
                    route.removePrefix(prefix)
                    for (list in model.values) list.removeAll { it.startsWith(prefix) }
                    model.entries.removeAll { it.value.isEmpty() }
                }
            }
            assertEquals(model.keys, route.keys.items().toSet())
            assertEquals(model.values.sumOf { it.size }, route.entryCount)
            for ((k, v) in model) assertEquals(v, route.lookup(k).items())
            assertEquals(emptyList(), route.lookup("absent").items())
        }
    }
}
