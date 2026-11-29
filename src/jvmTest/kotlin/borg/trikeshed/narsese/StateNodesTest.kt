package borg.trikeshed.narsese

import borg.trikeshed.cursor.BudgetCoord
import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.kif.KifKnowledgeBase
import borg.trikeshed.lcnc.LcncNode
import borg.trikeshed.rdf.RdfGraph
import kotlinx.coroutines.*
import kotlin.test.*

/** `state.freeze` then `state.thaw` returns the bag what it held: every field of every signal, at its budget. */
class StateNodesTest {
    private fun cid(label: String) = ContentId.of(label.encodeToByteArray()).value

    private fun signal(proposition: String) = SemanticSignal(
        angular = 0x5A5AL, evidence = EvidenceCoord(3, 1), relation = RelationKind.CAUSALITY,
        subjectCid = cid("subject"), objectCid = cid("object"),
        temporal = TemporalSignal(TemporalGrade.RELATIVE, validFrom = "2026-01-01", validUntil = "2026-12-31", sourceCid = cid("clock")),
        provenanceCid = cid("extraction"), basisBloom = 0b101L, propositionCid = cid(proposition),
    )

    private val budget = BudgetCoord(0.9f, 0.5f, 0.25f)

    /** A Twin has no structural equality, so rows compare by coordinate, budget and signal. */
    private fun BeliefBagElement.rows() = snapshot().map { (key, signal) -> Triple(key.a, key.b, signal) }.sortedBy { it.first }

    private suspend fun open(cas: CasStore) = BeliefBagElement(cas = cas, parentJob = currentCoroutineContext()[Job]).also { it.open() }

    private suspend fun freeze(bag: BeliefBagElement, cas: CasStore): Map<*, *> {
        val out = StateNodes.freezeRunner(bag, KifKnowledgeBase(), { RdfGraph(emptyList()) }, cas).execute(LcncNode("f", "state.freeze"), emptyMap())
        return out.getValue("snapshot") as Map<*, *>
    }

    private suspend fun thaw(bag: BeliefBagElement, cas: CasStore, snapshot: Map<*, *>): Map<*, *> {
        val out = StateNodes.thawRunner(bag, cas, KifKnowledgeBase()).execute(LcncNode("t", "state.thaw", mapOf("cid" to snapshot["cid"] as String)), emptyMap())
        return out.getValue("restored") as Map<*, *>
    }

    @Test fun aThawedBagHoldsTheSignalsItWasFrozenWith(): Unit = runBlocking {
        withTimeout(30_000) {
            val cas = CasStore.inMemory()
            val source = open(cas)
            val target = open(cas)
            try {
                source.submit(BeliefIntake.Mint(signal("proposition"), budget))
                val restored = thaw(target, cas, freeze(source, cas))
                target.awaitProcessed()
                assertEquals(1, restored["bagRestored"])
                assertEquals(source.rows(), target.rows())
            } finally { source.drain(); target.drain() }
        }
    }

    @Test fun aThawCountsWhatTheBagTookAndWhatItRefused(): Unit = runBlocking {
        withTimeout(30_000) {
            val cas = CasStore.inMemory()
            val source = open(cas)
            val target = open(cas)
            try {
                source.submit(BeliefIntake.Mint(signal("proposition"), budget))
                target.submit(BeliefIntake.Mint(signal("another proposition"), budget))
                val before = target.rows()
                val restored = thaw(target, cas, freeze(source, cas))
                assertEquals(0, restored["bagRestored"], "the resident names another proposition under the same coordinate")
                assertEquals(1, restored["bagRefused"])
                assertEquals(before, target.rows())
            } finally { source.drain(); target.drain() }
        }
    }

    @Test fun theSameBagFreezesToTheSameBytes(): Unit = runBlocking {
        withTimeout(30_000) {
            val cas = CasStore.inMemory()
            val source = open(cas)
            try {
                for (i in 1L..8L) source.submit(BeliefIntake.Mint(signal("proposition").copy(angular = i * 0x1111L), budget))
                assertEquals(freeze(source, cas)["bagCid"], freeze(source, cas)["bagCid"], "rows are frozen in coordinate order, not in the order a hash table yields them")
            } finally { source.drain() }
        }
    }

    @Test fun aSnapshotWrittenBeforeTheFullSignalRodeEachRowStillThaws(): Unit = runBlocking {
        withTimeout(30_000) {
            val cas = CasStore.inMemory()
            val target = open(cas)
            try {
                val bag = cas.put("""{"23130":{"angular":23130,"evidence":{"wPlus":3,"wMinus":1},"relation":"CAUSALITY","subject":"${cid("subject")}","budget":${budget.packed}}}""".encodeToByteArray())
                val receipt = cas.put("""{"bagCid":"${bag.value}"}""".encodeToByteArray())
                val restored = thaw(target, cas, mapOf("cid" to receipt.value))
                target.awaitProcessed()
                assertEquals(1, restored["bagRestored"])
                assertEquals(listOf(Triple(23130L, budget.packed, SemanticSignal(23130L, EvidenceCoord(3, 1), RelationKind.CAUSALITY, cid("subject")))), target.rows())
            } finally { target.drain() }
        }
    }
}
