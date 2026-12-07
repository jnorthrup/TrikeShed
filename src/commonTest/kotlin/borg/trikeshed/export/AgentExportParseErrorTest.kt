package borg.trikeshed.export

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `AgentExport.a2a` answers a JSON-RPC 2.0 request document. The spec (jsonrpc.org, section 7, "Examples") names the answer to a
 * text that is not JSON: the error -32700 "Parse error" with a null id, and no request is acted on. The reader it used,
 * `reify`, is the lenient one: it reads `{"jsonrpc":"2.0","id":1,"method":"message/send"` (no closing brace) as the request it
 * was cut from, so a request damaged in transit was answered as if it had arrived whole.
 */
class AgentExportParseErrorTest {
    private val export = AgentExport("agent", "an agent", "1") { """{"jsonrpc":"2.0","id":"a2a","result":{"content":[{"type":"text","text":"ran"}]}}""" }

    private fun code(reply: String): Int? = Regex(""""code":(-?\d+)""").find(reply)?.groupValues?.get(1)?.toInt()

    /** The spec's own example of invalid JSON (a string left open), and the shapes a transport cuts or a writer slips. */
    private val notJson = listOf(
        """{"jsonrpc": "2.0", "method": "foobar, "params": "bar", "baz]""",
        """{"jsonrpc":"2.0","id":1,"method":"message/send"""",
        """{"jsonrpc":"2.0","id":1,"method":"nope",}""",
        """{jsonrpc:"2.0",id:1,method:"nope"}""",
        """{'jsonrpc':'2.0','id':1,'method':'nope'}""",
        """{"jsonrpc":"2.0" "id":1 "method":"nope"}""",
        """{"jsonrpc":"2.0","id":1,"method":"nope"} trailing""",
        "",
        "not json at all",
    )

    @Test fun textThatIsNotJsonIsAParseError() = runTest {
        val wrong = notJson.filter { code(export.a2a(it)) != -32700 }.map { it.take(60) }
        assertTrue(wrong.isEmpty(), "${wrong.size} of ${notJson.size} texts that are not JSON were not answered -32700: $wrong")
    }

    @Test fun validJsonThatIsNotAnObjectIsAnInvalidRequest() = runTest {
        for (text in listOf("42", "\"x\"", "null", "true", "[1]", "[]")) assertEquals(-32600, code(export.a2a(text)), text)
    }

    @Test fun aRequestOfValidJsonStillReachesItsMethod() = runTest {
        assertEquals(-32601, code(export.a2a("""{"jsonrpc":"2.0","id":1,"method":"nope"}""")))
        assertEquals(-32601, code(export.a2a(""" {"jsonrpc":"2.0","id":"x","method":"nope"}  """)))
        assertEquals(-32600, code(export.a2a("""{"jsonrpc":"2.0","method":"nope"}""")))
        assertEquals(-32602, code(export.a2a("""{"jsonrpc":"2.0","id":1,"method":"message/send","params":{}}""")))
        assertTrue(export.a2a("""{"jsonrpc":"2.0","id":1,"method":"message/send","params":{"message":{"messageId":"m","parts":[{"kind":"data","data":{"skill":"t","arguments":{}}}]}}}""").contains("\"result\""))
    }
}
