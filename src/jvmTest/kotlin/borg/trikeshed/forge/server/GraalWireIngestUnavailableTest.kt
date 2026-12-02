package borg.trikeshed.forge.server

import borg.trikeshed.couch.Couch
import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.graal.subvm.GuestModules
import borg.trikeshed.graal.vitals.JvmVitals
import borg.trikeshed.job.CasStore
import borg.trikeshed.parse.reifyStrict
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.*

/** A drop that needs a guest module this host does not have is a missing capability (503), not a server fault (500). */
class GraalWireIngestUnavailableTest {
    @Test fun aDropThatNeedsAnUninstalledGuestModuleIsAnswered503() = runBlocking {
        val noModules = Files.createTempDirectory("subvm-none").toFile()
        val before = System.getProperty(GuestModules.HOME_PROPERTY)
        System.setProperty(GuestModules.HOME_PROPERTY, noModules.path)
        try {
            val wire = GraalWire(JvmVitals(), null, null, this, couch = Couch("ingest-unavailable", CouchStoreFactory.inMemory(), CasStore.inMemory()))
            val image = ByteArray(8) { it.toByte() }
            val frame = "POST /api/graal/ingest?name=scan.png HTTP/1.1\r\nContent-Length: ${image.size}\r\n\r\n".encodeToByteArray() + image
            val response = assertNotNull(wire.ingestRoute("POST", "/api/graal/ingest?name=scan.png", frame, null))
            assertEquals(503, response.status, response.body)
            val error = (reifyStrict(response.body) as Map<*, *>)["error"] as String
            assertTrue("guest module 'tika' is not installed" in error, error)
        } finally {
            if (before == null) System.clearProperty(GuestModules.HOME_PROPERTY) else System.setProperty(GuestModules.HOME_PROPERTY, before)
            noModules.deleteRecursively()
        }
    }
}
