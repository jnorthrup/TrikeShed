package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArpPacketTest {
    fun packet(frame: String): Series<Byte> = EthernetFrame(hex(frame)).payload

    @Test
    fun readsARequestFieldForField() {
        val request = ArpPacket(packet(ARP_REQUEST))
        assertTrue(request.valid)
        assertEquals(1, request.hardwareType)
        assertEquals(0x0800, request.protocolType)
        assertEquals(6, request.hardwareLength)
        assertEquals(4, request.protocolLength)
        assertEquals(ArpPacket.REQUEST, request.operation)
        assertEquals("525400123456", request.senderHardwareAddress.hex)
        assertEquals("0a00020f", request.senderProtocolAddress.hex)
        assertEquals("000000000000", request.targetHardwareAddress.hex)
        assertEquals("0a000202", request.targetProtocolAddress.hex)
    }

    @Test
    fun readsAReplyFieldForField() {
        val reply = ArpPacket(packet(ARP_REPLY))
        assertTrue(reply.valid)
        assertEquals(ArpPacket.REPLY, reply.operation)
        assertEquals("52550a000202", reply.senderHardwareAddress.hex)
        assertEquals("0a000202", reply.senderProtocolAddress.hex)
        assertEquals("525400123456", reply.targetHardwareAddress.hex)
        assertEquals("0a00020f", reply.targetProtocolAddress.hex)
    }

    @Test
    fun buildsBothByteForByte() {
        val unknown = hex("000000000000")
        val request = arpPacket(ArpPacket.REQUEST, GUEST_MAC, GUEST, unknown, GATEWAY)
        assertEquals(ArpPacket.BYTES, request.size)
        assertEquals(ARP_REQUEST, ethernetFrame(BROADCAST_MAC, GUEST_MAC, EthernetFrame.ARP, request).hex)

        // The reply is made of the request's own slices, as the answering side has them.
        val asked = ArpPacket(packet(ARP_REQUEST))
        val reply = arpPacket(ArpPacket.REPLY, GATEWAY_MAC, asked.targetProtocolAddress, asked.senderHardwareAddress, asked.senderProtocolAddress)
        assertEquals(ARP_REPLY, ethernetFrame(asked.senderHardwareAddress, GATEWAY_MAC, EthernetFrame.ARP, reply).hex)
    }

    @Test
    fun aShortPacketOrAnotherHardwareOrProtocolIsNotValid() {
        val packet = packet(ARP_REQUEST)
        for (n in 0 until ArpPacket.BYTES) assertFalse(ArpPacket(packet.truncated(n)).valid, "$n bytes")
        assertTrue(ArpPacket(packet.truncated(ArpPacket.BYTES)).valid)
        assertFalse(ArpPacket(packet.patched(1, 6)).valid, "hardware type 6, IEEE 802")
        assertFalse(ArpPacket(packet.patched(2, 0x86).patched(3, 0xdd)).valid, "protocol type 0x86dd, IPv6")
        assertFalse(ArpPacket(packet.patched(4, 8)).valid, "hardware length 8")
        assertFalse(ArpPacket(packet.patched(5, 16)).valid, "protocol length 16")
    }
}
