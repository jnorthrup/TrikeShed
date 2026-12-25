package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * TCP through the pair: the guest at end 0 and the gateway at end 1, both stacks, or one stack and the test playing the
 * other end. Every test checks that no segment on the pair exceeds the MSS its receiver named.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalAtomicApi::class)
class TcpElementTest {
    /**
     * Each frame is a literal; each is also printed, one "k3b-handshake end hex" line each, so that the run's own bytes
     * can be handed to a decoder that is not ours.
     */
    @Test
    fun aHandshakeFiveBytesEachWayAndACloseAreTheseFrames() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        assertNull(gateway.tcp.listen(4000))
        val server = async {
            val connection = listener.receive()
            val got = connection.received.receive()
            connection.send.send(hex("6e6f732121"))
            assertTrue(connection.received.receiveCatching().isClosed)
            connection.close()
            got.hex
        }
        // the ARP exchange, then SYN at 10, SYN-ACK at 15, ESTABLISHED at 20
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        assertEquals(20L, currentTime)
        assertEquals("10.0.2.15:1024", connection.local.text)
        assertEquals("10.0.2.2:4000", connection.remote.text)
        connection.send.send(hex("6b61397121"))
        assertEquals("6e6f732121", connection.received.receive().hex)
        connection.close()
        assertTrue(connection.received.receiveCatching().isClosed)
        assertEquals("6b61397121", server.await())
        assertEquals(TcpState.TIME_WAIT, connection.status()!!.state)
        delay(10.milliseconds)
        assertEquals(
            _l[
                "0 $ARP_REQUEST", "1 $ARP_REPLY", "0 $TCP_SYN_OUT", "1 $TCP_SYN_ACK", "0 $TCP_HANDSHAKE_ACK", "0 $TCP_GUEST_DATA",
                "1 $TCP_GATEWAY_ACK", "1 $TCP_GATEWAY_DATA", "0 $TCP_GUEST_ACK", "0 $TCP_GUEST_FIN", "1 $TCP_GATEWAY_FIN_ACK",
                "1 $TCP_GATEWAY_FIN", "0 $TCP_GUEST_LAST_ACK",
            ],
            frames,
        )
        for (frame in frames) println("k3b-handshake $frame")
        assertWithinMss(frames)
        assertEquals(1L, guest.tcp.tcpActiveOpens.load())
        assertEquals(1L, gateway.tcp.tcpPassiveOpens.load())
        assertEquals(6L, guest.tcp.tcpOutSegs.load())
        assertEquals(5L, gateway.tcp.tcpOutSegs.load())
        assertEquals(5L, guest.tcp.tcpInSegs.load())
        assertEquals(6L, gateway.tcp.tcpInSegs.load())
        assertEquals(0L, guest.tcp.tcpRetransSegs.load() + gateway.tcp.tcpRetransSegs.load())
        // the gateway's connection is gone; its listener is left
        assertEquals(1, gateway.tcp.table.size)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aCloseFromTheOpenerLeavesItInTimeWaitFor60SecondsAndThenTheConnectionIsGone() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val server = async {
            val connection = listener.receive()
            assertTrue(connection.received.receiveCatching().isClosed)
            connection.close()
            connection
        }
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        connection.close()
        // FIN at 20, its ACK and the gateway's FIN at 25, TIME-WAIT at 30
        assertTrue(connection.received.receiveCatching().isClosed)
        assertEquals(30L, currentTime)
        assertEquals(TcpState.TIME_WAIT, connection.status()!!.state)
        // the gateway's LAST-ACK has the guest's ACK at 35
        delay(10.milliseconds)
        assertNull(server.await().status())
        delay(60.seconds - 11.milliseconds)
        assertEquals(TcpState.TIME_WAIT, connection.status()!!.state)
        assertEquals(1, guest.tcp.table.size)
        delay(2.milliseconds)
        assertNull(connection.status())
        assertEquals(0, guest.tcp.table.size)
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aCloseFromTheListenerLeavesTheListenerInTimeWaitAndTheOpenerClosedAfterLastAck() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val accepted = listener.receive()
        delay(10.milliseconds)
        accepted.close()
        // the gateway's FIN at 30 ends what the guest receives at 35
        assertTrue(connection.received.receiveCatching().isClosed)
        assertEquals(TcpState.CLOSE_WAIT, connection.status()!!.state)
        connection.close()
        delay(1.milliseconds)
        assertEquals(TcpState.LAST_ACK, connection.status()!!.state)
        delay(10.milliseconds)
        assertNull(connection.status())
        assertEquals(TcpState.TIME_WAIT, accepted.status()!!.state)
        assertTrue(accepted.received.receiveCatching().isClosed)
        assertEquals(0L, guest.tcp.tcpEstabResets.load() + gateway.tcp.tcpEstabResets.load())
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun bothEndsClosingAtOnceGoThroughClosingToTimeWait() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val accepted = listener.receive()
        delay(10.milliseconds)
        // both FINs at 30, each to an end in FIN-WAIT-1 at 35
        connection.close()
        accepted.close()
        delay(6.milliseconds)
        assertEquals(TcpState.CLOSING, connection.status()!!.state)
        assertEquals(TcpState.CLOSING, accepted.status()!!.state)
        delay(5.milliseconds)
        assertEquals(TcpState.TIME_WAIT, connection.status()!!.state)
        assertEquals(TcpState.TIME_WAIT, accepted.status()!!.state)
        val fins = frames.filter { segmentOf(it)?.control?.and(TcpSegment.FIN) == TcpSegment.FIN }
        assertEquals(2, fins.size)
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /**
     * RFC 9293 3.5 Figure 7: SYNs that cross, each answered by a SYN,ACK, whose arrival at 15 makes each end ESTABLISHED:
     * its sequence is old, the SYN having come already, but its ACK is good (Appendix A.2). Each is answered by an ACK.
     */
    @Test
    fun aSimultaneousOpenEstablishesBothEnds() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val fromGuest = async { guest.tcp.connect(endpoint("10.0.2.2:5000"), 6000) }
        val fromGateway = async { gateway.tcp.connect(endpoint("10.0.2.15:6000"), 5000) }
        val a = fromGuest.await()
        val b = fromGateway.await()
        assertEquals(15L, currentTime)
        delay(5.milliseconds)
        assertEquals(TcpState.ESTABLISHED, a.status()!!.state)
        assertEquals(TcpState.ESTABLISHED, b.status()!!.state)
        val handshake = frames.mapNotNull { frame -> segmentOf(frame)?.let { "${frame.end} ${it.control}" } }
        // each end's SYN (2), SYN,ACK (18) and ACK (16)
        assertEquals(_l["0 16", "0 18", "0 2", "1 16", "1 18", "1 2"], handshake.sorted())
        a.send.send(hex("6b6139"))
        b.send.send(hex("6e6f73"))
        assertEquals("6e6f73", a.received.receive().hex)
        assertEquals("6b6139", b.received.receive().hex)
        for (host in s_[guest, gateway].view) {
            assertEquals(1L, host.tcp.tcpActiveOpens.load())
            assertEquals(0L, host.tcp.tcpPassiveOpens.load())
        }
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun anOpenToAPortNobodyListensOnIsRefused() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val refused = assertFailsWith<TcpError> { guest.tcp.connect(endpoint("10.0.2.2:4001"), 1024) }
        assertEquals(TcpError.CONNECTION_REFUSED, refused.message)
        assertEquals(20L, currentTime)
        val reset = segmentOf(frames.last())!!
        assertEquals(TcpSegment.RST or TcpSegment.ACK, reset.control)
        assertEquals(0, reset.sequenceNumber)
        assertEquals(GUEST_ISS + 1, reset.acknowledgmentNumber)
        assertEquals(1L, gateway.tcp.tcpOutRsts.load())
        assertEquals(1L, guest.tcp.tcpAttemptFails.load())
        delay(1.milliseconds)
        assertEquals(0, guest.tcp.table.size)
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /** RFC 9293 3.10.7.1: a RST draws nothing; a segment without an ACK a RST,ACK at 0; one with an ACK a RST at its number. */
    @Test
    fun aSegmentForNoConnectionDrawsTheResetOfItsCase() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        pair.ends.b.tx.send(hex(GATEWAY_ARP_REQUEST))
        delay(10.milliseconds)
        for (frame in s_[TCP_RST_IN, TCP_SYN_IN, TCP_ACK_IN].view) pair.ends.b.tx.send(hex(frame))
        delay(10.milliseconds)
        assertEquals(
            _l[
                "1 $GATEWAY_ARP_REQUEST", "0 $GUEST_ARP_REPLY", "1 $TCP_RST_IN", "1 $TCP_SYN_IN", "1 $TCP_ACK_IN",
                "0 $TCP_RST_ACK_OUT", "0 $TCP_RST_OUT",
            ],
            frames,
        )
        assertEquals(3L, guest.tcp.tcpInSegs.load())
        assertEquals(2L, guest.tcp.tcpOutRsts.load())
        guest.drain()
        pair.drain()
    }

    @Test
    fun aResetInTheWindowEndsTheConnectionAndOneOutsideItDoesNot() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        // the guest's window runs from the gateway's ISS + 1 for 65535
        val edge = GATEWAY_ISS + 1 + 65535
        pair.ends.b.tx.send(tcpFrame(GATEWAY, GUEST, 4000, 1024, edge, 0, TcpSegment.RST, 0))
        delay(10.milliseconds)
        assertEquals(TcpState.ESTABLISHED, connection.status()!!.state)
        pair.ends.b.tx.send(tcpFrame(GATEWAY, GUEST, 4000, 1024, edge - 1, 0, TcpSegment.RST, 0))
        delay(10.milliseconds)
        assertNull(connection.status())
        val reset = assertFailsWith<TcpError> { connection.received.receive() }
        assertEquals(TcpError.CONNECTION_RESET, reset.message)
        assertFailsWith<TcpError> { connection.send.send(hex("00")) }
        assertEquals(1L, guest.tcp.tcpEstabResets.load())
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aSynNamesTheMtuLess40AndNoSegmentExceedsIt() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames, mtu = 576)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val accepted = listener.receive()
        connection.send.send(pattern(2000))
        connection.close()
        assertTrue(accepted.readAll().contentEquals(pattern(2000).toArray()))
        val syns = frames.mapNotNull { segmentOf(it) }.filter { it.control and TcpSegment.SYN != 0 }
        assertEquals(_l[536, 536], syns.map { it.maximumSegmentSize })
        // RFC 5681's initial window for an MSS of 536 is four segments
        val sizes = frames.filter { it.end == 0 }.mapNotNull { segmentOf(it)?.payload?.size }.filter { it > 0 }
        assertEquals(_l[536, 536, 536, 392], sizes)
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aPeerWhoseSynNamesNoMssIsSentAtMost536() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val listener = guest.tcp.listen(4000)!!
        pair.ends.b.tx.send(hex(GATEWAY_ARP_REQUEST))
        delay(10.milliseconds)
        pair.ends.b.tx.send(tcpFrame(GATEWAY, GUEST, 5000, 4000, 1000, 0, TcpSegment.SYN, 65535))
        val accepted = listener.receive()
        delay(10.milliseconds)
        pair.ends.b.tx.send(tcpFrame(GATEWAY, GUEST, 5000, 4000, 1001, GUEST_ISS + 1, TcpSegment.ACK, 65535))
        delay(10.milliseconds)
        assertEquals(TcpState.ESTABLISHED, accepted.status()!!.state)
        accepted.send.send(pattern(2000))
        delay(10.milliseconds)
        val sizes = frames.filter { it.end == 0 }.mapNotNull { segmentOf(it)?.payload?.size }.filter { it > 0 }
        assertEquals(_l[536, 536, 536, 392], sizes)
        assertEquals(1460, segmentOf(frames.first { it.end == 0 && segmentOf(it) != null })!!.maximumSegmentSize)
        assertWithinMss(frames)
        guest.drain()
        pair.drain()
    }

    @Test
    fun theEchoServiceSendsBackWhatItReceivesUntilThePeerCloses() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val echo = TcpEchoService.open(this, gateway.tcp)!!
        assertNull(TcpEchoService.open(this, gateway.tcp))
        // no port given: the first SourcePorts has for the guest's address
        val connection = guest.tcp.connect(endpoint("10.0.2.2:7"))
        assertEquals(guest.tcp.sourcePorts.range.first, connection.local.b)
        connection.send.send(hex(ECHO_DATA))
        assertEquals(ECHO_DATA, connection.received.receive().hex)
        connection.close()
        assertTrue(connection.received.receiveCatching().isClosed)
        echo.drain()
        assertTrue(echo.supervisor.isCompleted)
        assertTrue(echo.worker.isCompleted && !echo.worker.isCancelled)
        assertFalse(gateway.tcp.unlisten(7))
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aListenerWhoseChannelIsFullDropsTheSynAndCountsIt() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000, backlog = 1)!!
        val first = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        // the listener holds the first; the second's SYN at 20 and again at 1020 find no room
        val second = async { guest.tcp.connect(endpoint("10.0.2.2:4000"), 1025) }
        delay(1500.milliseconds)
        assertEquals(2L, gateway.tcp.tcpListenDrops.load())
        assertEquals(1024, listener.receive().remote.b)
        // the SYN sent again at 3020 is taken
        val connected = second.await()
        assertEquals(3030L, currentTime)
        assertEquals(1025, listener.receive().remote.b)
        assertEquals(TcpState.ESTABLISHED, first.status()!!.state)
        assertEquals(TcpState.ESTABLISHED, connected.status()!!.state)
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /** The guest's TCP closes both with a FIN; the gateway's user closes on the end of what it receives; TIME-WAIT is cut at the linger. */
    @Test
    fun aDrainWithConnectionsOpenClosesEachWithAFinAndJoinsEverything() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connections = s_[guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024), guest.tcp.connect(endpoint("10.0.2.2:4000"), 1025)]
        for (n in 0 until 2) {
            val accepted = listener.receive()
            launch {
                assertTrue(accepted.received.receiveCatching().isClosed)
                accepted.close()
            }
        }
        val start = currentTime
        guest.drain()
        assertEquals(30_000L, currentTime - start)
        for (connection in connections.view) {
            assertTrue(connection.received.receiveCatching().isClosed)
            assertNull(connection.status())
        }
        assertFailsWith<ClosedSendChannelException> { guest.tcp.connect(endpoint("10.0.2.2:4000")) }
        assertTrue(guest.tcp.supervisor.isCompleted)
        assertTrue(guest.tcp.worker.isCompleted && !guest.tcp.worker.isCancelled)
        assertEquals(2, frames.count { it.end == 0 && segmentOf(it)?.control?.and(TcpSegment.FIN) == TcpSegment.FIN })
        gateway.drain()
        pair.drain()
        assertWithinMss(frames)
        assertTrue(coroutineContext.job.children.none { it.isActive }, "left running: ${coroutineContext.job.children.toList()}")
    }

    @Test
    fun aDrainMidTransferSendsWhatWasTakenThenAFin() = runTest(timeout = 5.minutes) {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val data = pattern(256 * 1024)
        var sent = 0
        val writer = launch {
            try {
                while (sent < data.size) {
                    connection.send.send(data[sent until sent + 4096])
                    sent += 4096
                }
            } catch (drained: ClosedSendChannelException) {
            }
        }
        val reader = async { listener.receive().readAll() }
        delay(40.milliseconds)
        guest.drain()
        writer.join()
        val received = reader.await()
        assertTrue(sent in 1 until data.size, "sent $sent")
        assertTrue(received.contentEquals(data[0 until sent].toArray()))
        gateway.drain()
        pair.drain()
        assertWithinMss(frames)
        assertTrue(coroutineContext.job.children.none { it.isActive }, "left running: ${coroutineContext.job.children.toList()}")
    }

    @Test
    fun aDrainWithAPeerThatNeverAnswersEndsAtTheLinger() = runTest {
        val frames = mutableListOf<String>()
        var cut = false
        val pair = tcpWire(frames) { _, _ -> if (cut) emptySeries() else s_[HOP] }
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        delay(10.milliseconds)
        cut = true
        val start = currentTime
        guest.drain()
        assertEquals(30_000L, currentTime - start)
        val aborted = assertFailsWith<TcpError> { connection.received.receive() }
        assertEquals(TcpError.CONNECTION_RESET, aborted.message)
        // the FIN, sent again at each timeout, and then the abort's RST
        val last = segmentOf(frames.last())!!
        assertEquals(TcpSegment.RST, last.control)
        gateway.drain()
        pair.drain()
        assertWithinMss(frames)
        assertTrue(coroutineContext.job.children.none { it.isActive }, "left running: ${coroutineContext.job.children.toList()}")
    }
}
