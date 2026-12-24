package borg.trikeshed.forge.server

import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.dag.PlaneFacts
import borg.trikeshed.dag.ReteNetwork
import borg.trikeshed.lib.*
import borg.trikeshed.narsese.LegalModule
import borg.trikeshed.narsese.LegalTierFacts
import borg.trikeshed.narsese.LegalTiers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The seven-tier legal corpus of [CORPUS], chased by [LegalTiers] and swapped into the Rete plane as one projection. */
object LegalTiersWire {
    const val CORPUS = "docs/cgifclif"

    /** The modules under [corpus] in the order they import each other: the manifest, the tiers, then the printed scans and what they settle. */
    suspend fun modules(corpus: File): Series<LegalModule> = withContext(Dispatchers.IO) {
        val scans = File(corpus, "tiers").listFiles().orEmpty().filter { it.extension == "clif" && it.name != "seven-tiers.clif" }.sortedBy { it.name }
        val files = (_l[File(corpus, "seed-manifest/manifest.clif"), File(corpus, "tiers/seven-tiers.clif")] + scans).filter { it.isFile }
        val read = Array(files.size) { files[it].relativeTo(corpus).invariantSeparatorsPath j (ByteArraySeries(files[it].readBytes()) as Series<Byte>) }
        read.size j read::get
    }

    /** The daemon's boot read of the corpus under [repoRoot]: a corpus the reader refuses is reported, never thrown into the daemon. */
    suspend fun open(rete: ReteNetwork, repoRoot: String) {
        try {
            println("[OROBOROS] legal-tiers: ${publish(rete, LegalTiers(modules(File(repoRoot, CORPUS))))} facts applied to the rete plane")
        } catch (refusal: IllegalArgumentException) {
            println("[OROBOROS] legal-tiers refused: ${refusal.message}")
        }
    }

    /** The facts applied; a corpus with no doctrine applies none and retracts what an earlier read published. */
    suspend fun publish(rete: ReteNetwork, tiers: LegalTiers): Int {
        val facts = LegalTierFacts.facts(tiers)
        return rete.replace(BlackboardContext(LegalTierFacts.PARTITION), PlaneFacts.KIND j LegalTierFacts.DOCTRINE) { facts }
    }
}
