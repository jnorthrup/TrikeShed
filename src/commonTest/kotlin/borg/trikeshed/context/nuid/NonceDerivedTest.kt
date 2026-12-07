package borg.trikeshed.context.nuid

import kotlin.test.Test
import kotlin.test.assertEquals

/** A derived nonce is a hash of a causal key that other parties hold: the same key gives the same 32 bytes in every build and on every target, so the bytes are pinned. */
class NonceDerivedTest {
    private fun hex(nonce: Nonce): String = nonce.bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun aDerivedNonceIsTheHashItHasAlwaysBeen() {
        assertEquals("4d9419a13a1331034784f8afaa3a43046469303e3866696469303e3866696469", hex(Nonce.Derived("lcnc:42")))
        assertEquals("ba7b17a13a033003dcdd2df2bfdbbd0b08055c52550a0508055c52550a050805", hex(Nonce.Derived("lcnc:43")))
        assertEquals("2c9229c20c40e40e5a15b14b54d5dd0d17171717171717171717171717171717", hex(Nonce.Derived("a")))
        assertEquals("16d10d40242202004c1471c72c02d00d28332c3f3e3e3f28332c3f3e3e3f2833", hex(Nonce.Derived("derived")))
    }

    @Test
    fun theKeyIsReadAsUtf8() {
        assertEquals("c7cc6cd66d265205b93bc3eceeeede0de6febdc210bdd18ee1e6febdc210bdd1", hex(Nonce.Derived("ünï😀")))
    }

    @Test
    fun anEmptyKeyIsThirtyTwoBytesToo() {
        assertEquals("c5dc9dc91c118108efeebedbadeade0d2a2a2a2a2a2a2a2a2a2a2a2a2a2a2a2a", hex(Nonce.Derived("")))
    }
}
