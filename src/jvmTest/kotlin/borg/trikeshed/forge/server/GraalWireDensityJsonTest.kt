package borg.trikeshed.forge.server

import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.graal.vitals.JvmVitals
import borg.trikeshed.job.CasStore
import borg.trikeshed.memory.MemoryStore
import borg.trikeshed.parse.reifyStrict
import kotlinx.coroutines.runBlocking
import java.net.URLEncoder
import kotlin.test.*

/** A refusal of the density route is JSON (RFC 8259) whatever path the request names. */
class GraalWireDensityJsonTest {
    private val awkward = "notes/\"quoted\" \\ slash.md"

    @Test fun anUnknownPathIsNamedExactlyInTheAnswer() = runBlocking {
        val cas = CasStore.inMemory()
        val wire = GraalWire(JvmVitals(), null, null, this, memoryStore = MemoryStore(cas, CouchStoreFactory.casBacked(cas)))
        val response = assertNotNull(wire.route("GET", "/api/graal/density?path=" + URLEncoder.encode(awkward, "UTF-8"), "", null))
        assertEquals(404, response.status)
        assertEquals("no spine for $awkward", (reifyStrict(response.body) as Map<*, *>)["error"])
    }
}
