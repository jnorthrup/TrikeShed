package borg.trikeshed.reactor

import borg.trikeshed.context.nuid.Capability
import borg.trikeshed.context.nuid.Nonce
import borg.trikeshed.context.nuid.Subnet
import borg.trikeshed.context.nuid.nuid
import borg.trikeshed.lib.j
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** An action as an envelope and back keeps its nonce: "Deterministic nonce ... Always 32 bytes", and two different causal keys are two different nonces on the wire as in memory. */
class ReactorCodecTest {
    private fun action(nonce: Nonce): ReactorAction =
        nuid(Capability.Process("bash"), nonce, Subnet.parse("local")) j ("run" j byteArrayOf(1, 2, 3))

    private fun roundTrip(nonce: Nonce): Nonce = action(nonce).toConfixEnvelope().toReactorAction().a.b.a

    @Test
    fun aDerivedNonceComesBackAsTheSameBytes() {
        val key = Nonce.Derived("lcnc:42")
        val back = roundTrip(key)
        assertEquals(key, back)
        assertTrue(key.bytes.contentEquals(back.bytes))
        assertEquals(32, back.bytes.size)
    }

    @Test
    fun twoDerivedKeysStayTwoNoncesAcrossTheEnvelope() {
        val a = roundTrip(Nonce.Derived("lcnc:42"))
        val b = roundTrip(Nonce.Derived("lcnc:43"))
        assertNotEquals(a, b, "lcnc:42 and lcnc:43 are different keys")
        assertNotEquals(a, roundTrip(Nonce.Derived("derived")), "and neither is the text the envelope used to put in place of its key")
    }

    @Test
    fun theOtherKindsOfNonceComeBackToo() {
        val random = Nonce.RandomBytes(24)
        assertEquals(random, roundTrip(random))
        val restored = Nonce.Restored(byteArrayOf(9, 8, 7))
        assertEquals(restored, roundTrip(restored))
    }

    @Test
    fun anActionKeepsItsVerbPayloadCapabilityAndScope() {
        val before = action(Nonce.Derived("k"))
        val back = before.toConfixEnvelope().toReactorAction()
        assertEquals("run", back.b.a)
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(back.b.b))
        assertEquals(Capability.Process("bash"), back.a.a)
        assertEquals("local", back.a.b.b.toString())
    }

    @Test
    fun anEmptyCausalKeyIsAKeyWithAThirtyTwoByteNonce() {
        val empty = Nonce.Derived("")
        assertEquals(32, empty.bytes.size)
        assertEquals(empty, Nonce.Derived(""), "deterministic")
        assertNotEquals(empty, Nonce.Derived("a"))
        assertFalse(empty.bytes.all { it == 0.toByte() })
        assertEquals(empty, roundTrip(empty))
    }
}
