package borg.trikeshed.narsese

import kotlin.test.*

/** A premise is capped below every source prior; one matching scan carries it, and a curated conflict falsifies it. */
class SourceAuthorityTest {

    // Measured on Gibson, Suits in Chancery (1907) p.100: 647 of 675 words agree across two engines, mean Tesseract confidence 0.841.
    private val gibson = ScanConfidence(0.958f, 0.841f)

    @Test fun premiseIsCappedAtTheCeiling() {
        assertEquals(SourceAuthority.PREMISE_CEILING, SourceAuthority.premise(0.9f, 0.9f).confidence, 1e-6f)
        assertEquals(0.4f, SourceAuthority.premise(0.9f, 0.4f).confidence, 1e-6f)
    }

    @Test fun scanConfidenceDiscountsTheSourcePrior() {
        val source = SourceAuthority.source(0.75f, 0.5f, gibson)
        assertEquals(0.5f * gibson.value, source.confidence, 1e-5f)
        assertEquals(0.75f, source.frequency, 1e-6f)
    }

    @Test fun oneMatchingScanCarriesTheRevision() {
        val premise = SourceAuthority.premise(0.9f, 0.4f)
        val source = SourceAuthority.source(0.75f, 0.6f, gibson)
        val verdict = SourceAuthority.adjudicate(premise, source, PremiseRelation.CONCORDS)
        assertIs<Verdict.Revised>(verdict)
        val truth = verdict.truth
        assertTrue(truth.confidence > source.confidence && truth.confidence > premise.confidence,
            "revision must be more confident than either base: ${truth.confidence}")
        assertTrue(truth.frequency in source.frequency..premise.frequency,
            "revised frequency must lie between the bases: ${truth.frequency}")
    }

    @Test fun aCuratedConflictFalsifiesThePremise() {
        val premise = SourceAuthority.premise(0.9f, 0.4f)
        val source = TruthCoord(0.0f, 0.6f)
        assertEquals(Verdict.Falsified(source),
            SourceAuthority.adjudicate(premise, source, PremiseRelation.CONTRADICTS))
    }

    @Test fun aWeakConflictLeavesThePremiseStanding() {
        val premise = SourceAuthority.premise(0.9f, 0.4f)
        val source = TruthCoord(0.0f, 0.2f)
        assertEquals(Verdict.Stands(premise),
            SourceAuthority.adjudicate(premise, source, PremiseRelation.CONTRADICTS))
    }

    @Test fun equalWeightConflictIsLeftForAHuman() {
        val premise = TruthCoord(0.9f, 0.5f)
        val source = TruthCoord(0.1f, 0.5f)
        val verdict = SourceAuthority.adjudicate(premise, source, PremiseRelation.CONTRADICTS)
        assertIs<Verdict.Unresolved>(verdict)
        assertEquals(0.5f, verdict.merged.frequency, 1e-2f, "opposed evidence of equal weight meets in the middle")
    }

    @Test fun occlusionLeavesTheSourceUnasserted() {
        val premise = SourceAuthority.premise(0.8f, 0.3f)
        val source = TruthCoord(0.75f, 0.5f)
        assertEquals(Verdict.SourceCovered(premise),
            SourceAuthority.adjudicate(premise, source, PremiseRelation.OCCLUDES))
    }

    @Test fun omissionChangesNoTruth() {
        assertEquals(Verdict.Omitted,
            SourceAuthority.adjudicate(TruthCoord(0.9f, 0.4f), TruthCoord(0.75f, 0.5f), PremiseRelation.OMISSION))
    }
}
