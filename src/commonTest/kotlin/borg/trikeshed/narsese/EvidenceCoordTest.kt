package borg.trikeshed.narsese

import kotlin.test.*

/** Evidence packs w+ and w- in 32 bits each; a sum that does not fit must stay at the limit, never carry into its neighbour. */
class EvidenceCoordTest {
    private val full = 0xFFFFFFFFL

    @Test fun revisionAddsWhatFits() {
        assertEquals(EvidenceCoord(3L, 5L), revise(EvidenceCoord(1L, 2L), EvidenceCoord(2L, 3L)))
    }

    @Test fun negativeEvidenceAtTheLimitNeverBecomesPositive() {
        val revised = revise(EvidenceCoord(0L, full), EvidenceCoord(0L, 1L))
        assertEquals(0L, revised.positive, "w- carried into w+")
        assertEquals(full, revised.negative)
    }

    @Test fun positiveEvidenceAtTheLimitIsNotLost() {
        val revised = revise(EvidenceCoord(full, 0L), EvidenceCoord(1L, 0L))
        assertEquals(full, revised.positive, "w+ wrapped past its field")
        assertEquals(0L, revised.negative)
    }
}
