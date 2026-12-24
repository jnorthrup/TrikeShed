package borg.trikeshed.forge.server

import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.dag.PlaneFacts
import borg.trikeshed.dag.ReteNetwork
import borg.trikeshed.lib.*
import borg.trikeshed.narsese.DoctrineStanding
import borg.trikeshed.narsese.LegalTierFacts
import borg.trikeshed.narsese.LegalTiers
import borg.trikeshed.parse.confix.LogicChase
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The real corpus through its own axioms. The counts were recomputed from the module text by regular expressions, not read off the chase. */
class LegalTiersWireTest {
    private val corpus = File(LegalTiersWire.CORPUS)
    private val tiers = runBlocking { LegalTiers(LegalTiersWire.modules(corpus)) }

    private fun LogicChase.texts(terms: IntArray): List<String> = terms.map(this.terms::text)

    @Test fun theCorpusReadsWholeAndKeepsItsOwnRules() {
        val chase = tiers.chase
        assertEquals(emptyList(), chase.texts(chase.unread.toIntArray()))
        assertEquals(emptyList(), chase.unmet().view.map { chase.texts(it.premises) })
        val contradicted = chase.facts.toIntArray().filter { f -> chase.terms.head(f) == chase.terms.not && chase.holds(chase.terms.elements(f)!![1]) }
        assertEquals(emptyList(), chase.texts(contradicted.toIntArray()))
    }

    @Test fun everyAtomStandsWhereTheAxiomsPutIt() {
        val atoms = tiers.doctrines.view.toList()
        assertEquals(_l[57, 61, 77, 45, 41, 51, 44], (7 downTo 1).map { tier -> atoms.count { it.tier == tier } })
        assertEquals(_l[0, 10, 6, 4, 2, 1, 2], (7 downTo 1).map { tier -> atoms.count { it.tier == tier && it.standing == DoctrineStanding.DEFEATER } })
        assertEquals(_s["t1.bl.parliament-sovereign", "t5.baldus.rex-imperator", "t5.digest.princeps-solutus", "t5.digest.quod-principi-placuit"],
            atoms.filter { it.standing == DoctrineStanding.OVERRIDDEN }.map { it.id }.toSet())
        assertEquals(347, atoms.count { it.standing == DoctrineStanding.ESTABLISHES })
        assertEquals(46, atoms.count { it.printed.size == 1 })
    }

    @Test fun anOverrideIsProvedByTheHighestAuthorityInTheConflict() {
        val chase = tiers.chase
        val terms = chase.terms
        val overrides = terms.list(_a[terms.name("overrides"), terms.name("t1.bracton.king-under-law"), terms.name("t1.bl.parliament-sovereign")])
        val proof = chase.support(overrides)
        assertEquals("(<prevails> <ruler-under-law> <ruler-above-law>)", terms.text(chase.steps[overrides]!![0].premises.first { terms.text(it).startsWith("(<prevails>") }))
        val tier = proof.view.single { terms.text(it).startsWith("(<doctrineTier> <t7.torah.king-under-law>") }
        assertEquals(_l["<tiers/seven-tiers.clif>"], chase.texts(chase.sources[tier]!!.toIntArray()))
    }

    @Test fun theTiersReachThePlaneAndAReadOfThemAgainChangesNothing() = runBlocking {
        val rete = ReteNetwork()
        val board = BlackboardContext(LegalTierFacts.PARTITION)
        assertEquals(376, LegalTiersWire.publish(rete, tiers))
        assertEquals(0, LegalTiersWire.publish(rete, LegalTiers(LegalTiersWire.modules(corpus))))
        assertEquals(4, rete.query(board, "standing" j "OVERRIDDEN").size)
        assertEquals(376, LegalTiersWire.publish(rete, LegalTiers(emptySeriesOf())))
        assertTrue(rete.query(board, PlaneFacts.KIND j LegalTierFacts.DOCTRINE).size == 0)
    }
}
