package borg.trikeshed.kanban.module

import borg.trikeshed.litebike.httpOriginAllowed
import kotlin.test.*

/** MCP Streamable HTTP: "Servers MUST validate the Origin header on all incoming connections to prevent DNS rebinding attacks." */
class McpOriginTest {
    private fun request(vararg headers: String) =
        "POST /api/mcp HTTP/1.1\r\nHost: localhost:8888\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n{\"jsonrpc\":\"2.0\"}"

    @Test fun aClientThatSendsNoOriginIsNotAsked() {
        assertTrue(httpOriginAllowed(request("Content-Type: application/json"), null))
    }

    @Test fun loopbackOriginsPassOnAnyPort() {
        for (origin in listOf("http://localhost:6274", "http://127.0.0.1:3000", "http://[::1]:8080", "https://localhost", "HTTP://LOCALHOST:1"))
            assertTrue(httpOriginAllowed(request("Origin: $origin"), null), origin)
    }

    @Test fun otherSitesAreRefusedEvenWhenTheyNameLoopbackInsideTheirOwn() {
        for (origin in listOf("http://evil.example", "http://localhost.evil.example", "http://127.0.0.1.evil.example:8888", "http://evil.example:8888", "null", ""))
            assertFalse(httpOriginAllowed(request("Origin: $origin"), null), "'$origin'")
    }

    @Test fun aDnsRebindingPageNamesItsOwnHostAndIsStillRefused() {
        val rebound = "POST /api/mcp HTTP/1.1\r\nHost: rebound.example:8888\r\nOrigin: http://rebound.example:8888\r\n\r\n"
        assertFalse(httpOriginAllowed(rebound, null))
    }

    @Test fun anOperatorCanListAnOrigin() {
        assertTrue(httpOriginAllowed(request("Origin: http://tool.lan:5173"), "http://other.lan, http://tool.lan:5173"))
        assertFalse(httpOriginAllowed(request("Origin: http://tool.lan:5174"), "http://tool.lan:5173"))
    }

    @Test fun anOriginLineInTheBodyIsNotAHeader() {
        assertTrue(httpOriginAllowed("POST /api/mcp HTTP/1.1\r\nHost: x\r\n\r\nOrigin: http://evil.example", null))
    }
}
