package borg.trikeshed.narsese

import borg.trikeshed.dag.PlaneFacts
import borg.trikeshed.lib.*
import kotlin.test.*

/** The adjudications as facts of the one plane: what a production can watch, and what RDF and KIF then carry. */
class PrintedScanFactsTest {

    private fun facts(text: String) = PrintedScanFacts.facts(PrintedScan.adjudicate(1 j { _: Int -> ByteArraySeries(text.encodeToByteArray()) }))

    @Test fun aRevisionIsOneFactNamingTheTierAtomItSettles() {
        val fact = facts("""(printedTruth "p" 0.75 0.5) (memoryTruth "s" 0.9 0.4) (mirrors "s" "t") (concords "p" "s")""")[0]
        assertEquals(PrintedScanFacts.PARTITION, fact.factId.a)
        assertEquals("concords/s/p", fact.factId.b)
        assertEquals(PrintedScanFacts.ADJUDICATION, fact.fields[PlaneFacts.KIND])
        assertEquals("s", fact.fields[PlaneFacts.KEY])
        assertEquals("Revised", fact.fields["verdict"])
        assertEquals("t", fact.fields["mirrored"])
        assertNotNull(fact.fields["frequency"])
        assertNotNull(fact.fields["confidence"])
    }

    @Test fun aFalsificationIsAFactAWatcherFindsByItsVerdictAndCarriesNoSettledTruth() {
        val fact = facts("""(printedTruth "p" 0.0 0.6) (memoryTruth "s" 0.9 0.4) (contradicts "p" "s")""")[0]
        assertEquals("Falsified", fact.fields["verdict"])
        assertNull(fact.fields["frequency"])
        assertNull(fact.fields["mirrored"])
        assertEquals(PlaneFacts.toTriples(fact).size, PlaneFacts.toKif(fact).size)
    }
}
