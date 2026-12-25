package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The initial sequence of the peer a test plays. */
const val PLAYED_ISS: SequenceNumber = 1000

/**
 * The guest's stack at end 0 of a pair whose end 1 the test plays as 10.0.2.2, with frames it builds; the guest has
 * the played station in its ARP cache, from the played end's request.
 */
class Played(val frames: MutableList<String>, val times: MutableList<Long>, val pair: LinkPair, val guest: Nos) {
    /** The TCP segments the guest sent to the played [port], from the [from]-th frame on. */
    fun sent(from: Int, port: Port): List<TcpSegment> =
        (from until frames.size).filter { frames[it].end == 0 }.mapNotNull { segmentOf(frames[it]) }.filter { it.destinationPort == port }

    /** A segment from the played [port] to the guest's [guestPort]. */
    suspend fun peer(
        port: Port, guestPort: Port, seq: SequenceNumber, ack: SequenceNumber, control: Int, window: Int = 65535,
        data: Series<Byte> = emptySeries(), mss: Int? = null,
    ) = pair.ends.b.tx.send(tcpFrame(GATEWAY, GUEST, port, guestPort, seq, ack, control, window, data, maximumSegmentSize = mss))
}

@OptIn(ExperimentalCoroutinesApi::class)
suspend fun TestScope.played(): Played {
    val frames = mutableListOf<String>()
    val times = mutableListOf<Long>()
    val pair = tcpWire(frames, times)
    val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
    pair.ends.b.tx.send(hex(GATEWAY_ARP_REQUEST))
    delay(10.milliseconds)
    return Played(frames, times, pair, guest)
}

/** The guest opens [guestPort] to the played [port], which answers with SYN,ACK from [PLAYED_ISS]: the connection, ESTABLISHED. */
suspend fun TestScope.established(p: Played, guestPort: Port, port: Port, window: Int = 65535): TcpConnection {
    val opening = async { p.guest.tcp.connect(endpoint("10.0.2.2:$port"), guestPort) }
    delay(10.milliseconds)
    p.peer(port, guestPort, PLAYED_ISS, GUEST_ISS + 1, TcpSegment.SYN or TcpSegment.ACK, window, mss = 1460)
    val connection = opening.await()
    delay(10.milliseconds)
    return connection
}

/** What a connection's user reads, as it comes, and how its reading ended: "end", or the error's words. */
class Reader(scope: CoroutineScope, val connection: TcpConnection) {
    val chunks = mutableListOf<Series<Byte>>()
    var end: String? = null
    val job: Job = scope.launch {
        end = try {
            for (data in connection.received) chunks += data
            "end"
        } catch (ended: TcpError) {
            ended.message
        }
    }
    val bytes: ByteArray get() = combine(chunks.toSeries()).toArray()
    val text: String get() = bytes.decodeToString()
}

fun text(s: String): Series<Byte> = s.encodeToByteArray().toSeries()

