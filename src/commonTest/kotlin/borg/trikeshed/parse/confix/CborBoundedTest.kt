package borg.trikeshed.parse.confix

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [Cbor.decodeBounded], "opt-in bounded structural decoding for untrusted, JSON-shaped CBOR" (read through `CanonicalCbor.decodeMap` and the document curator's codec): the limits are exact at their
 * edges (a record of exactly the limit is read, one past it is a [CborLimitException] of the right kind), and what is not JSON-shaped (indefinite lengths, tags, undefined, a key that is not text, a key
 * repeated, bytes after the item) is an [IllegalArgumentException].
 */
class CborBoundedTest {
    private fun bytes(hex: String): ByteArray = ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun limit(kind: CborLimitKind, call: () -> Unit) = assertEquals(kind, assertFailsWith<CborLimitException> { call() }.kind)

    @Test
    fun aJsonShapedRecordIsReadAsTheOrdinaryDecoderReadsIt() {
        for (hex in listOf("00", "20", "1903e8", "6449455446", "4401020304", "83010203", "a26161016162820203", "f4", "f5", "f6", "fb3ff199999999999a", "f93e00", "fa47c35000", "a0", "80", "8301820203820405")) {
            val data = bytes(hex)
            assertEquals(Cbor.decode(data), Cbor.decodeBounded(data, data.size), hex)
        }
    }

    @Test
    fun theByteLimitIsExactlyTheSizeOfTheInput() {
        val data = bytes("83010203")
        assertEquals(4, data.size)
        assertEquals(Cbor.decode(data), Cbor.decodeBounded(data, 4))
        limit(CborLimitKind.BYTES) { Cbor.decodeBounded(data, 3) }
        limit(CborLimitKind.BYTES) { Cbor.decodeBounded(data, 0) }
        assertEquals(Cbor.decode(bytes("00")), Cbor.decodeBounded(bytes("00"), 1))
    }

    @Test
    fun theDepthLimitCountsEdgesFromTheRoot() {
        // a scalar is at depth 0, the items of an array at 1, those of an array in it at 2
        assertEquals(Cbor.decode(bytes("01")), Cbor.decodeBounded(bytes("01"), 1, maxDepth = 0))
        assertEquals(Cbor.decode(bytes("8101")), Cbor.decodeBounded(bytes("8101"), 2, maxDepth = 1))
        limit(CborLimitKind.DEPTH) { Cbor.decodeBounded(bytes("8101"), 2, maxDepth = 0) }
        assertEquals(Cbor.decode(bytes("818101")), Cbor.decodeBounded(bytes("818101"), 3, maxDepth = 2))
        limit(CborLimitKind.DEPTH) { Cbor.decodeBounded(bytes("818101"), 3, maxDepth = 1) }
        assertEquals(Cbor.decode(bytes("a1616101")), Cbor.decodeBounded(bytes("a1616101"), 4, maxDepth = 1))
        limit(CborLimitKind.DEPTH) { Cbor.decodeBounded(bytes("a1616101"), 4, maxDepth = 0) }
        // sixty-four levels of array are the most the limit allows
        val deep = "81".repeat(64) + "01"
        assertEquals(Cbor.decode(bytes(deep)), Cbor.decodeBounded(bytes(deep), 65, maxDepth = 64))
        limit(CborLimitKind.DEPTH) { Cbor.decodeBounded(bytes(deep), 65, maxDepth = 63) }
    }

    @Test
    fun theItemLimitCountsEveryItemIncludingKeys() {
        // [1, 2, 3] is 4 items; {"a": 1} is 3 (the map, its key, its value)
        assertEquals(Cbor.decode(bytes("83010203")), Cbor.decodeBounded(bytes("83010203"), 4, maxItems = 4))
        limit(CborLimitKind.ITEMS) { Cbor.decodeBounded(bytes("83010203"), 4, maxItems = 3) }
        assertEquals(Cbor.decode(bytes("a1616101")), Cbor.decodeBounded(bytes("a1616101"), 4, maxItems = 3))
        limit(CborLimitKind.ITEMS) { Cbor.decodeBounded(bytes("a1616101"), 4, maxItems = 2) }
        // a count that cannot fit is refused before its items are read: an array of 1,000 items under a limit of 10, with no items at all behind the head
        limit(CborLimitKind.ITEMS) { Cbor.decodeBounded(bytes("9903e8" + "00".repeat(1000)), 1003, maxItems = 10) }
        limit(CborLimitKind.ITEMS) { Cbor.decodeBounded(bytes("b903e8" + "00".repeat(2000)), 2003, maxItems = 10) }
    }

    @Test
    fun whatIsNotJsonShapedIsRefused() {
        val refused = listOf(
            "9fff" to "an indefinite array", "bfff" to "an indefinite map", "5fff" to "an indefinite byte string", "7fff" to "an indefinite text string",
            "c11a514b67b0" to "a tag", "c249010000000000000000" to "a bignum", "f7" to "undefined",
            "a10102" to "an integer key", "a1400102" to "a byte string key", "a1f401" to "a boolean key",
            "a2616101616102" to "a key repeated", "a3616101616201616101" to "a key repeated after another",
            "0000" to "a byte after the item", "8200" to "an array of two with one item", "01ff" to "a break after the item",
        )
        val accepted = refused.filter { (h, _) -> try { Cbor.decodeBounded(bytes(h), 64); true } catch (_: Throwable) { false } }.map { "${it.first}: ${it.second}" }
        assertEquals(emptyList(), accepted, "inputs that were read")
        for ((h, what) in refused) {
            val failure = try { Cbor.decodeBounded(bytes(h), 64); null } catch (e: Throwable) { e }
            assertTrue(failure is IllegalArgumentException || failure is IllegalStateException, "$h ($what) failed as $failure")
        }
    }

    @Test
    fun theLimitsThemselvesAreChecked() {
        val data = bytes("01")
        assertFailsWith<IllegalArgumentException> { Cbor.decodeBounded(data, -1) }
        assertFailsWith<IllegalArgumentException> { Cbor.decodeBounded(data, 16 * 1024 * 1024 + 1) }
        assertFailsWith<IllegalArgumentException> { Cbor.decodeBounded(data, 1, maxDepth = -1) }
        assertFailsWith<IllegalArgumentException> { Cbor.decodeBounded(data, 1, maxDepth = 65) }
        assertFailsWith<IllegalArgumentException> { Cbor.decodeBounded(data, 1, maxItems = 0) }
        assertFailsWith<IllegalArgumentException> { Cbor.decodeBounded(data, 1, maxItems = 1_000_001) }
        assertEquals(Cbor.decode(data), Cbor.decodeBounded(data, 16 * 1024 * 1024 - 0, maxDepth = 64, maxItems = 1_000_000).also { })
    }
}
