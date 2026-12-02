package borg.trikeshed.forge.server

import borg.trikeshed.graal.ConfixBlackboard
import borg.trikeshed.lcnc.LcncNode
import borg.trikeshed.lcnc.LcncNodeRunner
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An inbound hook delivers its body to the named port of a node. A body that is JSON is delivered parsed; a body that is not is delivered as
 * its text (`runCatching { reify(body) }.getOrElse { body }`). The reader was `reify`, which does not throw on text that is not JSON: it
 * answers null for `ping` and for a form post, so the fallback never ran and the node was handed null in place of the delivery.
 */
class LcncHookPayloadTest {
    private val program = """{"name":"p","nodes":[{"id":"n","type":"t","params":{}}],"wires":[]}"""

    private suspend fun delivered(body: String): Any? {
        var seen: Any? = "never ran"
        val runners = mapOf("t" to LcncNodeRunner { _: LcncNode, inputs: Map<String, Any?> -> seen = inputs["in"]; emptyMap<String, Any?>() })
        val intake = lcncHookIntake(ConfixBlackboard(), runners) { program.encodeToByteArray() }
        intake.accept(HookIntake("p", "n", "in", "nuid-1", body))
        return seen
    }

    @Test fun aBodyThatIsNotJsonIsDeliveredAsItsText() = runTest {
        for (body in listOf("ping", "a=1&b=2", "<ping/>", "[a, b]", """{"a":1""", "{a:1}", "01")) assertEquals(body, delivered(body), body)
    }

    @Test fun aJsonBodyIsDeliveredParsed() = runTest {
        val parsed = delivered("""{"a":1}""") as Map<*, *>
        assertEquals(setOf<Any?>("a"), parsed.keys)
        assertEquals(1L, (parsed["a"] as Number).toLong())
        assertEquals(listOf(1L, 2L), (delivered("[1,2]") as List<*>).map { (it as Number).toLong() })
        assertEquals("text", delivered("\"text\""))
        assertEquals<Any?>(null, delivered("null"))
    }
}
