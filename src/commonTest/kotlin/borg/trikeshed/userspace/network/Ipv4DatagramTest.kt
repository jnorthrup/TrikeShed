package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Ipv4DatagramTest {
    @Test
    fun readsAHeaderFieldForFieldAndTrimsWhatFollowsTheTotalLength() {
        val echo = datagram(ICMP_ECHO)
        assertTrue(echo.valid)
        assertEquals(46, echo.bytes.size)
        assertEquals(4, echo.version)
        assertEquals(5, echo.ihl)
        assertEquals(20, echo.headerBytes)
        assertEquals(0, echo.typeOfService)
        assertEquals(33, echo.totalLength)
        assertEquals(1, echo.identification)
        assertEquals(0, echo.flags)
        assertEquals(0, echo.fragmentOffset)
        assertEquals(64, echo.timeToLive)
        assertEquals(Ipv4Datagram.ICMP, echo.protocol)
        assertEquals(0x62cb, echo.headerChecksum)
        assertEquals("0a00020f", echo.sourceAddress.hex)
        assertEquals("0a000202", echo.destinationAddress.hex)
        assertEquals(0, echo.options.size)
        assertEquals("4500002100010000400162cb0a00020f0a000202", echo.header.hex)
        assertEquals("0800e3dc4e4f00016b61397121", echo.payload.hex)

        val reply = datagram(ICMP_ECHO_REPLY)
        assertTrue(reply.valid)
        assertEquals(84, reply.totalLength)
        assertEquals(0x0d05, reply.identification)
        assertEquals(255, reply.timeToLive)
        assertEquals(0x9693, reply.headerChecksum)
        assertEquals("0a000202", reply.sourceAddress.hex)
        assertEquals("0a00020f", reply.destinationAddress.hex)
        assertEquals(64, reply.payload.size)
    }

    @Test
    fun readsAHeaderWithOptions() {
        val optioned = datagram(IPV4_OPTIONS)
        assertTrue(optioned.valid)
        assertEquals(4, optioned.version)
        assertEquals(6, optioned.ihl)
        assertEquals(24, optioned.headerBytes)
        assertEquals(40, optioned.totalLength)
        assertEquals(0x0d08, optioned.identification)
        assertEquals(Ipv4Datagram.UDP, optioned.protocol)
        assertEquals(0xc0a8, optioned.headerChecksum)
        assertEquals("94040000", optioned.options.hex)
        assertEquals("460000280d0800004011c0a80a0002020a00020f94040000", optioned.header.hex)
        assertEquals("0400000900101d4b6f7074696f6e7321", optioned.payload.hex)
    }

    @Test
    fun readsTheFlagsAndTheFragmentOffset() {
        val first = datagram(FRAGMENT_FIRST)
        val last = datagram(FRAGMENT_LAST)
        assertTrue(first.valid)
        assertTrue(last.valid)
        assertEquals(4, first.identification)
        assertEquals(4, last.identification)
        assertEquals(Ipv4Datagram.MORE_FRAGMENTS, first.flags)
        assertEquals(0, first.fragmentOffset)
        assertEquals(24, first.payload.size)
        assertEquals(0, last.flags)
        assertEquals(3, last.fragmentOffset)
        assertEquals(12, last.payload.size)

        // The two fragments' data, joined where the offset says, is the datagram tshark reassembled.
        val whole = first.payload + last.payload
        assertEquals(FRAGMENT_WHOLE, whole.hex)
        assertTrue(UdpDatagram(whole).valid(first.sourceAddress, first.destinationAddress))

        val segment = datagram(TCP_DATA)
        assertEquals(Ipv4Datagram.DONT_FRAGMENT, segment.flags)
        assertEquals(0, segment.fragmentOffset)
    }

    @Test
    fun buildsADatagramByteForByte() {
        val echo = ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.ICMP, 1, datagram(ICMP_ECHO).payload)
        assertEquals(33, echo.size)
        assertEquals(ICMP_ECHO, ethernetFrame(GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4, echo).hex)

        val reply = ipv4Datagram(GATEWAY, GUEST, Ipv4Datagram.ICMP, 0x0d05, datagram(ICMP_ECHO_REPLY).payload, timeToLive = 255)
        assertEquals(ICMP_ECHO_REPLY, ethernetFrame(GUEST_MAC, GATEWAY_MAC, EthernetFrame.IPV4, reply).hex)

        val segment = ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.TCP, 3, datagram(TCP_DATA).payload, flags = Ipv4Datagram.DONT_FRAGMENT)
        assertEquals(TCP_DATA, ethernetFrame(GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4, segment).hex)
    }

    @Test
    fun buildsTheFragmentsOfADatagram() {
        val whole = hex(FRAGMENT_WHOLE)
        val first = ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.UDP, 4, whole[0 until 24], flags = Ipv4Datagram.MORE_FRAGMENTS)
        val last = ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.UDP, 4, whole[24 until 36], fragmentOffset = 3)
        assertEquals(FRAGMENT_FIRST, ethernetFrame(GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4, first).hex)
        assertEquals(FRAGMENT_LAST, ethernetFrame(GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4, last).hex)
    }

    @Test
    fun aDatagramPastItsSixteenBitTotalLengthIsRefused() {
        val longest = ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.UDP, 1, 65515 j { _: Int -> 0.toByte() })
        assertEquals(65535, longest.size)
        assertEquals("ffff", longest[2 until 4].hex)
        assertFailsWith<IllegalArgumentException> { ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.UDP, 1, 65516 j { _: Int -> 0.toByte() }) }
    }

    @Test
    fun aShortDatagramIsNotValid() {
        val whole = datagram(ICMP_ECHO_REPLY).bytes
        for (n in 0 until whole.size) assertFalse(Ipv4Datagram(whole.truncated(n)).valid, "$n bytes of 84")
        assertTrue(Ipv4Datagram(whole.truncated(whole.size)).valid)
        // A header with options cut inside the options.
        val optioned = datagram(IPV4_OPTIONS).bytes
        for (n in 0 until 40) assertFalse(Ipv4Datagram(optioned.truncated(n)).valid, "$n bytes of 40")
        assertTrue(Ipv4Datagram(optioned.truncated(40)).valid)
    }

    @Test
    fun aDamagedHeaderIsNotValid() {
        val whole = datagram(ICMP_ECHO_REPLY).bytes
        for (bit in 0 until 8 * Ipv4Datagram.HEADER_BYTES) {
            val flipped = whole.patched(bit / 8, whole[bit / 8].toInt() xor (0x80 ushr bit % 8))
            assertFalse(Ipv4Datagram(flipped).valid, "bit $bit flipped")
        }
        // One field changed and the checksum made good again: the field's own test refuses it.
        assertTrue(Ipv4Datagram(whole.patched(8, 63).resealed(10, Ipv4Datagram.HEADER_BYTES)).valid, "time to live 63")
        assertFalse(Ipv4Datagram(whole.patched(0, 0x65).resealed(10, Ipv4Datagram.HEADER_BYTES)).valid, "version 6")
        assertFalse(Ipv4Datagram(whole.patched(0, 0x44).resealed(10, Ipv4Datagram.HEADER_BYTES)).valid, "IHL 4")
        assertFalse(Ipv4Datagram(whole.patched(3, 85).resealed(10, Ipv4Datagram.HEADER_BYTES)).valid, "a total length one past what arrived")
        assertFalse(Ipv4Datagram(whole.patched(3, 19).resealed(10, Ipv4Datagram.HEADER_BYTES)).valid, "a total length inside the header")
        val bare = Ipv4Datagram(whole.patched(3, 20).resealed(10, Ipv4Datagram.HEADER_BYTES))
        assertTrue(bare.valid, "a total length of the header alone")
        assertEquals(0, bare.payload.size)
    }
}
