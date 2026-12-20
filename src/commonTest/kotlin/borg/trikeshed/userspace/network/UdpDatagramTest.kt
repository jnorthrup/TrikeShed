package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UdpDatagramTest {
    @Test
    fun readsADatagramWithAPayloadOfOddLength() {
        val carrier = datagram(UDP_ODD)
        val udp = UdpDatagram(carrier.payload)
        assertTrue(udp.valid(carrier.sourceAddress, carrier.destinationAddress))
        assertEquals(1024, udp.sourcePort)
        assertEquals(7, udp.destinationPort)
        assertEquals(21, udp.length)
        assertEquals(0xbc2a, udp.checksum)
        assertEquals("6b613971206e6f73206563686f", udp.payload.hex)
        assertFalse(udp.valid(carrier.sourceAddress, carrier.sourceAddress), "another destination address in the pseudo-header")
    }

    @Test
    fun aChecksumThatComputesToZeroIsSentAndReadAsAllOnes() {
        val carrier = datagram(UDP_CHECKSUM_ZERO)
        val udp = UdpDatagram(carrier.payload)
        assertEquals(0xffff, udp.checksum)
        assertTrue(udp.valid(carrier.sourceAddress, carrier.destinationAddress))
        assertEquals("7a65726ff6e5", udp.payload.hex)

        val built = udpDatagram(GATEWAY, GUEST, 7, 1024, hex("7a65726ff6e5"))
        assertEquals(
            UDP_CHECKSUM_ZERO,
            ethernetFrame(GUEST_MAC, GATEWAY_MAC, EthernetFrame.IPV4, ipv4Datagram(GATEWAY, GUEST, Ipv4Datagram.UDP, 0x0d06, built)).hex,
        )
    }

    @Test
    fun aChecksumOfZeroIsNoneAndIsNotVerified() {
        val carrier = datagram(UDP_UNCHECKED)
        val udp = UdpDatagram(carrier.payload)
        assertEquals(0, udp.checksum)
        assertEquals(50000, udp.sourcePort)
        assertEquals(1024, udp.destinationPort)
        assertEquals(40, udp.length)
        assertEquals(32, udp.payload.size)
        assertTrue(udp.valid(carrier.sourceAddress, carrier.destinationAddress))
        assertTrue(udp.valid(carrier.sourceAddress, carrier.sourceAddress))
        // With no checksum to refuse it first, the length's own test is what a wrong length meets.
        assertFalse(UdpDatagram(udp.bytes.patched(5, 7)).valid(carrier.sourceAddress, carrier.destinationAddress), "a length inside the header")
        assertFalse(UdpDatagram(udp.bytes.patched(5, 41)).valid(carrier.sourceAddress, carrier.destinationAddress), "a length one past what arrived")
        val bare = UdpDatagram(udp.bytes.patched(5, 8))
        assertTrue(bare.valid(carrier.sourceAddress, carrier.destinationAddress), "a length of the header alone")
        assertEquals(0, bare.payload.size)
    }

    @Test
    fun buildsADatagramByteForByte() {
        val udp = udpDatagram(GUEST, GATEWAY, 1024, 7, hex("6b613971206e6f73206563686f"))
        assertEquals(21, udp.size)
        assertEquals(UDP_ODD, ethernetFrame(GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4, ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.UDP, 2, udp)).hex)

        val whole = udpDatagram(GUEST, GATEWAY, 1024, 7, UdpDatagram(hex(FRAGMENT_WHOLE)).payload)
        assertEquals(FRAGMENT_WHOLE, whole.hex)
    }

    @Test
    fun aDatagramPastItsSixteenBitLengthIsRefused() {
        val longest = udpDatagram(GUEST, GATEWAY, 1024, 7, 65527 j { _: Int -> 0.toByte() })
        assertEquals(65535, longest.size)
        assertEquals("ffff", longest[4 until 6].hex)
        assertFailsWith<IllegalArgumentException> { udpDatagram(GUEST, GATEWAY, 1024, 7, 65528 j { _: Int -> 0.toByte() }) }
    }

    @Test
    fun aShortOrDamagedDatagramIsNotValid() {
        val carrier = datagram(UDP_ODD)
        val udp = carrier.payload
        for (n in 0 until udp.size) {
            assertFalse(UdpDatagram(udp.truncated(n)).valid(carrier.sourceAddress, carrier.destinationAddress), "$n bytes of 21")
        }
        assertTrue(UdpDatagram(udp.truncated(udp.size)).valid(carrier.sourceAddress, carrier.destinationAddress))
        for (bit in 0 until 8 * udp.size) {
            val flipped = udp.patched(bit / 8, udp[bit / 8].toInt() xor (0x80 ushr bit % 8))
            assertFalse(UdpDatagram(flipped).valid(carrier.sourceAddress, carrier.destinationAddress), "bit $bit flipped")
        }
        // Bytes after the datagram's own length are not its payload and not in its sum.
        val trailed = UdpDatagram(udp + hex("dead"))
        assertTrue(trailed.valid(carrier.sourceAddress, carrier.destinationAddress))
        assertEquals("6b613971206e6f73206563686f", trailed.payload.hex)
    }
}
