package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EthernetFrameTest {
    @Test
    fun readsTheHeaderWhereItLies() {
        val request = EthernetFrame(hex(ARP_REQUEST))
        assertTrue(request.valid)
        assertEquals("ffffffffffff", request.destination.hex)
        assertEquals("525400123456", request.source.hex)
        assertEquals(EthernetFrame.ARP, request.ethertype)
        assertEquals(ARP_REQUEST.substring(28), request.payload.hex)

        val reply = EthernetFrame(hex(ICMP_ECHO_REPLY))
        assertEquals("525400123456", reply.destination.hex)
        assertEquals("52550a000202", reply.source.hex)
        assertEquals(EthernetFrame.IPV4, reply.ethertype)
        assertEquals(84, reply.payload.size)
    }

    @Test
    fun buildsAFrameAndPadsAShortOneToSixtyBytes() {
        val short = ethernetFrame(BROADCAST_MAC, GUEST_MAC, EthernetFrame.ARP, EthernetFrame(hex(ARP_REQUEST)).payload[0 until ArpPacket.BYTES])
        assertEquals(60, short.size)
        assertEquals(ARP_REQUEST, short.hex)

        val long = ethernetFrame(GUEST_MAC, GATEWAY_MAC, EthernetFrame.IPV4, EthernetFrame(hex(ICMP_ECHO_REPLY)).payload)
        assertEquals(98, long.size)
        assertEquals(ICMP_ECHO_REPLY, long.hex)

        // 46 bytes of payload is the frame that needs no padding, 45 the longest that does.
        assertEquals(60, ethernetFrame(BROADCAST_MAC, GUEST_MAC, EthernetFrame.ARP, hex(ARP_REQUEST)[14 until 60]).size)
        assertEquals(60, ethernetFrame(BROADCAST_MAC, GUEST_MAC, EthernetFrame.ARP, hex(ARP_REQUEST)[14 until 59]).size)
        assertEquals(61, ethernetFrame(BROADCAST_MAC, GUEST_MAC, EthernetFrame.ARP, hex(ICMP_ECHO_REPLY)[14 until 61]).size)
    }

    @Test
    fun aFrameShorterThanItsHeaderIsNotValid() {
        val frame = hex(ARP_REQUEST)
        for (n in 0 until EthernetFrame.HEADER_BYTES) assertFalse(EthernetFrame(frame.truncated(n)).valid, "$n bytes")
        val bare = EthernetFrame(frame.truncated(EthernetFrame.HEADER_BYTES))
        assertTrue(bare.valid)
        assertEquals(0, bare.payload.size)
    }

    @Test
    fun aViewIsOfTheBytesItWasGivenNotACopy() {
        val room = hex(UDP_ODD).toArray()
        val udp = UdpDatagram(Ipv4Datagram(EthernetFrame(room.toSeries()).payload).payload)
        assertEquals("6b613971206e6f73206563686f", udp.payload.hex)
        room[42] = 0x4b
        assertEquals("4b613971206e6f73206563686f", udp.payload.hex)
    }
}
