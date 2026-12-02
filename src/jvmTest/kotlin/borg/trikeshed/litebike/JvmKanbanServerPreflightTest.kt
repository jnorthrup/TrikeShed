package borg.trikeshed.litebike

import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.test.*

/**
 * The preflight of a browser (ledger row S58). A page on another loopback port that posts `application/json`, or sends a header such as `Authorization`,
 * is not allowed to send the request until the server has said, to an `OPTIONS` that names the `Origin` and the method, that the origin may. The daemon
 * answered that 405, so the maintainer's panels on other ports (the reason the Origin rule lets any loopback port through) could read the board and could
 * post only a `text/plain` body. The answer is the transport's, for every route; whether the origin may is the same rule as for the request itself.
 */
class JvmKanbanServerPreflightTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private fun server(allowed: String? = null) = JvmKanbanServer(stateDir = directory.toFile(), allowedOrigins = allowed)

    private fun options(origin: String?, host: String = "localhost:8888", path: String = "/api/submit", method: String? = "POST", headers: String? = "content-type"): ByteArray =
        (listOf("OPTIONS $path HTTP/1.1", "Host: $host") + listOfNotNull(
            origin?.let { "Origin: $it" }, method?.let { "Access-Control-Request-Method: $it" }, headers?.let { "Access-Control-Request-Headers: $it" },
        ) + listOf("", "")).joinToString("\r\n").encodeToByteArray()

    private class Reply(val status: Int, val body: String, val head: List<String>)

    private fun reply(server: JvmKanbanServer, request: ByteArray): Reply = runBlocking {
        val response = server.routeHttp(request)
        var wire = ByteArray(0)
        server.answer(LitebikeListenerElement.ChannelMessage(0u, 1L, request, { wire = it }), response)
        Reply(response.status, response.body, wire.decodeToString().substringBefore("\r\n\r\n").split("\r\n"))
    }

    private fun Reply.line(name: String) = head.filter { it.startsWith("$name:", ignoreCase = true) }

    @Test fun aPanelOnAnotherLoopbackPortIsAnsweredItsPreflight() {
        for (origin in listOf("http://localhost:8891", "http://127.0.0.1:3000", "http://[::1]:8080")) {
            val r = reply(server(), options(origin))
            assertEquals(204, r.status, origin)
            assertEquals("HTTP/1.1 204 No Content", r.head.first(), origin)
            assertEquals(listOf("Access-Control-Allow-Origin: $origin"), r.line("Access-Control-Allow-Origin"), origin)
            val methods = r.line("Access-Control-Allow-Methods").single()
            for (method in listOf("GET", "POST", "PUT", "PATCH", "DELETE")) assertTrue(method in methods, "$method in $methods")
            assertEquals(1, r.line("Access-Control-Max-Age").size, origin)
            assertEquals(1, r.head.count { it.equals("Vary: Origin", ignoreCase = true) }, origin)
        }
    }

    @Test fun theRequestHeadersAskedForAreTheOnesAllowed() {
        assertEquals(listOf("Access-Control-Allow-Headers: content-type, authorization"),
            reply(server(), options("http://localhost:8891", headers = "content-type, authorization")).line("Access-Control-Allow-Headers"))
        assertEquals(emptyList(), reply(server(), options("http://localhost:8891", headers = null)).line("Access-Control-Allow-Headers"))
    }

    @Test fun anAnswerThatHasNoBodyNamesNoLengthAndNoType() {
        val r = reply(server(), options("http://localhost:8891"))
        assertEquals(emptyList(), r.line("Content-Length"), "RFC 9110 section 8.6: a 204 names none")
        assertEquals(emptyList(), r.line("Content-Type"))
    }

    @Test fun aPageOfAnotherSiteIsRefusedAndToldNothing() {
        for (origin in listOf("https://evil.example", "null", "http://localhost.evil.example")) {
            val r = reply(server(), options(origin))
            assertEquals(403, r.status, origin)
            assertEquals("""{"error":"origin_not_allowed"}""", r.body, origin)
            assertEquals(emptyList(), r.line("Access-Control-Allow-Origin"), origin)
            assertEquals(emptyList(), r.line("Access-Control-Allow-Methods"), origin)
        }
    }

    @Test fun anOriginTheOperatorListedIsAnsweredToo() {
        val listed = server(allowed = "http://tool.lan:5173")
        val r = reply(listed, options("http://tool.lan:5173"))
        assertEquals(204, r.status)
        assertEquals(listOf("Access-Control-Allow-Origin: http://tool.lan:5173"), r.line("Access-Control-Allow-Origin"))
        assertEquals(403, reply(listed, options("http://tool.lan:5174")).status)
    }

    @Test fun aRebindingPageIsRefusedByItsHostBeforeItsOrigin() {
        val r = reply(server(), options("http://attacker.example:8888", host = "attacker.example:8888"))
        assertEquals(403, r.status)
        assertEquals("""{"error":"host_not_allowed"}""", r.body)
    }

    @Test fun anOptionsThatIsNotAPreflightIsLeftAlone() {
        for (request in listOf(options("http://localhost:8891", method = null, headers = null), options(null, method = "POST"), options(null, method = null, headers = null))) {
            val r = reply(server(), request)
            assertNotEquals(204, r.status)
            assertEquals(emptyList(), r.line("Access-Control-Allow-Methods"))
        }
    }

    @Test fun aPreflightNeedsNoRouteToExist() {
        assertEquals(204, reply(server(), options("http://localhost:8891", path = "/no/such/route")).status)
    }
}
