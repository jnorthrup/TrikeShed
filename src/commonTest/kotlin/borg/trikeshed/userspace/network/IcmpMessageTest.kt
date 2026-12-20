package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IcmpMessageTest {
    @Test
    fun readsAnEchoWithDataOfOddLength() {
        val echo = IcmpMessage(datagram(ICMP_ECHO).payload)
        assertTrue(echo.valid)
        assertEquals(IcmpMessage.ECHO, echo.type)
        assertEquals(0, echo.code)
        assertEquals(0xe3dc, echo.checksum)
        assertEquals(0x4e4f, echo.identifier)
        assertEquals(1, echo.sequenceNumber)
        assertEquals("6b61397121", echo.payload.hex)
    }

    @Test
    fun readsAnEchoReply() {
        val reply = IcmpMessage(datagram(ICMP_ECHO_REPLY).payload)
        assertTrue(reply.valid)
        assertEquals(IcmpMessage.ECHO_REPLY, reply.type)
        assertEquals(0, reply.code)
        assertEquals(0xd9ba, reply.checksum)
        assertEquals(0x4e4f, reply.identifier)
        assertEquals(2, reply.sequenceNumber)
        assertEquals(56, reply.payload.size)
        assertEquals(ICMP_ECHO_REPLY.substring(2 * (14 + 20 + 8)), reply.payload.hex)
    }

    @Test
    fun readsAnErrorAndTheDatagramItQuotes() {
        val error = IcmpMessage(datagram(ICMP_PORT_UNREACHABLE).payload)
        assertTrue(error.valid)
        assertEquals(IcmpMessage.DESTINATION_UNREACHABLE, error.type)
        assertEquals(IcmpMessage.PORT_UNREACHABLE, error.code)
        assertEquals(0xdb98, error.checksum)
        assertEquals(0, error.identifier)
        assertEquals(0, error.sequenceNumber)
        val quoted = Ipv4Datagram(error.payload)
        assertEquals(32, quoted.bytes.size)
        assertEquals(datagram(IPV4_OPTIONS).header.hex, quoted.header.hex)
        assertEquals(9, UdpDatagram(quoted.bytes[quoted.headerBytes until 32]).destinationPort)
    }

    @Test
    fun buildsAnEchoAndItsReplyByteForByte() {
        val echo = icmpMessage(IcmpMessage.ECHO, 0, 0x4e4f, 1, hex("6b61397121"))
        assertEquals(13, echo.size)
        assertEquals(ICMP_ECHO, ethernetFrame(GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4, ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.ICMP, 1, echo)).hex)

        val asked = IcmpMessage(datagram(ICMP_ECHO_REPLY).payload)
        val reply = icmpMessage(IcmpMessage.ECHO_REPLY, 0, asked.identifier, asked.sequenceNumber, asked.payload)
        assertEquals(
            ICMP_ECHO_REPLY,
            ethernetFrame(GUEST_MAC, GATEWAY_MAC, EthernetFrame.IPV4, ipv4Datagram(GATEWAY, GUEST, Ipv4Datagram.ICMP, 0x0d05, reply, timeToLive = 255)).hex,
        )
    }

    @Test
    fun buildsAnErrorQuotingTheOffendingHeaderAndEightBytes() {
        val offending = datagram(IPV4_OPTIONS)
        val error = icmpMessage(
            IcmpMessage.DESTINATION_UNREACHABLE, IcmpMessage.PORT_UNREACHABLE, 0, 0, offending.header + offending.payload[0 until 8],
        )
        assertEquals(
            ICMP_PORT_UNREACHABLE,
            ethernetFrame(GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4, ipv4Datagram(offending.destinationAddress, offending.sourceAddress, Ipv4Datagram.ICMP, 5, error)).hex,
        )
    }

    @Test
    fun aShortOrDamagedMessageIsNotValid() {
        val message = datagram(ICMP_ECHO).payload
        for (n in 0 until message.size) assertFalse(IcmpMessage(message.truncated(n)).valid, "$n bytes of 13")
        assertTrue(IcmpMessage(message.truncated(message.size)).valid)
        for (bit in 0 until 8 * message.size) {
            val flipped = message.patched(bit / 8, message[bit / 8].toInt() xor (0x80 ushr bit % 8))
            assertFalse(IcmpMessage(flipped).valid, "bit $bit flipped")
        }
    }
}
