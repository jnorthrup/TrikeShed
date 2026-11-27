package borg.trikeshed.lib

import kotlin.test.Test
import kotlin.test.assertEquals

/** Octal and binary digits written as decimal digits turn into the number they spell, and back. */
class OctalsTest {
    @Test
    fun octalDigitsTurnIntoTheNumberAndBack() {
        assertEquals(100, 64.toOctal())
        assertEquals(8, 10.fromOctal())
        assertEquals(0, 0.toOctal())
        for (n in 0..4096) assertEquals(n, n.toOctal().fromOctal(), "$n")
        assertEquals(15, `0o`.invoke(17))
    }

    @Test
    fun binaryDigitsTurnIntoTheNumber() {
        assertEquals(2, 10.fromBinary)
        assertEquals(10, 1010L.fromBinary)
        assertEquals(10, `0b`.invoke(1010))
        assertEquals(255, 11111111.fromBinary)
    }
}
