package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * One interface and its ARP worker, through the pair. Where one stack is under test it is the gateway at end 1, and
 * the test plays the guest at end 0 with literal frames.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EthernetElementTest {
    @Test
    fun aFrameForAnotherStationOrOfAnotherProtocolIsDroppedAndCounted() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val guest = pair.ends.a.tx
        guest.send(hex(ICMP_ECHO).patched(5, 0x03))
        guest.send(hex(IPV6_ROUTER_ADVERTISEMENT))
        delay(100.milliseconds)
        assertEquals(2L, gateway.en0.ifInOtherHost)
        guest.send(GATEWAY_MAC + hex(IPV6_ROUTER_ADVERTISEMENT)[6 until 70])
        delay(100.milliseconds)
        assertEquals(1L, gateway.en0.ifInUnknownProtos)
        guest.send(hex(ICMP_ECHO)[0 until 13])
        delay(100.milliseconds)
        assertEquals(1L, gateway.en0.ifInErrors)
        guest.send(hex(ARP_AX25))
        guest.send(hex(ARP_REQUEST)[0 until 40])
        guest.send(hex(ARP_PROBE))
        delay(100.milliseconds)
        assertEquals(3L, gateway.en0.arpRecv)
        assertEquals(2L, gateway.en0.arpBadtype)
        assertEquals(1L, gateway.en0.arpBadaddr)
        assertEquals(0, gateway.en0.cache.size)
        assertEquals(0L, gateway.ip.ipInReceives)
        assertEquals(2L, gateway.en0.ifInOtherHost)
        assertTrue(frames.none { it.startsWith("1 ") }, "the gateway sent $frames")
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aFrameTheElementAboveHasNoRoomForIsDroppedAndCounted() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = Nos.open(this, testTimeSource, s_["en0" j (pair.ends.b j GATEWAY_PREFIX)], capacity = 1)
        // four frames reach the interface at one instant: IP's waiting worker is handed one, and its channel holds one
        for (sequence in 1..4) pair.ends.a.tx.send(hex(ICMP_ECHO))
        delay(100.milliseconds)
        assertEquals(2L, gateway.en0.ifInDiscards)
        assertEquals(2L, gateway.ip.ipInReceives)
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aRequestForOurAddressIsAnsweredToItsSenderWhoIsLearnedOnlyThen() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val guest = pair.ends.a.tx
        guest.send(hex(ARP_REQUEST_ABSENT))
        delay(100.milliseconds)
        assertEquals(0, gateway.en0.cache.size)
        guest.send(hex(ARP_REQUEST))
        delay(100.milliseconds)
        assertEquals(_l["0 $ARP_REQUEST_ABSENT", "0 $ARP_REQUEST", "1 $ARP_REPLY"], frames)
        assertEquals(1, gateway.en0.cache.size)
        assertEquals("0a00020f", gateway.en0.cache[0].address.octets.hex)
        assertEquals("525400123456", gateway.en0.cache[0].hardwareAddress.hex)
        // a sender the cache holds has its hardware address replaced, whoever it asks for
        guest.send(hex(ARP_REQUEST_ABSENT).patched(27, 0x57))
        delay(100.milliseconds)
        assertEquals("525400123457", gateway.en0.cache[0].hardwareAddress.hex)
        assertEquals(1, frames.count { it.startsWith("1 ") })
        assertEquals(1L, gateway.en0.arpInreq)
        assertEquals(1L, gateway.en0.arpReplies)
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aNextHopThatNeverAnswersCostsItsDatagramAfterOneSecondAndASecondDatagramAtOnce() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val first = async { guest.icmp.echo(ipv4("10.0.2.99"), 0x4e4f, 1, emptySeries(), 3.seconds) }
        delay(500.milliseconds)
        val second = async { guest.icmp.echo(ipv4("10.0.2.99"), 0x4e4f, 2, emptySeries(), 3.seconds) }
        delay(499.milliseconds)
        assertEquals(1, guest.en0.pending.size)
        assertEquals(1L, guest.en0.arpUnresolvedDiscards)
        assertEquals(0L, guest.en0.arpResolutionsFailed)
        delay(2.milliseconds)
        assertEquals(0, guest.en0.pending.size)
        assertEquals(1L, guest.en0.arpResolutionsFailed)
        assertNull(first.await())
        assertNull(second.await())
        assertEquals(3500L, currentTime)
        assertEquals(_l["0 $ARP_REQUEST_ABSENT"], frames)
        assertEquals(1L, guest.en0.arpOutreq)
        assertEquals(2L, guest.ip.ipOutRequests)
        guest.drain()
        pair.drain()
    }

    @Test
    fun aCacheRowLives900SecondsPastThePacketThatLastConfirmedIt() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        // the gateway learns the guest at 5 ms, the guest the gateway at 10 ms
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, emptySeries(), 1.seconds))
        delay(450.seconds)
        // at 450.025 s the gateway hears the guest ask for a host nobody is: a sender it holds, whose life begins again
        assertNull(guest.icmp.echo(ipv4("10.0.2.99"), 0x4e4f, 2, emptySeries(), 2.seconds))
        delay(447.seconds)
        assertEquals(899_020L, currentTime)
        assertEquals(1, guest.en0.cache.size)
        assertEquals(1, gateway.en0.cache.size)
        delay(2.seconds)
        assertEquals(0, guest.en0.cache.size)
        assertEquals(1, gateway.en0.cache.size)
        delay(449.seconds)
        assertEquals(1_350_020L, currentTime)
        assertEquals(1, gateway.en0.cache.size)
        delay(10.milliseconds)
        assertEquals(0, gateway.en0.cache.size)
        // gone, the gateway is asked for again
        assertEquals(20.milliseconds, guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 3, emptySeries(), 1.seconds)!!.a)
        assertEquals(3L, guest.en0.arpOutreq)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDrainWaitsOutAResolutionThatIsPending() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val echo = async { guest.icmp.echo(ipv4("10.0.2.99"), 0x4e4f, 1, emptySeries(), 3.seconds) }
        delay(100.milliseconds)
        guest.drain()
        assertNull(echo.await())
        assertEquals(1000L, currentTime)
        assertEquals(1L, guest.en0.arpResolutionsFailed)
        assertTrue(guest.en0.supervisor.isCompleted)
        pair.drain()
    }
}
