package borg.trikeshed.couch

import borg.trikeshed.job.CasStore
import borg.trikeshed.parse.reifyMap
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * What the query of `_all_docs` and `_changes` says. A count the client got wrong is its mistake and is answered as one (a negative `limit`
 * or `skip` threw out of the router and the client was never answered), and `startkey` and `endkey` are JSON, as CouchDB reads them: a client
 * that encodes `café` as `"caf\u00e9"` (Python's json.dumps does) or a key holding a quote asks for that key, not for its spelling.
 */
class CouchWireRouterQueryTest {
    private val db = Couch("db", CouchStoreFactory.inMemory(), CasStore.inMemory())
    private val router = CouchWireRouter(db, "")
    private val ids = listOf("a\"b", "a\\b", "b", "cafe", "caf\u00e9")

    init { for (id in ids) db.put(id, mapOf("n" to 1), null) }

    /** A query value as a client writes it: every byte but the unreserved ones percent-encoded. */
    private fun pct(s: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 255
            if (c.toChar() in 'A'..'Z' || c.toChar() in 'a'..'z' || c.toChar() in '0'..'9' || c.toChar() in "-._~") append(c.toChar())
            else append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
    }

    private suspend fun get(path: String): WireReply = checkNotNull(router.handle("GET", path, ByteArray(0)))

    private fun idsOf(reply: WireReply): List<Any?> = (reifyMap(reply.bytes.decodeToString())["rows"] as List<*>).map { (it as Map<*, *>)["id"] }

    @Test fun theStoredIdsAreInTheOrderTheseTestsAssume() = runTest {
        assertEquals(ids, idsOf(get("/db/_all_docs")))
    }

    @Test fun aNegativeLimitOrSkipIsTheClientsMistake() = runTest {
        for (path in listOf("/db/_all_docs?limit=-1", "/db/_all_docs?skip=-1", "/db/_changes?limit=-1")) {
            val reply = get(path)
            assertEquals(400, reply.status, path)
            assertEquals("bad_request", reifyMap(reply.bytes.decodeToString())["error"], path)
        }
        assertEquals(200, get("/db/_all_docs?limit=0&skip=0").status)
        assertEquals(200, get("/db/_changes?limit=0").status)
    }

    @Test fun aStartKeyThatIsJsonIsTheKeyItDecodesTo() = runTest {
        assertEquals(listOf("caf\u00e9"), idsOf(get("/db/_all_docs?startkey=" + pct("\"caf\\u00e9\""))))
        assertEquals(ids.drop(0), idsOf(get("/db/_all_docs?startkey=" + pct("\"a\\\"b\""))))
        assertEquals(ids.drop(1), idsOf(get("/db/_all_docs?startkey=" + pct("\"a\\\\b\""))))
    }

    @Test fun anEndKeyThatIsJsonIsTheKeyItDecodesTo() = runTest {
        assertEquals(ids, idsOf(get("/db/_all_docs?endkey=" + pct("\"caf\\u00e9\""))))
        assertEquals(ids.take(1), idsOf(get("/db/_all_docs?endkey=" + pct("\"a\\\"b\""))))
    }

    @Test fun aKeyThatIsNotValidJsonIsReadAsBefore() = runTest {
        // what the Futon page sent: the id between quotes, nothing escaped
        assertEquals(ids.drop(0), idsOf(get("/db/_all_docs?startkey=" + pct("\"a\"b\""))))
        assertEquals(ids.drop(2), idsOf(get("/db/_all_docs?startkey=b")))
        assertEquals(ids.drop(2), idsOf(get("/db/_all_docs?startkey=" + pct("\"b\""))))
    }
}
