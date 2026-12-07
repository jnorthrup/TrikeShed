package borg.trikeshed.lcnc

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A program document is read whole or not at all. `LcncProgramConfix.fromJson` says what a half-read document is ("a document could execute
 * with wires the author wrote and the engine never saw: the same class of lie the type checker exists to end") and refuses a wire that is
 * not whole, but it read the text with `reify`, the lenient reader, which answers a value for a document that stops after any element:
 * a text cut after its first wire is a program with one wire.
 */
class LcncProgramCutTest {
    private val document = """{"name":"p","nodes":[{"id":"a","type":"t","params":{}},{"id":"b","type":"t","params":{}}],"wires":[{"from":["a","out"],"to":["b","in"]},{"from":["b","out"],"to":["a","in"]}]}"""

    /** Where a writer that stops early leaves a document: after a complete node, after a complete wire, a bracket or a brace short. */
    private val cuts = listOf(
        document.indexOf(""",{"id":"b""""),
        document.indexOf("""],"wires""""),
        document.indexOf(""",{"from":["b""""),
        document.length - 2,
        document.length - 1,
    )

    @Test fun aDocumentThatStopsEarlyIsNotAProgram() {
        val accepted = cuts.filter { runCatching { LcncProgramConfix.fromJson("p", document.substring(0, it)) }.isSuccess }
        assertTrue(accepted.isEmpty(), "${accepted.size} of ${cuts.size} cut documents loaded as programs, at ${accepted.map { "$it of ${document.length}" }}")
    }

    @Test fun theWholeDocumentStillLoads() {
        val program = LcncProgramConfix.fromJson("p", document)
        assertEquals(2, program.nodes.size)
        assertEquals(2, program.wires.size)
        assertEquals(2, LcncProgramConfix.fromJson("p", " \n$document\n ").wires.size)
    }
}
