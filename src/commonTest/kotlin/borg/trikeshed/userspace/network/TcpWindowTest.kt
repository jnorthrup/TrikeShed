package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The windows: the receive window a user who does not read closes, resequencing, the sequence space's wrap, and the long runs. */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalAtomicApi::class)
class TcpWindowTest {
    @Test
    fun aUserWhoDoesNotReadClosesTheWindowAndTheSenderProbesWithOneByteUntilItOpens() = runTest(timeout = 5.minutes) {
        val frames = mutableListOf<String>()
        val times = mutableListOf<Long>()
        val pair = tcpWire(frames, times)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val accepted = listener.receive()
        val data = pattern(100_000, 3)
        connection.send.send(data)
        connection.close()
        delay(30.seconds)
        // the receive buffer, 65535, is full and the user has taken none of it
        assertEquals(0, accepted.status()!!.rcvWnd)
        val probes = frames.indices.filter { frames[it].end == 0 && segmentOf(frames[it])?.payload?.size == 1 } α { times[it] }
        assertTrue(probes.size >= 3, "probes at ${probes.toList()}")
        // each sent again after twice the time of the last, the timer backed off
        for (at in 2 until probes.size) assertEquals(2 * (probes[at - 1] - probes[at - 2]), probes[at] - probes[at - 1])
        val received = accepted.readAll()
        assertTrue(received.contentEquals(data.toArray()))
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /**
     * The test plays 10.0.2.2:5000 and sends 28 bytes, beginning at sequence 1001, in pieces: out of order, again, and
     * overlapping. The guest acknowledges each piece at once.
     */
    @Test
    fun segmentsOutOfOrderAreKeptAndTheAckJumpsWhenTheHoleFillsAndRepeatsAreTrimmed() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val listener = guest.tcp.listen(4000)!!
        pair.ends.b.tx.send(hex(GATEWAY_ARP_REQUEST))
        delay(10.milliseconds)
        pair.ends.b.tx.send(tcpFrame(GATEWAY, GUEST, 5000, 4000, 1000, 0, TcpSegment.SYN, 65535, maximumSegmentSize = 1460))
        val accepted = listener.receive()
        delay(10.milliseconds)
        pair.ends.b.tx.send(tcpFrame(GATEWAY, GUEST, 5000, 4000, 1001, GUEST_ISS + 1, TcpSegment.ACK, 65535))
        val reader = async { accepted.readAll() }
        val text = "abcdefghijklmnopqrstuvwxyz01".encodeToByteArray().toSeries()
        val pieces = s_[5 until 10, 10 until 15, 0 until 5, 0 until 5, 12 until 20, 24 until 28, 18 until 26]
        for (piece in pieces.view) {
            delay(10.milliseconds)
            pair.ends.b.tx.send(
                tcpFrame(GATEWAY, GUEST, 5000, 4000, 1001 + piece.first, GUEST_ISS + 1, TcpSegment.PSH or TcpSegment.ACK, 65535, text[piece]),
            )
        }
        delay(10.milliseconds)
        pair.ends.b.tx.send(tcpFrame(GATEWAY, GUEST, 5000, 4000, 1029, GUEST_ISS + 1, TcpSegment.FIN or TcpSegment.ACK, 65535))
        assertTrue(reader.await().contentEquals(text.toArray()))
        delay(10.milliseconds)
        val acks = frames.filter { it.end == 0 }.mapNotNull { segmentOf(it) }.filter { it.control and TcpSegment.SYN == 0 }
        // held out of order, held, the hole filled; a repeat; trimmed to what is new; held; the hole filled through what was held; the FIN
        assertEquals(_l[0, 0, 15, 15, 20, 20, 28, 29], acks.map { it.acknowledgmentNumber - 1001 })
        assertWithinMss(frames)
        guest.drain()
        pair.drain()
    }

    @Test
    fun aMebibyteCrossesTheWrapOfTheSequenceSpace() = runTest(timeout = 5.minutes) {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val iss = 0xfffffff0.toInt()
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, iss)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, iss)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val reader = async { listener.receive().readAll() }
        val data = pattern(1 shl 20, 5)
        connection.send.send(data)
        connection.close()
        assertTrue(reader.await().contentEquals(data.toArray()))
        val sequences = frames.filter { it.end == 0 }.mapNotNull { segmentOf(it) }.filter { it.payload.size > 0 }.map { it.sequenceNumber }
        assertEquals(iss + 1, sequences.first())
        assertTrue(sequences.any { it in 0 until (1 shl 21) }, "no segment past the wrap")
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /**
     * Each end sends 1 MiB and reads the other's at once, over a pair that loses 5 percent of the frames, duplicates 2
     * percent a millisecond apart, and delays each by 5 to 9 ms, so that frames overtake each other; seeded, so a failure
     * repeats. What it took is printed ("k3b-lossy"), and so is every frame ("k3b-lossy-frame end hex").
     */
    @Test
    fun aMebibyteEachWayAtOnceOverALossyPairArrivesWhole() = runTest(timeout = 10.minutes) {
        val frames = mutableListOf<String>()
        val random = Random(9293)
        var lost = 0
        var duplicated = 0
        val pair = tcpWire(frames) { _, _ ->
            val chance = random.nextDouble()
            val delay = HOP + random.nextInt(5).milliseconds
            when {
                chance < 0.05 -> {
                    lost++
                    emptySeries()
                }
                chance < 0.07 -> {
                    duplicated++
                    s_[delay, delay + 1.milliseconds]
                }
                else -> s_[delay]
            }
        }
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val accepted = listener.receive()
        val start = currentTime
        val toGateway = pattern(1 shl 20, 1)
        val toGuest = pattern(1 shl 20, 2)
        launch {
            connection.send.send(toGateway)
            connection.close()
        }
        launch {
            accepted.send.send(toGuest)
            accepted.close()
        }
        val atGuest = async { connection.readAll() }
        val atGateway = async { accepted.readAll() }
        assertTrue(atGateway.await().contentEquals(toGateway.toArray()))
        assertTrue(atGuest.await().contentEquals(toGuest.toArray()))
        println(
            "k3b-lossy ${currentTime - start} ms after the handshake (${start} ms); ${frames.size} frames, $lost lost, $duplicated duplicated; " +
                "retransmitted: guest ${guest.tcp.tcpRetransSegs.load()} of ${guest.tcp.tcpOutSegs.load() + guest.tcp.tcpRetransSegs.load()} segments, " +
                "gateway ${gateway.tcp.tcpRetransSegs.load()} of ${gateway.tcp.tcpOutSegs.load() + gateway.tcp.tcpRetransSegs.load()}",
        )
        for (frame in frames) println("k3b-lossy-frame $frame")
        assertTrue(guest.tcp.tcpRetransSegs.load() > 0 && gateway.tcp.tcpRetransSegs.load() > 0)
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }
}
