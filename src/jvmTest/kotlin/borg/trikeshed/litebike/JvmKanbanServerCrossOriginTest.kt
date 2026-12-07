package borg.trikeshed.litebike

import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.test.*

/**
 * Which page may read what the daemon answers (ledger row S51). Every reply used to say `Access-Control-Allow-Origin: *`, so a page of any
 * site open in the operator's browser could `fetch` the board, the facts and the Couch stores from `http://127.0.0.1:8888`. The transport now
 * decides it, for every route: the origin of a request that passes [httpOriginAllowed] is named in the reply, and any other page is told nothing,
 * which a browser reads as "not for you".
 */
class JvmKanbanServerCrossOriginTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private fun head(
        origin: String?,
        allowed: String? = null,
        resp: WireHttpResponse = WireHttpResponse(200, "{}"),
    ): List<String> = runBlocking {
        var wire = ByteArray(0)
        val request = ("GET /api/board HTTP/1.1\r\nHost: localhost:8888\r\n" + (origin?.let { "Origin: $it\r\n" } ?: "") + "\r\n").encodeToByteArray()
        JvmKanbanServer(stateDir = directory.toFile(), allowedOrigins = allowed)
            .answer(LitebikeListenerElement.ChannelMessage(0u, 1L, request, { wire = it }), resp)
        wire.decodeToString().substringBefore("\r\n\r\n").split("\r\n")
    }

    private fun List<String>.allowOrigin() = filter { it.startsWith("Access-Control-Allow-Origin:", ignoreCase = true) }

    @Test fun aPageOfAnotherSiteIsNotToldItMayReadTheAnswer() {
        for (origin in listOf("https://evil.example", "http://localhost.evil.example", "http://127.0.0.1.evil.example:8888", "null", "http://rebound.example:8888"))
            assertEquals(emptyList(), head(origin).allowOrigin(), origin)
    }

    @Test fun aPanelOnAnyLoopbackPortIsNamedAndNotToldEveryone() {
        for (origin in listOf("http://localhost:8891", "http://127.0.0.1:3000", "http://[::1]:8080"))
            assertEquals(listOf("Access-Control-Allow-Origin: $origin"), head(origin).allowOrigin(), origin)
    }

    @Test fun aClientThatSendsNoOriginIsToldNothing() {
        assertEquals(emptyList(), head(null).allowOrigin())
    }

    @Test fun anOriginTheOperatorListedMayRead() {
        assertEquals(listOf("Access-Control-Allow-Origin: http://tool.lan:5173"), head("http://tool.lan:5173", allowed = "http://tool.lan:5173").allowOrigin())
        assertEquals(emptyList(), head("http://tool.lan:5174", allowed = "http://tool.lan:5173").allowOrigin())
    }

    @Test fun theReplyVariesWithTheOriginWhoeverAsks() {
        for (origin in listOf("https://evil.example", "http://localhost:8891", null))
            assertEquals(1, head(origin).count { it.equals("Vary: Origin", ignoreCase = true) }, origin.toString())
    }

    @Test fun aRouteCannotWidenWhatTheTransportDecided() {
        val route = WireHttpResponse(200, "{}", headers = mapOf("Access-Control-Allow-Origin" to "*"))
        assertEquals(emptyList(), head("https://evil.example", resp = route).allowOrigin())
        assertEquals(listOf("Access-Control-Allow-Origin: http://localhost:8891"), head("http://localhost:8891", resp = route).allowOrigin())
        assertEquals(emptyList(), head(null, resp = route).allowOrigin())
    }
}
