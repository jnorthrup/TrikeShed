package borg.trikeshed.provenance

import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import kotlin.test.*

class ProvenanceTraceTest {
    private fun cid(name: String) = ContentId.of(name.encodeToByteArray())
    private fun edge(label: String, input: ContentId, output: ContentId, receipt: ContentId? = null) =
        ProvenanceEdge(label, label, receipt, s_[input], s_[output])

    @Test fun backwardWalkFromAnOutcomeReachesTheRawFootingThroughEveryStage() {
        val raw = cid("raw"); val parsed = cid("parsed"); val answer = cid("answer")
        val nlp = edge("nlp", raw, parsed, cid("receipt-nlp")); val model = edge("model", parsed, answer, cid("receipt-model"))
        val nodes = ProvenanceTrace.trace(answer, _l[nlp, model], TraceDirection.BACKWARD)
        assertEquals(_l[answer, parsed, raw], ProvenanceTrace.frontier(nodes))
        assertEquals(_l[model, nlp], nodes.mapNotNull { (it as? ProvenanceNode.Production)?.edge })
    }

    @Test fun aReceiptThatFeedsALaterStageDoesNotLoopTheWalk() {
        val raw = cid("raw"); val parsed = cid("parsed"); val answer = cid("answer"); val receipt = cid("receipt-nlp")
        val nlp = edge("nlp", raw, parsed, receipt)
        val model = ProvenanceEdge("model", "model", cid("receipt-model"), s_[parsed, receipt], s_[answer])
        val nodes = ProvenanceTrace.trace(answer, _l[nlp, model], TraceDirection.BACKWARD)
        assertEquals(2, nodes.count { it is ProvenanceNode.Production })
        assertEquals(_s[answer, parsed, receipt, raw], ProvenanceTrace.frontier(nodes).toSet())
    }

    /** No retained receipt: the production is named by what it read and wrote, not by how many cids that was. */
    @Test fun receiptlessProductionsOfTheSameShapeAreDistinct() {
        val raw = cid("raw"); val first = cid("first"); val second = cid("second")
        val nodes = ProvenanceTrace.trace(raw, _l[edge("nlp", raw, first), edge("nlp", raw, second)], TraceDirection.FORWARD)
        assertEquals(2, nodes.count { it is ProvenanceNode.Production })
        assertEquals(_s[raw, first, second], ProvenanceTrace.frontier(nodes).toSet())
    }
}
