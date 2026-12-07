package borg.trikeshed.modelmux

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * `BrainChatOptions.parse` reads `models`, the ordered admissible routes of a chat, as a list or its JSON text, and refuses what is not a
 * list of endpoint/model pairs. The text was read with `reify`, the lenient reader, which answers a value for a list that was cut off,
 * a list with a comma left after its last row and a list that has a closing bracket missing: the roster then admitted whatever rows
 * the damaged text still held.
 */
class BrainChatOptionsModelsTest {
    private fun refused(models: String): Boolean = try { BrainChatOptions.parse(mapOf("models" to models)); false } catch (_: IllegalArgumentException) { true }

    @Test fun aListThatIsNotJsonIsRefused() {
        val damaged = listOf(
            """[{"key":"a","model":"b"}""",
            """[{"key":"a","model":"b"},]""",
            """[{"key":"a","model":"b"},{"key":"c","model":"d"}""",
            """[{key:"a",model:"b"}]""",
            """[{'key':'a','model':'b'}]""",
            """[{"key":"a" "model":"b"}]""",
            """[{"key":"a","model":"b"}] trailing""",
            "not a list",
        )
        val accepted = damaged.filterNot { refused(it) }
        assertTrue(accepted.isEmpty(), "${accepted.size} of ${damaged.size} texts that are not JSON lists of pairs were admitted: $accepted")
    }

    @Test fun aListOfPairsIsReadAsBefore() {
        val options = BrainChatOptions.parse(mapOf("models" to """ [{"key":"a","model":"b"},{"key":" c ","model":"d"}] """))
        assertEquals(2, options.models.size)
        assertEquals("a", options.models[0].a)
        assertEquals(0, BrainChatOptions.parse(mapOf("models" to "  ")).models.size)
        assertEquals(1, BrainChatOptions.parse(mapOf("models" to listOf(mapOf("key" to "a", "model" to "b")))).models.size)
    }
}
