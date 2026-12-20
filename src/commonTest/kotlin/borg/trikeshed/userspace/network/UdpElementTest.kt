package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** "ka9q nos echo", the data of [UDP_TO_ECHO] and [UDP_ECHO_REPLY]. */
const val ECHO_DATA = "6b613971206e6f73206563686f"

/**
 * UDP through the pair: the guest at end 0 and the gateway at end 1, both stacks, or one stack and the test playing the
 * other end with literal frames.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UdpElementTest {
    @Test
    fun aDatagramForABoundPortArrivesWithItsSourceEndpointAndItsOddLengthData() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val port = gateway.udp.bind(7)!!
        assertNull(gateway.udp.bind(7))
        guest.udp.send(1024, endpoint("10.0.2.2:7"), hex(ECHO_DATA))
        delay(100.milliseconds)
        val (source, data) = port.tryReceive().getOrNull()!!
        assertEquals("10.0.2.15:1024", source.text)
        assertEquals(ECHO_DATA, data.hex)
        assertEquals(_l["0 $ARP_REQUEST", "1 $ARP_REPLY", "0 $UDP_TO_ECHO"], frames)
        assertEquals(1L, guest.udp.udpOutDatagrams)
        assertEquals(1L, gateway.udp.udpInDatagrams)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDatagramForAPortNobodyHoldsDrawsPortUnreachableWhichTheSendersIcmpCounts() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        guest.udp.send(1024, endpoint("10.0.2.2:7"), hex(ECHO_DATA))
        delay(100.milliseconds)
        // the header and 8 bytes of the datagram, quoted
        assertEquals(_l["0 $ARP_REQUEST", "1 $ARP_REPLY", "0 $UDP_TO_ECHO", "1 $PORT_UNREACHABLE"], frames)
        assertEquals(1L, gateway.udp.udpNoPorts)
        assertEquals(1L, gateway.icmp.icmpOutDestUnreachs)
        assertEquals(1L, guest.icmp.icmpInDestUnreachs)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aChecksumOfZeroIsAcceptedAndABadChecksumOrLengthIsDroppedAndCounted() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val unchecked = guest.udp.bind(1024)!!
        val echo = gateway.udp.bind(7)!!
        // the gateway's sender computed no checksum
        pair.ends.b.tx.send(hex(UDP_UNCHECKED))
        // a length one past what arrived, which no checksum refuses first; and one byte of the data changed
        pair.ends.b.tx.send(hex(UDP_UNCHECKED).patched(14 + 20 + 5, 41))
        pair.ends.a.tx.send(hex(UDP_ODD).patched(14 + 20 + 8, 0x4b))
        delay(100.milliseconds)
        val (source, data) = unchecked.tryReceive().getOrNull()!!
        assertEquals("10.0.2.2:50000", source.text)
        assertEquals("404142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f", data.hex)
        assertTrue(unchecked.tryReceive().isFailure)
        assertTrue(echo.tryReceive().isFailure)
        assertEquals(1L, guest.udp.udpInDatagrams)
        assertEquals(1L, guest.udp.udpInErrors)
        assertEquals(0L, gateway.udp.udpInDatagrams)
        assertEquals(1L, gateway.udp.udpInErrors)
        assertEquals(0L, gateway.udp.udpNoPorts)
        assertEquals(0L, guest.icmp.icmpOutMsgs + gateway.icmp.icmpOutMsgs)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDatagramOf1472BytesGoesInOneFrameAndOneOf4000IsFragmentedAndReassembled() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val port = gateway.udp.bind(4000)!!
        guest.udp.send(5000, endpoint("10.0.2.2:4000"), TRAIN[0 until 1472])
        delay(100.milliseconds)
        assertEquals(TRAIN[0 until 1472].hex, port.tryReceive().getOrNull()!!.data.hex)
        guest.udp.send(5000, endpoint("10.0.2.2:4000"), TRAIN[0 until 4000])
        delay(100.milliseconds)
        val (source, data) = port.tryReceive().getOrNull()!!
        assertEquals("10.0.2.15:5000", source.text)
        assertEquals(TRAIN[0 until 4000].hex, data.hex)
        // the ARP exchange; 14 + 20 + 8 + 1472 bytes, the MTU's whole; then 4008 bytes as 1480, 1480 and 1048
        assertEquals("60 60 1514 1514 1514 1082", frames.joinToString(" ") { "${(it.length - 2) / 2}" })
        assertEquals(3L, guest.ip.ipFragCreates)
        assertEquals(1L, guest.ip.ipFragOKs)
        assertEquals(3L, gateway.ip.ipReasmReqds)
        assertEquals(1L, gateway.ip.ipReasmOKs)
        assertEquals(2L, gateway.udp.udpInDatagrams)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun theEchoServiceSendsEachDatagramBackToItsSource() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val echo = UdpEchoService.open(this, gateway.udp)!!
        assertNull(UdpEchoService.open(this, gateway.udp))
        val port = guest.udp.bind(1024)!!
        guest.udp.send(1024, endpoint("10.0.2.2:7"), hex(ECHO_DATA))
        delay(100.milliseconds)
        val (source, data) = port.tryReceive().getOrNull()!!
        assertEquals("10.0.2.2:7", source.text)
        assertEquals(ECHO_DATA, data.hex)
        assertEquals(_l["0 $ARP_REQUEST", "1 $ARP_REPLY", "0 $UDP_TO_ECHO", "1 $UDP_ECHO_REPLY"], frames)
        echo.drain()
        assertTrue(echo.supervisor.isCompleted)
        assertTrue(echo.worker.isCompleted && !echo.worker.isCancelled)
        assertFalse(gateway.udp.unbind(7))
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aPortWhoseChannelIsFullLosesTheDatagramAndCountsIt() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val port = gateway.udp.bind(4000, capacity = 1)!!
        // the first resolves the next hop; the next two find the channel holding it
        guest.udp.send(5000, endpoint("10.0.2.2:4000"), hex("01"))
        delay(100.milliseconds)
        guest.udp.send(5000, endpoint("10.0.2.2:4000"), hex("02"))
        guest.udp.send(5000, endpoint("10.0.2.2:4000"), hex("03"))
        delay(100.milliseconds)
        assertEquals(1L, gateway.udp.udpInDatagrams)
        assertEquals(2L, gateway.udp.udpInErrors)
        assertEquals(3L, guest.udp.udpOutDatagrams)
        assertEquals("01", port.tryReceive().getOrNull()!!.data.hex)
        assertTrue(port.tryReceive().isFailure)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDatagramAfterItsPortIsGivenUpDrawsPortUnreachable() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val port = gateway.udp.bind(4000)!!
        guest.udp.send(5000, endpoint("10.0.2.2:4000"), hex("01"))
        delay(100.milliseconds)
        assertTrue(gateway.udp.unbind(4000))
        // what came before is still there, and then the channel ends
        assertEquals("01", port.receive().data.hex)
        assertTrue(port.receiveCatching().isClosed)
        assertFalse(gateway.udp.unbind(4000))
        guest.udp.send(5000, endpoint("10.0.2.2:4000"), hex("02"))
        delay(100.milliseconds)
        assertEquals(1L, gateway.udp.udpInDatagrams)
        assertEquals(1L, gateway.udp.udpNoPorts)
        assertEquals(1L, gateway.icmp.icmpOutDestUnreachs)
        assertEquals(1L, guest.icmp.icmpInDestUnreachs)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDrainClosesEveryBoundPortAndRefusesWhatComesAfter() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val port = guest.udp.bind(1024)!!
        guest.drain()
        assertTrue(port.receiveCatching().isClosed)
        assertTrue(guest.udp.supervisor.isCompleted)
        assertTrue(guest.udp.worker.isCompleted && !guest.udp.worker.isCancelled)
        assertFailsWith<ClosedSendChannelException> { guest.udp.bind(1025) }
        assertFailsWith<ClosedSendChannelException> { guest.udp.send(1024, endpoint("10.0.2.2:7"), emptySeries()) }
        pair.drain()
    }
}
