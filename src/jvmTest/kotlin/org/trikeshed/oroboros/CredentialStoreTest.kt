package borg.trikeshed.daemon

import borg.trikeshed.agent.keymux.CouchKeyStore
import borg.trikeshed.agent.keymux.KeyMux
import borg.trikeshed.couch.Couch
import borg.trikeshed.couch.CouchStorage
import borg.trikeshed.job.PackCasStore
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The daemon's provider keys live in a database of their own, not in the primary Couch that `/<db>/_all_docs`, `/api/rete/facts`,
 * `/api/lcnc/facts` and `/api/facts/rdf` answer (ledger row S65).
 */
class CredentialStoreTest {
    @TempDir lateinit var home: Path

    private fun <T> withDatabases(block: suspend (publicDb: Couch, sourceDb: Couch) -> T): T {
        val files = JvmFileOperations()
        val cas = PackCasStore(files, home.resolve("cas").toString())
        return CouchStorage.open("public", cas, files, home.resolve("public").toString()).use { public ->
            CouchStorage.open("source", cas, files, home.resolve("source").toString()).use { source ->
                runBlocking { block(public.couch, source.couch) }
            }
        }
    }

    private fun publicCredentialIds(db: Couch): List<String> =
        (db.allDocs(prefix = "credential:")["rows"] as List<*>).map { (it as Map<*, *>)["id"] as String }

    @Test fun keysAnEarlierDaemonKeptInThePublicDatabaseMoveOutOfIt() = withDatabases { publicDb, sourceDb ->
        // What the daemon did until S65: CouchKeyStore over the primary Couch.
        val earlier = CouchKeyStore(publicDb)
        earlier.storeCredential("groq", "gsk-moved-0001", "https://api.groq.com/openai/v1", "openai")
        earlier.storeCredential("zai", "zai-moved-0002", "https://api.z.ai/v1", "openai")
        assertEquals(listOf("credential:groq", "credential:zai"), publicCredentialIds(publicDb))

        val credentials = OroborosDaemon.credentialStore(home.resolve("private").toString(), publicDb, KeyMux { })
        try {
            assertEquals(emptyList(), publicCredentialIds(publicDb), "no credential document is left in the primary Couch")
            assertEquals(null, publicDb.docJson("credential:groq"))
            assertEquals("gsk-moved-0001", credentials.keys.readCredential("groq")?.get("key"))
            assertEquals("zai-moved-0002", credentials.keys.readCredential("zai")?.get("key"))
            assertEquals(listOf("groq", "zai"), credentials.keys.listProviders().sorted())
        } finally {
            credentials.close()
        }
    }

    @Test fun aKeyTheKeyMuxResolvesIsStoredPrivatelyAndNeverEntersThePublicChangesFeed() = withDatabases { publicDb, sourceDb ->
        val source = CouchKeyStore(sourceDb)
        source.storeCredential("anthropic", "sk-ant-resolved-0003", "https://api.anthropic.com", "openai")
        val keyMux = KeyMux { bind("llm.*.*", source) }

        val credentials = OroborosDaemon.credentialStore(home.resolve("private").toString(), publicDb, keyMux)
        try {
            assertEquals("sk-ant-resolved-0003", credentials.keys.readCredential("anthropic")?.get("key"))
            assertEquals(emptyList(), publicCredentialIds(publicDb))
            val feed = publicDb.changes(0, includeDocs = true)
            assertTrue(!feed.toString().contains("sk-ant-resolved-0003"), "the key is in no change of the primary Couch")
            assertTrue((feed["results"] as List<*>).none { ((it as Map<*, *>)["id"] as String).startsWith("credential:") })
        } finally {
            credentials.close()
        }
    }

    @Test fun theFilesThatHoldTheKeysAreReadableByTheirOwnerOnly() = withDatabases { publicDb, _ ->
        val private = home.resolve("private")
        val credentials = OroborosDaemon.credentialStore(private.toString(), publicDb, KeyMux { })
        try {
            val owner = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
            for (name in listOf("credentials.cas", "credentials.wal"))
                assertEquals(owner, Files.getPosixFilePermissions(private.resolve(name)), name)
            assertEquals(owner + PosixFilePermission.OWNER_EXECUTE, Files.getPosixFilePermissions(private))
        } finally {
            credentials.close()
        }
    }

    // A migration that cannot run leaves the documents where they were (a key typed by hand is in one of them): hidden from every route, and
    // the daemon says how many and which, ids only (ledger row S72).

    @Test fun aMigrationThatCannotOpenItsStoreLeavesTheDocumentsAndTheDaemonNamesThem() = withDatabases { publicDb, _ ->
        val earlier = CouchKeyStore(publicDb)
        earlier.storeCredential("groq", "gsk-left-0001", "https://api.groq.com/openai/v1", "openai")
        earlier.storeCredential("zai", "zai-left-0002", "https://api.z.ai/v1", "openai")
        val private = home.resolve("private")
        Files.writeString(private, "") // a plain file where the directory goes
        assertFails { OroborosDaemon.credentialStore(private.toString(), publicDb, KeyMux { }) }

        publicDb.hidden = OroborosDaemon::isCredentialId
        val said = assertNotNull(OroborosDaemon.credentialsLeftBehind(publicDb))
        assertTrue("2 credential document(s)" in said, said)
        assertTrue("credential:groq" in said && "credential:zai" in said, said)
        assertTrue("gsk-left-0001" !in said && "zai-left-0002" !in said, "ids and a count, never a value: $said")
        assertEquals(listOf("credential:groq", "credential:zai"), publicDb.hiddenLive(), "nothing was deleted")
        assertEquals(null, publicDb.docJson("credential:groq"), "and no call of the Couch shows one")
    }

    @Test fun aMigrationThatRanLeavesNothingToSay() = withDatabases { publicDb, _ ->
        CouchKeyStore(publicDb).storeCredential("groq", "gsk-moved-0003", "https://api.groq.com/openai/v1", "openai")
        val credentials = OroborosDaemon.credentialStore(home.resolve("private").toString(), publicDb, KeyMux { })
        try {
            publicDb.hidden = OroborosDaemon::isCredentialId
            assertEquals(null, OroborosDaemon.credentialsLeftBehind(publicDb))
        } finally {
            credentials.close()
        }
    }
}
