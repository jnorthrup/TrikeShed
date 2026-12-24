package borg.trikeshed.narsese

import borg.trikeshed.dag.PlaneFacts
import borg.trikeshed.dag.ReteStoredFact
import borg.trikeshed.lib.*

/**
 * THE SEVEN TIERS AS PLANE FACTS. Each [Doctrine] is one fact of the `legal-tiers` partition, keyed by the atom's own name:
 * where it is read, its settled truth and what settled it, its standing, and what it asserts with the content address the
 * chase knows it by. A production gates on `tier`, `standing` or `work`; the Rete plane is the read surface
 * (`/api/rete/facts?partition=legal-tiers&field=standing&value=OVERRIDDEN`), and [PlaneFacts] projects the RDF and the KIF.
 */
object LegalTierFacts {
    const val PARTITION = "legal-tiers"
    const val DOCTRINE = "doctrine"
    const val ACTOR = "legal-tiers"

    /** One fact per doctrine; the same corpus read again is the same facts. */
    fun facts(tiers: LegalTiers): Series<ReteStoredFact> {
        val terms = tiers.chase.terms
        return tiers.doctrines α { d ->
            PlaneFacts.fact(PARTITION, d.id, _m[
                PlaneFacts.KIND j DOCTRINE, PlaneFacts.KEY j d.id, PlaneFacts.ACTOR j ACTOR,
                "tier" j d.tier, "work" j d.work, "locator" j d.locator, "gloss" j d.gloss,
                "frequency" j d.truth.frequency, "confidence" j d.truth.confidence, "settledBy" j d.printed.view.toList(),
                "families" j d.families.view.toList(), "standing" j d.standing.name, "overriddenBy" j d.overriddenBy.view.toList(),
                "asserts" j terms.text(d.asserts), "assertsCid" j terms.cid(d.asserts)])
        }
    }
}