/**
 * The guest sends [n] bytes to the gateway's echo service over a pair whose frames arrive as [arrival] says, reads
 * what comes back and closes: whether it came back whole, and what the run took.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalAtomicApi::class)
suspend fun TestScope.echoed(n: Int, arrival: (end: Int, frame: Series<Byte>) -> Series<Duration>): Join<Boolean, String> {
    val frames = mutableListOf<String>()
    val pair = tcpWire(frames, arrival = arrival)
    val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
    val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
    val echo = TcpEchoService.open(this, gateway.tcp)!!
    val start = currentTime
    val data = pattern(n, 11)
    val outcome = runCatching {
        val connection = guest.tcp.connect(endpoint("10.0.2.2:7"), 1024)
        val writer = launch {
            try {
                connection.send.send(data)
                connection.close()
            } catch (ended: TcpError) {
            } catch (ended: ClosedSendChannelException) {
            }
        }
        val back = connection.readAll()
        writer.join()
        back
    }
    val took = currentTime - start
    val whole = outcome.getOrNull()?.contentEquals(data.toArray()) == true
    val summary = "${outcome.exceptionOrNull()?.let { "failed: ${it.message}" } ?: "${outcome.getOrNull()!!.size} of $n bytes back"} " +
        "in $took ms; ${frames.size} frames; retransmitted: guest ${guest.tcp.tcpRetransSegs.load()}, gateway ${gateway.tcp.tcpRetransSegs.load()}"
    guest.drain()
    gateway.drain()
    echo.drain()
    pair.drain()
    return whole j summary
}

/**
 * TCP against a peer that misbehaves, played by hand, and over links that lose, reorder, delay and duplicate; each
 * test aimed at a law of CONTRACT.md section 3 or RFC 9293.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalAtomicApi::class)
class TcpAdversaryTest {
    /** RFC 9293 3.9.1.1 (MUST-46): a local OPEN for an invalid remote address, a broadcast or multicast one, is an error. */
    @Test
    fun anOpenForABroadcastOrMulticastAddressIsRefusedAndSendsNoSyn() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        guest.ip.routeAdd(prefix("0.0.0.0/0"), guest.en0, ipv4("10.0.2.2"))
        pair.ends.b.tx.send(hex(GATEWAY_ARP_REQUEST))
        delay(10.milliseconds)
        val remotes = s_["10.0.2.255:4000", "255.255.255.255:4000", "224.0.0.1:4000"]
        val opens = mutableListOf<Deferred<Result<TcpConnection>>>()
        for ((n, remote) in remotes.view.withIndex()) opens += async { runCatching { guest.tcp.connect(endpoint(remote), 1024 + n) } }
        delay(100.milliseconds)
        val pending = remotes.view.filterIndexed { n, _ -> !opens[n].isCompleted }
        val syns = frames.filter { it.end == 0 && segmentOf(it)?.let { s -> s.control and TcpSegment.SYN != 0 } == true }
            .map { "to station ${it.substring(2, 14)} for ${inet_ntop(hex(it.substring(2 + 60, 2 + 68)).toArray())}" }
        guest.drain()
        pair.drain()
        for (open in opens) open.await()
        assertTrue(pending.isEmpty() && syns.isEmpty(), "OPENs still waiting after 100 ms: $pending; SYNs sent for them: $syns")
    }

    /**
     * RFC 9293 3.9.2.3 (MUST-63, from RFC 1122 4.2.3.10): a SYN whose source is not one host's address, here a
     * multicast, the unspecified and a class E one, is ignored; it makes no connection and draws no segment.
     */
    @Test
    fun aSynFromAMulticastUnspecifiedOrClassESourceMakesNoConnectionAndDrawsNoSegment() = runTest {
        val p = played()
        p.guest.ip.routeAdd(prefix("0.0.0.0/0"), p.guest.en0, ipv4("10.0.2.2"))
        val listener = p.guest.tcp.listen(4000)!!
        val mark = p.frames.size
        for (source in s_["224.0.0.1", "0.0.0.0", "240.0.0.1"].view) {
            val address = ipv4(source).toSeries()
            val segment = tcpSegment(address, GUEST, 5000, 4000, PLAYED_ISS, 0, TcpSegment.SYN, 65535, emptySeries(), 1460)
            p.pair.ends.b.tx.send(ethernetFrame(GUEST_MAC, GATEWAY_MAC, EthernetFrame.IPV4, ipv4Datagram(address, GUEST, Ipv4Datagram.TCP, 0x0300, segment)).toArray().toSeries())
        }
        delay(100.milliseconds)
        val handed = mutableListOf<String>()
        while (true) handed += (listener.tryReceive().getOrNull() ?: break).remote.text
        val answered = p.sent(mark, 5000).map { "control ${it.control} ack ${it.acknowledgmentNumber - PLAYED_ISS}" }
        p.guest.drain()
        p.pair.drain()
        assertTrue(handed.isEmpty() && answered.isEmpty(), "connections handed to the listener: $handed; segments sent to them: $answered")
    }

    /**
     * RFC 1122 4.2.2.13 (RFC 9293 3.10.5): data that reaches a connection whose user will read no more is lost, and the
     * peer is to be told so by a RST, not left believing it was delivered. The guest's user cancels its received
     * channel; the gateway then sends 4 bytes.
     */
    @Test
    fun aUserThatCancelsWhatItReceivesLeavesItsPeerEstablishedWithNeitherResetNorFin() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val accepted = listener.receive()
        delay(10.milliseconds)
        connection.received.cancel()
        val mark = frames.size
        accepted.send.send(hex("6e6f7321"))
        delay(10.minutes)
        val told = (mark until frames.size).filter { frames[it].end == 0 }.mapNotNull { segmentOf(frames[it]) }
        val ending = told.filter { it.control and (TcpSegment.RST or TcpSegment.FIN) != 0 }
        val peer = accepted.status()
        val own = connection.status()
        val story = "the guest sent ${told.map { "control ${it.control} ack ${it.acknowledgmentNumber - GATEWAY_ISS}" }}; 10 minutes on, the " +
            "gateway's connection is ${peer?.state} with ${peer?.let { it.sndNxt - it.sndUna }} bytes unacknowledged, the guest's is ${own?.state ?: "gone"}, " +
            "guest table rows ${guest.tcp.table.size}"
        gateway.drain()
        guest.drain()
        pair.drain()
        assertTrue(ending.isNotEmpty() || peer == null, story)
    }

    /**
     * CONTRACT.md section 4, Drain: each connection is closed (FIN, bounded by a timeout) and everything is joined. The
     * echo service's drain, with one peer that keeps its connection open and idle, is given 10 minutes.
     */
    @Test
    fun anEchoServiceDrainEndsWhileItsPeerKeepsAConnectionOpen() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val echo = TcpEchoService.open(this, gateway.tcp)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:7"), 1024)
        connection.send.send(hex(ECHO_DATA))
        val back = connection.received.receive().hex
        val start = currentTime
        val drained = withTimeoutOrNull(10.minutes) { echo.drain() }
        val took = currentTime - start
        val fins = frames.count { it.end == 1 && segmentOf(it)?.control?.and(TcpSegment.FIN) == TcpSegment.FIN }
        guest.drain()
        echo.drain()
        gateway.drain()
        pair.drain()
        assertEquals(ECHO_DATA, back)
        assertTrue(drained != null, "the echo service's drain had not returned after $took ms; the service sent $fins FINs")
        assertEquals(0L, took, "an echo with nothing left to send back has nothing to wait for")
    }

    /**
     * The same drain when the peer takes nothing back: it sends 60 full segments and closes its window, so the echo waits
     * for room in its send buffer for ever. What is left after TCP's linger is given up.
     */
    @Test
    fun anEchoServiceDrainEndsWithinTheLingerThoughItsPeerTakesNothing() = runTest(timeout = 5.minutes) {
        val p = played()
        val echo = TcpEchoService.open(this, p.guest.tcp)!!
        p.peer(5000, 7, PLAYED_ISS, 0, TcpSegment.SYN, mss = 1460)
        delay(10.milliseconds)
        p.peer(5000, 7, PLAYED_ISS + 1, GUEST_ISS + 1, TcpSegment.ACK, window = 0)
        delay(10.milliseconds)
        val data = pattern(60 * 1460, 2)
        for (k in 0 until 60) {
            p.peer(5000, 7, PLAYED_ISS + 1 + 1460 * k, GUEST_ISS + 1, TcpSegment.PSH or TcpSegment.ACK, window = 0, data = data[1460 * k until 1460 * (k + 1)])
            if (k % 20 == 19) delay(10.milliseconds)
        }
        val start = currentTime
        val drained = withTimeoutOrNull(10.minutes) { echo.drain() }
        val took = currentTime - start
        p.guest.drain()
        p.pair.drain()
        assertTrue(drained != null, "the echo service's drain had not returned after $took ms")
        assertEquals(p.guest.tcp.linger.inWholeMilliseconds, took)
    }

    /**
     * RFC 9293 3.10.7.4 (MUST-58, MUST-59): segments queued together are all processed before any ACK is sent. The
     * played peer sends five segments of 10 bytes back to back, which reach the guest together.
     */
    @Test
    fun segmentsQueuedTogetherAreAllProcessedBeforeOneAcknowledgment() = runTest {
        val p = played()
        val listener = p.guest.tcp.listen(4000)!!
        p.peer(5000, 4000, PLAYED_ISS, 0, TcpSegment.SYN, mss = 1460)
        val accepted = listener.receive()
        delay(10.milliseconds)
        p.peer(5000, 4000, PLAYED_ISS + 1, GUEST_ISS + 1, TcpSegment.ACK)
        delay(10.milliseconds)
        val reader = Reader(this, accepted)
        val mark = p.frames.size
        val data = pattern(50, 1)
        for (k in 0 until 5) p.peer(5000, 4000, PLAYED_ISS + 1 + 10 * k, GUEST_ISS + 1, TcpSegment.PSH or TcpSegment.ACK, data = data[10 * k until 10 * k + 10])
        delay(20.milliseconds)
        val acks = p.sent(mark, 5000).map { it.acknowledgmentNumber - PLAYED_ISS - 1 }
        val read = reader.bytes.size
        p.guest.drain()
        p.pair.drain()
        reader.job.join()
        assertEquals(50, read)
        assertEquals(_l[50], acks, "the guest's ACKs, as bytes acknowledged")
    }

    /**
     * What is queued together is processed together, and then a full-sized segment draws an acknowledgment of its own, so
     * that none stretches over more (RFC 5681 4.2), and each segment above a gap a duplicate, which the sender's fast
     * retransmit counts: the played peer sends its first three, leaves out the fourth, and sends four more.
     */
    @Test
    fun fullSizedSegmentsQueuedTogetherEachDrawAnAcknowledgmentAndThoseAboveAGapADuplicateEach() = runTest {
        val p = played()
        val listener = p.guest.tcp.listen(4000)!!
        p.peer(5000, 4000, PLAYED_ISS, 0, TcpSegment.SYN, mss = 1460)
        val accepted = listener.receive()
        delay(10.milliseconds)
        p.peer(5000, 4000, PLAYED_ISS + 1, GUEST_ISS + 1, TcpSegment.ACK)
        delay(10.milliseconds)
        val reader = Reader(this, accepted)
        val mark = p.frames.size
        val data = pattern(8 * 1460, 1)
        for (k in s_[0, 1, 2, 4, 5, 6, 7].view)
            p.peer(5000, 4000, PLAYED_ISS + 1 + 1460 * k, GUEST_ISS + 1, TcpSegment.PSH or TcpSegment.ACK, data = data[1460 * k until 1460 * (k + 1)])
        delay(8.milliseconds)
        val sent = p.sent(mark, 5000)
        val edges = p.sent(0, 5000).map { it.acknowledgmentNumber + it.window }
        p.guest.drain()
        p.pair.drain()
        reader.job.join()
        assertEquals(_l[1, 2, 3, 3, 3, 3, 3], sent.take(7).map { (it.acknowledgmentNumber - PLAYED_ISS - 1) / 1460 }, "the guest's ACKs, as segments acknowledged")
        // whatever it acknowledges, none takes back what the one before it allowed (RFC 9293 3.8.6, SHLD-14)
        assertEquals(edges.sorted(), edges, "the right edges of the guest's window, from its SYN on")
    }

    /**
     * RFC 9293 3.10.7.4, fifth: a segment whose ACK acknowledges what was never sent is answered with an ACK and dropped;
     * so is one without the ACK bit. Each comes ahead of RCV.NXT with "XYZ", and then "abc" fills the hole before it.
     */
    @Test
    fun aSegmentWhoseAckIsAheadOrAbsentIsDroppedWithItsDataThoughItArrivesAheadOfRcvNxt() = runTest {
        val p = played()
        val seen = mutableListOf<String>()
        for ((k, case) in s_["ack ahead", "no ack"].view.withIndex()) {
            val connection = established(p, 4500 + k, 5500 + k)
            val reader = Reader(this, connection)
            if (k == 0) p.peer(5500, 4500, PLAYED_ISS + 4, GUEST_ISS + 1001, TcpSegment.PSH or TcpSegment.ACK, data = text("XYZ"))
            else p.peer(5501, 4501, PLAYED_ISS + 4, 0, TcpSegment.PSH, data = text("XYZ"))
            delay(10.milliseconds)
            p.peer(5500 + k, 4500 + k, PLAYED_ISS + 1, GUEST_ISS + 1, TcpSegment.PSH or TcpSegment.ACK, data = text("abc"))
            delay(10.milliseconds)
            val ack = p.sent(0, 5500 + k).last().acknowledgmentNumber - PLAYED_ISS - 1
            seen += "$case: read ${reader.text}, acknowledged $ack"
            reader.job.cancel()
        }
        p.guest.drain()
        p.pair.drain()
        assertEquals(_l["ack ahead: read abc, acknowledged 3", "no ack: read abc, acknowledged 3"], seen)
    }

    /**
     * RFC 9293 3.10.7.4: in SYN-RECEIVED an ACK of what was not sent draws a reset, but not that of a segment whose
     * sequence is old, which is answered with an ACK and dropped. The played peer's SYN comes again with such an ACK, and
     * then the ACK that completes the open.
     */
    @Test
    fun anOldSegmentWithABadAckInSynReceivedIsAnsweredAndDrawsNoReset() = runTest {
        val p = played()
        val listener = p.guest.tcp.listen(4000)!!
        p.peer(5000, 4000, PLAYED_ISS, 0, TcpSegment.SYN, mss = 1460)
        val accepted = listener.receive()
        delay(10.milliseconds)
        val mark = p.frames.size
        p.peer(5000, 4000, PLAYED_ISS, GUEST_ISS + 77, TcpSegment.SYN or TcpSegment.ACK)
        delay(10.milliseconds)
        val answer = p.sent(mark, 5000).map { it.control j it.acknowledgmentNumber - PLAYED_ISS }.map { (control, ack) -> "$control/$ack" }
        val before = accepted.status()?.state
        p.peer(5000, 4000, PLAYED_ISS + 1, GUEST_ISS + 1, TcpSegment.ACK)
        delay(10.milliseconds)
        val after = accepted.status()?.state
        p.guest.drain()
        p.pair.drain()
        assertEquals(_l["${TcpSegment.ACK}/1"], answer)
        assertEquals(TcpState.SYN_RECEIVED, before)
        assertEquals(TcpState.ESTABLISHED, after)
    }

    /**
     * RFC 6298 5.4 and RFC 9293 3.8.6 (MUST-34, SHLD-16): when the retransmission timer comes, the earliest
     * unacknowledged data is sent again, within the window, however the peer has shrunk it. The played peer moves its
     * right edge from 65535 to 1000 past SND.UNA; the guest's user then gives 5000 bytes, and the peer acknowledges none.
     */
    @Test
    fun aSegmentSentIntoAWindowLessThanASegmentIsSentAgainWhenItsTimerComes() = runTest {
        val p = played()
        val connection = established(p, 4600, 5600)
        p.peer(5600, 4600, PLAYED_ISS + 1, GUEST_ISS + 1, TcpSegment.ACK, window = 1000)
        delay(10.milliseconds)
        val mark = p.frames.size
        connection.send.send(pattern(5000, 3))
        delay(120.seconds)
        val data = (mark until p.frames.size).filter { p.frames[it].end == 0 && (segmentOf(p.frames[it])?.payload?.size ?: 0) > 0 }
            .map { "at ${p.times[it]} ms ${segmentOf(p.frames[it])!!.payload.size} bytes" }
        val status = connection.status()
        p.guest.drain()
        p.pair.drain()
        assertTrue(data.size > 1, "in 120 s the guest sent ${data} and no more; its timer has backed off ${status?.backoff} times, rto ${status?.rto} ms, ${status?.state}")
    }

    /**
     * RFC 9293 3.10.7.4: a RST is taken only when its sequence is in the window, in every state but SYN-SENT, where its
     * ACK must be acceptable. Outside it (70000 past RCV.NXT, and RCV.NXT - 1) it is ignored.
     */
    @Test
    fun aResetOutsideTheWindowIsIgnoredAndOneInsideItEndsTheConnectionInEveryState() = runTest {
        val p = played()
        val verdicts = mutableListOf<String>()
        val fin = TcpSegment.FIN or TcpSegment.ACK
        val states = s_["ESTABLISHED", "FIN_WAIT_1", "FIN_WAIT_2", "CLOSE_WAIT", "LAST_ACK", "CLOSING", "TIME_WAIT"]
        for ((k, name) in states.view.withIndex()) {
            val guestPort = 4700 + k
            val port = 5700 + k
            val connection = established(p, guestPort, port)
            suspend fun peer(seq: SequenceNumber, ack: SequenceNumber, control: Int) {
                p.peer(port, guestPort, seq, ack, control)
                delay(10.milliseconds)
            }
            suspend fun close() {
                connection.close()
                delay(10.milliseconds)
            }
            val rcvNxt = when (name) {
                "ESTABLISHED" -> PLAYED_ISS + 1
                "FIN_WAIT_1" -> {
                    close()
                    PLAYED_ISS + 1
                }
                "FIN_WAIT_2" -> {
                    close()
                    peer(PLAYED_ISS + 1, GUEST_ISS + 2, TcpSegment.ACK)
                    PLAYED_ISS + 1
                }
                "CLOSE_WAIT" -> {
                    peer(PLAYED_ISS + 1, GUEST_ISS + 1, fin)
                    PLAYED_ISS + 2
                }
                "LAST_ACK" -> {
                    peer(PLAYED_ISS + 1, GUEST_ISS + 1, fin)
                    close()
                    PLAYED_ISS + 2
                }
                "CLOSING" -> {
                    close()
                    peer(PLAYED_ISS + 1, GUEST_ISS + 1, fin)
                    PLAYED_ISS + 2
                }
                else -> {
                    close()
                    peer(PLAYED_ISS + 1, GUEST_ISS + 2, fin)
                    PLAYED_ISS + 2
                }
            }
            val before = connection.status()?.state
            peer(rcvNxt + 70000, 0, TcpSegment.RST)
            peer(rcvNxt - 1, 0, TcpSegment.RST)
            val wrong = connection.status()?.state
            peer(rcvNxt, 0, TcpSegment.RST)
            val right = connection.status()?.state
            verdicts += "$name: $before, wrong $wrong, right ${right ?: "gone"}"
        }
        // SYN-SENT: a RST counts by its ACK alone
        run {
            val opening = async { runCatching { p.guest.tcp.connect(endpoint("10.0.2.2:5790"), 4790) } }
            delay(10.milliseconds)
            p.peer(5790, 4790, 0, GUEST_ISS + 5, TcpSegment.RST or TcpSegment.ACK)
            delay(10.milliseconds)
            p.peer(5790, 4790, 0, 0, TcpSegment.RST)
            delay(10.milliseconds)
            val wrong = if (opening.isCompleted) "ended" else "SYN_SENT"
            p.peer(5790, 4790, 0, GUEST_ISS + 1, TcpSegment.RST or TcpSegment.ACK)
            delay(10.milliseconds)
            val right = if (opening.isCompleted) "ended" else "SYN_SENT"
            verdicts += "SYN_SENT: wrong $wrong, right $right"
        }
        // SYN-RECEIVED from a passive open
        run {
            val listener = p.guest.tcp.listen(4791)!!
            p.peer(5791, 4791, PLAYED_ISS, 0, TcpSegment.SYN, mss = 1460)
            val accepted = listener.receive()
            delay(10.milliseconds)
            val before = accepted.status()?.state
            p.peer(5791, 4791, PLAYED_ISS + 1 + 70000, 0, TcpSegment.RST)
            delay(10.milliseconds)
            p.peer(5791, 4791, PLAYED_ISS, 0, TcpSegment.RST)
            delay(10.milliseconds)
            val wrong = accepted.status()?.state
            p.peer(5791, 4791, PLAYED_ISS + 1, 0, TcpSegment.RST)
            delay(10.milliseconds)
            val right = accepted.status()?.state
            verdicts += "SYN_RECEIVED passive: $before, wrong $wrong, right ${right ?: "gone"}"
        }
        // SYN-RECEIVED from an active open: the peer answers the SYN with a SYN
        run {
            val opening = async { runCatching { p.guest.tcp.connect(endpoint("10.0.2.2:5792"), 4792) } }
            delay(10.milliseconds)
            val mark = p.frames.size
            p.peer(5792, 4792, PLAYED_ISS, 0, TcpSegment.SYN, mss = 1460)
            delay(10.milliseconds)
            val answer = p.sent(mark, 5792).map { "${it.control}/${it.acknowledgmentNumber - PLAYED_ISS}" }
            p.peer(5792, 4792, PLAYED_ISS + 1 + 70000, 0, TcpSegment.RST)
            delay(10.milliseconds)
            p.peer(5792, 4792, PLAYED_ISS, 0, TcpSegment.RST)
            delay(10.milliseconds)
            val wrong = if (opening.isCompleted) "ended" else "SYN_RECEIVED"
            p.peer(5792, 4792, PLAYED_ISS + 1, 0, TcpSegment.RST)
            delay(10.milliseconds)
            val right = if (opening.isCompleted) opening.await().exceptionOrNull()?.message else "SYN_RECEIVED"
            verdicts += "SYN_RECEIVED active: sent $answer, wrong $wrong, right $right"
        }
        // a SYN answered with a SYN, then the ACK: the simultaneous open completes
        run {
            val opening = async { p.guest.tcp.connect(endpoint("10.0.2.2:5793"), 4793) }
            delay(10.milliseconds)
            p.peer(5793, 4793, PLAYED_ISS, 0, TcpSegment.SYN, mss = 1460)
            delay(10.milliseconds)
            p.peer(5793, 4793, PLAYED_ISS + 1, GUEST_ISS + 1, TcpSegment.ACK)
            delay(10.milliseconds)
            verdicts += "SYN answered by SYN: ${if (opening.isCompleted) opening.await().status()?.state else "pending"}"
        }
        p.guest.drain()
        p.pair.drain()
        assertEquals(
            _l[
                "ESTABLISHED: ESTABLISHED, wrong ESTABLISHED, right gone",
                "FIN_WAIT_1: FIN_WAIT_1, wrong FIN_WAIT_1, right gone",
                "FIN_WAIT_2: FIN_WAIT_2, wrong FIN_WAIT_2, right gone",
                "CLOSE_WAIT: CLOSE_WAIT, wrong CLOSE_WAIT, right gone",
                "LAST_ACK: LAST_ACK, wrong LAST_ACK, right gone",
                "CLOSING: CLOSING, wrong CLOSING, right gone",
                "TIME_WAIT: TIME_WAIT, wrong TIME_WAIT, right gone",
                "SYN_SENT: wrong SYN_SENT, right ended",
                "SYN_RECEIVED passive: SYN_RECEIVED, wrong SYN_RECEIVED, right gone",
                "SYN_RECEIVED active: sent [18/1], wrong SYN_RECEIVED, right connection refused",
                "SYN answered by SYN: ESTABLISHED",
            ],
            verdicts,
        )
    }

    /**
     * A peer that sends its FIN again and one where none can be, overruns the window, sends 1-byte segments, replays
     * what was taken, and acknowledges one byte at a time; each case on its own connection.
     */
    @Test
    fun aPeerThatRepeatsItsFinOverrunsTheWindowSendsSingleBytesReplaysAndAcknowledgesByteByByteIsHeldToTheStream() = runTest(timeout = 5.minutes) {
        val p = played()
        val verdicts = mutableListOf<String>()
        val fin = TcpSegment.FIN or TcpSegment.ACK
        val push = TcpSegment.PSH or TcpSegment.ACK
        // the FIN twice, then a FIN 8 past it
        run {
            val connection = established(p, 4800, 5800)
            val reader = Reader(this, connection)
            val mark = p.frames.size
            for (seq in s_[PLAYED_ISS + 1, PLAYED_ISS + 1, PLAYED_ISS + 9].view) {
                p.peer(5800, 4800, seq, GUEST_ISS + 1, fin)
                delay(10.milliseconds)
            }
            verdicts += "FIN again: acks ${p.sent(mark, 5800).map { it.acknowledgmentNumber - PLAYED_ISS }}, ${connection.status()?.state}, read ${reader.end}"
        }
        // 46 segments of 1460 against a window of 65535, read only after
        run {
            val connection = established(p, 4801, 5801)
            val data = pattern(67160, 5)
            for (k in 0 until 46) {
                p.peer(5801, 4801, PLAYED_ISS + 1 + 1460 * k, GUEST_ISS + 1, push, data = data[1460 * k until 1460 * (k + 1)])
                if (k % 20 == 19) delay(10.milliseconds)
            }
            delay(10.milliseconds)
            val last = p.sent(0, 5801).last()
            val held = "acknowledged ${last.acknowledgmentNumber - PLAYED_ISS - 1} window ${last.window}"
            val reader = Reader(this, connection)
            delay(10.milliseconds)
            val taken = reader.bytes.size
            p.peer(5801, 4801, PLAYED_ISS + 1 + 65535, GUEST_ISS + 1, push, data = data[65535 until 66995])
            p.peer(5801, 4801, PLAYED_ISS + 1 + 66995, GUEST_ISS + 1, push, data = data[66995 until 67160])
            delay(10.milliseconds)
            verdicts += "overrun: $held, read $taken then ${reader.bytes.size}, intact ${reader.bytes.contentEquals(data.toArray())}"
        }
        // 600 segments of one byte
        run {
            val connection = established(p, 4802, 5802)
            val reader = Reader(this, connection)
            val data = pattern(600, 7)
            for (k in 0 until 600) {
                p.peer(5802, 4802, PLAYED_ISS + 1 + k, GUEST_ISS + 1, push, data = data[k until k + 1])
                if (k % 20 == 19) delay(10.milliseconds)
            }
            delay(10.milliseconds)
            verdicts += "single bytes: read ${reader.bytes.size}, intact ${reader.bytes.contentEquals(data.toArray())}"
        }
        // what was taken, and the SYN,ACK, sent again
        run {
            val connection = established(p, 4803, 5803)
            val reader = Reader(this, connection)
            p.peer(5803, 4803, PLAYED_ISS + 1, GUEST_ISS + 1, push, data = text("abc"))
            delay(10.milliseconds)
            val mark = p.frames.size
            p.peer(5803, 4803, PLAYED_ISS + 1, GUEST_ISS + 1, push, data = text("abc"))
            delay(10.milliseconds)
            p.peer(5803, 4803, PLAYED_ISS, GUEST_ISS + 1, TcpSegment.SYN or TcpSegment.ACK, mss = 1460)
            delay(10.milliseconds)
            p.peer(5803, 4803, PLAYED_ISS + 1, GUEST_ISS + 1, push, data = text("abcd"))
            delay(10.milliseconds)
            verdicts += "replay: read ${reader.text}, acks ${p.sent(mark, 5803).map { it.acknowledgmentNumber - PLAYED_ISS - 1 }}, ${connection.status()?.state}"
        }
        // 40 bytes, acknowledged one byte at a time
        run {
            val connection = established(p, 4804, 5804)
            val mark = p.frames.size
            connection.send.send(pattern(40, 9))
            delay(10.milliseconds)
            for (n in 1..40) {
                p.peer(5804, 4804, PLAYED_ISS + 1, GUEST_ISS + 1 + n, TcpSegment.ACK)
                delay(1.milliseconds)
            }
            delay(10.milliseconds)
            val status = connection.status()!!
            val segments = p.sent(mark, 5804).filter { it.payload.size > 0 }.map { it.payload.size }
            verdicts += "byte by byte: acknowledged ${status.sndUna - GUEST_ISS - 1}, data segments $segments, cwnd ${status.cwnd}"
        }
        p.guest.drain()
        p.pair.drain()
        assertEquals(
            _l[
                "FIN again: acks [2, 2, 2], CLOSE_WAIT, read end",
                "overrun: acknowledged 65535 window 0, read 65535 then 67160, intact true",
                "single bytes: read 600, intact true",
                "replay: read abcd, acks [3, 3, 4], ESTABLISHED",
                "byte by byte: acknowledged 40, data segments [40], cwnd 4420",
            ],
            verdicts,
        )
    }

    /** 30 percent of the frames, ARP's among them, are lost (seeded). */
    @Test
    fun anEchoOverALinkThatLosesThirtyPercentComesBackWhole() = runTest(timeout = 5.minutes) {
        val random = Random(30)
        val (whole, summary) = echoed(64 * 1024) { _, _ -> if (random.nextDouble() < 0.3) emptySeries() else s_[HOP] }
        println("k3-adversary lose 30%: $summary")
        assertTrue(whole, summary)
    }

    @Test
    fun anEchoOverALinkThatLosesEveryThirdDataSegmentComesBackWhole() = runTest(timeout = 5.minutes) {
        val count = IntArray(2)
        val (whole, summary) = echoed(256 * 1024) { end, frame ->
            if ((segmentIn(frame)?.payload?.size ?: 0) > 0 && ++count[end] % 3 == 0) emptySeries() else s_[HOP]
        }
        println("k3-adversary lose every third data segment: $summary")
        assertTrue(whole, summary)
    }

    /** Every segment that carries no data, SYN, FIN or RST is lost: only acknowledgments that ride on data arrive. */
    @Test
    fun anEchoOverALinkThatLosesOnlyAcknowledgmentsComesBackWhole() = runTest(timeout = 5.minutes) {
        val (whole, summary) = echoed(256 * 1024) { _, frame ->
            val segment = segmentIn(frame)
            if (segment != null && segment.payload.size == 0 && segment.control and (TcpSegment.SYN or TcpSegment.FIN or TcpSegment.RST) == 0) emptySeries()
            else s_[HOP]
        }
        println("k3-adversary lose only acknowledgments: $summary")
        assertTrue(whole, summary)
    }

    /** Every 51st data segment each way is held back 100 ms, ten round trips, so the 50 after it and more overtake it. */
    @Test
    fun anEchoOverALinkThatReordersByFiftySegmentsComesBackWhole() = runTest(timeout = 5.minutes) {
        val count = IntArray(2)
        val (whole, summary) = echoed(512 * 1024) { end, frame ->
            if ((segmentIn(frame)?.payload?.size ?: 0) > 0 && ++count[end] % 51 == 0) s_[HOP + 100.milliseconds] else s_[HOP]
        }
        println("k3-adversary reorder by 50: $summary")
        assertTrue(whole, summary)
    }

    /** Every frame takes 3 s, three times ARP's wait for a reply. */
    @Test
    fun anEchoOverALinkThatDelaysEveryFrameThreeSecondsComesBackWhole() = runTest(timeout = 5.minutes) {
        val (whole, summary) = echoed(64 * 1024) { _, _ -> s_[3.seconds] }
        println("k3-adversary delay 3 s: $summary")
        assertTrue(whole, summary)
    }

    @Test
    fun anEchoOverALinkThatDuplicatesEveryFrameComesBackWhole() = runTest(timeout = 5.minutes) {
        val (whole, summary) = echoed(256 * 1024) { _, _ -> s_[HOP, HOP] }
        println("k3-adversary duplicate everything: $summary")
        assertTrue(whole, summary)
    }

    /** 64 connections opened at once to one listener, the echo service's with its backlog of 8, each echoing 1000 bytes. */
    @Test
    fun sixtyFourConnectionsOpenedAtOnceToOneListenerAreEachEchoedWhole() = runTest(timeout = 5.minutes) {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val echo = TcpEchoService.open(this, gateway.tcp)!!
        val start = currentTime
        val clients = mutableListOf<Deferred<String>>()
        for (k in 0 until 64) clients += async {
            runCatching {
                val connection = guest.tcp.connect(endpoint("10.0.2.2:7"), 2000 + k)
                val opened = currentTime - start
                val data = pattern(1000, k)
                connection.send.send(data)
                connection.close()
                if (connection.readAll().contentEquals(data.toArray())) "ok $opened" else "corrupt"
            }.getOrElse { "failed ${it.message}" }
        }
        val results = clients.map { it.await() }
        val took = currentTime - start
        val summary = "${results.count { it.startsWith("ok") }} of 64 whole in $took ms; opened at ${results.map { it.substringAfter("ok ") }.distinct()}; " +
            "listen drops ${gateway.tcp.tcpListenDrops.load()}, SYNs sent again ${guest.tcp.tcpRetransSegs.load()}, ARP discards ${guest.en0.arpUnresolvedDiscards}"
        println("k3-adversary sixty-four: $summary")
        guest.drain()
        gateway.drain()
        echo.drain()
        pair.drain()
        assertTrue(results.all { it.startsWith("ok") }, summary)
    }

    /** The user closes while a writer of its own is still sending: what the peer reads is what was sent before the close, then the end. */
    @Test
    fun aUserThatClosesMidTransferHasWhatItSentBeforeDeliveredAndThenTheEnd() = runTest(timeout = 5.minutes) {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val accepted = listener.receive()
        val reader = async { runCatching { accepted.readAll() } }
        val data = pattern(400_000, 13)
        var given = 0
        val writer = launch {
            try {
                while (given < data.size) {
                    connection.send.send(data[given until given + 8000])
                    given += 8000
                }
            } catch (closed: ClosedSendChannelException) {
            }
        }
        delay(30.milliseconds)
        connection.close()
        writer.join()
        val got = reader.await()
        val summary = "given $given; read ${got.getOrNull()?.size ?: got.exceptionOrNull()?.message}"
        guest.drain()
        gateway.drain()
        pair.drain()
        assertTrue(given in 1 until data.size, summary)
        assertTrue(got.getOrNull()?.contentEquals(data[0 until given].toArray()) == true, summary)
    }

    /**
     * A drain while an open is in SYN-SENT (the gateway's SYN,ACK takes 3 s) and while a passive one is in SYN-RECEIVED
     * (the played peer never sends its ACK): the open fails, and each drain ends within the linger with nothing left
     * running.
     */
    @Test
    fun aDrainDuringTheHandshakeFailsTheOpenAndEndsWithinTheLinger() = runTest(timeout = 5.minutes) {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames) { end, frame -> if (end == 1 && segmentIn(frame) != null) s_[3.seconds] else s_[HOP] }
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        gateway.tcp.listen(4000)!!
        val opening = async { runCatching { guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024) } }
        delay(50.milliseconds)
        var start = currentTime
        guest.drain()
        val active = "drain ${currentTime - start} ms, open ${opening.await().exceptionOrNull()?.message}"
        start = currentTime
        gateway.drain()
        val gatewayTook = currentTime - start
        pair.drain()
        val p = played()
        val listener = p.guest.tcp.listen(4000)!!
        p.peer(5000, 4000, PLAYED_ISS, 0, TcpSegment.SYN, mss = 1460)
        val accepted = listener.receive()
        delay(10.milliseconds)
        val reader = Reader(this, accepted)
        start = currentTime
        p.guest.drain()
        val passive = "drain ${currentTime - start} ms, user ${reader.end}, last ${p.sent(0, 5000).last().control}"
        p.pair.drain()
        reader.job.join()
        val running = coroutineContext.job.children.filter { it.isActive }.toList()
        assertEquals("drain 0 ms, open closing", active)
        assertTrue(gatewayTook <= 30_000, "the gateway's drain took $gatewayTook ms")
        assertEquals("drain 30000 ms, user connection reset, last ${TcpSegment.RST}", passive)
        assertTrue(running.isEmpty(), "left running: $running")
    }
}
