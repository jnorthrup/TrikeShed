package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * The retransmission timer (NOS's arithmetic, RFC 6298's bounds, Karn's rule, the abort) and RFC 5681's congestion
 * control, on a pair whose every frame takes 5 ms. A round trip on it is 10 ms; the guest's SYN takes 20, the ARP
 * exchange delaying it by one.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalAtomicApi::class)
class TcpRetransmissionTest {
    val mss = 1460

    /** The guest's data segment whose first byte is byte [n] of what it sends. */
    fun guestData(n: Int): SequenceNumber = GUEST_ISS + 1 + n

    fun TcpStatus.timer(): String = "$srtt $mdev $rto"

    /**
     * srtt = (7 srtt + rtt + 4) >> 3, mdev = (3 mdev + |rtt - srtt| + 2) >> 2, rto = srtt + 4 mdev within 500 ms and
     * 60 s, from srtt 1000 and mdev 0, worked out by hand for a first sample of 20 ms and every later one of 10.
     */
    @Test
    fun theRoundTripSamplesRunNosIntegratorsFromAFirstTimeoutOfOneSecond() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val accepted = async { listener.receive() }
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        // the gateway's connection, in SYN-RECEIVED until 25, has no sample yet
        assertEquals("1000 0 1000", accepted.await().status()!!.timer())
        // the SYN's 20 ms: 7024 >> 3, 982 >> 2
        assertEquals("878 245 1858", connection.status()!!.timer())
        delay(10.milliseconds)
        // the SYN,ACK's 10 ms
        assertEquals("876 248 1868", accepted.await().status()!!.timer())
        val expected = s_[
            "770 401 2374", "675 491 2639", "592 535 2732", "519 547 2707", "455 538 2607", "399 515 2459", "350 484 2286",
            "308 448 2100", "271 411 1915", "238 374 1734", "210 338 1562", "185 304 1401", "163 272 1251", "144 242 1112",
            "127 215 987", "112 191 876", "99 169 775", "88 149 684", "78 131 602", "70 115 530",
            // srtt + 4 mdev is 467: the floor
            "63 101 500", "56 89 500", "50 78 500",
        ]
        for (row in expected.view) {
            connection.send.send(hex("2a"))
            delay(20.milliseconds)
            val status = connection.status()!!
            assertEquals(row, status.timer())
            assertEquals(0, status.backoff)
        }
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aSegmentSentTwiceGivesNoSampleAndTheBackoffStaysUntilOneThatCounts() = runTest {
        val frames = mutableListOf<String>()
        val times = mutableListOf<Long>()
        var dropped = false
        val pair = tcpWire(frames, times) { end, frame ->
            val segment = segmentIn(frame)
            if (end == 0 && segment != null && segment.payload.size > 0 && !dropped) {
                dropped = true
                emptySeries()
            } else s_[HOP]
        }
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        connection.send.send(hex("61"))
        // lost at 20, sent again at 20 + 1858, acknowledged 10 ms after
        delay(1870.milliseconds)
        val sent = frames.indices.filter { frames[it].end == 0 && (segmentOf(frames[it])?.payload?.size ?: 0) > 0 } α { times[it] }
        assertEquals(_l[20L, 1878L], sent.toList())
        var status = connection.status()!!
        assertEquals("878 245 3716", status.timer())
        assertEquals(1, status.backoff)
        connection.send.send(hex("62"))
        delay(12.milliseconds)
        status = connection.status()!!
        assertEquals("770 401 2374", status.timer())
        assertEquals(0, status.backoff)
        assertEquals(1L, guest.tcp.tcpRetransSegs.load())
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /** From an rto of 1 s, doubled at each timeout and held at 60 s: the twelfth, at 423 s, ends the open. */
    @Test
    fun twelveTimeoutsInARowAbortTheOpenAndTheOpenerIsToldSo() = runTest {
        val frames = mutableListOf<String>()
        val times = mutableListOf<Long>()
        val pair = tcpWire(frames, times) { end, frame -> if (end == 0 && segmentIn(frame) != null) emptySeries() else s_[HOP] }
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val failed = assertFailsWith<TcpError> { guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024) }
        assertEquals(TcpError.USER_TIMEOUT, failed.message)
        assertEquals(423_000L, currentTime)
        val syns = frames.indices.filter { segmentOf(frames[it]) != null } α { times[it] }
        assertEquals(
            _l[10L, 1_000L, 3_000L, 7_000L, 15_000L, 31_000L, 63_000L, 123_000L, 183_000L, 243_000L, 303_000L, 363_000L],
            syns.toList(),
        )
        assertEquals(11L, guest.tcp.tcpRetransSegs.load())
        assertEquals(1L, guest.tcp.tcpAttemptFails.load())
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /** From an rto of 1858 ms: the twelfth timeout comes 477054 ms after the byte was sent at 21. */
    @Test
    fun twelveTimeoutsInARowAbortAnEstablishedConnectionAndItsUserIsToldSo() = runTest {
        val frames = mutableListOf<String>()
        var cut = false
        val pair = tcpWire(frames) { end, _ -> if (cut && end == 0) emptySeries() else s_[HOP] }
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        // the handshake's ACK has left at 20
        delay(1.milliseconds)
        cut = true
        connection.send.send(hex("2a"))
        val failed = assertFailsWith<TcpError> { connection.received.receive() }
        assertEquals(TcpError.USER_TIMEOUT, failed.message)
        assertEquals(477_075L, currentTime)
        assertFailsWith<TcpError> { connection.send.send(hex("2b")) }
        assertEquals(11L, guest.tcp.tcpRetransSegs.load())
        // the abort's RST, which the cut wire lost
        delay(1.milliseconds)
        assertEquals(TcpSegment.RST, segmentOf(frames.last())!!.control)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /**
     * IW is 3 segments (RFC 5681 3.1, an MSS of 1460); the second flight is the six segments 4 to 9 at 30, and the
     * pair loses segment 4 once. Its five duplicates reach the guest at 40: the third sets ssthresh to FlightSize / 2 =
     * 8760 / 2 = 4380 and cwnd to 4380 + 3 x 1460 = 8760 and sends segment 4 again at once; the fourth and fifth add
     * 1460 each, 11680. The acknowledgment of segment 4 at 50 ends fast recovery at ssthresh, 4380; the next two grow it
     * as congestion avoidance does, 1460 x 1460 / cwnd: 4866, then 5304.
     */
    @Test
    fun threeDuplicateAcknowledgementsRetransmitAtOnceAndFastRecoveryEndsAtTheThreshold() = runTest {
        val frames = mutableListOf<String>()
        val times = mutableListOf<Long>()
        var dropped = false
        val pair = tcpWire(frames, times) { end, frame ->
            val segment = segmentIn(frame)
            if (end == 0 && segment != null && segment.sequenceNumber == guestData(3 * mss) && segment.payload.size > 0 && !dropped) {
                dropped = true
                emptySeries()
            } else s_[HOP]
        }
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val reader = async { listener.receive().readAll() }
        val data = pattern(30 * mss)
        connection.send.send(data)
        delay(22.milliseconds)
        var status = connection.status()!!
        assertEquals(_l[11680, 4380], _l[status.cwnd, status.ssthresh])
        val fourth = frames.indices.filter { at -> frames[at].end == 0 && segmentOf(frames[at])?.let { it.sequenceNumber == guestData(3 * mss) && it.payload.size > 0 } == true } α { times[it] }
        assertEquals(_l[30L, 40L], fourth.toList())
        delay(10.milliseconds)
        status = connection.status()!!
        assertEquals(_l[5304, 4380], _l[status.cwnd, status.ssthresh])
        assertEquals(1L, guest.tcp.tcpRetransSegs.load())
        connection.close()
        assertTrue(reader.await().contentEquals(data.toArray()))
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /**
     * The pair loses the first flight, three segments. The timeout at 20 + 1858 sets ssthresh to max(FlightSize / 2,
     * 2 x 1460) = max(2190, 2920) = 2920 and cwnd to one segment, 1460 (RFC 5681 (4)), and sends the first again. Its
     * acknowledgment is slow start's: 2920. From there, cwnd = ssthresh, it is congestion avoidance's: 2920 + 730, then
     * 3650 + 584.
     */
    @Test
    fun aTimeoutLeavesOneSegmentAndHalfTheFlightAndSlowStartGivesWayToCongestionAvoidance() = runTest {
        val frames = mutableListOf<String>()
        val times = mutableListOf<Long>()
        var drops = 0
        val pair = tcpWire(frames, times) { end, frame ->
            val segment = segmentIn(frame)
            if (end == 0 && segment != null && segment.payload.size > 0 && drops < 3) {
                drops++
                emptySeries()
            } else s_[HOP]
        }
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val reader = async { listener.receive().readAll() }
        val data = pattern(30 * mss)
        connection.send.send(data)
        delay(1860.milliseconds)
        var status = connection.status()!!
        assertEquals(_l[1460, 2920, 1], _l[status.cwnd, status.ssthresh, status.backoff])
        val first = frames.indices.filter { at -> frames[at].end == 0 && segmentOf(frames[at])?.let { it.sequenceNumber == guestData(0) && it.payload.size > 0 } == true } α { times[it] }
        assertEquals(_l[20L, 1878L], first.toList())
        delay(10.milliseconds)
        assertEquals(2920, connection.status()!!.cwnd)
        delay(10.milliseconds)
        status = connection.status()!!
        assertEquals(_l[4234, 2920], _l[status.cwnd, status.ssthresh])
        connection.close()
        assertTrue(reader.await().contentEquals(data.toArray()))
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    /**
     * Slow start on a clean pair: from IW, 4380, each acknowledgment adds a segment, so each round trip doubles it,
     * 8760, 17520, 35040. In the fourth round the 21st acknowledgment takes it to 65700, past ssthresh 65535, and the
     * last three add 1460 x 1460 / cwnd each, 32, 32 and 32: 65796.
     */
    @Test
    fun slowStartDoublesTheWindowEachRoundTripAndCongestionAvoidanceAddsLessThanASegment() = runTest {
        val frames = mutableListOf<String>()
        val pair = tcpWire(frames)
        val guest = tcpStack(pair.ends.a, GUEST_PREFIX, GUEST_ISS)
        val gateway = tcpStack(pair.ends.b, GATEWAY_PREFIX, GATEWAY_ISS)
        val listener = gateway.tcp.listen(4000)!!
        val connection = guest.tcp.connect(endpoint("10.0.2.2:4000"), 1024)
        val reader = async { listener.receive().readAll() }
        val data = pattern(200 * mss)
        connection.send.send(data)
        val windows = mutableListOf(connection.status()!!.cwnd)
        delay(15.milliseconds)
        for (round in 0 until 4) {
            windows += connection.status()!!.cwnd
            delay(10.milliseconds)
        }
        assertEquals(_l[4380, 8760, 17520, 35040, 65796], windows)
        assertEquals(65535, connection.status()!!.ssthresh)
        connection.close()
        assertTrue(reader.await().contentEquals(data.toArray()))
        assertEquals(0L, guest.tcp.tcpRetransSegs.load())
        assertWithinMss(frames)
        guest.drain()
        gateway.drain()
        pair.drain()
    }
}
