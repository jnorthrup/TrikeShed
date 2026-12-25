@file:OptIn(ExperimentalCoroutinesApi::class, ExperimentalAtomicApi::class)

package borg.trikeshed.userspace.network

import borg.trikeshed.collections.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.selects.*
import kotlin.concurrent.atomics.*
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

/** RFC 9293 3.3.2's eleven states: each decides what a segment, a user's call and a timeout do. */
enum class TcpState { CLOSED, LISTEN, SYN_SENT, SYN_RECEIVED, ESTABLISHED, FIN_WAIT_1, FIN_WAIT_2, CLOSE_WAIT, CLOSING, LAST_ACK, TIME_WAIT }

/** RFC 9293 3.4: [a] comes before [b], the sequence space being modulo 2^32 (tcpsubr.c's seq_lt). */
fun seqLt(a: SequenceNumber, b: SequenceNumber): Boolean = a - b < 0
fun seqLe(a: SequenceNumber, b: SequenceNumber): Boolean = a - b <= 0
fun seqGt(a: SequenceNumber, b: SequenceNumber): Boolean = a - b > 0
fun seqGe(a: SequenceNumber, b: SequenceNumber): Boolean = a - b >= 0

/** How a connection or a call to TCP ended other than normally, in the words of RFC 9293 3.10's error responses. */
class TcpError(response: String) : Exception(response) {
    companion object {
        const val CONNECTION_REFUSED = "connection refused"
        const val CONNECTION_RESET = "connection reset"
        const val USER_TIMEOUT = "connection aborted due to user timeout"
        const val CLOSING = "closing"
        const val CONNECTION_EXISTS = "connection already exists"
        const val INSUFFICIENT_RESOURCES = "insufficient resources"

        /** The remote address of an OPEN is no one host's: a broadcast, a multicast, the unspecified (RFC 9293 3.9.1.1, MUST-46). */
        const val INVALID_REMOTE = "remote address invalid"

        /** IP has no route to the remote address, so no segment for it could leave (RFC 1213's ipOutNoRoutes). */
        const val NO_ROUTE = "no route"
    }
}

/**
 * RFC 9293 3.9.1.5's STATUS of a connection: its state, its send and receive sequence variables (3.3.1), its
 * congestion window and slow start threshold (RFC 5681), and its retransmission timer's smoothed round trip, mean
 * deviation, timeout and backoff, in milliseconds (NOS's tcp status).
 */
class TcpStatus(
    val state: TcpState,
    val sndUna: SequenceNumber,
    val sndNxt: SequenceNumber,
    val sndWnd: Int,
    val rcvNxt: SequenceNumber,
    val rcvWnd: Int,
    val cwnd: Int,
    val ssthresh: Int,
    val srtt: Int,
    val mdev: Int,
    val rto: Int,
    val backoff: Int,
)

/**
 * The user's side of one connection (RFC 9293 3.9.1): its two sockets, [local] and [remote]; [received], the data in
 * order, which ends when the peer has closed and fails with a [TcpError] when the connection ends otherwise; [send],
 * RFC 9293's SEND, which suspends while the connection's send buffer is full and whose data is read each time a segment
 * carrying it is written, so whoever sends it writes it no more; and [close].
 */
class TcpConnection(
    val local: Endpoint,
    val remote: Endpoint,
    val received: ReceiveChannel<Series<Byte>>,
    val send: SendChannel<Series<Byte>>,
    val statuses: SendChannel<CompletableDeferred<TcpStatus>>,
) {
    /** RFC 9293's CLOSE: there is no more to send. What was sent before it is delivered, and then a FIN. */
    fun close() {
        send.close()
    }

    /** RFC 9293's STATUS, answered by the connection's coroutine; null once the connection is gone. */
    suspend fun status(): TcpStatus? {
        val answer = CompletableDeferred<TcpStatus>()
        return if (statuses.trySend(answer).isSuccess) answer.await() else null
    }
}

/** Data, and perhaps the FIN after it, that arrived ahead of RCV.NXT and waits for what comes before it (RFC 9293 3.10.7.4). */
class Resequenced(val seq: SequenceNumber, val data: Series<Byte>, val fin: Boolean)

/**
 * RFC 9293 3.3.1's Transmission Control Block: the local state of one connection's coroutine, [run], and of nothing
 * else. Its [segments] come from TCP's demultiplexer, the user's data from [send]; what it has taken in order goes to
 * the user through [received]; its one timer is select's onTimeout, against the deadline of the retransmission (or
 * persist) timer or of TIME-WAIT.
 *
 * Sending follows RFC 9293 3.8.6.2.1 (a segment goes when a whole one can, when all that is queued fits the usable
 * window, every send being pushed, or when half the largest window seen can), bounded by the usable window, the lesser
 * of the peer's window and the congestion window less what is in flight (tcpout.c:47-53). Every segment that takes
 * sequence space is acknowledged at once, when all that is queued with it is processed (RFC 9293 3.10.7.4, MUST-59):
 * one acknowledgment for each full-sized segment taken, so that none stretches over more (RFC 5681 4.2), one for all the
 * lesser ones together (MUST-58), and a duplicate for each segment that left a gap before it. The receive window is the room [received] has left in bytes, its right edge
 * held still until it can move by the lesser of half the buffer and a segment (3.8.6.2.2), so it never shrinks.
 */
