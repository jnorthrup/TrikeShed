package borg.trikeshed.forge.server

import borg.trikeshed.modelmux.BrainClient
import borg.trikeshed.parse.reify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.*

/** The session routes of the multi-model chat: what a session is called, what a restart brings back, and what a run records. */
class MuxSessionServiceTest {
    /** Answers every turn without a provider. */
    private class Echo : BrainClient() {
        override suspend fun chatSeat(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Double, contextId: String?, preferredModel: String?, timeoutMs: Long): Pair<String, String> =
            "echo of ${messages.last().second.lineSequence().first()}" to "test/model"
    }

    private fun file(): File = File.createTempFile("mux-sessions", ".json").also { it.delete(); it.deleteOnExit() }
    private fun service(file: File, scope: CoroutineScope? = null) = MuxSessionService(Echo(), null, scope, EmptyCoroutineContext, null, file)
    private fun call(s: MuxSessionService, method: String, path: String, body: String = "") = runBlocking { s.route(method, path, body)!! }
    private fun body(r: borg.trikeshed.litebike.WireHttpResponse): Map<*, *> = reify(r.body) as Map<*, *>
    private fun id(r: borg.trikeshed.litebike.WireHttpResponse): Long = (body(r)["id"] as Number).toLong()
    private fun titles(s: MuxSessionService): List<Pair<Long, String>> =
        (body(call(s, "GET", "/api/mux/sessions"))["sessions"] as List<*>).map { (it as Map<*, *>).let { m -> (m["id"] as Number).toLong() to m["title"] as String } }

    @Test fun aSessionIsNamedTrimmedOrDefaultedRenamedForkedAndBroughtBackByARestart() {
        val file = file()
        val s = service(file)
        val plan = call(s, "POST", "/api/mux/sessions", """{"title":"  Plan  "}""")
        assertEquals(201, plan.status)
        assertEquals("Plan", body(plan)["title"])
        val bare = id(call(s, "POST", "/api/mux/sessions", "{}"))
        assertEquals("New session", titles(s).first { it.first == bare }.second)
        assertEquals("x".repeat(100), body(call(s, "POST", "/api/mux/sessions", """{"title":"${"x".repeat(150)}"}"""))["title"])
        val planId = id(plan)
        call(s, "POST", "/api/mux/sessions/update", """{"id":$planId,"title":"   ","archived":true}""")
        assertEquals(listOf("Plan"), titles(s).filter { it.first == planId }.map { it.second }, "a blank title does not rename")
        assertEquals(true, body(call(s, "GET", "/api/mux/sessions?id=$planId"))["archived"])
        val fork = call(s, "POST", "/api/mux/sessions/fork", """{"id":"$planId"}""")
        assertEquals("Plan (fork)", body(fork)["title"])
        assertEquals(planId, (body(fork)["parentId"] as Number).toLong())
        assertEquals(409, call(s, "POST", "/api/mux/sessions/cancel", """{"id":$planId}""").status, "an idle session is not running")
        assertEquals(400, call(s, "POST", "/api/mux/sessions/update", """{"id":1.5}""").status)
        assertEquals("raw", body(call(s, "POST", "/api/mux/sessions", "POST /api/mux/sessions HTTP/1.1\r\nContent-Type: application/json\r\n\r\n{\"title\":\"raw\"}"))["title"])
        val before = titles(s)
        val back = service(file)
        assertEquals(before.toSet(), titles(back).toSet(), "a restart brings every session back")
        assertTrue(id(call(back, "POST", "/api/mux/sessions", "{}")) > before.maxOf { it.first }, "and numbers the next one above them")
    }

    private fun runAndRead(prompt: String): String {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val s = service(file(), scope)
            val id = id(call(s, "POST", "/api/mux/sessions", "{}"))
            val promptJson = prompt.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
            assertEquals(202, call(s, "POST", "/api/mux/sessions/run", """{"id":$id,"prompt":"$promptJson"}""").status)
            var seen: Map<*, *> = emptyMap<Any?, Any?>()
            for (attempt in 1..100) {
                seen = body(call(s, "GET", "/api/mux/sessions?id=$id"))
                if (seen["status"] == "completed" || seen["status"] == "failed") break
                runBlocking { delay(50) }
            }
            assertEquals("completed", seen["status"], seen["error"]?.toString())
            return seen["title"] as String
        } finally { scope.cancel() }
    }

    @Test fun aFirstRunTitlesTheSessionWithTheFirstLineThatHasText() {
        assertEquals("first real line", runAndRead("\n  \nfirst real line\nsecond"))
        assertEquals("only line", runAndRead("only line"))
    }

    @Test fun aTitleIsNotCutInsideAnEmoji() {
        val title = runAndRead("x".repeat(79) + "\uD83D\uDE00 and more")
        assertTrue(title.none { it == '\uFFFD' } && title.length <= 80, title)
        assertFalse(title.last().isHighSurrogate(), "the title ends in half an emoji")
    }
}
