package borg.trikeshed.narsese

import borg.trikeshed.couch.isam.DurableAppendLog
import borg.trikeshed.graal.subvm.harness.DocumentModelFixture
import borg.trikeshed.job.*
import borg.trikeshed.lib.*
import borg.trikeshed.modelmux.ModelResponse
import borg.trikeshed.modelmux.ModelUsage
import borg.trikeshed.nlp.*
import borg.trikeshed.parse.jsonOf
import kotlinx.coroutines.*
import kotlin.test.*

/**
 * The whole curation pipeline, NLP -> model -> grounding -> ledger -> bag, against a scripted model and a hand-built parse.
 * It holds the invariants the airgap brief names for it: I01 (source bytes are retained before they are read), I04
 * (a quotation occurs without the reading being admitted), I06 (a repeated proposal adds nothing), I07 (a refusal is
 * retained, never turned into a belief), I08 (the ledger frame precedes any intake and a restart retries nothing).
 */
class DocumentCuratorPipelineTest {
    private val text = "Acme pays Beta."
    private val cid = ContentId.of(text.encodeToByteArray())
    private val source = DocumentSource(cid, cid, text, "fixture.txt", "text/plain", "fixture")
    private val parse = NlpDocument(text, s_[NlpSentence(0, 0, 15,
        s_[NlpToken(1, 0, 4, "Acme", "acme", "NNP", "O"), NlpToken(2, 5, 9, "pays", "pay", "VBZ", "O"),
            NlpToken(3, 10, 14, "Beta", "beta", "NNP", "O"), NlpToken(4, 14, 15, ".", ".", ".", "O")],
        s_[NlpDependency(0, 2, "root"), NlpDependency(2, 1, "nsubj"), NlpDependency(2, 3, "obj"), NlpDependency(2, 4, "punct")])])
    private fun reply(vararg rows: Map<String, Any?>) = jsonOf(mapOf("format" to "TRIPLET_JSON", "triplets" to rows.toList()))
    private fun proposal(quote: String = text, begin: Int = 0, end: Int = 15) = mapOf("subject" to "Acme", "predicate" to "pay",
        "object" to "Beta", "confidence" to 0.73, "quote" to quote, "begin" to begin, "end" to end,
        "polarity" to true, "modality" to "asserted")

    /** An in-memory frame log: replays what was appended, in order; it does not claim disk durability. */
    private class Frames : DurableAppendLog {
        val frames = mutableListOf<Join<Long, ByteArray>>()
        override fun append(sequence: Long, payload: ByteArray): Long { frames.add(sequence j payload.copyOf()); return sequence }
        override suspend fun replay(onFrame: suspend (Long, ByteArray) -> Unit): Long {
            for (frame in frames) onFrame(frame.a, frame.b.copyOf())
            return frames.lastOrNull()?.a ?: 0L
        }
        override fun flush() {}
        override fun injectCorruptionAfter(sequence: Long) { error("This fixture does not emulate CRC corruption") }
    }

    private suspend fun <T> curated(content: String, cas: CasStore, log: Frames,
        body: suspend (DocumentCuratorElement, BeliefBagElement) -> T): T {
        val bag = BeliefBagElement(cas = cas, parentJob = currentCoroutineContext()[Job]); bag.open()
        val fixture = DocumentModelFixture.open { ModelResponse(content, ModelUsage(1, 1, 2), "fixture", "fixture") }
        val curator = DocumentCuratorElement.create(CoroutineScope(currentCoroutineContext() + fixture.htx + fixture.reactor),
            NlpReader { parse }, fixture.model, "fixture", cas, log, bag)
        try { return body(curator, bag) } finally { curator.drain(); bag.drain(); fixture.close() }
    }

    private fun retained(): CasStore = CasStore.inMemory().also { it.put(text.encodeToByteArray()) }

