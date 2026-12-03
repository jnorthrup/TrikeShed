package borg.trikeshed.memory

import borg.trikeshed.agent.modelmux.acp.TOOL_CREATE
import borg.trikeshed.agent.modelmux.acp.TOOL_DELETE
import borg.trikeshed.agent.modelmux.acp.TOOL_GREP
import borg.trikeshed.agent.modelmux.acp.TOOL_INSERT
import borg.trikeshed.agent.modelmux.acp.TOOL_RENAME
import borg.trikeshed.agent.modelmux.acp.TOOL_STR_REPLACE
import borg.trikeshed.agent.modelmux.acp.TOOL_VIEW
import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.job.CasStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ACP memory tools of `MemoryToolDispatcher` against the store they drive and the schemas in `MemoryTools.kt`:
 * every tool answers an observation (never an exception) for the arguments an agent can send, `insert`'s line is
 * 0-based with 0 a prepend and a line past the end an append, `str_replace` refuses an old string that is absent or
 * not unique, `rename` moves the content and the description, `grep` numbers its lines from 1 and filters by path
 * prefix, `view` writes the frontmatter, and an unknown tool is null.
 */
class MemoryToolDispatcherTest {
    private fun newStore(): MemoryStore {
        val cas = CasStore.inMemory()
        return MemoryStore(cas, CouchStoreFactory.casBacked(cas))
    }

    private fun text(store: MemoryStore, path: String): String? = store.get(path)?.content?.decodeToString()

    @Test
    fun everyToolAnswersAnObservationAndWritesWhatItSays() {
        val store = newStore()
        val tools = MemoryToolDispatcher(store)
        assertNull(tools.dispatch("no-such-tool", emptyMap()), "an unknown tool is null")

        val created = tools.dispatch(TOOL_CREATE, mapOf("path" to "/memories/a.md", "description" to "first", "content" to "one\ntwo\nthree"), "agent-1")
        assertNotNull(created)
        assertTrue(created.startsWith("ok: created /memories/a.md"), created)
        assertEquals("one\ntwo\nthree", text(store, "/memories/a.md"))

        val view = tools.dispatch(TOOL_VIEW, mapOf("path" to "/memories/a.md"))!!
        assertTrue(view.contains("name: a"), view)
        assertTrue(view.contains("description: first"), view)
        assertTrue(view.endsWith("one\ntwo\nthree"), view)
        assertEquals("error: file not found: /memories/none.md", tools.dispatch(TOOL_VIEW, mapOf("path" to "/memories/none.md")))

        // insert's line is 0-based: 0 prepends, the size appends, past the end clamps to an append
        tools.dispatch(TOOL_INSERT, mapOf("path" to "/memories/a.md", "line" to "0", "content" to "zero"))
        assertEquals("zero\none\ntwo\nthree", text(store, "/memories/a.md"))
        tools.dispatch(TOOL_INSERT, mapOf("path" to "/memories/a.md", "line" to "4", "content" to "four"))
        assertEquals("zero\none\ntwo\nthree\nfour", text(store, "/memories/a.md"))
        tools.dispatch(TOOL_INSERT, mapOf("path" to "/memories/a.md", "line" to "99", "content" to "last"))
        assertEquals("zero\none\ntwo\nthree\nfour\nlast", text(store, "/memories/a.md"))

        // str_replace: absent and repeated old strings are refused, a unique one is replaced
        assertTrue(tools.dispatch(TOOL_STR_REPLACE, mapOf("path" to "/memories/a.md", "old" to "nope", "new" to "x"))!!.startsWith("error: old string not found"))
        assertTrue(tools.dispatch(TOOL_STR_REPLACE, mapOf("path" to "/memories/a.md", "old" to "o", "new" to "0"))!!.contains("must be unique"))
        assertTrue(tools.dispatch(TOOL_STR_REPLACE, mapOf("path" to "/memories/a.md", "old" to "two", "new" to "2"))!!.startsWith("ok: replaced"))
        assertEquals("zero\none\n2\nthree\nfour\nlast", text(store, "/memories/a.md"))

        // grep numbers lines from 1 and filters on the path prefix
        val grep = tools.dispatch(TOOL_GREP, mapOf("pattern" to "one"))!!
        assertEquals(listOf("/memories/a.md:2: one"), grep.lines())
        assertTrue(tools.dispatch(TOOL_GREP, mapOf("pattern" to "one", "path" to "/elsewhere"))!!.startsWith("no matches"))
        assertTrue(tools.dispatch(TOOL_GREP, mapOf("pattern" to "["))!!.startsWith("error: invalid regex"))

        // rename moves the content and the description; the old path reads as missing
        assertTrue(tools.dispatch(TOOL_RENAME, mapOf("old_path" to "/memories/a.md", "new_path" to "/memories/b.md"))!!.startsWith("ok: renamed"))
        assertNull(store.get("/memories/a.md"))
        assertEquals("zero\none\n2\nthree\nfour\nlast", text(store, "/memories/b.md"))
        assertEquals("first", store.get("/memories/b.md")!!.description)

        // delete tombstones the file
        assertTrue(tools.dispatch(TOOL_DELETE, mapOf("path" to "/memories/b.md"))!!.startsWith("ok: deleted"))
        assertNull(store.get("/memories/b.md"))
    }

    @Test
    fun anEmptyOldStringIsAnAnswerNotAnException() {
        val store = newStore()
        val tools = MemoryToolDispatcher(store)
        tools.dispatch(TOOL_CREATE, mapOf("path" to "/memories/c.md", "description" to "d", "content" to "abc"))
        val answer = tools.dispatch(TOOL_STR_REPLACE, mapOf("path" to "/memories/c.md", "old" to "", "new" to "x"))
        assertNotNull(answer, "an empty old string must answer, not throw")
        assertTrue(answer.startsWith("error:"), answer)
        assertEquals("abc", text(store, "/memories/c.md"), "a refused replace changes nothing")
    }
}
