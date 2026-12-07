package borg.trikeshed.forge.server

import borg.trikeshed.agent.keymux.KeyMux
import borg.trikeshed.agent.modelmux.ModelMux
import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.lib.*
import borg.trikeshed.memory.*
import borg.trikeshed.modelmux.BrainClient
import borg.trikeshed.narsese.DecisionProvider
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import borg.trikeshed.util.oroboros.*
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import kotlin.test.*

/** An explicit ingest names its provider, or `none`: the document is read and joined with no judgments, to be scored later by name. */
class IngestUnscoredTest {
    @TempDir lateinit var directory: Path

    @Test fun noneAdmitsADocumentOfAManualProjectWithNoProviderAndTheOthersKeepTheirs(): Unit = runBlocking {
        val root = directory.toFile()
        val files = JvmFileOperations()
        val cas = FileCasStore(files, File(root, "cas").absolutePath)
        val store = CouchStoreFactory.casBacked(cas)
        val gateway = CouchAttachmentGateway(store, cas)
        val registry = ProjectDbRegistry("primary")
        val scopes = ProjectScopes(files, gateway, CouchIndexBridge(gateway, MemoryIndexLayer(MemoryStore(cas, store))),
            cas, null, projectDbs = registry, ledgerFile = File(root, "projects.tsv"), filesRoot = File(root, "files"))
        val keys = KeyMux {}
        val wire = PatchWire(BrainClient(apiKey = "fixture", keyMux = keys, modelMux = ModelMux(keys) {}),
            scopes, attachments = gateway, corpus = JvmProjectCorpus(registry, scopes))
        val admitted = mutableListOf<Pair<String, DecisionProvider?>>()
        scopes.onExplicitDocument = { selected, provider -> admitted.add(selected.id to provider) }
        try {
            scopes.beginUpload("manual", manualIntake = true)
            for (id in s_["a.pdf", "b.pdf", "c.pdf"].view) scopes.uploadPut("manual", id, "a document $id".encodeToByteArray(), null, manualIntake = true)
            suspend fun ingest(id: String, body: String): Pair<Int, Map<String, Any?>> {
                val path = "/api/projects/manual/ingest/$id"
                val response = assertNotNull(wire.route("POST", path, "POST $path HTTP/1.1\r\n\r\n$body", null))
                return response.status to reifyMap(response.body)
            }
            val (status, receipt) = ingest("a.pdf", """{"decisionProvider":"none"}""")
            assertEquals(202, status); assertEquals("queued", receipt["verdict"]); assertNull(receipt["decisionProvider"])
            assertEquals(202, ingest("b.pdf", """{"decisionProvider":"jeva"}""").first)
            assertEquals(400, ingest("c.pdf", """{"decisionProvider":"nonsense"}""").first)
            assertEquals(_l["a.pdf" to null, "b.pdf" to DecisionProvider.JEVA], admitted, "none reaches the intake as no provider; a named provider is kept; a bad name admits nothing")
            assertNull(scopes.decisionProvider("manual", "a.pdf"), "an unscored admission pins no provider")
            assertEquals(DecisionProvider.JEVA, scopes.decisionProvider("manual", "b.pdf"))
        } finally { scopes.drain() }
    }
}
