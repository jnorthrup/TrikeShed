package borg.trikeshed.parse.confix

import borg.trikeshed.lib.*
import borg.trikeshed.rdf.QuadStore
import kotlin.test.*

/** The chase over CLIF and CGIF sentences: what it concludes, from which facts, and what it refuses to conclude. */
class LogicChaseTest {

    private fun sentences(syntax: LogicSyntax, text: String, store: QuadStore): Series<String> =
        syntax.index(ByteArraySeries(text.encodeToByteArray()), store).facet(ConfixIndexK.Sentences)

    /** [clif] read as closed axioms and [open] as open ones, not yet run. */
    private fun chase(clif: String, open: String = ""): LogicChase {
        val chase = LogicChase()
        for (s in sentences(LogicSyntax.CLIF, clif, chase.terms.store).view) chase.read(chase.terms.read(s))
        for (s in sentences(LogicSyntax.CLIF, open, chase.terms.store).view) chase.read(chase.terms.read(s), closed = false)
        return chase
    }

    private fun LogicChase.term(clif: String): TermCode = terms.read(sentences(LogicSyntax.CLIF, clif, terms.store)[0])
    private fun LogicChase.holds(clif: String): Boolean = holds(term(clif))
    /** The derivations of [clif], each as the texts of what it met. */
    private fun LogicChase.premises(clif: String): Set<Set<String>> =
        steps[term(clif)]?.view?.map { step -> step.premises.map { terms.text(it) }.toSet() }?.toSet() ?: emptySet()

    @Test fun aNormalFormReadsBackToItsOwnTextAndHash() {
        val text = """(forall (x) (if (and (Cat x) (< x 0.5)) (burden x God (that (exists (y) (= y "a name")))))) (note d 'it\'s \\ "so"') (n 42)"""
        val store = QuadStore()
        val index = LogicSyntax.CLIF.index(ByteArraySeries(text.encodeToByteArray()), store)
        val terms = LogicTerms(store)
        val hashes = index.facet(ConfixIndexK.StructuralHash)
        for ((i, s) in index.facet(ConfixIndexK.Sentences).view.withIndex()) {
            assertEquals(s, terms.text(terms.read(s)))
            assertEquals(hashes[i], terms.cid(terms.read(s)))
            assertTrue(terms.ground(terms.read(s)), "its quantifiers bind every variable of $s")
        }
        val body = terms.elements(terms.read(index.facet(ConfixIndexK.Sentences)[0]))!![2]
        assertEquals(_l[0], terms.free(body).toList())
        assertEquals(2, terms.width(body))
        for (bad in s_["(a", "a)", "(<a> <b", "(<a>) (<b>)", ""].view) assertFailsWith<IllegalArgumentException>(bad) { terms.read(bad) }
    }

    @Test fun aConclusionKeepsTheFactsItCameFrom() {
        val c = chase("""(TierAbove 7 6) (TierAbove 6 5) (TierAbove 5 4)
            (forall (x y z) (if (and (TierAbove x y) (TierAbove y z)) (TierAbove x z)))""").run()
        assertEquals(6, c.facts.n)
        assertTrue(c.holds("(TierAbove 7 4)"))
        assertFalse(c.holds("(TierAbove 4 7)"))
        fun above(x: Int, y: Int) = c.terms.text(c.term("(TierAbove $x $y)"))
        assertEquals(_s[_s[above(7, 6), above(6, 4)], _s[above(7, 5), above(5, 4)]], c.premises("(TierAbove 7 4)"))
        assertEquals(emptySet(), c.premises("(TierAbove 7 6)"), "a sentence told has no derivation")
    }

