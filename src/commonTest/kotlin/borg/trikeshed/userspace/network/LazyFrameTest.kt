package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A header to send is a lazy Series over its payload: building one reads no payload byte, and draining it reads each
 * byte once into the checksum and once into the room it is drained to. The payload is never copied on the way.
 */
class LazyFrameTest {
    val text = hex("6b613971206e6f73206563686f")

    @Test
    fun aUdpFrameReadsItsPayloadOnlyWhenItIsDrained() {
        var reads = 0
        val payload: Series<Byte> = text.size j { i: Int -> reads++; text[i] }
        val frame = ethernetFrame(
            GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4,
            ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.UDP, 2, udpDatagram(GUEST, GATEWAY, 1024, 7, payload)),
        )
        assertEquals(60, frame.size)
        assertEquals(0, reads, "built, not drained")
        val room = frame.toArray()
        assertEquals(2 * text.size, reads, "drained once: summed, then copied")
        assertEquals(UDP_ODD, room.toSeries().hex)
        frame.toArray()
        assertEquals(3 * text.size, reads, "drained again: the sum is kept, the copy is made")
    }

    @Test
    fun aTcpFrameReadsItsPayloadOnlyWhenItIsDrained() {
        var reads = 0
        val payload: Series<Byte> = text.size j { i: Int -> reads++; text[i] }
        val frame = ethernetFrame(
            GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4,
            ipv4Datagram(
                GUEST, GATEWAY, Ipv4Datagram.TCP, 3,
                tcpSegment(GUEST, GATEWAY, 7, 49152, -16, 0x1d2c3b4b, TcpSegment.PSH or TcpSegment.ACK, 2920, payload),
                flags = Ipv4Datagram.DONT_FRAGMENT,
            ),
        )
        assertEquals(67, frame.size)
        assertEquals(0, reads, "built, not drained")
        val room = frame.toArray()
        assertEquals(2 * text.size, reads, "drained once: summed, then copied")
        assertEquals(TCP_DATA, room.toSeries().hex)
    }

    @Test
    fun anIcmpFrameReadsItsPayloadOnlyWhenItIsDrained() {
        val data = hex("6b61397121")
        var reads = 0
        val payload: Series<Byte> = data.size j { i: Int -> reads++; data[i] }
        val frame = ethernetFrame(
            GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4,
            ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.ICMP, 1, icmpMessage(IcmpMessage.ECHO, 0, 0x4e4f, 1, payload)),
        )
        assertEquals(60, frame.size)
        assertEquals(0, reads, "built, not drained")
        val room = frame.toArray()
        assertEquals(2 * data.size, reads, "drained once: summed, then copied")
        assertEquals(ICMP_ECHO, room.toSeries().hex)
    }

    @Test
    fun aFrameBuiltOverRoomSendsWhatTheRoomHoldsWhenItIsDrained() {
        val room = ByteArray(text.size)
        val frame = ethernetFrame(
            GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4,
            ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.UDP, 2, udpDatagram(GUEST, GATEWAY, 1024, 7, room.toSeries())),
        )
        text.toArray().copyInto(room)
        assertEquals(UDP_ODD, frame.hex)
    }
}
