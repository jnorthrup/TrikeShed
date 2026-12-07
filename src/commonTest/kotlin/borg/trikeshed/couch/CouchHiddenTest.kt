package borg.trikeshed.couch

import borg.trikeshed.dag.ReteNetwork
import borg.trikeshed.job.CasStore
import borg.trikeshed.lib.view
import borg.trikeshed.parse.reify
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.relaxfactory.RelaxStore
import borg.trikeshed.relaxfactory.ViewDocs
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

    private suspend fun post(path: String, json: String): WireReply = checkNotNull(router.handle("POST", path, json.encodeToByteArray()))

    private suspend fun status(method: String, path: String, json: String = ""): Int = checkNotNull(router.handle(method, path, json.encodeToByteArray())).status

    private fun rows(reply: WireReply): List<Map<*, *>> = (reifyMap(reply.bytes.decodeToString())["rows"] as List<*>).map { it as Map<*, *> }

    @Test fun anIdAskedByKeyIsNotFoundAsAnyUnknownIdIs() = runTest {
        db.delete("credential:groq", db.store.head.getRev("credential:groq"))
        val asked = """{"keys":["credential:groq","source-credential:s1","plain","never-written"]}"""
        val before = rows(post("/db/_all_docs", asked))
        assertEquals(true, (before[0]["value"] as Map<*, *>)["deleted"], "a deleted document names its tombstone until it is hidden")
        assertNotNull((before[1]["value"] as Map<*, *>)["rev"])
        hide()
        val after = rows(post("/db/_all_docs", asked))
        assertEquals(listOf("credential:groq", "source-credential:s1", "plain", "never-written"), after.map { it["key"] })
        for (index in listOf(0, 1, 3)) {
            assertEquals("not_found", after[index]["error"], "row $index")
            assertNull(after[index]["value"], "row $index")
            assertNull(after[index]["id"], "row $index")
        }
        assertNotNull((after[2]["value"] as Map<*, *>)["rev"], "an id that is shown keeps its row")
    }

    @Test fun aRevisionOfAHiddenIdIsMissingAsOneOfAnUnknownIdIs() {
        val rev = db.store.head.getRev("credential:groq")!!
        val plain = db.store.head.getRev("plain")!!
        val offered = mapOf("credential:groq" to listOf(rev), "plain" to listOf(plain))
        assertEquals(emptyMap<String, Any?>(), db.revsDiff(offered), "a revision the database holds is not missing")
        hide()
        assertEquals(mapOf("credential:groq" to mapOf("missing" to listOf(rev))), db.revsDiff(offered))
        assertEquals(db.revsDiff(mapOf("never-written" to listOf(rev))).values.single(), db.revsDiff(mapOf("credential:groq" to listOf(rev))).values.single())
    }

    @Test fun theCountOfDocumentsDoesNotCountWhatIsHidden() {
        assertEquals(4, db.info()["doc_count"])
        hide()
        assertEquals(2, db.info()["doc_count"])
    }

    @Test fun aWriteToAHiddenIdIsRefusedWhateverTheWayItComes() = runTest {
        hide()
        val sequence = db.store.changes.lastCommittedSequence
        val revision = db.store.head.getRev("credential:groq")
        assertEquals(403, status("PUT", "/db/credential:new", """{"a":1}"""), "an id nobody wrote")
        assertEquals(403, status("PUT", "/db/credential:groq", """{"a":1}"""), "an id an older daemon wrote, with no revision: not a conflict, which would say it exists")
        assertEquals(403, status("DELETE", "/db/credential:groq?rev=$revision"))
        for (newEdits in listOf("true", "false")) {
            val answered = reify(post("/db/_bulk_docs", """{"new_edits":$newEdits,"docs":[{"_id":"credential:bulk","_rev":"1-sha256:00","a":1}]}""").bytes.decodeToString()) as List<*>
            assertEquals("forbidden", (answered.single() as Map<*, *>)["error"], "new_edits=$newEdits")
        }
        assertEquals(sequence, db.store.changes.lastCommittedSequence, "no frame was written")
        assertEquals(revision, db.store.head.getRev("credential:groq"), "the hidden document is as it was")
        assertNull(db.store.head.getRev("credential:new"))
        assertNull(db.store.head.getRev("credential:bulk"))
        assertEquals(201, status("PUT", "/db/another", """{"a":1}"""), "an id that is shown is written as before")
        val shown = reify(post("/db/_bulk_docs", """{"docs":[{"_id":"bulk-shown","a":1}]}""").bytes.decodeToString()) as List<*>
        assertEquals(true, (shown.single() as Map<*, *>)["ok"])
    }

    // What reads the store and not the Couch API: a daemon whose migration of the credentials failed (the private directory could not be made)
    // keeps them live in this database, hidden from the API and not from these (ledger row S72).

    @Test fun theFactTendonAssertsNoFactForAHiddenDocument() = runTest {
        val shown = ReteNetwork()
        CouchChangesFactElement(db, shown).drainFrames()
        assertEquals(listOf("credential:groq", "plain", "source-credential:s1", "tail"), shown.snapshot().view.map { it.factId.b }.sorted(), "every live document until ids are hidden")
        hide()
        val rete = ReteNetwork()
        CouchChangesFactElement(db, rete).drainFrames()
        val facts = rete.snapshot().view.toList()
        assertEquals(listOf("plain", "tail"), facts.map { it.factId.b }.sorted())
        assertTrue(facts.none { fact -> fact.fields.values.any { it.toString().contains(secret) } }, "no fact holds the secret")
    }

    @Test fun anIncrementalViewMapsNoHiddenDocument() = runTest {
        fun definition(name: String) = ViewDefinition("d", name, MapFunction.Emit(KeyExpr.JsPathExpr("key"), ValueExpr.Const(1)))
        fun keys(view: IncrementalViewElement): List<String> = view.answer().let { answer -> List(answer.size) { answer[it].key.toString() } }
        val before = IncrementalViewElement(db, definition("every"))
        before.drainFrames()
        assertTrue(keys(before).any { secret in it }, "the view emits the key of a live document until ids are hidden: ${keys(before)}")
        hide()
        val view = IncrementalViewElement(db, definition("shown"))
        view.drainFrames()
        assertEquals(2L, view.documentsMapped, "plain and tail: the documents that are shown")
        assertTrue(keys(view).none { secret in it }, "the view holds no secret: ${keys(view)}")
    }

    @Test fun theViewDocumentsAndThePrefixListingDoNotShowAHiddenDocument() {
        val everything = listOf("credential:groq", "plain", "source-credential:s1", "tail")
        assertEquals(everything, ViewDocs.of(db).all().map { it.first }.sorted())
        assertEquals(everything, RelaxStore.of(db).ids("").map { it.first }.sorted())
        hide()
        assertEquals(listOf("plain", "tail"), ViewDocs.of(db).all().map { it.first }.sorted())
        assertEquals(listOf("plain", "tail"), RelaxStore.of(db).ids("").map { it.first }.sorted())
        assertEquals(emptyList(), RelaxStore.of(db).ids("credential:"))
    }

    // What a daemon asks after it moved the credentials out and set the hiding rule: which live documents it still holds and does not show.

    @Test fun theLiveDocumentsThatAreHiddenAreNamedAndNothingElseIs() {
        assertEquals(emptyList(), db.hiddenLive(), "nothing is hidden until ids are")
        hide()
        assertEquals(listOf("credential:groq", "source-credential:s1"), db.hiddenLive(), "two live documents, the others are shown")
    }

    @Test fun aDeletedHiddenDocumentIsNoLongerLive() {
        db.delete("credential:groq", db.store.head.getRev("credential:groq"))
        hide()
        assertEquals(listOf("source-credential:s1"), db.hiddenLive(), "a good migration deletes the documents it moved: only what stayed is named")
        assertEquals(2, db.shown().size, "and the shown ones are as before")
    }
}
