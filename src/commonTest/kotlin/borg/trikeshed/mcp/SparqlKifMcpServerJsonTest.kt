package borg.trikeshed.mcp

import borg.trikeshed.ontology.OpenCycOntology
import borg.trikeshed.ontology.SumoOntology
import borg.trikeshed.parse.reifyStrict
import kotlin.test.*

/** What the tools answer is JSON (RFC 8259) whatever term, constant or message they name. */
class SparqlKifMcpServerJsonTest {
    private val server = SparqlKifMcpServer()
    private val awkward = "a\"b\\c\td"

    @Test fun anUnknownTermOrConstantIsNamedExactlyInAnAnswerThatIsJson() {
        val sumo = reifyStrict(server.callTool("ontology.sumo", mapOf("term" to awkward))) as Map<*, *>
        assertEquals("unknown sumo term $awkward", sumo["error"])
        val cyc = reifyStrict(server.callTool("ontology.cyc", mapOf("constant" to awkward))) as Map<*, *>
        assertEquals("unknown cyc constant $awkward", cyc["error"])
    }

    @Test fun everyKnownTermAnswersItsDocumentationExactly() {
        for (c in SumoOntology.SumoCategory.entries) {
            val answer = reifyStrict(server.callTool("ontology.sumo", mapOf("term" to c.kifName))) as Map<*, *>
            assertEquals(c.doc, answer["doc"])
        }
        for (c in OpenCycOntology.upperConstants) {
            val answer = reifyStrict(server.callTool("ontology.cyc", mapOf("constant" to c.cyclName))) as Map<*, *>
            assertEquals(c.doc, answer["doc"])
        }
    }

    @Test fun aMessageWithAControlCharacterIsEscaped() {
        val answer = server.callTool("no\ttool", emptyMap())
        assertTrue(answer.none { it.code < 0x20 }, "a raw control character in a JSON string is not JSON")
        assertEquals("unknown tool no\ttool", (reifyStrict(answer) as Map<*, *>)["error"])
    }
}