class TransmissionControlBlock(
    val tcp: TcpElement,
    val row: TcpRow,
    val connection: TcpConnection,
    val segments: Channel<TcpSegment>,
    val received: Channel<Series<Byte>>,
    val send: Channel<Series<Byte>>,
    val statuses: Channel<CompletableDeferred<TcpStatus>>,
    val mtu: Int,
    /** The active opener's answer, completed when the connection is ESTABLISHED; null for a passive open. */
    val opened: CompletableDeferred<TcpConnection>?,
) {
    companion object {
        /** The send MSS of a peer whose SYN names none (RFC 9293 3.7.1). */
        const val DEFAULT_MSS = 536

        /** NOS's floor under the retransmission timeout (tcp.h:38). */
        const val MIN_RTO = 500L

        /** RFC 6298 2.5's ceiling. */
        const val MAX_RTO = 60_000L

        /** NOS's initial guess at the round trip (tcp.h:36, 5 s there), taken at RFC 6298 2.1's 1 s: the first timeout is 1 s. */
        const val INITIAL_RTT = 1000

        /** RFC 9293 3.8.3's R2, as a count: the timeout that makes this many in a row closes the connection. */
        const val RETRIES = 12

        /** Two maximum segment lifetimes of 30 s (RFC 9293 3.6.1). */
        const val TIME_WAIT = 60_000L

        /** RFC 5681 3.1's initial window for a send MSS. */
        fun initialWindow(mss: Int): Int = when {
            mss > 2190 -> 2 * mss
            mss > 1095 -> 3 * mss
            else -> 4 * mss
        }
    }

    var state = if (opened == null) TcpState.LISTEN else TcpState.CLOSED

    val source: Series<Byte> = connection.local.a.toSeries()
    val destination: Series<Byte> = connection.remote.a.toSeries()

    // RFC 9293 3.3.1's send sequence variables, and NOS's working send pointer (tcp.h:140)
    var iss: SequenceNumber = 0
    var sndUna: SequenceNumber = 0
    var sndNxt: SequenceNumber = 0
    var sndPtr: SequenceNumber = 0
    var sndWnd = 0
    var sndWl1: SequenceNumber = 0
    var sndWl2: SequenceNumber = 0

    /** Max(SND.WND), the sender's estimate of the peer's buffer (RFC 9293 3.8.6.2.1). */
    var maxSndWnd = 0

    /** The window of the last acknowledgment, for RFC 5681's test of a duplicate. */
    var peerWindow = -1

    // RFC 9293 3.3.1's receive sequence variables: RCV.WND is rcvEdge - rcvNxt
    var irs: SequenceNumber = 0
    var rcvNxt: SequenceNumber = 0
    var rcvEdge: SequenceNumber = 0

    /** Eff.snd.MSS (RFC 9293 3.7.1): the lesser of the peer's MSS and this end's MTU less 40. */
    var effMss = minOf(DEFAULT_MSS, mtu - 40)

    // RFC 5681's congestion control
    var cwnd = effMss
    var ssthresh = 0xffff
    var dupacks = 0
    var recovery = false

    // the retransmission timer, with NOS's arithmetic and Karn's rule (tcpin.c:654-680)
    var srtt = INITIAL_RTT
    var mdev = 0
    var backoff = 0
    var timing = false
    var rttSeq: SequenceNumber = 0
    var rttStart = 0L

    /** Some segment was sent again since SND.UNA last moved, so no round trip timed now counts (NOS's flags.retran). */
    var retransmitted = false

    /** Timeouts since the peer was last heard from. */
    var expiries = 0

    /** The SYN went more than once, so the initial window is one segment (RFC 5681 3.1). */
    var synRetransmitted = false

    /** The persist timer has come: a segment goes whatever the window says (RFC 9293 3.8.6.1, 3.8.6.2.1 (4)). */
    var probe = false

    var rexmtAt: Long? = null
    var timeWaitAt: Long? = null

    // the send queue: what the user gave and the peer has not acknowledged, from SND.UNA's first data byte
    val sendQueue = ArrayDeque<Series<Byte>>()
    var sendOffset = 0
    var queuedBytes = 0
    var dataStart: SequenceNumber = 0
    var synAcked = false
    var finQueued = false
    var finSeq: SequenceNumber = 0

    // the receive side: in order and not yet taken by the user, and ahead of RCV.NXT
    val held = ArrayDeque<Series<Byte>>()
    var heldBytes = 0
    val reseq = SortedSeries<Resequenced> { a, b -> (a.seq - b.seq).compareTo(0) }
    var finReceived = false

    /** What was taken, or the window that opened, is owed an acknowledgment, which may ride on data. */
    var ackOwed = false

    /** RCV.NXT after each full-sized segment taken since the last output, each owed an acknowledgment of its own, and how many have gone. */
    val acks = IntColumn(4)
    var acksGone = 0

    /** Segments since RCV.NXT last moved that did not move it: each draws a duplicate acknowledgment, which carries no data. */
    var duplicates = 0

    /** Why the connection ended, when it did not end normally. */
    var cause: TcpError? = null

    val now: Long get() = tcp.now.inWholeMilliseconds

    /** RFC 6298's RTO from NOS's integrators: backoff x (srtt + 4 x mdev), within [MIN_RTO] and [MAX_RTO] (tcpout.c:199-200). */
    val rto: Long get() = ((srtt + 4L * mdev) shl minOf(backoff, 31)).coerceIn(MIN_RTO, MAX_RTO)

    /** The end of the sequence space queued: the SYN alone until it is acknowledged, then the data and the FIN. */
    val sendEnd: SequenceNumber get() = if (!synAcked) iss + 1 else dataStart + queuedBytes + if (finQueued) 1 else 0

    val finAcked: Boolean get() = finQueued && sndUna == finSeq + 1

    /** Whether the user's data is taken now: before a FIN is queued, in a state that takes SENDs, with room in the send buffer. */
    val taking: Boolean
        get() = !finQueued && queuedBytes < tcp.sendBuffer && when (state) {
            TcpState.SYN_SENT, TcpState.SYN_RECEIVED, TcpState.ESTABLISHED, TcpState.CLOSE_WAIT -> true
            else -> false
        }

    /**
     * The connection: an active open sends its SYN, a passive one answers the SYN it was made for; then segments, the
     * user's data and calls, deliveries and timeouts, until it is CLOSED and the user has taken what was received.
     * However it ends, the user's channels are left closed, with the cause when there is one.
     */
    suspend fun run(syn: TcpSegment?) {
        try {
            if (syn == null) open() else listen(syn)
            output()
            while (state != TcpState.CLOSED || cause == null && held.isNotEmpty()) {
                val deadline = rexmtAt?.let { at -> timeWaitAt?.let { minOf(at, it) } ?: at } ?: timeWaitAt
                try {
                    select<Unit> {
                        segments.onReceiveCatching { arrived ->
                            var segment = arrived.getOrNull()
                            if (segment == null) abort(TcpError(TcpError.CONNECTION_RESET))
                            while (segment != null) {
                                arrive(segment)
                                segment = if (state == TcpState.CLOSED) null else segments.tryReceive().getOrNull()
                            }
                        }
                        if (taking) send.onReceiveCatching { given -> given.getOrNull()?.let(::queue) ?: close() }
                        if (held.isNotEmpty()) received.onSend(held.first()) { delivered() }
                        statuses.onReceive { it.complete(status()) }
                        if (deadline != null) onTimeout((deadline - now).milliseconds) { expire() }
                    }
                } catch (cancelled: CancellationException) {
                    // unless this coroutine was cancelled, its user has cancelled what it receives: the data that waits for it
                    // is lost, and the peer is told so by a RST (RFC 1122 4.2.2.13)
                    currentCoroutineContext().ensureActive()
                    abort(TcpError(TcpError.CONNECTION_RESET))
                }
                deliver()
                output()
            }
        } finally {
            end()
        }
    }

    /** RFC 9293 3.10.1's active OPEN: a SYN, and SYN-SENT. */
    fun open() {
        sendSequence()
        enter(TcpState.SYN_SENT)
    }

    /** RFC 9293 3.10.7.2's third step: the SYN that made this connection, answered with a SYN of its own. */
    fun listen(syn: TcpSegment) {
        sendSequence()
        synchronize(syn)
        enter(TcpState.SYN_RECEIVED)
        keep(syn)
    }

    /** The ISS, from the function TCP was handed, and the send sequence variables begun at it (RFC 9293 3.4.1). */
    fun sendSequence() {
        iss = tcp.initialSequence(tcp.now)
        sndUna = iss
        sndNxt = iss
        sndPtr = iss
        sndWl2 = iss
        dataStart = iss + 1
    }

    /** What a SYN tells: IRS, RCV.NXT and the window's right edge, the peer's MSS, and the send window. */
    fun synchronize(syn: TcpSegment) {
        irs = syn.sequenceNumber
        rcvNxt = irs + 1
        rcvEdge = rcvNxt + tcp.receiveBuffer
        effMss = minOf(syn.maximumSegmentSize ?: DEFAULT_MSS, mtu - 40)
        sndWnd = syn.window
        sndWl1 = irs
        maxSndWnd = maxOf(maxSndWnd, sndWnd)
    }

    /** The data and FIN a SYN carried past itself, kept for when the connection is synchronized ("queued for processing later"). */
    fun keep(syn: TcpSegment) {
        val fin = syn.control and TcpSegment.FIN != 0
        if (syn.payload.size > 0 || fin) reseq.append(Resequenced(syn.sequenceNumber + 1, syn.payload, fin))
    }

    /**
     * A state change, counted as RFC 1213's tcp group counts it (tcpsubr.c:213-246). ESTABLISHED gives the active
     * opener its connection and sets RFC 5681's initial window; TIME-WAIT starts its timer and stops the other.
     */
    fun enter(next: TcpState) {
        when (state) {
            TcpState.CLOSED -> if (next == TcpState.SYN_SENT) tcp.tcpActiveOpens += 1
            TcpState.LISTEN -> if (next == TcpState.SYN_RECEIVED) tcp.tcpPassiveOpens += 1
            TcpState.SYN_SENT -> if (next == TcpState.CLOSED) tcp.tcpAttemptFails += 1
            TcpState.SYN_RECEIVED -> if (next == TcpState.CLOSED || next == TcpState.LISTEN) tcp.tcpAttemptFails += 1
            TcpState.ESTABLISHED, TcpState.CLOSE_WAIT ->
                if (next == TcpState.CLOSED || next == TcpState.LISTEN) tcp.tcpEstabResets += 1
            else -> {}
        }
        state = next
        when (next) {
            TcpState.ESTABLISHED -> {
                cwnd = if (synRetransmitted) effMss else initialWindow(effMss)
                opened?.complete(connection)
            }
            TcpState.TIME_WAIT -> {
                rexmtAt = null
                timeWaitAt = now + TIME_WAIT
            }
            TcpState.CLOSED -> {
                rexmtAt = null
                timeWaitAt = null
            }
            else -> {}
        }
    }

    /** RFC 9293 3.10.7: a segment arrives. A connection already CLOSED answers as no connection does (3.10.7.1). */
    fun arrive(segment: TcpSegment) {
        when (state) {
            TcpState.CLOSED -> tcp.refuse(row.localAddress, row.remoteAddress, segment)
            TcpState.SYN_SENT -> synSent(segment)
            else -> synchronized(segment)
        }
    }

    /** RFC 9293 3.10.7.3. */
    fun synSent(segment: TcpSegment) {
        val control = segment.control
        val ack = control and TcpSegment.ACK != 0
        val ackNumber = segment.acknowledgmentNumber
        if (ack && (seqLe(ackNumber, iss) || seqGt(ackNumber, sndNxt))) {
            if (control and TcpSegment.RST == 0) tcp.reset(row, ackNumber, null)
            return
        }
        if (control and TcpSegment.RST != 0) {
            // the ACK is acceptable: the remote end refuses the open
            if (ack) {
                cause = TcpError(TcpError.CONNECTION_REFUSED)
                enter(TcpState.CLOSED)
            }
            return
        }
        if (control and TcpSegment.SYN == 0) return
        synchronize(segment)
        expiries = 0
        if (ack) advance(ackNumber)
        keep(segment)
        if (seqGt(sndUna, iss)) {
            sndWl2 = ackNumber
            enter(TcpState.ESTABLISHED)
            ackOwed = true
            resequence()
        } else {
            // simultaneous open: our SYN again, now with an ACK of theirs
            enter(TcpState.SYN_RECEIVED)
            transmit(iss, 1)
        }
    }

    /** RFC 9293 3.10.7.4, for SYN-RECEIVED and the synchronized states; and what acknowledgment the segment is owed. */
    fun synchronized(segment: TcpSegment) {
        val next = rcvNxt
        val owed = process(segment)
        if (rcvNxt != next) duplicates = 0
        when {
            !owed -> {}
            rcvNxt == next -> duplicates++
            segment.payload.size >= effMss -> acks.add(rcvNxt)
            else -> ackOwed = true
        }
    }

    /** RFC 9293 3.10.7.4's steps; whether the segment, which took sequence space or could not be taken, is owed an acknowledgment. */
    fun process(segment: TcpSegment): Boolean {
        val control = segment.control
        var seq = segment.sequenceNumber
        var data = segment.payload
        var syn = control and TcpSegment.SYN != 0
        var fin = control and TcpSegment.FIN != 0
        val rst = control and TcpSegment.RST != 0
        val length = data.size + (if (syn) 1 else 0) + if (fin) 1 else 0

        // First, the sequence test of Table 6; a closed window still takes the ACK of a segment at RCV.NXT
        val acceptable = when {
            rcvEdge == rcvNxt -> seq == rcvNxt
            length == 0 -> seqLe(rcvNxt, seq) && seqLt(seq, rcvEdge)
            else -> seqLt(seq, rcvEdge) && seqGt(seq + length, rcvNxt)
        }
        // What is wholly old is answered and dropped, but its ACK is taken when it is good: two ends whose acknowledgments
        // were lost send each other only what the other has, and must not wait for each other for ever (BSD's tcp_input).
        val old = !acceptable && length > 0 && seqLe(seq + length, rcvNxt)
        if (!acceptable) {
            if (rst) return false
            if (state == TcpState.TIME_WAIT && fin) timeWaitAt = now + TIME_WAIT
            if (!old) return true
            data = emptySeries()
            syn = false
            fin = false
        }
        // trimmed to the window: what comes before RCV.NXT, the SYN first, and what lies past the right edge, the FIN with it
        var before = rcvNxt - seq
        if (before > 0) {
            if (syn) {
                syn = false
                seq++
                before--
            }
            val cut = minOf(before, data.size)
            data = data[cut until data.size]
            seq += cut
        }
        val room = rcvEdge - seq
        if (data.size > room) data = data[0 until room]
        if (fin && data.size >= room) fin = false
        // ahead of RCV.NXT: kept once its RST, SYN and ACK have been found good
        var ahead: Resequenced? = null
        if (seq != rcvNxt && (data.size > 0 || fin)) {
            ahead = Resequenced(seq, data, fin)
            data = emptySeries()
            fin = false
        }

        // Second, the RST bit
        if (rst) {
            reset()
            return false
        }
        // Fourth, the SYN bit: a passive open returns to LISTEN; elsewhere a SYN in the window resets the connection
        if (syn) {
            if (state == TcpState.SYN_RECEIVED && opened == null) {
                enter(TcpState.LISTEN)
                cause = TcpError(TcpError.CONNECTION_RESET)
                enter(TcpState.CLOSED)
            } else {
                tcp.reset(row, sndNxt, null)
                cause = TcpError(TcpError.CONNECTION_RESET)
                flush()
                enter(TcpState.CLOSED)
            }
            return false
        }
        // Fifth, the ACK field: a segment without one is dropped
        if (control and TcpSegment.ACK == 0) return old
        val ackNumber = segment.acknowledgmentNumber
        if (state == TcpState.SYN_RECEIVED) {
            if (!(seqLt(sndUna, ackNumber) && seqLe(ackNumber, sndNxt))) {
                if (!old) tcp.reset(row, ackNumber, null)
                return old
            }
            sndWnd = segment.window
            sndWl1 = segment.sequenceNumber
            sndWl2 = ackNumber
            maxSndWnd = maxOf(maxSndWnd, sndWnd)
            enter(TcpState.ESTABLISHED)
            if (finQueued) enter(TcpState.FIN_WAIT_1)
        }
        if (!update(segment.sequenceNumber, ackNumber, segment.window, segment.payload.size, control)) return true
        when (state) {
            TcpState.FIN_WAIT_1 -> if (finAcked) enter(TcpState.FIN_WAIT_2)
            TcpState.CLOSING -> if (finAcked) enter(TcpState.TIME_WAIT) else return length > 0
            TcpState.LAST_ACK -> if (finAcked) {
                enter(TcpState.CLOSED)
                return false
            }
            else -> {}
        }
        // Seventh and eighth, the text and the FIN; then what was kept and now begins at RCV.NXT
        take(data, fin)
        ahead?.let(reseq::append)
        resequence()
        return length > 0
    }

    /** What was kept and now begins at or before RCV.NXT is taken, less what came before; what is wholly old is dropped. */
    fun resequence() {
        while (reseq.size > 0 && seqLe(reseq[0].seq, rcvNxt)) {
            val next = reseq.removeAt(0)
            val old = rcvNxt - next.seq
            if (old > next.data.size || old == next.data.size && !next.fin) continue
            take(next.data[old until next.data.size], next.fin)
        }
    }

    /**
     * RFC 9293 3.10.7.4's fifth step as ESTABLISHED takes it: an ACK of what was not sent is to be answered and the segment
     * dropped (false); else the send window is updated from the newest segment, and what is newly acknowledged
     * advances SND.UNA, or a duplicate is counted (RFC 5681 2: outstanding data, no data, no SYN or FIN, the window
     * unchanged; and, here, not a zero window, whose acknowledgments answer probes).
     */
    fun update(seq: SequenceNumber, ackNumber: SequenceNumber, window: Int, dataLength: Int, control: Int): Boolean {
        if (seqGt(ackNumber, sndNxt)) return false
        expiries = 0
        if (seqLt(sndWl1, seq) || sndWl1 == seq && seqLe(sndWl2, ackNumber)) {
            // a window that was closed and opens resumes at once, not at the next probe (tcpin.c:552-557)
            if (sndWnd == 0 && window > 0) sndPtr = sndUna
            sndWnd = window
            sndWl1 = seq
            sndWl2 = ackNumber
            maxSndWnd = maxOf(maxSndWnd, window)
        }
        val lastWindow = peerWindow
        peerWindow = window
        if (seqLt(ackNumber, sndUna)) return true
        if (ackNumber == sndUna) {
            if (sndNxt != sndUna && dataLength == 0 && control and (TcpSegment.SYN or TcpSegment.FIN) == 0 &&
                window == lastWindow && window > 0
            ) duplicate()
            return true
        }
        advance(ackNumber)
        return true
    }

    /**
     * SND.UNA moves to [ackNumber]: the round trip of the timed segment is a sample unless a segment went twice since
     * (Karn); what is acknowledged leaves the send queue; the congestion window grows, or fast recovery ends at the
     * threshold (RFC 5681 3.2 (6)); and the retransmission timer restarts, or stops with nothing in flight (RFC 6298 5.2, 5.3).
     */
    fun advance(ackNumber: SequenceNumber) {
        if (timing && seqGe(ackNumber, rttSeq)) {
            timing = false
            if (!retransmitted) sample(now - rttStart)
        }
        retransmitted = false
        var acked = ackNumber - sndUna
        if (!synAcked) {
            synAcked = true
            acked--
        }
        val bytes = minOf(acked, queuedBytes)
        var left = bytes
        while (left > 0) {
            val rest = sendQueue.first().size - sendOffset
            if (rest <= left) {
                sendQueue.removeFirst()
                sendOffset = 0
                left -= rest
            } else {
                sendOffset += left
                left = 0
            }
        }
        dataStart += bytes
        queuedBytes -= bytes
        sndUna = ackNumber
        if (recovery) {
            cwnd = ssthresh
            recovery = false
        } else if (bytes > 0) {
            // RFC 5681 (2) below the threshold, (3) at or above it
            cwnd += if (cwnd < ssthresh) minOf(bytes, effMss) else maxOf(effMss * effMss / cwnd, 1)
        }
        dupacks = 0
        if (seqLt(sndPtr, sndUna)) sndPtr = sndUna
        rexmtAt = if (sndUna == sndNxt) null else now + rto
    }

    /** NOS's integrators over a round trip of [rtt] ms, and the backoff back to 1 (tcpin.c:673-680). */
    fun sample(rtt: Long) {
        val r = rtt.toInt()
        val error = abs(r - srtt)
        srtt = (7 * srtt + r + 4) shr 3
        mdev = (3 * mdev + error + 2) shr 2
        backoff = 0
    }

    /** RFC 5681 3.2: the third duplicate retransmits at once and enters fast recovery; each after it inflates the window. */
    fun duplicate() {
        dupacks++
        if (dupacks == 3 && !recovery) {
            ssthresh = maxOf((sndNxt - sndUna) / 2, 2 * effMss)
            transmit(sndUna, minOf(sendEnd - sndUna, effMss + 1))
            cwnd = ssthresh + 3 * effMss
            recovery = true
        } else if (dupacks > 3 && recovery) {
            cwnd += effMss
        }
    }

    /** Text taken in order, while the state takes it, and the FIN after it (RFC 9293 3.10.7.4, seventh and eighth). */
    fun take(data: Series<Byte>, fin: Boolean) {
        if (data.size > 0) when (state) {
            TcpState.ESTABLISHED, TcpState.FIN_WAIT_1, TcpState.FIN_WAIT_2 -> {
                held.addLast(data)
                heldBytes += data.size
                rcvNxt += data.size
            }
            else -> {}
        }
        if (!fin) return
        when (state) {
            TcpState.SYN_RECEIVED, TcpState.ESTABLISHED -> {
                rcvNxt++
                finReceived = true
                enter(TcpState.CLOSE_WAIT)
            }
            TcpState.FIN_WAIT_1 -> {
                rcvNxt++
                finReceived = true
                enter(if (finAcked) TcpState.TIME_WAIT else TcpState.CLOSING)
            }
            TcpState.FIN_WAIT_2 -> {
                rcvNxt++
                finReceived = true
                enter(TcpState.TIME_WAIT)
            }
            TcpState.TIME_WAIT -> timeWaitAt = now + TIME_WAIT
            else -> {}
        }
    }

    /** RFC 9293 3.10.7.4's second step: a RST in the window. */
    fun reset() {
        when (state) {
            TcpState.SYN_RECEIVED -> {
                if (opened == null) enter(TcpState.LISTEN)
                cause = TcpError(if (opened == null) TcpError.CONNECTION_RESET else TcpError.CONNECTION_REFUSED)
                flush()
            }
            TcpState.ESTABLISHED, TcpState.FIN_WAIT_1, TcpState.FIN_WAIT_2, TcpState.CLOSE_WAIT -> {
                cause = TcpError(TcpError.CONNECTION_RESET)
                flush()
            }
            else -> {}
        }
        enter(TcpState.CLOSED)
    }

    /** RFC 9293 3.10.5's ABORT: a RST where one is owed, every queue flushed, CLOSED, and the user told [error]. */
    fun abort(error: TcpError) {
        when (state) {
            TcpState.SYN_RECEIVED, TcpState.ESTABLISHED, TcpState.FIN_WAIT_1, TcpState.FIN_WAIT_2, TcpState.CLOSE_WAIT ->
                tcp.reset(row, sndNxt, null)
            else -> {}
        }
        cause = error
        flush()
        enter(TcpState.CLOSED)
    }

    fun flush() {
        held.clear()
        heldBytes = 0
        reseq.clear()
        sendQueue.clear()
        sendOffset = 0
        queuedBytes = 0
    }

    /** RFC 9293 3.10.2's SEND: the data joins the send queue. */
    fun queue(data: Series<Byte>) {
        if (data.size == 0) return
        sendQueue.addLast(data)
        queuedBytes += data.size
    }

    /** RFC 9293 3.10.4's CLOSE. In SYN-RECEIVED the FIN waits for ESTABLISHED. */
    fun close() {
        when (state) {
            TcpState.SYN_SENT -> {
                cause = TcpError(TcpError.CLOSING)
                enter(TcpState.CLOSED)
            }
            TcpState.SYN_RECEIVED -> fin()
            TcpState.ESTABLISHED -> {
                fin()
                enter(TcpState.FIN_WAIT_1)
            }
            TcpState.CLOSE_WAIT -> {
                fin()
                enter(TcpState.LAST_ACK)
            }
            else -> {}
        }
    }

    fun fin() {
        finQueued = true
        finSeq = dataStart + queuedBytes
    }

    /** The user took the oldest data held for it; the window opens by what RFC 9293 3.8.6.2.2 allows, and says so. */
    fun delivered() {
        heldBytes -= held.removeFirst().size
        val edge = rcvEdge
        advertise()
        if (rcvEdge != edge) ackOwed = true
    }

    /** What the user is waiting for is handed over; once the peer's FIN is reached, [received] ends. */
    fun deliver() {
        while (held.isNotEmpty() && received.trySend(held.first()).isSuccess) delivered()
        if (finReceived && held.isEmpty()) received.close()
    }

    /** RFC 9293 3.10.8: TIME-WAIT ends; or the retransmission timer has come (RFC 6298 5.4-5.6, RFC 5681 (4)), or the persist timer. */
    fun expire() {
        val now = now
        timeWaitAt?.let {
            if (now >= it) enter(TcpState.CLOSED)
            return
        }
        val at = rexmtAt ?: return
        if (now < at) return
        rexmtAt = null
        if (++expiries >= RETRIES) {
            abort(TcpError(TcpError.USER_TIMEOUT))
            return
        }
        backoff++
        if (sndNxt != sndUna) {
            if (!synAcked) synRetransmitted = true
            else {
                ssthresh = maxOf((sndNxt - sndUna) / 2, 2 * effMss)
                cwnd = effMss
            }
            recovery = false
            dupacks = 0
            sndPtr = sndUna
        }
        // the oldest segment goes, whatever the window or 3.8.6.2.1 would withhold (RFC 6298 5.4); with nothing in flight, the next
        probe = true
    }

    /**
     * What is due: a probe, and the segments the windows and RFC 9293 3.8.6.2.1 let go from SND.PTR, each taking with it
     * an acknowledgment that is owed; then those no data took, and the duplicates last, so that where IP has no room it is
     * a duplicate that is lost. An acknowledgment owed while old data is being sent again goes alone at SND.NXT
     * (tcpout.c:83-89). While any of the queue is unacknowledged a timer runs: the retransmission timer, or with nothing
     * in flight the persist timer.
     */
    fun output() {
        if (state == TcpState.CLOSED || state == TcpState.LISTEN) return
        if (probe) {
            probe = false
            val pending = sendEnd - sndPtr
            if (pending > 0) transmit(sndPtr, maxOf(1, minOf(pending, usable())))
        }
        while (true) {
            val pending = sendEnd - sndPtr
            val usable = usable()
            var units = minOf(pending, usable)
            // RFC 9293 3.8.6.2.1: withheld unless (1) a whole segment, (2) all the data queued, (3) half the largest window
            val data = pending - if (finQueued) 1 else 0
            if (synAcked && units in 1 until data && units < effMss && units < maxSndWnd / 2) units = 0
            if (units == 0) break
            if (sndPtr != sndNxt) acknowledge()
            transmit(sndPtr, units, due())
        }
        if (state != TcpState.SYN_SENT) acknowledge()
        repeat(duplicates) { transmit(sndNxt, 0) }
        duplicates = 0
        if (rexmtAt == null && sendEnd != sndUna) rexmtAt = now + rto
    }

    /** The next acknowledgment owed one by one; with none, that of all that was taken. */
    fun due(): SequenceNumber = if (acksGone < acks.n) acks[acksGone++] else rcvNxt

    /** Every acknowledgment still owed, each alone. */
    fun acknowledge() {
        while (acksGone < acks.n) transmit(sndNxt, 0, due())
        acks.n = 0
        acksGone = 0
        if (ackOwed) transmit(sndNxt, 0)
    }

    /** The lesser of the peer's window and the congestion window, less what is in flight from SND.PTR; the SYN alone before it is acknowledged. */
    fun usable(): Int =
        if (!synAcked) (if (sndPtr == iss) 1 else 0)
        else maxOf(minOf(sndWnd, cwnd) - (sndPtr - sndUna), 0)

    /**
     * The segment at [seq] taking up to [units] of the sequence space: the SYN alone, with its MSS option, until it is
     * acknowledged; else at most Eff.snd.MSS bytes of data and the FIN when the queue ends within [units]. Counted as
     * RFC 1213 counts (a segment holding only octets sent before is a retransmission); timed when it is new and none
     * is timed; the retransmission timer started when it is not running (RFC 6298 5.1). It acknowledges what came before
     * [next], its window reaching to the same right edge whatever that is.
     */
    fun transmit(seq: SequenceNumber, units: Int, next: SequenceNumber = rcvNxt) {
        val syn = !synAcked && seq == iss && units > 0
        val offset = if (syn) 0 else seq - dataStart
        val bytes = if (syn) 0 else minOf(units, queuedBytes - offset, effMss).coerceAtLeast(0)
        val fin = !syn && finQueued && offset + bytes == queuedBytes && units > bytes
        val length = (if (syn) 1 else 0) + bytes + if (fin) 1 else 0
        var control = if (state == TcpState.SYN_SENT) 0 else TcpSegment.ACK
        if (syn) control = control or TcpSegment.SYN
        if (fin) control = control or TcpSegment.FIN
        if (bytes > 0 && offset + bytes == queuedBytes) control = control or TcpSegment.PSH
        val acknowledged = if (control and TcpSegment.ACK != 0) next else 0
        val window = minOf(advertise() + (rcvNxt - next), 0xffff)
        tcp.emit(
            row.localAddress, row.remoteAddress,
            tcpSegment(
                source, destination, row.localPort, row.remotePort, seq, acknowledged, control, window, data(offset, bytes),
                if (syn) mtu - 40 else null,
            ),
        )
        if (length > 0 && seqLt(seq, sndNxt)) {
            tcp.tcpRetransSegs += 1
            retransmitted = true
        }
        if (length == 0 || seqGt(seq + length, sndNxt)) tcp.tcpOutSegs += 1
        if (length > 0) {
            if (!timing && seq == sndNxt) {
                timing = true
                rttSeq = seq + length
                rttStart = now
            }
            if (seq == sndPtr) sndPtr += length
            if (seqGt(sndPtr, sndNxt)) sndNxt = sndPtr
            if (rexmtAt == null) rexmtAt = now + rto
        }
        if (next == rcvNxt) ackOwed = false
    }

    /** [n] bytes of the send queue from [offset], slices of what the user gave. */
    fun data(offset: Int, n: Int): Series<Byte> {
        if (n == 0) return emptySeries()
        var skip = sendOffset + offset
        var left = n
        val parts = SeriesBuffer<Series<Byte>>()
        for (chunk in sendQueue) {
            if (skip >= chunk.size) {
                skip -= chunk.size
                continue
            }
            val take = minOf(chunk.size - skip, left)
            parts.append(chunk[skip until skip + take])
            left -= take
            skip = 0
            if (left == 0) break
        }
        return if (parts.size == 1) parts[0] else combine(parts.drain())
    }

    /** The window to advertise: its right edge moves only when it can move by the lesser of half the buffer and a segment. */
    fun advertise(): Int {
        if (state == TcpState.SYN_SENT) return tcp.receiveBuffer
        val free = tcp.receiveBuffer - heldBytes
        if (free - (rcvEdge - rcvNxt) >= minOf(tcp.receiveBuffer / 2, effMss)) rcvEdge = rcvNxt + free
        return rcvEdge - rcvNxt
    }

    fun status(): TcpStatus =
        TcpStatus(state, sndUna, sndNxt, sndWnd, rcvNxt, rcvEdge - rcvNxt, cwnd, ssthresh, srtt, mdev, rto.toInt(), backoff)

    /**
     * The opener, if still waiting, fails with the cause; the user's channels close, with the cause when there is one,
     * and a SEND still waiting is refused by it; STATUS is answered; and TCP's demultiplexer is told the row is free.
     */
    fun end() {
        val error = cause
        if (state != TcpState.CLOSED) state = TcpState.CLOSED
        opened?.completeExceptionally(error ?: TcpError(TcpError.CLOSING))
        received.close(error)
        send.close(error)
        send.cancel()
        segments.close()
        statuses.close()
        while (true) (statuses.tryReceive().getOrNull() ?: break).complete(status())
        tcp.ended.trySend(row)
    }
}
