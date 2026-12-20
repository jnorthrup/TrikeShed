package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The whole composition: stacks opened through [Nos], talking over pairs under virtual time, and drained. */
@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
class NosTest {
    /**
     * The guest pings the gateway twice. Each frame the two stacks put on the pair is also printed, one "k2-ping end
     * hex" line each, so that the run's own bytes can be handed to a decoder that is not ours.
     */
    @Test
    fun aPingResolvesItsNextHopAndReturnsInTheLinksDelay() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        // the request there and the reply back, then the echo there and its reply back
        val first = guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, hex("6b61397121"), 1.seconds)!!
        assertEquals(20.milliseconds, first.a)
        assertEquals("0a000202", first.b.sourceAddress.hex)
        assertEquals(64, first.b.timeToLive)
        assertEquals(IcmpMessage.ECHO_REPLY, IcmpMessage(first.b.payload).type)
        assertEquals("6b61397121", IcmpMessage(first.b.payload).payload.hex)
        // resolved, there and back
        val second = guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 2, hex(ECHO_SECOND)[42 until 98], 1.seconds)!!
        assertEquals(10.milliseconds, second.a)
        assertEquals(30L, currentTime)
        assertEquals(
            _l["0 $ARP_REQUEST", "1 $ARP_REPLY", "0 $ICMP_ECHO", "1 $ECHO_REPLY_FIRST", "0 $ECHO_SECOND", "1 $ECHO_REPLY_SECOND"],
            frames,
        )
        for (frame in frames) println("k2-ping $frame")
        assertEquals(1L, guest.en0.arpOutreq)
        assertEquals(1L, gateway.en0.arpInreq)
        assertEquals(1L, gateway.en0.arpReplies)
        assertEquals(1, guest.en0.cache.size)
        assertEquals(1, gateway.en0.cache.size)
        assertEquals(2L, guest.icmp.icmpOutEchos)
        assertEquals(2L, guest.icmp.icmpInEchoReps)
        assertEquals(2L, gateway.icmp.icmpInEchos)
        assertEquals(2L, gateway.icmp.icmpOutEchoReps)
        for (host in s_[guest, gateway].view) {
            assertEquals(2L, host.ip.ipOutRequests)
            assertEquals(2L, host.ip.ipInReceives)
            assertEquals(2L, host.ip.ipInDelivers)
            assertEquals(3, host.ip.identification)
        }
        guest.drain()
        gateway.drain()
        pair.drain()
        assertEquals(0L, pair.discards)
    }

    @Test
    fun aPingCrossesAGatewayThatForwardsAndATimeToLiveOfOneDrawsTimeExceeded() = runTest {
        val near = mutableListOf<String>()
        val far = mutableListOf<String>()
        // a subnet of 2^24 addresses on one side of the gateway, one of four on the other
        val large = wire(near, stations = station("02:00:00:00:00:0a") j station("02:00:00:00:00:b1")) { _, _ -> s_[2.milliseconds] }
        val snug = wire(far, stations = station("02:00:00:00:00:b2") j station("02:00:00:00:00:0c")) { _, _ -> s_[2.milliseconds] }
        val a = stack(large.ends.a, prefix("10.1.2.3/8"))
        val b = Nos.open(
            this, testTimeSource,
            s_["en0" j (large.ends.b j prefix("10.0.0.1/8")), "en1" j (snug.ends.a j prefix("192.168.7.1/30"))],
            forwarding = true,
        )
        val c = stack(snug.ends.b, prefix("192.168.7.2/30"))
        a.ip.routeAdd(prefix("0.0.0.0/0"), a.en0, ipv4("10.0.0.1"))
        c.ip.routeAdd(prefix("0.0.0.0/0"), c.en0, ipv4("192.168.7.1"))
        // four frames to resolve the two links, and the echo and its reply over two links each
        val first = a.icmp.echo(ipv4("192.168.7.2"), 7, 1, hex("6b61397121"), 1.seconds)!!
        assertEquals(16.milliseconds, first.a)
        assertEquals("c0a80702", first.b.sourceAddress.hex)
        assertEquals(63, first.b.timeToLive)
        assertEquals(8.milliseconds, a.icmp.echo(ipv4("192.168.7.2"), 7, 2, hex("6b61397121"), 1.seconds)!!.a)
        assertEquals(4L, b.ip.ipForwDatagrams)
        assertEquals(2L, c.icmp.icmpInEchos)
        assertEquals(0L, b.icmp.icmpInMsgs)
        // a time to live of 1 ends at the gateway
        assertNull(a.icmp.echo(ipv4("192.168.7.2"), 7, 3, hex("6b61397121"), 1.seconds, timeToLive = 1))
        assertEquals(5L, b.ip.ipForwDatagrams)
        assertEquals(1L, b.icmp.icmpOutTimeExcds)
        assertEquals(1L, a.icmp.icmpInTimeExcds)
        assertEquals(2L, c.icmp.icmpInEchos)
        val error = Ipv4Datagram(EthernetFrame(hex(near.last().substring(2))).payload)
        assertTrue(error.valid)
        assertEquals("0a000001", error.sourceAddress.hex)
        assertEquals("0a010203", error.destinationAddress.hex)
        val message = IcmpMessage(error.payload)
        assertTrue(message.valid)
        assertEquals(IcmpMessage.TIME_EXCEEDED, message.type)
        assertEquals(IcmpMessage.TIME_TO_LIVE_EXCEEDED, message.code)
        // it quotes the echo as the gateway took it, the header and 8 bytes: the guest's third datagram, sequence 3
        assertEquals(28, message.payload.size)
        val quoted = Ipv4Datagram(message.payload)
        assertEquals(1, quoted.timeToLive)
        assertEquals(3, quoted.identification)
        assertEquals("c0a80702", quoted.destinationAddress.hex)
        assertEquals("00070003", message.payload[24 until 28].hex)
        a.drain()
        b.drain()
        c.drain()
        large.drain()
        snug.drain()
        for (stack in s_[a, b, c].view) assertTrue(stack.supervisor.isCompleted)
    }

    @Test
    fun aDrainWhileFramesAreInFlightJoinsEverythingAndRefusesWhatComesAfter() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val ping = async { guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, hex("6b61397121"), 10.seconds) }
        // at 12 ms the next hop is resolved and the echo is on the pair, to arrive at 15
        delay(12.milliseconds)
        assertEquals(_l["0 $ARP_REQUEST", "1 $ARP_REPLY", "0 $ICMP_ECHO"], frames)
        guest.drain()
        gateway.drain()
        assertEquals(12L, currentTime)
        pair.drain()
        // the pair waited for the frame in flight, which found its end given up
        assertEquals(15L, currentTime)
        assertEquals(1L, pair.discards)
        assertNull(ping.await())
        val supervisors = s_[
            guest.supervisor, guest.icmp.supervisor, guest.ip.supervisor, guest.en0.supervisor,
            gateway.supervisor, gateway.icmp.supervisor, gateway.ip.supervisor, gateway.en0.supervisor, pair.supervisor,
        ]
        for (supervisor in supervisors.view) assertTrue(supervisor.isCompleted)
        for (worker in s_[guest.icmp.worker, guest.ip.worker, guest.en0.receiver, guest.en0.resolver, pair.carriers.a, pair.carriers.b].view)
            assertTrue(worker.isCompleted && !worker.isCancelled)
        assertFailsWith<ClosedSendChannelException> { guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 2, emptySeries(), 1.seconds) }
        assertFalse(guest.ip.output.trySend(IpSend(0, GATEWAY.inAddr, Ipv4Datagram.ICMP, 64, emptySeries())).isSuccess)
        assertFalse(guest.en0.output.trySend(GATEWAY.inAddr j emptySeries()).isSuccess)
        assertFalse(pair.ends.a.tx.trySend(hex(ICMP_ECHO)).isSuccess)
        assertTrue(coroutineContext.job.children.none { it.isActive }, "left running: ${coroutineContext.job.children.toList()}")
    }

    @Test
    fun anInterfaceThatIsRefusedLeavesNothingOpened() = runTest {
        val good = LinkPair.open(this, GUEST_STATION j GATEWAY_STATION)
        val small = LinkPair.open(this, station("02:00:00:00:00:b2") j station("02:00:00:00:00:0c"), mtu = 60)
        val before = coroutineContext.job.children.count()
        val refused = assertFailsWith<IllegalArgumentException> {
            Nos.open(this, testTimeSource, s_["en0" j (good.ends.a j GUEST_PREFIX), "en1" j (small.ends.a j prefix("192.168.7.1/30"))])
        }
        assertEquals("an MTU of 60: RFC 791 has every module take 68 bytes unfragmented", refused.message)
        assertEquals(before, coroutineContext.job.children.count())
        // and the link of the interface that was not refused is still there to be opened on
        val guest = stack(good.ends.a, GUEST_PREFIX)
        guest.drain()
        good.drain()
        small.drain()
    }

    @Test
    fun whenTheStacksParentFailsAnEchoThatWaitsIsCancelledWithItAndALaterOneIsRefused() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val host = Job(coroutineContext.job)
        val guest = Nos.open(CoroutineScope(coroutineContext + host), testTimeSource, s_["en0" j (pair.ends.a j GUEST_PREFIX)])
        // asked from a coroutine that is not the stack's
        val waiting = async { runCatching { guest.icmp.echo(ipv4("10.0.2.99"), 0x4e4f, 1, emptySeries(), 10.seconds) } }
        delay(500.milliseconds)
        assertEquals(1, guest.icmp.waits.size)
        host.cancel()
        assertTrue(waiting.await().exceptionOrNull() is CancellationException)
        host.join()
        assertEquals(500L, currentTime)
        for (worker in s_[guest.icmp.worker, guest.ip.worker, guest.en0.receiver, guest.en0.resolver].view) assertTrue(worker.isCancelled)
        // nothing is admitted that nobody will read
        assertTrue(guest.icmp.echoes.isClosedForSend && guest.icmp.errors.isClosedForSend && guest.icmp.input.isClosedForSend)
        assertTrue(guest.ip.output.isClosedForSend && guest.ip.input.isClosedForSend)
        assertTrue(guest.en0.output.isClosedForSend && guest.en0.arp.isClosedForSend)
        assertFailsWith<ClosedSendChannelException> { guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 2, emptySeries(), 1.seconds) }
        pair.drain()
    }
}
