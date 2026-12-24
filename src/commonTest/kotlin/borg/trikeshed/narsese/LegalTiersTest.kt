package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.ConfixIndexK
import borg.trikeshed.parse.confix.LogicChase
import borg.trikeshed.parse.confix.LogicSyntax
import borg.trikeshed.parse.confix.facet
import kotlin.test.*

/** A small corpus of the tier module's own shape: how an atom stands, and which atoms make law of what they assert. */
class LegalTiersTest {
    private fun module(name: String, clif: String): LegalModule = name j ByteArraySeries(clif.encodeToByteArray())

    private fun atom(id: String, tier: Int, work: String, says: String, truth: String = "0.9 0.4"): String =
        """(Doctrine "$id") (fromWork "$id" "$work") (doctrineTier "$id" $tier) (locator "$id" 'p. $tier') (gloss "$id" 'what $id says')
           (asserts "$id" (that $says)) (memoryTruth "$id" $truth) """

    private val axioms = """
        (forall (d p) (if (and (asserts d p) (not (defeater d)) (not (needsResettlement d)) (not (exists (r) (overrides r d)))) (establishes d p)))
        (forall (d w) (if (and (fromWork d w) (hasRole w router)) (defeater d)))
        (forall (s p) (if (falsifiedBy s p) (needsResettlement s))) """

    private val tiers = LegalTiers(s_[
        module("tiers", axioms + atom("t2.default", 2, "code", "(forall (d b) (if (and (servedOn d b) (not (appears d b))) (power complainant d (that (confessed b)))))") +
            atom("t2.treatise", 2, "treatise", "(forall (d) (if (Sheriff d) (burden d crown (that (account d)))))") +
            atom("t1.prince", 1, "digest", "(forall (p) (if (Prince p) (not (bound p))))") +
            atom("t1.maxim", 1, "code", "(Maxim equity)") +
            """(hasRole "treatise" router) (inFamily "t2.default" "pro-confesso") (overrides "t2.default" "t1.prince") (falsifiedBy "t1.maxim" "p.maxim")"""),
        module("scan", """(mirrors "s.default" "t2.default") (concords "p.default" "s.default") (revisedTruth "t2.default" 0.88 0.68)"""),
    ])

    private fun doctrine(id: String): Doctrine = tiers.doctrines.view.single { it.id == id }

    @Test fun anAtomStandsAsTheCorpusConcludes() {
        assertEquals(_l[DoctrineStanding.ESTABLISHES, DoctrineStanding.DEFEATER, DoctrineStanding.OVERRIDDEN, DoctrineStanding.RESETTLEMENT],
            tiers.doctrines.view.map { it.standing })
        assertEquals(_l["t2.default"], doctrine("t1.prince").overriddenBy.view.toList())
    }

    @Test fun aPrintedAtomSettlesTheAtomItsSuppositionMirrors() {
        val settled = doctrine("t2.default")
        assertEquals(_l["p.default"], settled.printed.view.toList())
        assertEquals(TruthCoord(0.88f, 0.68f), settled.truth)
        assertEquals(TruthCoord(0.9f, 0.4f), doctrine("t2.treatise").truth, "no print has met it: the recalled truth stands")
        assertEquals(_l["code", "p. 2", "what t2.default says", "pro-confesso"], _l[settled.work, settled.locator, settled.gloss, settled.families[0]])
    }

    @Test fun onlyWhatAnAtomEstablishesIsLawAndItAwaitsAStatedDenial() {
        fun LogicChase.term(clif: String) = terms.read(LogicSyntax.CLIF.index(ByteArraySeries(clif.encodeToByteArray()), terms.store).facet(ConfixIndexK.Sentences)[0])
        val law = tiers.law()
        assertEquals(_l["<t2.default>"], law.rules.view.map { law.terms.text(it.source) }, "a defeater, an overridden atom and one awaiting resettlement make no rule")
        assertEquals(0, law.facts.n)
        law.tell(law.term("(servedOn doe bill)"))
        assertFalse(law.run().holds(law.term("(power complainant doe (that (confessed bill)))")))
        law.tell(law.term("(not (appears doe bill))"))
        assertTrue(law.run().holds(law.term("(power complainant doe (that (confessed bill)))")))
    }

    @Test fun aDoctrineIsOnePlaneFactUnderItsOwnName() {
        val fact = LegalTierFacts.facts(tiers)[2]
        assertEquals(_l[LegalTierFacts.PARTITION, "t1.prince"], _l[fact.factId.a, fact.factId.b])
        assertEquals(_l[1 as Any?, "OVERRIDDEN", _l["t2.default"]], _l["tier", "standing", "overriddenBy"].map { fact.fields[it] })
        assertEquals("(that (forall (?0) (if (<Prince> ?0) (not (<bound> ?0)))))", fact.fields["asserts"])
        assertEquals(tiers.chase.terms.cid(doctrine("t1.prince").asserts), fact.fields["assertsCid"])
    }
}
