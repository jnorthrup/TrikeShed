package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import kotlin.test.*

/** The gate over printed-scan modules: the pair's direction, the verdict, and what refuses the import. */
class PrintedScanTest {

    private fun bytes(text: String): Series<Byte> = ByteArraySeries(text.encodeToByteArray())

    private fun adjudicate(text: String): Series<Adjudication> = PrintedScan.adjudicate(1 j { _: Int -> bytes(text) })

    @Test fun aContradictionTheSourceOutweighsIsFalsifiedWithoutBeingRecorded() {
        val verdict = adjudicate("""(printedTruth "p" 0.0 0.6) (memoryTruth "s" 0.9 0.4) (contradicts "p" "s")""")[0]
        assertEquals("s", verdict.supposition)
        assertIs<Verdict.Falsified>(verdict.verdict)
        assertNull(verdict.mirrored)
    }

    @Test fun aRecordedFalsifiedByTheGateDoesNotUpholdRefusesTheImport() {
        assertFailsWith<IllegalArgumentException> {
            adjudicate("""(printedTruth "p" 0.0 0.2) (memoryTruth "s" 0.9 0.4) (falsifiedBy "s" "p")""")
        }
    }

    @Test fun aConcordSettlesTheMirroredTierAtom() {
        val verdict = adjudicate("""(printedTruth "p" 0.75 0.5) (memoryTruth "s" 0.9 0.4) (mirrors "s" "t") (concords "p" "s")""")[0]
        assertEquals("t", verdict.mirrored)
        val revised = assertIs<Verdict.Revised>(verdict.verdict)
        assertTrue(revised.truth.confidence > 0.5f, "revision is more confident than either base: ${revised.truth.confidence}")
    }

    @Test fun aPartialConcordSettlesTheMirroredTierAtomAsAConcordDoes() {
        val modules = """(printedTruth "p" 0.75 0.5) (memoryTruth "s" 0.9 0.4) (mirrors "s" "t")"""
        val partial = adjudicate("""$modules (partialConcord "p" "s" 'the printed text states the ordering only')""")[0]
        assertEquals(ScanRelation.PARTIAL_CONCORD, partial.recorded)
        assertEquals(adjudicate("""$modules (concords "p" "s")""")[0].verdict, partial.verdict)
        assertEquals("t", partial.mirrored)
    }

    @Test fun aTruthValueStatedTwiceRefusesTheImport() {
        assertFailsWith<IllegalArgumentException> {
            adjudicate("""(printedTruth "p" 0.75 0.5) (memoryTruth "s" 0.9 0.4) (memoryTruth "s" 0.2 0.4) (concords "p" "s")""")
        }
    }

    @Test fun aPairWithASideThatHasNoTruthRefusesTheImport() {
        assertFailsWith<IllegalArgumentException> { adjudicate("""(memoryTruth "s" 0.9 0.4) (concords "p" "s")""") }
    }
}
