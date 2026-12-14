package borg.trikeshed.narsese

/**
 * Scan confidence of one OCR'd page, from two independent readings: the share
 * of words both engines agree on ([agreement]) and the mean word confidence
 * the engine reports for them ([engineConfidence]).
 *
 * Apple's Vision OCR reads old print well but reports confidence 1.0 for
 * nearly every line, including lines it misreads, so its self-reported
 * confidence is no signal; cross-engine agreement is. Measured on Gibson,
 * Suits in Chancery (1907) p.100: 647 of 675 Tesseract words agree with
 * Vision (0.958), Tesseract mean word confidence 0.841.
 */
data class ScanConfidence(val agreement: Float, val engineConfidence: Float) {
    init {
        require(agreement in 0f..1f) { "agreement out of range: $agreement" }
        require(engineConfidence in 0f..1f) { "engine confidence out of range: $engineConfidence" }
    }

    /** One number for the scan: agreement, discounted by how sure the engine is of the words it read. */
    val value: Float get() = agreement * engineConfidence
}

/** Relation of a premise to the source statement it was tested against (the printed-scan vocabulary). */
enum class PremiseRelation { CONCORDS, CONTRADICTS, OCCLUDES, OMISSION }

/** Outcome of testing one premise against its source at import. */
sealed interface Verdict {
    /** Both assert the same: the evidence bases merge (NARS revision). */
    data class Revised(val truth: TruthCoord) : Verdict

    /** The source contradicts and outweighs the premise: the premise is falsified, loses `eternal` and is resettled. */
    data class Falsified(val by: TruthCoord) : Verdict

    /** The source contradicts but the premise outweighs it: the premise stands; the source is only a defeater. */
    data class Stands(val truth: TruthCoord) : Verdict

    /** Contradiction of equal weight between different authorities: both stand, for a human. */
    data class Unresolved(val merged: TruthCoord) : Verdict

    /** The premise stands in place of the printed text (occludes): the source is not separately asserted. */
    data class SourceCovered(val by: TruthCoord) : Verdict

    /** The source should be carried and is not (omission): no truth changes, a work item is recorded. */
    data object Omitted : Verdict
}

/**
 * SourceAuthority: the import-time test between a model premise and the source text.
 *
 * A premise is an assertion a model (e.g. subq) produced en masse from recall.
 * It is capped at [PREMISE_CEILING] confidence, below every source prior, so
 * that one matching scan carries the revision and a curated scan overrides it
 * (docs/cgifclif, seven-tiers.clif). A source statement's confidence is its
 * authority prior scaled by the scan confidence of its OCR. The comparison is
 * in NARS evidence weight w = c/(1-c), so the outcome is the same revision
 * arithmetic the rest of the belief store uses, not a separate score.
 */
object SourceAuthority {

    /** Recall stays below the weakest source prior (the seven-tiers bands cap at 0.4). */
    const val PREMISE_CEILING: Float = 0.5f

    /** A recall premise: [frequency] as the model states it, [band] capped below any source. */
    fun premise(frequency: Float, band: Float): TruthCoord =
        TruthCoord(frequency, band.coerceAtMost(PREMISE_CEILING))

    /** A source statement: [frequency] read from the text, [prior] from its authority role, discounted by [scan]. */
    fun source(frequency: Float, prior: Float, scan: ScanConfidence): TruthCoord =
        TruthCoord(frequency, (prior * scan.value).coerceIn(0f, prior))

    /** NARS evidence weight of a truth value. */
    fun weight(truth: TruthCoord): Float = truth.confidence / (1f - truth.confidence)

    /**
     * Test [premise] against [source]. A [PremiseRelation.CONTRADICTS] with the
     * source heavier falsifies the premise (the caller then applies the
     * printed-scan axioms: `not eternal`, `needsResettlement`); with the premise
     * heavier the source is a defeater only; equal weights are left for a human.
     */
    fun adjudicate(premise: TruthCoord, source: TruthCoord, relation: PremiseRelation): Verdict {
        val premiseWeight = weight(premise)
        val sourceWeight = weight(source)
        return when (relation) {
            PremiseRelation.CONCORDS -> Verdict.Revised(merge(premise, source))
            PremiseRelation.CONTRADICTS -> when {
                sourceWeight > premiseWeight -> Verdict.Falsified(source)
                premiseWeight > sourceWeight -> Verdict.Stands(premise)
                else -> Verdict.Unresolved(merge(premise, source))
            }
            PremiseRelation.OCCLUDES -> Verdict.SourceCovered(premise)
            PremiseRelation.OMISSION -> Verdict.Omitted
        }
    }

    /** Combine two evidence bases for one statement as evidence (NARS revision in milli-evidence units). */
    fun merge(premise: TruthCoord, source: TruthCoord): TruthCoord =
        Nal.truthOf(revise(Nal.weights(premise), Nal.weights(source)))
}
