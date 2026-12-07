package borg.trikeshed.litebike

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

/**
 * Who may ask the daemon to change anything. The daemon runs programs, starts terminals and writes the board, so a page of any site open in
 * the operator's browser could post to it: a cross-origin `text/plain` POST needs no preflight. The Origin of such a request names the
 * site, and a client that is not a browser sends none. A GET names its Origin only when the page asks in CORS mode (a no-cors `fetch`, an `<img>` and a
 * navigation name none): what a browser says of such a request is `Sec-Fetch-Site`, which a page cannot set (S77).
 */
class JvmKanbanServerAdmissionTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private val plan = "6. Work packages\n\nA1 — First package\nDo the first thing.\n\n7. Next steps\n"

    private fun server(bind: String = ListenAddress.LOOPBACK, allowedOrigins: String? = null) =
        JvmKanbanServer(stateDir = directory.toFile(), bind = bind, allowedOrigins = allowedOrigins)

    private fun request(method: String, path: String, origin: String? = null, body: String = ""): ByteArray =
        ("$method $path HTTP/1.1\r\nHost: localhost:8888\r\n" + (origin?.let { "Origin: $it\r\n" } ?: "") +
            "Content-Type: text/plain\r\nContent-Length: ${body.encodeToByteArray().size}\r\n\r\n$body").encodeToByteArray()

    private fun send(method: String, path: String, origin: String? = null, body: String = "", server: JvmKanbanServer = server(), peer: String? = null) =
        runBlocking { server.routeHttp(request(method, path, origin, body), peer) }

    /**
     * The head of a GET as Chrome sent it for a page, field for field as `xsite.py` logged it on 2026-12-02: `Origin` only when the page asks in CORS
     * mode, and `Sec-Fetch-Site`, `-Mode` and `-Dest` always (a page of another site was `http://evil.localhost:19102`).
     */
    private fun fromAPage(path: String, site: String?, mode: String = "no-cors", dest: String = "empty", origin: String? = null): ByteArray =
        ("GET $path HTTP/1.1\r\nHost: localhost:8888\r\n" + (origin?.let { "Origin: $it\r\n" } ?: "") +
            (site?.let { "Sec-Fetch-Site: $it\r\nSec-Fetch-Mode: $mode\r\nSec-Fetch-Dest: $dest\r\n" } ?: "") +
            "Referer: http://evil.localhost:19102/\r\n\r\n").encodeToByteArray()

    private fun fetched(path: String, site: String?, mode: String = "no-cors", dest: String = "empty", origin: String? = null) =
        runBlocking { server().routeHttp(fromAPage(path, site, mode, dest, origin)) }

    private val writingGets = listOf("/api/beliefs/render", "/api/beliefs/render?k=8", "/api/graal/strength", "/api/graal/strength?a=sha256:00&b=sha256:11")

    private val written get() = Files.exists(directory.resolve(".ingest").resolve("last-submit.md"))

    @Test fun aPageOfAnotherSiteCannotChangeAnythingOnAnyRoute() {
        val routes = listOf("/api/submit", "/api/donor", "/api/invoke", "/api/mcp", "/api/lcnc/run", "/api/graal/ingest",
            "/api/graal/capsule/spawn", "/api/panels/x", "/trikeshed/_bulk_docs", "/_project/p/putDocumentBatch")
        for (method in listOf("POST", "PUT", "PATCH", "DELETE")) for (route in routes) {
            val response = send(method, route, origin = "http://evil.example", body = plan)
            assertEquals(403, response.status, "$method $route: ${response.body.take(80)}")
            assertEquals("""{"error":"origin_not_allowed"}""", response.body, "$method $route")
        }
        assertFalse(written, "a refused request wrote nothing")
    }

    @Test fun aDnsRebindingPageAndAnOpaqueOriginAreRefusedToo() {
        for (origin in listOf("http://rebound.example:8888", "null", "http://localhost.evil.example", "http://127.0.0.1.evil.example:8888"))
            assertEquals(403, send("POST", "/api/submit", origin, plan).status, origin)
        assertFalse(written)
    }

    @Test fun aPanelOnAnyLoopbackPortAndAClientThatSendsNoOriginAreServed() {
        for (origin in listOf("http://localhost:8891", "http://127.0.0.1:3000", "http://[::1]:8080", null)) {
            val response = send("POST", "/api/submit", origin, plan, server = server())
            assertEquals(201, response.status, "$origin: ${response.body}")
        }
    }

    @Test fun anOperatorCanListAnOriginOfAnotherMachine() {
        val listed = server(allowedOrigins = "http://tool.lan:5173")
        assertEquals(201, send("POST", "/api/submit", "http://tool.lan:5173", plan, server = listed).status)
        assertEquals(403, send("POST", "/api/submit", "http://tool.lan:5174", plan, server = listed).status)
    }

    @Test fun aReadIsNotRefusedWhateverSiteAsks() {
        assertEquals(200, send("GET", "/api/health", origin = "http://evil.example").status)
    }

    @Test fun aGetThatWritesIsAskedForItsOriginAsAPostIs() {
        for (route in listOf("/api/beliefs/render", "/api/beliefs/render?k=8", "/api/graal/strength", "/api/graal/strength?a=sha256:00&b=sha256:11")) {
            val refused = send("GET", route, origin = "https://evil.example")
            assertEquals(403, refused.status, route)
            assertEquals("""{"error":"origin_not_allowed"}""", refused.body, route)
            for (origin in listOf("http://localhost:8891", "http://127.0.0.1:3000", null))
                assertNotEquals(403, send("GET", route, origin = origin).status, "$route from $origin")
        }
        assertEquals(403, send("GET", "/api/beliefs/render", origin = "null").status, "an opaque origin is another site")
        assertEquals(403, send("GET", "/api/graal/strength", origin = "null").status, "an opaque origin is another site")
    }

    @Test fun aGetThatWritesIsRefusedWhenAPageOfAnotherSiteSendsItWithNoOrigin() {
        // the three requests of Chrome's log that name no Origin, and the same-site one (another port of the host's own name)
        val logged = listOf(
            Triple("cross-site", "no-cors", "empty"), // fetch(url, {mode: 'no-cors'})
            Triple("cross-site", "no-cors", "image"), // new Image().src = url
            Triple("cross-site", "navigate", "document"), // location.href = url
            Triple("same-site", "no-cors", "image"),
        )
        for (route in writingGets) for ((site, mode, dest) in logged) {
            val refused = fetched(route, site, mode, dest)
            assertEquals(403, refused.status, "$route: Sec-Fetch-Site: $site, mode $mode, dest $dest")
            assertEquals("""{"error":"cross_site_not_allowed"}""", refused.body, "$route: $site $mode $dest")
        }
        // the page that asks in CORS mode names its Origin, and the Origin rule refuses it as before
        for (route in writingGets)
            assertEquals("""{"error":"origin_not_allowed"}""", fetched(route, "cross-site", "cors", origin = "http://evil.localhost:19102").body, route)
    }

    @Test fun aGetThatWritesIsServedWhenTheSiteIsTheBoardsOwnOrNoneOrNotSaid() {
        for (route in writingGets) {
            for ((site, mode, dest) in listOf(Triple("same-origin", "no-cors", "image"), Triple("same-origin", "cors", "empty"), Triple("none", "navigate", "document")))
                assertNotEquals(403, fetched(route, site, mode, dest).status, "$route: Sec-Fetch-Site: $site")
            assertNotEquals(403, fetched(route, null).status, "$route: curl, or a browser that says nothing of the site")
            assertNotEquals(403, fetched(route, "same-site", "cors", origin = "http://localhost:8891").status, "$route: a loopback panel in CORS mode")
        }
        assertEquals(200, fetched("/api/health", "cross-site").status, "a read is not asked, whatever site sends it")
    }

    @Test fun aTerminalIsNotStartedForAPeerOffTheMachine() {
        val offMachine = send("POST", "/api/graal/capsule/spawn", body = "{}", peer = "203.0.113.9")
        assertEquals(403, offMachine.status, offMachine.body)
        assertEquals("""{"error":"loopback_only"}""", offMachine.body)
        for (peer in listOf("127.0.0.1", "::1", null))
            assertNotEquals(403, send("POST", "/api/graal/capsule/spawn", body = "{}", peer = peer).status, "peer $peer is the machine itself")
    }

    @Test fun anOperatorWhoOpenedTheBindHasAnsweredForItsPeers() {
        val opened = server(bind = "0.0.0.0")
        assertNotEquals(403, send("POST", "/api/graal/capsule/spawn", body = "{}", server = opened, peer = "203.0.113.9").status)
    }
}
