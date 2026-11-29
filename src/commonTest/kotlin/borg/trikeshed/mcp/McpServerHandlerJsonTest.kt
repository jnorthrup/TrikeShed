package borg.trikeshed.mcp

import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.job.CasStore
import borg.trikeshed.memory.MemoryStore
import borg.trikeshed.memory.memoryFile
import borg.trikeshed.parse.reifyStrict
import kotlin.test.*

/** What the handler answers is JSON (RFC 8259) whatever characters a memory path, description or content holds. */
class McpServerHandlerJsonTest {
    private val awkward = "notes/\"quoted\" \\ slash.md"
    private val control = "tab\there\r\nsecond line\u0001end\n"

    private fun respond(path: String, description: String, content: String, method: String, params: Map<String, String> = emptyMap()): String {
        val cas = CasStore.inMemory()
        val store = MemoryStore(cas, CouchStoreFactory.casBacked(cas))
        store.put(memoryFile(path, description, content))
        val transport = InMemoryMcpTransport()
        McpServerHandler(store, transport).dispatch(method, params, "1")
        return transport.responses.getValue("1")
    }

    @Test fun aPathWithQuotesAndBackslashesIsNamedExactly() {
        val read = reifyStrict(respond(awkward, "d", "c", "resources/read", mapOf("uri" to awkward))) as Map<*, *>
        assertEquals(awkward, read["uri"])
        val listed = (reifyStrict(respond(awkward, "d", "c", "resources/list")) as Map<*, *>)["resources"] as List<*>
        assertEquals(listOf(awkward), listed.map { (it as Map<*, *>)["uri"] })
        val found = reifyStrict(respond(awkward, "d", "c", "tools/call", mapOf("query" to "c"))) as Map<*, *>
        assertEquals(listOf(awkward), found["citations"])
    }

    @Test fun controlCharactersInContentDescriptionAndQueryAreEscaped() {
        val read = respond("notes/a.md", "tab\there", control, "resources/read", mapOf("uri" to "notes/a.md"))
        assertTrue(read.none { it.code < 0x20 }, "a raw control character in a JSON string is not JSON")
        assertEquals(control, (reifyStrict(read) as Map<*, *>)["content"])
        val found = respond("notes/a.md", "d", control, "tools/call", mapOf("query" to "second\tline|second line"))
        assertTrue(found.none { it.code < 0x20 }, "the answer quotes the query")
    }
}
