package borg.trikeshed.litebike

import borg.trikeshed.parse.reifyMap
import borg.trikeshed.parse.reifyStrict
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

/** What an error reply says: JSON that reads back as exactly the text it was given, and a status that names whose mistake it was. */
class JvmKanbanServerErrorBodyTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private val plan = "6. Work packages\n\nA1 — First package\nDo the first thing.\n\nA2 — Second package\nDepends on: A1\nDo the second thing.\n\n7. Next steps\n"

    private fun get(path: String, home: Path = directory) = runBlocking {
        JvmKanbanServer(stateDir = home.toFile()).routeHttp("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".encodeToByteArray())
    }

    private fun post(path: String, body: String, home: Path = directory) = runBlocking {
        JvmKanbanServer(stateDir = home.toFile()).routeHttp("POST $path HTTP/1.1\r\nContent-Length: ${body.encodeToByteArray().size}\r\n\r\n$body".encodeToByteArray())
    }

    @Test fun anUnknownPathComesBackAsTheSameTextInsideValidJson() {
        for (path in listOf("/a\"b", "/a\\b", "/a\\\"b", "/ünï/😀", "/%22x")) {
            val response = get(path)
            assertEquals(404, response.status, path)
            reifyStrict(response.body)
            assertEquals(path, reifyMap(response.body)["path"], response.body)
        }
    }

    @Test fun aBodyThatIsNotAPlanIsTheClientsMistakeAndPersistsNothing() {
        val response = post("/api/submit", """{"title":"a card"}""")
        assertEquals(400, response.status, response.body)
        assertEquals("not_a_kanban_plan", reifyMap(response.body)["error"], response.body)
        assertFalse(response.body.contains(directory.toString()), "the reply does not name the server's own paths: ${response.body}")
        assertFalse(Files.exists(directory.resolve(".ingest").resolve("last-submit.md")), "a refused body is not written down")
    }

    @Test fun aPlanIsStillAccepted() {
        val response = post("/api/submit", plan)
        assertEquals(201, response.status, response.body)
        assertEquals(true, reifyMap(response.body)["ok"], response.body)
    }

    @Test fun aFailureReasonThatNamesAPathWithAQuoteIsStillValidJson() {
        val home = Files.createDirectory(directory.resolve("q\"uote"))
        Files.writeString(home.resolve(".ingest"), "a file where the ingest directory goes")
        val response = post("/api/submit", plan, home)
        assertEquals(500, response.status, response.body)
        reifyStrict(response.body)
        val reason = reifyMap(response.body)["reason"].toString()
        assertTrue(reason.contains("q\"uote"), "the reason keeps the quote it was given: $reason")
    }
}
