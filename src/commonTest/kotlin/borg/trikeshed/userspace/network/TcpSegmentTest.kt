package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TcpSegmentTest {
    /** A header, not a frame, whose options are [options] (whole 32-bit words): the walk over them reads nothing else. */
    fun optioned(options: String): TcpSegment =
        TcpSegment(hex("c00000071d2c3b4a00000000" + (5 + options.length / 8).toString(16) + "002ffff00000000" + options))

    @Test
    fun readsASynWithItsMaximumSegmentSize() {
        val carrier = datagram(TCP_SYN)
        val syn = TcpSegment(carrier.payload)
        assertTrue(syn.valid(carrier.sourceAddress, carrier.destinationAddress))
        assertEquals(49152, syn.sourcePort)
        assertEquals(7, syn.destinationPort)
        assertEquals(0x1d2c3b4a, syn.sequenceNumber)
        assertEquals(0, syn.acknowledgmentNumber)
        assertEquals(6, syn.dataOffset)
        assertEquals(24, syn.headerBytes)
        assertEquals(TcpSegment.SYN, syn.control)
        assertEquals(65535, syn.window)
        assertEquals(0x6798, syn.checksum)
        assertEquals(0, syn.urgentPointer)
        assertEquals("020405b4", syn.options.hex)
        assertEquals(1460, syn.maximumSegmentSize)
        assertEquals(0, syn.payload.size)
    }

    @Test
    fun stepsOverAnOptionItDoesNotKnowToReachTheMaximumSegmentSize() {
        val carrier = datagram(TCP_SYN_WINDOW_SCALE)
        val syn = TcpSegment(carrier.payload)
        assertTrue(syn.valid(carrier.sourceAddress, carrier.destinationAddress))
        assertEquals(49153, syn.sourcePort)
        assertEquals(0x7a6b5c4d, syn.sequenceNumber)
        assertEquals(7, syn.dataOffset)
        assertEquals(TcpSegment.SYN, syn.control)
        assertEquals(64240, syn.window)
        assertEquals(0xda55, syn.checksum)
        assertEquals("01030307020405b4", syn.options.hex)
        assertEquals(1460, syn.maximumSegmentSize)
        assertEquals(0, syn.payload.size)
    }

    @Test
    fun readsDataOfOddLengthAndASequenceNumberPastTwoToTheThirtyOne() {
        val carrier = datagram(TCP_DATA)
        val data = TcpSegment(carrier.payload)
        assertTrue(data.valid(carrier.sourceAddress, carrier.destinationAddress))
        assertEquals(7, data.sourcePort)
        assertEquals(49152, data.destinationPort)
        assertEquals(-16, data.sequenceNumber)
        assertEquals(0x1d2c3b4b, data.acknowledgmentNumber)
        assertEquals(5, data.dataOffset)
        assertEquals(TcpSegment.PSH or TcpSegment.ACK, data.control)
        assertEquals(2920, data.window)
        assertEquals(0x4c55, data.checksum)
        assertEquals(0, data.options.size)
        assertNull(data.maximumSegmentSize)
        assertEquals("6b613971206e6f73206563686f", data.payload.hex)
        assertFalse(data.valid(carrier.sourceAddress, carrier.sourceAddress), "another destination address in the pseudo-header")
    }

    @Test
    fun theOptionWalkEndsWhereTheOptionsAreDamaged() {
        assertEquals(1460, optioned("020405b4").maximumSegmentSize)
        assertEquals(536, optioned("0303070102040218").maximumSegmentSize)
        assertEquals(1460, optioned("fe04abcd020405b4").maximumSegmentSize)
        assertNull(optioned("").maximumSegmentSize)
        assertNull(optioned("01010101").maximumSegmentSize, "no-operations only")
        assertNull(optioned("00020405b4000000").maximumSegmentSize, "the end of the option list comes first")
        assertNull(optioned("01010204").maximumSegmentSize, "a maximum segment size cut off by the end of the options")
        assertNull(optioned("03000000020405b4").maximumSegmentSize, "an option of length 0")
        assertNull(optioned("03010000020405b4").maximumSegmentSize, "an option of length 1")
        assertNull(optioned("01010103").maximumSegmentSize, "a kind with no length after it")
        assertNull(optioned("0309070102040218").maximumSegmentSize, "an option longer than the options")
    }

    @Test
    fun buildsASynWithItsOneOptionByteForByte() {
        val syn = tcpSegment(GATEWAY, GUEST, 49152, 7, 0x1d2c3b4a, 0, TcpSegment.SYN, 65535, emptySeries(), maximumSegmentSize = 1460)
        assertEquals(24, syn.size)
        assertEquals(TCP_SYN, ethernetFrame(GUEST_MAC, GATEWAY_MAC, EthernetFrame.IPV4, ipv4Datagram(GATEWAY, GUEST, Ipv4Datagram.TCP, 0x0d09, syn)).hex)
    }

    @Test
    fun buildsDataOfOddLengthByteForByte() {
        val data = tcpSegment(
            GUEST, GATEWAY, 7, 49152, -16, 0x1d2c3b4b, TcpSegment.PSH or TcpSegment.ACK, 2920, hex("6b613971206e6f73206563686f"),
        )
        assertEquals(33, data.size)
        assertEquals(
            TCP_DATA,
            ethernetFrame(
                GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4,
                ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.TCP, 3, data, flags = Ipv4Datagram.DONT_FRAGMENT),
            ).hex,
        )
    }

    @Test
    fun aShortOrDamagedSegmentIsNotValid() {
        val carrier = datagram(TCP_DATA)
        val data = carrier.payload
        for (n in 0 until data.size) {
            assertFalse(TcpSegment(data.truncated(n)).valid(carrier.sourceAddress, carrier.destinationAddress), "$n bytes of 33")
        }
        assertTrue(TcpSegment(data.truncated(data.size)).valid(carrier.sourceAddress, carrier.destinationAddress))
        for (bit in 0 until 8 * data.size) {
            val flipped = data.patched(bit / 8, data[bit / 8].toInt() xor (0x80 ushr bit % 8))
            assertFalse(TcpSegment(flipped).valid(carrier.sourceAddress, carrier.destinationAddress), "bit $bit flipped")
        }
        // A header cut inside its options.
        val synCarrier = datagram(TCP_SYN)
        for (n in 0 until 24) {
            assertFalse(TcpSegment(synCarrier.payload.truncated(n)).valid(synCarrier.sourceAddress, synCarrier.destinationAddress), "$n bytes of 24")
        }

        // One field changed and the checksum made good again: the data offset's own test refuses it.
        val ahead = pseudoHeader(carrier.sourceAddress, carrier.destinationAddress, Ipv4Datagram.TCP, data.size)
        fun changed(at: Int, value: Int) = TcpSegment(data.patched(at, value).resealed(16, ahead = ahead))
        assertTrue(changed(14, 0x10).valid(carrier.sourceAddress, carrier.destinationAddress), "another window")
        assertFalse(changed(12, 0x40).valid(carrier.sourceAddress, carrier.destinationAddress), "data offset 4")
        assertFalse(changed(12, 0xf0).valid(carrier.sourceAddress, carrier.destinationAddress), "data offset 15, past the segment")
        val bare = changed(12, 0x80)
        assertTrue(bare.valid(carrier.sourceAddress, carrier.destinationAddress), "data offset 8: 12 bytes of the data read as options")
        assertEquals(1, bare.payload.size)
    }
}