    @Test fun aGroundedProposalIsRetainedBeforeItIsMintedAndBothTheReadingAndTheQuotationAreBeliefs(): Unit = runBlocking {
        withTimeout(30_000) {
            val log = Frames()
            curated(reply(proposal()), retained(), log) { curator, bag ->
                val result = curator.curate(source)
                assertEquals(0, result.record.reasons.size, result.unresolvedReasons.values().toString())
                assertEquals(0, result.record.proposals[0].reasons.size)
                assertEquals(_l[DocumentToolStage.NLP, DocumentToolStage.MODEL, DocumentToolStage.GROUNDING, DocumentToolStage.AXIOMATICS],
                    result.record.toolReceipts.values { it.stage })
                assertEquals(2, result.attributions.size, "the reading and the quotation of it")
                assertEquals(1, result.record.submittedReceiptCids.size)
                assertEquals(1, result.record.quotationSubmittedReceiptCids.size)
                bag.awaitProcessed()
                assertEquals(2, bag.size)
                // I08: the ledger frame precedes intake. The first frame reserved the receipts before anything was sent;
                // the second records what was sent. Both stay in the ledger, in that order.
                assertEquals(2, log.frames.size, "reservation frame, then the frame that records what was sent")
                assertEquals(result.recordCid.value, log.frames.last().b.decodeToString())
                val written = curator.records()
                assertEquals(0, written[0].submittedReceiptCids.size, "reserved, not yet sent")
                assertEquals(1, written[0].reservedReceiptCids.size)
                assertEquals(1, written[1].submittedReceiptCids.size, "then sent")
            }
        }
    }

    @Test fun aRepeatedProposalAddsNothing(): Unit = runBlocking {
        withTimeout(30_000) {
            curated(reply(proposal()), retained(), Frames()) { curator, bag ->
                curator.curate(source); bag.awaitProcessed()
                val before = bag.size
                val again = curator.curate(source)
                assertEquals(0, again.attributions.size)
                assertEquals(1, again.record.duplicateReceiptCids.size)
                assertEquals(1, again.record.quotationDuplicateReceiptCids.size)
                bag.awaitProcessed()
                assertEquals(before, bag.size)
            }
        }
    }

    @Test fun aQuoteThatIsNotTheWholeSentenceIsQuotedButNotAdmitted(): Unit = runBlocking {
        withTimeout(30_000) {
            curated(reply(proposal(quote = "Acme pays Beta", end = 14)), retained(), Frames()) { curator, bag ->
                val result = curator.curate(source)
                assertEquals(0, result.record.submittedReceiptCids.size, "the reading is refused")
                assertContains(result.record.proposals[0].reasons.values().joinToString(), "complete NLP sentence")
                assertEquals(1, result.record.quotationSubmittedReceiptCids.size, "the span still occurs in the text")
                bag.awaitProcessed()
                assertEquals(1, bag.size)
            }
        }
    }

    @Test fun aModelReplyThatIsNotAProposalIsRetainedAsARefusalAndMintsNothing(): Unit = runBlocking {
        withTimeout(30_000) {
            val log = Frames()
            curated("this is prose, not triplets", retained(), log) { curator, bag ->
                val result = curator.curate(source)
                assertEquals(0, result.attributions.size)
                assertContains(result.unresolvedReasons.values().joinToString(), "model-json")
                assertEquals(1, curator.records().size)
                bag.awaitProcessed()
                assertEquals(0, bag.size)
            }
        }
    }

    @Test fun aSourceThatIsNotInTheCasIsRefusedBeforeAnythingIsMinted(): Unit = runBlocking {
        withTimeout(30_000) {
            curated(reply(proposal()), CasStore.inMemory(), Frames()) { curator, bag ->
                val result = curator.curate(source)
                assertContains(result.record.reasons.values().joinToString(), "source CID absent")
                assertEquals(0, result.attributions.size)
                bag.awaitProcessed()
                assertEquals(0, bag.size)
            }
        }
    }

    @Test fun aRestartReplaysTheLedgerAndRetriesNothing(): Unit = runBlocking {
        withTimeout(30_000) {
            val cas = retained(); val log = Frames()
            curated(reply(proposal()), cas, log) { curator, bag -> curator.curate(source); bag.awaitProcessed() }
            val frames = log.frames.size
            curated(reply(proposal()), cas, log) { curator, bag ->
                assertEquals(2, curator.records().size, "the first run replays as its reservation record and its sent record")
                val again = curator.curate(source)
                assertEquals(0, again.attributions.size, "a reserved receipt is never minted again")
                bag.awaitProcessed()
                assertEquals(0, bag.size, "the restarted bag is not refilled by replay")
                assertEquals(frames + 1, log.frames.size)
            }
        }
    }
}
