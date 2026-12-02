package borg.trikeshed.lcnc

import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** `json.value` and `list.pairs` say \"not valid json\" for a literal that is not JSON, which the lenient reader never did: it answered a value for all of these. */
class JsonValueNodeTest {
    private suspend fun run(type: String, param: String, raw: String): Map<String, Any?> =
        PureNodes.registry { 0L }.getValue(type).run(LcncNode("n", type, params = mapOf(param to raw)), emptyMap())

    private val nodes = listOf("json.value" to "value", "list.pairs" to "pairs")

    @Test fun aLiteralThatIsNotJsonSaysSo() = runTest {
        val bad = listOf("abc", "Option A", "[1,2", "[1,2,]", "{\"a\":1", "{'a':1}", "{\"a\" 1}", "{a:1}", "01", "[1] x", "\"unterminated", "[a, b]", "tru", "[1;2]", "{\"a\":1}}")
        val wrong = nodes.flatMap { (type, param) -> bad.mapNotNull { raw -> run(type, param, raw).takeIf { it != mapOf("error" to "$type: not valid json") }?.let { "$type '$raw' answered $it" } } }
        assertEquals(emptyList(), wrong)
    }

    @Test fun aLiteralThatIsJsonIsItsValue() = runTest {
        for ((type, param) in nodes) {
            val key = param
            assertEquals(listOf(listOf("a", 1.0), listOf("b", 2.0)), run(type, param, " [[\"a\",1],[\"b\",2]] \n")[key], type)
            assertEquals(1.0, (run(type, param, "{\"a\":1}")[key] as Map<*, *>)["a"], type)
            assertEquals(mapOf(key to null), run(type, param, "null"), type)
            assertEquals("text", run(type, param, "\"text\"")[key], type)
            assertEquals(emptyList<Any?>(), run(type, param, "  ")[key], "an empty literal is an empty list: $type")
        }
    }
}
