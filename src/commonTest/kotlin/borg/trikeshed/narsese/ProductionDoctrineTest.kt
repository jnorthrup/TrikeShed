package borg.trikeshed.narsese

import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import kotlin.test.*

/** I06 (duplicate and dependent proof paths add no evidence), I11-I13 (authority and version identity) over the doctrine types. */
class ProductionDoctrineTest {
    private fun cid(name: String) = ContentId.of(name.encodeToByteArray())
    private val none = emptySeriesOf<ContentId>()
    private val one = Nal.observe(true)
    private val rule = KgNalBridge.bridgeToRules("(causes Rain Flood)")[0]

    @Test fun aReceiptSeenTwiceAddsNoEvidence() {
        val decision = OverlapSafeRevision.revise(cid("a"), cid("a"), one, one, EvidenceBasis.of(cid("leaf")), EvidenceBasis.of(cid("other")))
        assertEquals(RevisionDecision(one, EvidenceDependence.DUPLICATE, accepted = false), decision)
    }

    @Test fun anUnknownBasisAddsNoEvidence() {
        val known = EvidenceBasis.of(cid("leaf"))
        for (decision in _l[
            OverlapSafeRevision.revise(cid("a"), cid("b"), one, one, null, known),
            OverlapSafeRevision.revise(cid("a"), cid("b"), one, one, known, null),
            OverlapSafeRevision.revise(cid("a"), cid("b"), one, one, known, EvidenceBasis.of()),
        ]) assertEquals(RevisionDecision(one, EvidenceDependence.UNRESOLVED, accepted = false), decision)
    }

    @Test fun anOverlappingBasisKeepsTheEvidenceItHad() {
        val decision = OverlapSafeRevision.revise(cid("a"), cid("b"), one, one,
            EvidenceBasis.of(cid("leaf"), cid("x")), EvidenceBasis.of(cid("leaf")))
        assertEquals(RevisionDecision(one, EvidenceDependence.DEPENDENT, accepted = true), decision)
    }

    @Test fun aDisjointBasisRevises() {
        val decision = OverlapSafeRevision.revise(cid("a"), cid("b"), one, one, EvidenceBasis.of(cid("x")), EvidenceBasis.of(cid("y")))
        assertEquals(RevisionDecision(revise(one, one), EvidenceDependence.INDEPENDENT, accepted = true), decision)
        assertEquals(2 * one.positive, decision.evidence.positive)
    }

    private fun admission(support: Series<ContentId> = none, refute: Series<ContentId> = none,
        authority: AdmissionAuthority = AdmissionAuthority.HUMAN, policy: ContentId? = null) =
        RuleAdmissionReceipt.create(rule.ruleCid, authority, policy, 1, support, refute, "reviewed", 7L)

    @Test fun anAdmissionReceiptNamesWhatSupportsAndRefutesTheRule() {
        val plain = admission()
        assertEquals(plain.receiptCid, admission().receiptCid)
        assertNotEquals(plain.receiptCid, admission(support = s_[cid("support")]).receiptCid)
        assertNotEquals(admission(support = s_[cid("support")]).receiptCid, admission(support = s_[cid("other")]).receiptCid)
        assertNotEquals(plain.receiptCid, admission(refute = s_[cid("refutation")]).receiptCid)
    }

    @Test fun aDeclaredPolicyAuthorityNamesItsPolicy() {
        assertFailsWith<IllegalArgumentException> { admission(authority = AdmissionAuthority.DECLARED_POLICY) }
        assertEquals(cid("policy"), admission(authority = AdmissionAuthority.DECLARED_POLICY, policy = cid("policy")).policyCid)
    }

    @Test fun aRuleSetHoldsOnlyRulesThatWereAdmitted() {
        assertFailsWith<IllegalArgumentException> { RuleSetVersion.create(s_[rule], emptySeriesOf<RuleAdmissionReceipt>(), null, 10L) }
        val receipt = admission()
        val version = RuleSetVersion.create(s_[rule], s_[receipt], null, 10L)
        assertEquals(_l[receipt.receiptCid], version.admissionReceiptCids.view.toList())
    }

    @Test fun aSupersedingRuleSetIsANewVersionThatNamesItsPredecessor() {
        val receipt = admission()
        val first = RuleSetVersion.create(s_[rule], s_[receipt], null, 10L)
        assertEquals(first.versionCid, RuleSetVersion.create(s_[rule], s_[receipt], null, 10L).versionCid)
        val second = RuleSetVersion.create(s_[rule], s_[receipt], first.versionCid, 10L)
        assertEquals(first.versionCid, second.previousVersionCid)
        assertNotEquals(first.versionCid, second.versionCid)
    }

    @Test fun aBundleIdentityCommitsToTheContextItCarries() {
        fun bundle(rules: Series<ContentId> = none, records: Series<ContentId> = none,
            contradictions: Series<ContentId> = none, derivations: Series<ContentId> = none) =
            ContextBundle.create(emptySeriesOf(), rules, records, contradictions, derivations, createdAtMs = 1L).bundleCid
        val empty = bundle()
        assertEquals(empty, bundle())
        val carried = _l[bundle(rules = s_[cid("r")]), bundle(records = s_[cid("r")]),
            bundle(contradictions = s_[cid("r")]), bundle(derivations = s_[cid("r")])]
        assertEquals(4, carried.toSet().size, "each carried list is its own context")
        assertFalse(empty in carried)
    }

    @Test fun twoStatementsBridgedFromOneEventKeepSeparateExtractionReceipts() {
        val event = HermesProductionEvent(eventId = cid("event"), eventKind = HermesEventKind.TOOL_RESULT,
            sourceCid = cid("source"), outcomeCid = cid("outcome"), actor = "agent", timestampMs = 1L)
        val first = event.bridgeToNal("Rain", "causes", "Flood")
        val second = event.bridgeToNal("Fire", "causes", "Smoke")
        assertEquals(first.extractionReceiptCid, event.bridgeToNal("Rain", "causes", "Flood").extractionReceiptCid)
        assertNotEquals(first.extractionReceiptCid, second.extractionReceiptCid)
    }
}
