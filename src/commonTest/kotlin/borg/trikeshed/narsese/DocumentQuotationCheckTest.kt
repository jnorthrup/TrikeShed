package borg.trikeshed.narsese

import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import kotlin.test.*

/** I01/I02/I04: a quotation receipt names exact extracted text; nothing here authenticates the original. */
class DocumentQuotationCheckTest {
    private val text = "Alice \uD83D\uDCDA joins Acme. Bob leaves Acme."
    private val emoji = text.indexOf('\uD83D')
    private val quote = "Bob leaves Acme."
    private val begin = text.indexOf(quote)
    private val end = begin + quote.length
    private val textCid = ContentId.of(text.encodeToByteArray())
    private val source = DocumentSource(textCid, textCid, text, "fixture.txt", "text/plain", "fixture")
    private val located = DocumentProposal("{}", subject = "Bob", predicate = "leave", obj = "Acme", confidence = 0.9,
        quote = quote, begin = begin, end = end, polarity = true, modality = "asserted", quotationBegin = begin, quotationEnd = end)
    private val receipt = DocumentCuratorGrounding.quotationReceipt(source, located)
    private val receiptCid = ContentId.of(receipt)
    private val proposalCid = ContentId.of("proposal".encodeToByteArray())
    private val proposal = located.copy(receiptCid = proposalCid, quotationReceiptCid = receiptCid)

    private fun record(proposals: List<DocumentProposal>) =
        DocumentCuratorCodec.encode(DocumentCurationRecord(source, null, null, "none", proposals.toSeries(), s_["fixture"]))
    private fun claimOver(record: ByteArray, quotationCid: ContentId = receiptCid) = DocumentQuotationClaim(ContentId.of(record),
        textCid, textCid, quotationCid, proposalCid, "Bob", "leave", "Acme", true, "asserted", quote, begin, end)
    private val retained = record(_l[proposal])
    private val claim = claimOver(retained)
    private fun verify(claim: DocumentQuotationClaim = this.claim, record: ByteArray? = retained,
        extracted: ByteArray? = text.encodeToByteArray(), quotation: ByteArray? = receipt) =
        DocumentQuotationCheck.verify(claim, record, extracted, quotation)

    @Test fun aRetainedQuotationIsTheExactExtractedSpan() {
        assertEquals(DocumentQuotationStatus.EXACT_EXTRACTED_SPAN, verify())
        assertEquals(quote, text.substring(begin, end))
        // Offsets are UTF-16: the astral character before the quote counts as two units, so the quote begins one unit later.
        assertEquals(1, text.substring(0, begin).count { it.isHighSurrogate() })
    }

    @Test fun missingBytesAreUnavailableNotARefusalOfTheQuote() {
        assertEquals(DocumentQuotationStatus.UNAVAILABLE, verify(record = null))
        assertEquals(DocumentQuotationStatus.UNAVAILABLE, verify(extracted = null))
        assertEquals(DocumentQuotationStatus.UNAVAILABLE, verify(quotation = null))
        val none = record(emptyList())
        assertEquals(DocumentQuotationStatus.UNAVAILABLE, verify(claim = claimOver(none), record = none))
    }

    @Test fun bytesThatAreNotTheClaimedIdentitiesAreAnIntegrityMismatch() {
        assertEquals(DocumentQuotationStatus.INTEGRITY_MISMATCH, verify(extracted = "other".encodeToByteArray()))
        assertEquals(DocumentQuotationStatus.INTEGRITY_MISMATCH, verify(record = record(_l[proposal.copy(subject = "Carol")])))
        assertEquals(DocumentQuotationStatus.INTEGRITY_MISMATCH, verify(quotation = receipt + 0.toByte()))
    }

    @Test fun anOversizedClaimIsRefusedBeforeAnyDecoding() {
        assertEquals(DocumentQuotationStatus.LIMIT, verify(claim = claim.copy(quote = "x".repeat(32_769))))
    }

    @Test fun recordBytesThatAreNotAMapAreMalformed() {
        val notAMap = _a[1.toByte()]
        assertEquals(DocumentQuotationStatus.MALFORMED, verify(claim = claimOver(notAMap), record = notAMap))
    }

    @Test fun twoProposalsRetainingTheSameQuotationReceiptAreAmbiguous() {
        val twice = record(_l[proposal, proposal])
        assertEquals(DocumentQuotationStatus.AMBIGUOUS, verify(claim = claimOver(twice), record = twice))
    }

    @Test fun aReceiptWhoseBytesAreNotTheCanonicalOnesIsAMismatchNotTampering() {
        val altered = receipt.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        val alteredCid = ContentId.of(altered)
        val retainedAltered = record(_l[proposal.copy(quotationReceiptCid = alteredCid)])
        assertEquals(DocumentQuotationStatus.RECEIPT_MISMATCH,
            verify(claim = claimOver(retainedAltered, alteredCid), record = retainedAltered, quotation = altered))
    }

    @Test fun aSpanCannotSplitASurrogatePair() {
        assertTrue(DocumentQuotationCheck.exactSpan(text, emoji, emoji + 2, "\uD83D\uDCDA"))
        assertFalse(DocumentQuotationCheck.exactSpan(text, emoji + 1, emoji + 3, text.substring(emoji + 1, emoji + 3)))
        assertFalse(DocumentQuotationCheck.exactSpan(text, emoji - 1, emoji + 1, text.substring(emoji - 1, emoji + 1)))
        assertFalse(DocumentQuotationCheck.exactSpan(text, begin, end, "Bob leaves Acme"))
    }

    @Test fun theSourceQuotationNamesWhatItDoesNotEstablish() {
        val attributed = source.copy(provenance = _m["author" j "claimed in the file"])
        val quotation = attributed.quotation(begin, end)
        assertEquals("unverified", quotation["authentication"])
        assertEquals(quote, quotation["quote"])
        assertEquals(textCid.value, quotation["originalCid"])
        assertFails { attributed.quotation(emoji + 1, emoji + 3) }
    }

    /**
     * The vector utils/lcnc-demo/tests/test_lcnc.py (QuotationTests.test_offsets_and_u16) pins for the Python lane:
     * code points 6..12 are UTF-16 units 6..13. Python's `begin`/`end` are code points and its `u16Begin`/`u16End`
     * are the units this side counts, so only the u16 pair can cross the lanes.
     */
    @Test fun theUtf16OffsetsThePythonLaneEmitsAreTheOnesThisSideAccepts() {
        val vector = "Alpha \uD83D\uDE00 beta gamma"
        val id = ContentId.of(vector.encodeToByteArray())
        val retained = DocumentSource(id, id, vector, "t", "text/plain", "test")
        assertEquals("\uD83D\uDE00 beta", retained.quotation(6, 13)["quote"])
        assertNotEquals("\uD83D\uDE00 beta", retained.quotation(6, 12)["quote"], "code points read as UTF-16 quote another span")
        assertFails { retained.quotation(7, 13) }
        assertFails { retained.quotation(6, 7) }
    }
}
