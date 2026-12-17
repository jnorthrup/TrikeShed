package borg.trikeshed.narsese

import borg.trikeshed.dag.PlaneFacts
import borg.trikeshed.dag.ReteStoredFact
import borg.trikeshed.lib.*

/**
 * PRINTED-SCAN ADJUDICATIONS AS PLANE FACTS. Each [Adjudication] is one fact of the `printed-scan` partition: the pair
 * the corpus recorded, the [Verdict] the gate ruled on it, and for a revision the settled truth and the tier atom it
 * settles. Nothing here is a page: a production gates on `verdict` (`field == value`), the Rete plane is the read
 * surface (`/api/rete/facts?partition=printed-scan&field=verdict&value=Falsified`), and [PlaneFacts.toTriples] and
 * [PlaneFacts.toKif] are the RDF and the KIF.
 */
object PrintedScanFacts {
    const val PARTITION = "printed-scan"
    const val ADJUDICATION = "printed-scan-adjudication"
    const val ACTOR = "printed-scan"

    /** One fact per pair, keyed by the relation, the supposition and the printed atom, so a re-read of the same corpus is a no-op. */
    fun facts(adjudicated: Series<Adjudication>): Series<ReteStoredFact> = adjudicated α { a ->
        val settled = (a.verdict as? Verdict.Revised)?.truth
        PlaneFacts.fact(PARTITION, "${a.recorded.head}/${a.supposition}/${a.printed}", _m[
            PlaneFacts.KIND j ADJUDICATION, PlaneFacts.KEY j a.supposition, PlaneFacts.ACTOR j ACTOR,
            "supposition" j a.supposition, "printed" j a.printed, "recorded" j a.recorded.head,
            "verdict" j a.verdict::class.simpleName, "mirrored" j a.mirrored,
            "frequency" j settled?.frequency, "confidence" j settled?.confidence])
    }
}
