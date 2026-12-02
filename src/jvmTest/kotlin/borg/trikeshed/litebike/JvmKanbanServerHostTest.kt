package borg.trikeshed.litebike

import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.test.*

/**
 * Which `Host` a daemon that listens on the loopback answers (ledger row S67). A DNS-rebinding page is served from a name its author owns and then
 * has that name answer with `127.0.0.1`: the browser takes it for the daemon's own page, sends no `Origin` with a read, and the page reads the
 * board. Only the name in `Host` differs from the board's own page, and an address is not a name anyone's DNS answers for.
 */
class JvmKanbanServerHostTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private fun server(bind: String = ListenAddress.LOOPBACK, allowedOrigins: String? = null) =
        JvmKanbanServer(stateDir = directory.toFile(), bind = bind, allowedOrigins = allowedOrigins)

    private fun request(method: String, path: String, host: String?, origin: String? = null): ByteArray =
        ("$method $path HTTP/1.1\r\n" + (host?.let { "Host: $it\r\n" } ?: "") + (origin?.let { "Origin: $it\r\n" } ?: "") + "\r\n").encodeToByteArray()

    private fun status(host: String?, path: String = "/api/health", method: String = "GET", server: JvmKanbanServer = server()) =
        runBlocking { server.routeHttp(request(method, path, host)) }.status

    @Test fun aNameThatIsNotThisMachineIsRefusedOnEveryRoute() {
        for (host in listOf("attacker.example:8888", "rebound.example", "localhost.evil.example:8888", "127.0.0.1.evil.example:8888", "evil.example:80"))
            for (path in listOf("/api/health", "/api/board", "/trikeshed/_all_docs", "/api/facts/rdf"))
                assertEquals(403, status(host, path), "$host $path")
        val refused = runBlocking { server().routeHttp(request("GET", "/api/board", "attacker.example:8888")) }
        assertEquals("""{"error":"host_not_allowed"}""", refused.body)
    }

    @Test fun theMachineItselfAndAnyAddressAreAnswered() {
        for (host in listOf("localhost:8888", "LOCALHOST", "127.0.0.1:8888", "127.0.0.1", "[::1]:8888", "[::1]", "192.168.8.149:8888", "10.0.0.5", "[fe80::1]:8888"))
            assertEquals(200, status(host), host)
    }

    @Test fun aRequestWithNoHostIsAnswered() {
        assertEquals(200, status(null))
    }

    @Test fun anOperatorWhoListedAnOriginHasListedItsHost() {
        val listed = server(allowedOrigins = "http://other.lan, http://tool.lan:5173")
        assertEquals(200, status("tool.lan:8888", server = listed))
        assertEquals(200, status("OTHER.lan", server = listed))
        assertEquals(403, status("third.lan:8888", server = listed))
    }

    @Test fun anOperatorWhoOpenedTheBindHasAnsweredForItsPeers() {
        assertEquals(200, status("mac.lan:8888", server = server(bind = "0.0.0.0")))
    }

    @Test fun theRuleIsAskedBeforeTheRouteWhateverTheMethod() {
        for (method in listOf("POST", "PUT", "DELETE", "HEAD", "OPTIONS"))
            assertEquals(403, status("attacker.example:8888", "/api/submit", method), method)
    }
}
