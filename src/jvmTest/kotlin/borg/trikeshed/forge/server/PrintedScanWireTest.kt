package borg.trikeshed.forge.server

import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.dag.PlaneFacts
import borg.trikeshed.dag.ReteNetwork
import borg.trikeshed.lib.*
import borg.trikeshed.narsese.PrintedScanFacts
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The real corpus, published into a Rete network and read back through the one gate a production has. */
class PrintedScanWireTest {
    private val tiers = File(PrintedScanWire.TIERS)
    private val board = BlackboardContext(PrintedScanFacts.PARTITION)

    @Test fun theCorpusReachesThePlaneAndAReadOfItAgainChangesNothing() = runBlocking {
        val rete = ReteNetwork()
        assertEquals(55, PrintedScanWire.publish(rete, tiers))
        assertEquals(0, PrintedScanWire.publish(rete, tiers))
        assertEquals(4, rete.query(board, "verdict" j "Falsified").view.map { it.fields["supposition"] }.toSet().size)
        assertEquals(46, rete.query(board, "verdict" j "Revised").size)
    }

    @Test fun aDirectoryWithNoCorpusRetractsWhatWasPublished() = runBlocking {
        val rete = ReteNetwork()
        PrintedScanWire.publish(rete, tiers)
        assertEquals(55, PrintedScanWire.publish(rete, tiers.parentFile))
        assertEquals(0, rete.query(board, PlaneFacts.KIND j PrintedScanFacts.ADJUDICATION).size)
    }
}
