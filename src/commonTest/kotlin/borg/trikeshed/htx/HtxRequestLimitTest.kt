package borg.trikeshed.htx

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Ledger row S87. A request that named no response limit was given `Int.MAX_VALUE`, and the reactor reads a response into one array
 * that doubles up to its limit, so a host that went on sending was read until the exchange's own time ran out, however many bytes
 * that was. The default is now what the daemon takes in a request body.
 */
class HtxRequestLimitTest {
    @Test fun aRequestThatNamesNoLimitIsGivenTheBodyBound() {
        assertEquals(256 * 1024 * 1024, parseHtxRequest("http://example.test/x").maxResponseBytes)
        assertEquals(HtxRequest.DEFAULT_MAX_RESPONSE_BYTES, parseHtxRequest("https://example.test/y").maxResponseBytes)
    }
}
