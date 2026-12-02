package borg.trikeshed.couch

import borg.trikeshed.job.CasStore
import borg.trikeshed.parse.reifyMap
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * A database that does not show some ids (ledger row S65): the credentials an older daemon wrote into the primary Couch stay in its log, and
 * the log is what `_changes`, `_all_docs`, a document read and the feed a peer replicates are made from.
 */
class CouchHiddenTest {
    private val secret = "gsk-hidden-test-0001"
    private val db = Couch("db", CouchStoreFactory.inMemory(), CasStore.inMemory())
    private val router = CouchWireRouter(db, "")

    init {
        val first = db.put("credential:groq", mapOf("key" to secret, "provider" to "groq"), null)
        db.put("credential:groq", mapOf("key" to "$secret-rotated", "provider" to "groq"), first["rev"] as String)
        db.put("plain", mapOf("n" to 1), null)
        db.put("source-credential:s1", mapOf("value" to "Bearer $secret"), null)
        db.put("tail", mapOf("n" to 2), null)
    }

    private fun hide() { db.hidden = { it.startsWith("credential:") || it.startsWith("source-credential:") } }

    private suspend fun get(path: String): WireReply = checkNotNull(router.handle("GET", path, ByteArray(0)))

    private fun ids(reply: WireReply, key: String): List<Any?> = (reifyMap(reply.bytes.decodeToString())[key] as List<*>).map { (it as Map<*, *>)["id"] }

    @Test fun everythingShowsUntilIdsAreHidden() = runTest {
        assertEquals(200, get("/db/credential:groq").status)
        assertEquals(listOf("credential:groq", "plain", "source-credential:s1", "tail"), ids(get("/db/_all_docs"), "rows"))
        assertEquals(5, ids(get("/db/_changes?since=0"), "results").size)
    }

    @Test fun aHiddenDocumentIsNeitherReadNorListedNorFed() = runTest {
        hide()
        assertEquals(404, get("/db/credential:groq").status)
        assertEquals(404, get("/db/source-credential:s1").status)
        assertEquals(listOf("plain", "tail"), ids(get("/db/_all_docs"), "rows"))
        assertEquals(listOf("plain", "tail"), ids(get("/db/_all_docs?include_docs=true"), "rows"))
        assertEquals(listOf("plain", "tail"), ids(get("/db/_changes?since=0&include_docs=true"), "results"))
        for (path in listOf("/db/_all_docs?include_docs=true", "/db/_changes?since=0&include_docs=true", "/db/_changes?since=0"))
            assertFalse(get(path).bytes.decodeToString().contains(secret), path)
    }

    @Test fun theRevisionsOfAHiddenDocumentAreNamedInNoChange() = runTest {
        val revisions = db.framesSince(0).filter { it.docId.startsWith("credential:") }.map { it.rev }
        assertEquals(2, revisions.size)
        // A revision is `<n>-<content id of its body>`: whoever reads one can fetch the body from `/db/_cas/<cid>`.
        assertTrue(revisions.all { Couch.revToCid(it) != null })
        val before = get("/db/_changes?since=0").bytes.decodeToString()
        for (rev in revisions) assertTrue(before.contains(rev), "shown before: $rev")
        hide()
        val shown = get("/db/_changes?since=0&include_docs=true").bytes.decodeToString()
        for (rev in revisions) assertFalse(shown.contains(rev), rev)
    }

    @Test fun theLimitCountsWhatIsShown() = runTest {
        hide()
        assertEquals(listOf("plain"), db.framesSince(0, limit = 1).map { it.docId })
        assertEquals(listOf("plain", "tail"), db.framesSince(0, limit = 10).map { it.docId })
    }

    @Test fun aHiddenDocumentIsHiddenWhenItIsDeletedToo() = runTest {
        hide()
        db.delete("credential:groq", db.store.head.getRev("credential:groq"))
        assertEquals(listOf("plain", "tail"), db.framesSince(0).map { it.docId })
    }
}
