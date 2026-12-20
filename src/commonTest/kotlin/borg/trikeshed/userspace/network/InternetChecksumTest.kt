package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

/** RFC 1071's sum. Every expected value was computed outside this code, by the script that packed the fixture's frames. */
class InternetChecksumTest {
    @Test
    fun rfc1071sOwnExample() {
        // Section 3: the words 0001 f203 f4f5 f6f7 sum to ddf2, whose complement is 220d.
        assertEquals(0x220d, hex("0001f203f4f5f6f7").internetChecksum())
    }

    @Test
    fun anOddLastByteIsPaddedOnItsRight() {
        assertEquals(0x2304, hex("0001f203f4f5f6").internetChecksum())
        assertEquals(0x00ff, hex("ff").internetChecksum())
        assertEquals(0x7ffe, hex("8000800080").internetChecksum())
    }

    @Test
    fun carriesFoldBackIn() {
        assertEquals(0x0000, hex("ffffffffffff").internetChecksum())
        // 40000 words of ffff and a last word 0001: a sum far past 16 bits.
        val long: Series<Byte> = 80002 j { i: Int -> if (i < 80000) (-1).toByte() else (i - 80000).toByte() }
        assertEquals(0xfffe, long.internetChecksum())
    }

    @Test
    fun noBytesAndZeroBytesSumToNothing() {
        assertEquals(0xffff, emptySeries<Byte>().internetChecksum())
        assertEquals(0xffff, hex("0000").internetChecksum())
    }

    @Test
    fun bytesThatCarryTheirOwnChecksumReadZero() {
        assertEquals(0, hex("0001f203f4f5f6f7220d").internetChecksum())
        assertEquals(0, hex("0001f203f4f5220df6f7").internetChecksum())
    }

    @Test
    fun wordsAreTheirBytesMostSignificantFirst() {
        assertEquals("0800450000ff", words16(3) { w -> s_[0x0800, 0x4500, 0x00ff][w] }.hex)
    }

    @Test
    fun thePseudoHeaderIsAddressesZeroProtocolLength() {
        assertEquals("0a00020f0a00020200110015", pseudoHeader(GUEST, GATEWAY, Ipv4Datagram.UDP, 21).hex)
        assertEquals("0a00020f0a00020200060021", pseudoHeader(GUEST, GATEWAY, Ipv4Datagram.TCP, 33).hex)
    }
}