    @Test fun aProofIsReadDownToTheAuthoritiesThatStateItsFacts() {
        val c = LogicChase()
        fun read(authority: String, clif: String) {
            for (s in sentences(LogicSyntax.CLIF, clif, c.terms.store).view) c.read(c.terms.read(s), c.terms.name(authority))
        }
        read("manifest", "(TierAbove 7 6) (forall (x y z) (if (and (TierAbove x y) (TierAbove y z)) (TierAbove x z)))")
        read("tiers", "(TierAbove 6 5) (TierAbove 7 6)")
        c.run()
        val top = c.term("(TierAbove 7 5)"); val upper = c.term("(TierAbove 7 6)"); val lower = c.term("(TierAbove 6 5)")
        assertEquals(_l[top, upper, lower], c.support(top).view.toList())
        assertEquals(_l["<manifest>", "<tiers>"], c.sources[upper]!!.toIntArray().map(c.terms::text))
        assertNull(c.sources[top], "what is only derived no authority states")
        val rule = c.steps[top]!![0].rule
        assertEquals("<manifest>", c.terms.text(rule.source))
        assertEquals("(forall (?0 ?1 ?2) (if (and (<TierAbove> ?0 ?1) (<TierAbove> ?1 ?2)) (<TierAbove> ?0 ?2)))", c.terms.text(rule.axiom))
        assertEquals(_s[top, upper], c.facts(c.terms.name("TierAbove"), 1, c.terms.elements(top)!![1]).view.toSet())
        assertEquals(0, c.facts(c.terms.name("TierAbove"), 3, top).size)
    }

    @Test fun aDerivationIsKeptOnceWhateverOrderItIsMetIn() {
        // `few` starts shorter than `some` and is met first; what the first round concludes makes it the longer one.
        val c = chase("""(few k1) (some k1) (some k2) (some k3)
            (forall (x) (if (and (few x) (some x)) (both x)))
            (forall (x) (if (both x) (and (few j1) (few j2) (few j3))))""").run()
        assertEquals(1, c.steps[c.term("(both k1)")]!!.size)
    }

    @Test fun anAbsenceIsReadAfterEveryRuleThatCouldFillIt() {
        // The defeater rule stands first: read in order it would call d1 a defeater before d1 is confirmed.
        val c = chase("""
            (forall (d) (if (and (Doctrine d) (not (confirmed d))) (defeater d)))
            (forall (d f e) (if (and (inFamily d f) (inFamily e f) (primary e)) (confirmed d)))
            (Doctrine d1) (Doctrine d2) (inFamily d1 f) (inFamily d3 f) (primary d3)""").run()
        assertTrue(c.holds("(confirmed d1)"))
        assertFalse(c.holds("(defeater d1)"))
        assertTrue(c.holds("(defeater d2)"))
        assertEquals(_s[_s["(<Doctrine> <d2>)", "(not (<confirmed> <d2>))"]], c.premises("(defeater d2)"))
        assertFalse(c.holds("(not (confirmed d2))"), "an absence is no fact")
        val absent = c.proof(c.term("(defeater d2)")).view.single { it["absent"] == true }
        assertEquals(_l["(not (<confirmed> <d2>))", emptyList<String>()], _l[absent["fact"], absent["statedBy"]], "and its proof says so")
    }

    @Test fun aRelationConcludedFromItsOwnAbsenceIsRefused() {
        assertFailsWith<IllegalArgumentException> { chase("(forall (x) (if (and (P x) (not (Q x))) (Q x))) (P a)").run() }
    }

    @Test fun anOpenRuleWaitsForTheDenialItReads() {
        val rule = "(forall (d b) (if (and (servedOn d b) (not (appears d b))) (inDefault d b)))"
        assertFalse(chase("(servedOn doe bill)", rule).run().holds("(inDefault doe bill)"), "no fact settles the appearance")
        val c = chase("(servedOn doe bill) (not (appears doe bill)) (servedOn roe bill) (appears roe bill)", rule).run()
        assertTrue(c.holds("(inDefault doe bill)"))
        assertFalse(c.holds("(inDefault roe bill)"))
        assertEquals(_s[_s["(<servedOn> <doe> <bill>)", "(not (<appears> <doe> <bill>))"]], c.premises("(inDefault doe bill)"))
        // The denial of a conjunction is a denial of a part of it, that of a disjunction of every part.
        val parts = "(forall (x) (if (and (Party x) (not (and (P x) (Q x)))) (r1 x))) (forall (x) (if (and (Party x) (not (or (P x) (Q x)))) (r2 x)))"
        val one = chase("(Party a) (not (P a))", parts).run()
        assertTrue(one.holds("(r1 a)"))
        assertFalse(one.holds("(r2 a)"))
        assertTrue(chase("(Party a) (not (P a)) (not (Q a))", parts).run().holds("(r2 a)"))
    }

