package borg.trikeshed.pgwire

import kotlin.test.*

/** What the frame decoder says about a message length before it holds any of the message. */
class PgWireTest {
    private fun header(type: Char, length: Int): ByteArray =
        byteArrayOf(type.code.toByte(), (length ushr 24).toByte(), (length ushr 16).toByte(), (length ushr 8).toByte(), length.toByte())

    @Test fun aQueryOfOrdinarySizeWaitsForItsBytes() {
        assertNull(PgWire.decode(header('Q', 4 + 20), 0, 5, startup = false), "incomplete is null, not an error")
    }

    @Test fun aQueryOf32MegabytesWaitsForItsBytes() {
        assertNull(PgWire.decode(header('Q', 32 shl 20), 0, 5, startup = false))
    }

    @Test fun aLengthPastSixtyFourMegabytesIsRefusedBeforeAnyOfItIsHeld() {
        // One Query of 128 MB was served by the listener, 738 MB of a 1 GB heap while it was held; the bound is on what a peer may ask for.
        val refusal = assertFailsWith<PgProtocolError> { PgWire.decode(header('Q', (64 shl 20) + 1), 0, 5, startup = false) }
        assertTrue("length" in refusal.message!!, refusal.message)
    }
}
