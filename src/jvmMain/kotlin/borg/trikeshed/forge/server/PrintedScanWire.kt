package borg.trikeshed.forge.server

import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.dag.PlaneFacts
import borg.trikeshed.dag.ReteNetwork
import borg.trikeshed.lib.*
import borg.trikeshed.narsese.PrintedScan
import borg.trikeshed.narsese.PrintedScanFacts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The legal corpus's printed-scan modules, adjudicated by [PrintedScan] and swapped into the Rete plane as one projection. */
object PrintedScanWire {
    const val TIERS = "docs/cgifclif/tiers"

    /** The daemon's boot read of the corpus under [repoRoot]: a corpus the gate refuses is reported, never thrown into the daemon. */
    suspend fun open(rete: ReteNetwork, repoRoot: String) {
        try {
            println("[OROBOROS] printed-scan: ${publish(rete, File(repoRoot, TIERS))} facts applied to the rete plane")
        } catch (refusal: IllegalArgumentException) {
            println("[OROBOROS] printed-scan refused: ${refusal.message}")
        }
    }

    /**
     * The facts applied. A corpus the gate refuses throws before the plane is touched; a directory with no corpus applies
     * none and retracts what an earlier read published.
     */
    suspend fun publish(rete: ReteNetwork, tiers: File): Int {
        val modules = withContext(Dispatchers.IO) {
            tiers.listFiles().orEmpty().filter { it.name.startsWith("printed-scan-") && it.extension == "clif" }
                .sortedBy { it.name }.map { ByteArraySeries(it.readBytes()) }
        }
        val facts = PrintedScanFacts.facts(PrintedScan.adjudicate(modules.size j { i: Int -> modules[i] }))
        return rete.replace(BlackboardContext(PrintedScanFacts.PARTITION), PlaneFacts.KIND j PrintedScanFacts.ADJUDICATION) { facts }
    }
}