    @Test fun aPropositionIsATermThatRulesCarry() {
        val c = chase("""
            (asserts d1 (that (forall (l) (if (UnjustLaw l) (not (Law l)))))) (asserts d2 (that (Law x))) (defeater d2)
            (forall (d p) (if (and (asserts d p) (not (defeater d))) (establishes d p)))
            (forall (d p) (if (and (asserts d p) (defeater d)) (not (establishes d p))))""").run()
        assertTrue(c.holds("(establishes d1 (that (forall (m) (if (UnjustLaw m) (not (Law m))))))"), "whatever its variable is called")
        assertTrue(c.holds("(not (establishes d2 (that (Law x))))"))
        // A conclusion's proposition takes the rule's bindings.
        val duty = chase("(Sheriff doe)", "(forall (s) (if (Sheriff s) (burden s crown (that (renderAccount s exchequer)))))").run()
        assertTrue(duty.holds("(burden doe crown (that (renderAccount doe exchequer)))"))
    }

    @Test fun aConclusionThatIsNoAtomIsACheck() {
        val c = chase("""
            (forall (d) (if (Doctrine d) (exists (w) (fromWork d w))))
            (forall (d f c) (if (memoryTruth d f c) (and (< c 0.5) (provenance d recall))))
            (forall (c r) (if (hasRole c r) (or (= r primary) (= r router))))
            (Doctrine d1) (Doctrine d2) (fromWork d1 w1) (memoryTruth d1 0.9 0.4) (memoryTruth d2 0.9 0.5)
            (hasRole w1 primary) (hasRole w2 reporter)""").run()
        val unmet = c.unmet().view.map { step -> step.premises.map { c.terms.text(it) } }.toSet()
        assertEquals(_s[_l["(<Doctrine> <d2>)"], _l["(<memoryTruth> <d2> <0.9> <0.5>)"], _l["(<hasRole> <w2> <reporter>)"]], unmet)
        assertTrue(c.holds("(provenance d2 recall)"), "the atom beside the comparison is concluded")
    }

    @Test fun whatIsNeitherRuleNorCheckIsNamed() {
        val c = chase("(forall (x) (Thing x)) (forall (x y) (if (P x) (Q x y))) (forall (r x) (if (r x) (P x))) (P a)").run()
        assertEquals(3, c.unread.n)
        assertEquals(1, c.facts.n)
    }

    /** What is said of everyone is read of whoever the record tells to have done it, or not to have; of the rest it says nothing here. */
    @Test fun whatNoOneShallDoIsReadOfWhoeverDidIt() {
        val law = "(forall (x y) (and (embargo x God (that (steal x y))) (embargo x God (that (murder x y)))))"
        val c = chase("(steal doe roe) (not (murder doe roe)) (Party poe)", law).run()
        fun embargoes(c: LogicChase) = c.relations[c.terms.name("embargo")]?.rows?.toIntArray()?.map { c.terms.text(c.facts[it]) }?.toSet() ?: emptySet<String>()
        assertEquals(_s["(<embargo> <doe> <God> (that (<steal> <doe> <roe>)))", "(<embargo> <doe> <God> (that (<murder> <doe> <roe>)))"], embargoes(c))
        assertEquals(0, c.unread.n)
        assertEquals(_s[_s["(<steal> <doe> <roe>)"]], c.premises("(embargo doe God (that (steal doe roe)))"))
        // A condition of the law's own is kept, and what neither it nor the act names leaves the sentence unread.
        val state = chase("(State tennessee) (deprive tennessee doe) (deprive poe roe)", "(forall (s x) (if (State s) (immunity x s (that (deprive s x)))))").run()
        assertTrue(state.holds("(immunity doe tennessee (that (deprive tennessee doe)))"))
        assertFalse(state.holds("(immunity roe poe (that (deprive poe roe)))"))
        assertEquals(1, chase("(steal doe)", "(forall (x y) (embargo x y (that (steal x))))").run().unread.n)
        assertEquals(1, chase("$law (steal doe roe)").run().unread.toIntArray().toSet().size, "a text read as whole says it of everyone or not at all")
    }

