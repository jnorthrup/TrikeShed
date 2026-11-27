package borg.trikeshed.modelmux

import borg.trikeshed.lib.AppendWal
import borg.trikeshed.parse.reifyStrict
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import kotlin.test.*

/** What a model call leaves in its write-ahead log is JSON (RFC 8259) whatever the prompt or the failure message holds. */
class ModelWalJsonTest {
    private class Recording : AppendWal {
        override val key: CoroutineContext.Key<*> get() = AppendWal.Key
        val records = mutableListOf<Pair<String, ByteArray>>()
        override suspend fun append(key: String, payload: ByteArray): Long { records += key to payload; return records.size.toLong() }
        override fun replay(): Sequence<Pair<String, ByteArray>> = records.asSequence()
        override fun close() {}
    }

    private val awkward = "tab\there \"q\" \\ slash\r\nnext\u000Cpage\u0001end"

    @Test fun anAssessmentOfAPromptWithControlCharactersIsJson() = runBlocking {
        val wal = Recording()
        ModelCallLeaf(wal).appendAssessment("call-1", "card-1", "model-1", "provider-1", "chat", awkward)
        val json = wal.records.single().second.decodeToString()
        assertTrue(json.none { it.code < 0x20 }, "a raw control character in a JSON string is not JSON")
        assertEquals(awkward, (reifyStrict(json) as Map<*, *>)["prompt"])
    }

    @Test fun aReceiptOfAFailureWhoseMessageHoldsControlCharactersIsJson() {
        val receipt = ModelResponseReceipt.mint("model-1", "provider-1", "hash-1", "chat", 500, 12, error = IllegalStateException(awkward))
        val json = receipt.toJsonLine()
        assertTrue(json.none { it.code < 0x20 }, "a raw control character in a JSON string is not JSON")
        assertEquals(awkward, (reifyStrict(json) as Map<*, *>)["errorMessage"])
    }
}