    /** IKL: `(p)` says that the proposition p holds. */
    @Test fun aPropositionHoldsWhenWhatItSaysDoes() {
        val breach = "(forall (x y p) (if (and (embargo x y p) (p)) (breach x y p))) (forall (x y p) (if (and (burden x y p) (not (p))) (breach x y p)))"
        val law = "(forall (x y) (embargo x y (that (harm x y)))) (forall (x y g) (if (owes x y g) (burden x y (that (pays x y g)))))"
        val c = chase("(owes doe roe rent) (owes poe roe rent) (owes moe roe rent) (harm doe roe) (not (harm poe roe)) (not (pays poe roe rent)) (pays moe roe rent)", "$breach $law").run()
        val breaches = c.relations[c.terms.name("breach")]!!.rows.toIntArray().map { c.terms.text(c.facts[it]) }.toSet()
        assertEquals(_s["(<breach> <doe> <roe> (that (<harm> <doe> <roe>)))", "(<breach> <poe> <roe> (that (<pays> <poe> <roe> <rent>)))"], breaches, "doe's rent no one tells of")
        assertEquals(_s[_s["(<burden> <poe> <roe> (that (<pays> <poe> <roe> <rent>)))", "(not (<pays> <poe> <roe> <rent>))"]], c.premises("(breach poe roe (that (pays poe roe rent)))"))
        // Whichever rule comes first, the acts are all told before it is asked whether they were.
        val late = chase("(robs doe roe)", "$breach $law (forall (x y) (if (robs x y) (hurts x y))) (forall (x y) (if (hurts x y) (harm x y)))").run()
        assertTrue(late.holds("(breach doe roe (that (harm doe roe)))"))
        assertEquals(1, late.ask(late.term("(exists (p) (and (embargo doe roe p) (p)))")).size)
        // An act known only once it is settled that another was not done is told after the embargo, and the breach waits for it.
        val settled = chase("(Landlord doe roe) (opens doe roe) (forall (x y) (if (and (opens x y) (not (bidden x y))) (enters x y)))",
            "$breach (forall (x y) (if (Landlord x y) (embargo x y (that (enters x y)))))").run()
        assertTrue(settled.holds("(breach doe roe (that (enters doe roe)))"))
    }

    @Test fun aQuestionIsAskedInClifOrCgif() {
        val c = chase("""(inFamily d1 pacta) (inFamily d2 pacta) (inFamily d3 other) (doctrineTier d1 7) (doctrineTier d2 5) (doctrineTier d3 7)
            (forall (x y) (if (TierAbove x y) (Tier x))) (TierAbove 7 5)""").run()
        fun ask(syntax: LogicSyntax, text: String): Set<String> =
            c.ask(c.terms.read(sentences(syntax, text, c.terms.store)[0])).view.map { c.terms.text(it.bound[0]) }.toSet()
        assertEquals(_s["<d1>"], ask(LogicSyntax.CLIF, "(exists (d t u) (and (inFamily d pacta) (doctrineTier d t) (TierAbove t u)))"))
        assertEquals(_s["<d1>"], ask(LogicSyntax.CGIF, "[*d] [Tier: *t] (inFamily ?d pacta) (doctrineTier ?d ?t)"))
        assertEquals(_s["<d2>"], ask(LogicSyntax.CLIF, "(exists (d) (and (inFamily d pacta) (not (doctrineTier d 7))))"))
        val answer = c.ask(c.term("(exists (x) (Tier x))"))[0]
        assertEquals("(<Tier> \"7\"^^<${LogicReading.XSD_INTEGER}>)", c.terms.text(answer.premises.single()))
    }
}
