package borg.trikeshed.sctp

import borg.trikeshed.job.hmacSha256
import kotlin.random.Random

/*
 * SCTP associations (RFC 9260) as a pure state machine, split from I/O the way the feed server splits Xio from its
 * Poller: the owner loop gives [SctpTcbTable.receive] each datagram of a wake, then calls [SctpTcbTable.flush] once,
 * and every sealed packet leaves through [SctpSink] inside those two calls. One table serves every association of a
 * local port, so the kernel holds one UDP socket however many connections there are.
 *
 * Scope of this version, stated so nothing reads as more than it is:
 * - ordered streams (RFC 9260 §6.5): one per association unless the table offers more ([SctpTcbTable.streams]); with
 *   more, a whole message held ahead of order is delivered as soon as every earlier message of its own stream has
 *   been, so a lost chunk stalls only its stream; messages are fragmented with B/E flags and never interleave;
 * - congestion control is RFC 9260 §7.2 slow start and congestion avoidance; loss recovery is QUIC's (RFC 9002): a
 *   chunk is lost on three miss indications (§7.2.4, counted by HTNA) or once a later chunk is acknowledged and 9/8 of
 *   the RTT has passed since it was sent; T3 runs as QUIC's PTO, srtt + max(4 rttvar, 1 ms) + the peer's ACK delay,
 *   with no RTO.Min; a loss halves cwnd once per Fast Recovery, and PTOs shrink it only when three come in a row;
 * - gap-acked chunks are not sent again; there are no HEARTBEATs (a path is presumed alive while it carries data);
 * - the receive window is the table's constant less what the layer above still holds ([SctpTcbTable.taken]); out-of-order
 *   chunks are held until the gap fills, as far as the window and [SctpTcbTable.MAX_HELD] allow (the rest are dropped
 *   and sent again), and a message longer than [SctpTcbTable.maxMessage] aborts.
 */

/** An index the owner gives to a peer address (UDP address and port); the table only hands it back. */
typealias SctpPath = Int

/** Association states (RFC 9260 §4). */
enum class SctpState {
    CLOSED,
    COOKIE_WAIT,
    COOKIE_ECHOED,
    ESTABLISHED,
    SHUTDOWN_PENDING,
    SHUTDOWN_SENT,
    SHUTDOWN_RECEIVED,
    SHUTDOWN_ACK_SENT,
}

/** What the table delivers upward. One implementation per program keeps these calls monomorphic. */
interface SctpUpper {
    /** [tcb] reached ESTABLISHED, on either side. */
    fun associated(tcb: SctpTcb)

    /**
     * One whole message: [bytes] from [offset] for [length], on stream [SctpTcb.inStream]. The array is reused after the
     * call returns.
     */
    fun message(tcb: SctpTcb, ppid: Ppid, bytes: ByteArray, offset: Int, length: Int)

    /** [tcb] is gone: shut down, aborted or out of retransmissions. */
    fun closed(tcb: SctpTcb)
}

/** Where sealed packets go. The array is reused after the call returns: the owner copies or sends at once. */
interface SctpSink {
    fun send(path: SctpPath, packet: ByteArray, length: Int)

    /**
     * [path] as an association may keep it. A datagram from an address no association owns arrives on a path that
     * lasts for that datagram only; the table asks for a lasting one when it stores the path in an association, and
     * never for a datagram it refuses.
     */
    fun keep(path: SctpPath): SctpPath = path
}

/**
 * Transmission Control Block (RFC 9260 §14.1): one association. The send queue is a ring of chunk descriptors in TSN
 * order over per-message arrays; [upperData] belongs to the layer above (the feed server's connection, a load user).
 */
class SctpTcb(val table: SctpTcbTable) {
    var localTag: VerificationTag = 0
    var peerTag: VerificationTag = 0
    var path: SctpPath = 0
    var peerPort: Int = 0
    var state: SctpState = SctpState.CLOSED
    var upperData: Any? = null
    /** Streams each way, agreed in the handshake: the least of what both ends offered (RFC 9260 §5.1.1). */
    var streams = 1
    /** The next stream sequence number to send, per stream; empty with one stream, whose SSN stays 0. */
    var ssnOut = NO_INTS
    /** The next stream sequence number to deliver, per stream; empty with one stream. */
    var ssnIn = NO_INTS
    /** The stream of the message in [SctpUpper.message]. */
    var inStream = 0
    /** Bytes delivered and not yet given back by the layer above ([SctpTcbTable.taken]): they close the window. */
    var taken = 0

    val number: ConnectionNumber get() = ConnectionNumber(localTag, peerTag)

    // Transmit side.
    var nextTsn: Tsn = 0
    /** Every TSN up to and including this one is acknowledged by the peer. */
    var ackedTsn: Tsn = 0
    var peerRwnd: Int = 0
    var cwnd: Int = 0
    var ssthresh: Int = 0
    var partialAcked: Int = 0
    /** Bytes sent and not yet acknowledged, counted per DATA chunk value. */
    var flight: Int = 0
    var rto: Long = 0
    var srtt: Long = 0
    var rttvar: Long = 0
    /** The last RTT sample, for the time threshold. */
    var latestRtt: Long = 0
    /** The TSN being timed for an RTT sample, valid while [timing]; cleared by a retransmission (Karn). */
    var timedTsn: Tsn = 0
    var timedAt: Long = 0
    var timing = false
    /** T3-rtx (or T1 during the handshake) expiry, valid while [timerOn]. */
    var deadline: Long = 0
    var timerOn = false
    /** In the table's timer list; the list drops it once [timerOn] is off. */
    var listed = false
    var retransmissions = 0
    /** INIT or COOKIE ECHO kept for T1 retransmission while the handshake runs. */
    var cookie: ByteArray? = null
    var localInitTsn: Tsn = 0

    // Send ring: entries [head, tail) by counter; [sent] is the first never sent. Index = counter and (capacity - 1).
    var qTsn = IntArray(16)
    var qFlags = IntArray(16)
    var qPpid = IntArray(16)
    var qOff = IntArray(16)
    var qLen = IntArray(16)
    var qGapAcked = BooleanArray(16)
    /** Miss indications (RFC 9260 §7.2.4): 0 to 2 counting, [MARKED] for the next flush, [FAST_SENT] once resent. */
    var qMiss = IntArray(16)
    /** When each chunk last left, on the owner's clock, for the time threshold. */
    var qSentAt = LongArray(16)
    var qMsg = arrayOfNulls<ByteArray>(16)
    /** Stream in the high half, stream sequence number in the low. */
    var qSid = IntArray(16)
    var head = 0
    var sent = 0
    var tail = 0
    /** Some chunk in [head, sent) is [MARKED]. */
    var fastPending = false
    /** Fast Recovery (§7.2.4): cwnd holds until the cumulative TSN reaches [recoverTsn]. */
    var recovering = false
    var recoverTsn: Tsn = 0
    /** The loss timer (RFC 9002 §6.1.2): when the earliest chunk below an acknowledged one passes the time threshold. */
    var lossOn = false
    var lossAt: Long = 0

    // Receive side.
    /** The last TSN received in order. */
    var cumTsn: Tsn = 0
    var sackDue = false
    var reasm = NO_DATA
    var reasmLength = 0
    var reasmPpid: Ppid = 0
    /** Empty until a chunk arrives ahead of order; the empty arrays are shared, so an association that never holds one allocates none. */
    var oooTsn = NO_INTS
    var oooFlags = NO_INTS
    var oooPpid = NO_INTS
    var oooData = NO_MESSAGES
    /** Stream and SSN of each held chunk, as [qSid]; its message is delivered ahead of order once whole ([DELIVERED]). */
    var oooSid = NO_INTS
    var oooCount = 0
    /** The bytes held in [oooData]: what the receive window has given up to chunks ahead of order. */
    var oooBytes = 0

    /** In the table's dirty list for the next [SctpTcbTable.flush]. */
    var dirty = false
    /** SHUTDOWN, SHUTDOWN ACK, COOKIE ACK or COOKIE ECHO to send at the next flush. */
    var control = 0
    /** close() was asked: SHUTDOWN once the send queue is empty. */
    var closing = false

    inline val queued: Int get() = tail - head

    fun grow() {
        val cap = qTsn.size
        val n = cap * 2
        fun IntArray.regrow(): IntArray { val r = IntArray(n); for (c in head until tail) r[c and (n - 1)] = this[c and (cap - 1)]; return r }
        qTsn = qTsn.regrow(); qFlags = qFlags.regrow(); qPpid = qPpid.regrow(); qOff = qOff.regrow(); qLen = qLen.regrow()
        qMiss = qMiss.regrow(); qSid = qSid.regrow()
        val at = LongArray(n)
        for (c in head until tail) at[c and (n - 1)] = qSentAt[c and (cap - 1)]
        qSentAt = at
        val g = BooleanArray(n); val m = arrayOfNulls<ByteArray>(n)
        for (c in head until tail) { g[c and (n - 1)] = qGapAcked[c and (cap - 1)]; m[c and (n - 1)] = qMsg[c and (cap - 1)] }
        qGapAcked = g; qMsg = m
    }

    companion object {
        val NO_DATA = ByteArray(0)
        val NO_INTS = IntArray(0)
        val NO_MESSAGES = arrayOfNulls<ByteArray>(0)
        /** [oooData] of a held chunk whose message went up ahead of order: its TSN waits for the gap, its bytes are gone. */
        val DELIVERED = ByteArray(0)
        /** [qMiss]: the third miss indication came; the chunk goes again at the next flush. */
        const val MARKED = 3
        /** [qMiss]: fast retransmitted; it takes no more miss indications (only T3 sends it again). */
        const val FAST_SENT = -1
        const val SEND_SHUTDOWN = 1
        const val SEND_SHUTDOWN_ACK = 2
        const val SEND_COOKIE_ACK = 4
        const val SEND_COOKIE_ECHO = 8
        const val SEND_SHUTDOWN_COMPLETE = 16
    }
}

/**
 * Message arrays kept for reuse. A response is copied into one at [SctpTcbTable.send] and goes back when its last chunk is
 * acknowledged, so a steady stream of requests allocates none. Sizes are powers of two from 256 bytes to 64 KB, each
 * in a stack of at most [DEPTH] arrays; a larger message, or an array that finds its stack full, is left to the collector.
 * A leased array is at least as long as asked: callers keep the length they asked for.
 */
class MessagePool {
    val stacks = Array(CLASSES) { arrayOfNulls<ByteArray>(DEPTH) }
    val counts = IntArray(CLASSES)

    fun lease(minimum: Int): ByteArray {
        if (minimum > MAX) return ByteArray(minimum)
        var c = 0
        while ((MIN shl c) < minimum) c++
        val n = counts[c]
        if (n == 0) return ByteArray(MIN shl c)
        counts[c] = n - 1
        val array = stacks[c][n - 1]!!
        stacks[c][n - 1] = null
        return array
    }

    /** [array] is no longer read by anyone. One that [lease] did not hand out (its size is not a class) is ignored. */
    fun release(array: ByteArray) {
        val size = array.size
        if (size < MIN || size > MAX || size and (size - 1) != 0) return
        val c = size.countTrailingZeroBits() - SHIFT
        val n = counts[c]
        if (n < DEPTH) {
            stacks[c][n] = array
            counts[c] = n + 1
        }
    }

    companion object {
        const val SHIFT = 8
        const val MIN = 1 shl SHIFT
        const val MAX = 1 shl 16
        const val CLASSES = 9
        const val DEPTH = 256
    }
}

/**
 * Open addressing from a verification tag to its TCB: IntArray keys, linear probing, backward-shift deletion. Tags
 * are random, so a multiplicative hash spreads them; there is no boxing on lookup.
 */
class TagTable(initialBits: Int = 12) {
    var bits = initialBits
    var keys = IntArray(1 shl bits)
    var values = arrayOfNulls<SctpTcb>(1 shl bits)
    var count = 0

    inline fun index(tag: Int): Int = ((tag * -0x61c88647) ushr (32 - bits))

    operator fun get(tag: VerificationTag): SctpTcb? {
        val mask = keys.size - 1
        var i = index(tag)
        while (true) {
            val v = values[i] ?: return null
            if (keys[i] == tag) return v
            i = (i + 1) and mask
        }
    }

    fun put(tag: VerificationTag, tcb: SctpTcb) {
        if ((count + 1) * 2 > keys.size) resize()
        val mask = keys.size - 1
        var i = index(tag)
        while (values[i] != null) {
            if (keys[i] == tag) { values[i] = tcb; return }
            i = (i + 1) and mask
        }
        keys[i] = tag; values[i] = tcb; count++
    }

    fun remove(tag: VerificationTag) {
        val mask = keys.size - 1
        var i = index(tag)
        while (true) {
            if (values[i] == null) return
            if (keys[i] == tag) break
            i = (i + 1) and mask
        }
        values[i] = null; count--
        var j = (i + 1) and mask
        while (values[j] != null) {
            val home = index(keys[j])
            // Move j back to the hole when its home is cyclically outside (i, j].
            if (if (i <= j) home <= i || home > j else home <= i && home > j) {
                keys[i] = keys[j]; values[i] = values[j]; values[j] = null; i = j
            }
            j = (j + 1) and mask
        }
    }

    fun resize() {
        val oldKeys = keys; val oldValues = values
        bits++
        keys = IntArray(1 shl bits); values = arrayOfNulls(1 shl bits); count = 0
        for (k in oldKeys.indices) oldValues[k]?.let { put(oldKeys[k], it) }
    }
}

/**
 * Every association of [localPort]: handshake, transfer, retransmission and shutdown, driven by the owner loop.
 * The listening side keeps no state before a COOKIE ECHO (RFC 9260 §5.1.3): the INIT ACK's cookie carries both tags
 * and both initial TSNs, MACed with [secret].
 */
class SctpTcbTable(
    val localPort: Int,
    val upper: SctpUpper,
    val sink: SctpSink,
    val secret: ByteArray,
    /** SCTP packet bytes per datagram: 1452 fits Ethernet under IPv4 and UDP. */
    val mtu: Int = 1452,
    val rwnd: Int = 1 shl 20,
    /** The longest message the table puts together from fragments: one that would pass it ends its association. The feed's largest request is a 1 MiB body behind a 16 KiB head. */
    val maxMessage: Int = 4 shl 20,
    val rtoInitialNanos: Long = 1_000_000_000L,
    /** QUIC's kGranularity (RFC 9002): the least variance term in the PTO, and the least loss delay. */
    val granularityNanos: Long = 1_000_000L,
    /** The peer's ACK delay in the PTO, QUIC's max_ack_delay default: a SACK leaves at the end of the wake its DATA came in. */
    val maxAckDelayNanos: Long = 25_000_000L,
    val rtoMaxNanos: Long = 60_000_000_000L,
    val maxRetransmissions: Int = 10,
    /** A cookie older than this on the owner's monotonic clock is refused (RFC 9260 Valid.Cookie.Life). */
    val cookieLifeNanos: Long = 60_000_000_000L,
    val random: Random = Random.Default,
    /** Streams offered each way in INIT and INIT ACK; an association gets the least of this and the peer's. */
    val streams: Int = 1,
) {
    init { require(streams in 1..0xffff) { "streams: $streams" } }

    val tags = TagTable()
    val pool = MessagePool()
    /** [writeSack]'s gap blocks: start and end pairs, at most [MAX_GAP_BLOCKS] of them. */
    val sackGaps = IntArray(2 * MAX_GAP_BLOCKS)
    val writer = SctpPacketWriter(ByteArray(mtu))
    var dirty = arrayOfNulls<SctpTcb>(256)
    var dirtyCount = 0
    var timed = arrayOfNulls<SctpTcb>(256)
    var timedCount = 0
    /** Packets refused: checksum, port, unknown tag, malformed. */
    var dropped = 0L
    /** Largest DATA value per chunk under [mtu]. */
    val maxData = mtu - SCTP_HEADER - DATA_HEADER

    val count: Int get() = tags.count

    fun newTag(): VerificationTag {
        while (true) {
            val t = random.nextInt()
            if (t != 0 && tags[t] == null) return t
        }
    }

    fun markDirty(t: SctpTcb) {
        if (t.dirty) return
        t.dirty = true
        if (dirtyCount == dirty.size) dirty = dirty.copyOf(dirtyCount * 2)
        dirty[dirtyCount++] = t
    }

    /** The PTO (T1 or T3) from [now], or the loss timer when that comes first. */
    fun arm(t: SctpTcb, now: Long) {
        t.deadline = now + t.rto
        if (t.lossOn && t.lossAt - t.deadline < 0) t.deadline = t.lossAt
        t.timerOn = true
        if (t.listed) return
        t.listed = true
        if (timedCount == timed.size) timed = timed.copyOf(timedCount * 2)
        timed[timedCount++] = t
    }

    fun begin(t: SctpTcb, rto: Long) {
        t.rto = rto
        t.cwnd = minOf(4 * mtu, maxOf(2 * mtu, 4380))
        t.ssthresh = t.peerRwnd
    }

    /** The earliest armed T1/T3 deadline on the owner's clock, or Long.MAX_VALUE when none is armed. */
    fun nextDeadline(): Long {
        var d = Long.MAX_VALUE
        for (k in 0 until timedCount) {
            val t = timed[k]!!
            if (t.timerOn && t.deadline < d) d = t.deadline
        }
        return d
    }

    // ── Client side ───────────────────────────────────────────────────────────

    /** INIT toward [path]:[peerPort]; [SctpUpper.associated] follows once the COOKIE ACK arrives. */
    fun connect(path: SctpPath, peerPort: Int, now: Long): SctpTcb {
        val t = SctpTcb(this)
        t.localTag = newTag()
        t.path = path
        t.peerPort = peerPort
        t.localInitTsn = random.nextInt()
        t.nextTsn = t.localInitTsn
        t.ackedTsn = t.localInitTsn - 1
        t.state = SctpState.COOKIE_WAIT
        t.rto = rtoInitialNanos
        tags.put(t.localTag, t)
        sendInit(t)
        arm(t, now)
        return t
    }

    fun sendInit(t: SctpTcb) {
        writer.begin(localPort, t.peerPort, 0)
        writer.init(ChunkType.INIT, t.localTag, rwnd, streams, streams, t.localInitTsn)
        sink.send(t.path, writer.buffer, writer.seal())
    }

    // ── Upper-layer calls ─────────────────────────────────────────────────────

    /**
     * Queues one message on the association's stream, fragmented to fit [mtu]; it leaves at the next [flush] as far as
     * the windows allow. [bytes] is copied: the caller may reuse it.
     */
    fun send(t: SctpTcb, ppid: Ppid, bytes: ByteArray, offset: Int, length: Int, stream: Int = 0) {
        val msg = pool.lease(length)
        bytes.copyInto(msg, 0, offset, offset + length)
        sendLeased(t, ppid, msg, length, stream)
    }

    /**
     * [send] of the first [length] bytes of [msg], which the table takes: [msg] comes from [pool] ([MessagePool.lease])
     * and goes back to it once acknowledged, so the caller neither reads nor writes it again.
     */
    fun sendLeased(t: SctpTcb, ppid: Ppid, msg: ByteArray, length: Int, stream: Int = 0) {
        check(t.state == SctpState.ESTABLISHED || t.state == SctpState.COOKIE_ECHOED || t.state == SctpState.COOKIE_WAIT) {
            "send on ${t.state}"
        }
        require(stream in 0 until t.streams) { "stream $stream of ${t.streams}" }
        val sid = if (t.streams == 1) 0 else (stream shl 16) or (t.ssnOut[stream]++ and 0xffff)
        var at = 0
        do {
            val n = minOf(maxData, length - at)
            if (t.tail - t.head == t.qTsn.size) t.grow()
            val i = t.tail and (t.qTsn.size - 1)
            var flags = 0
            if (at == 0) flags = flags or DataFlags.B
            if (at + n == length) flags = flags or DataFlags.E
            t.qTsn[i] = t.nextTsn++
            t.qFlags[i] = flags
            t.qPpid[i] = ppid
            t.qOff[i] = at
            t.qLen[i] = n
            t.qGapAcked[i] = false
            t.qMiss[i] = 0
            t.qSentAt[i] = 0L
            t.qMsg[i] = msg
            t.qSid[i] = sid
            t.tail++
            at += n
        } while (at < length)
        markDirty(t)
    }

    /** SHUTDOWN once everything queued is acknowledged (RFC 9260 §9.2). */
    fun close(t: SctpTcb) {
        if (t.closing || t.state != SctpState.ESTABLISHED) return
        t.closing = true
        t.state = SctpState.SHUTDOWN_PENDING
        markDirty(t)
    }

    /** ABORT now: the peer drops the association at once. */
    fun abort(t: SctpTcb) {
        writer.begin(localPort, t.peerPort, t.peerTag)
        writer.bare(ChunkType.ABORT)
        sink.send(t.path, writer.buffer, writer.seal())
        release(t)
    }

    fun release(t: SctpTcb) {
        if (t.state == SctpState.CLOSED && tags[t.localTag] !== t) return
        t.state = SctpState.CLOSED
        tags.remove(t.localTag)
        t.timerOn = false
        for (c in t.head until t.tail) t.qMsg[c and (t.qMsg.size - 1)] = null
        t.head = t.tail
        upper.closed(t)
    }

    // ── Receive ───────────────────────────────────────────────────────────────

    /** One datagram of the wake from [path]. */
    fun receive(p: ByteArray, length: Int, path: SctpPath, now: Long) {
        if (length < SCTP_HEADER + 4 || !sctpChecksumValid(p, length) || p.destinationPort() != localPort) { dropped++; return }
        val tag = p.verificationTag()
        if (p.chunkType(SCTP_HEADER) == ChunkType.INIT) {
            if (tag == 0) answerInit(p, length, path, now) else dropped++
            return
        }
        var t: SctpTcb? = tags[tag]
        p.forEachChunk(length) { type, flags, at, len ->
            if (type == ChunkType.COOKIE_ECHO) {
                if (t == null) t = acceptCookie(p, at, len, tag, path, now) ?: run { dropped++; return }
                else if (t!!.state == SctpState.ESTABLISHED) { t!!.control = t!!.control or SctpTcb.SEND_COOKIE_ACK; markDirty(t!!) }
                return@forEachChunk
            }
            val tcb = t ?: run { dropped++; return }
            if (tcb.path != path) tcb.path = sink.keep(path)
            when (type) {
                ChunkType.DATA -> data(tcb, p, flags, at, len)
                ChunkType.SACK -> sack(tcb, p, at, len, now)
                ChunkType.INIT_ACK -> initAck(tcb, p, at, len, now)
                ChunkType.COOKIE_ACK -> if (tcb.state == SctpState.COOKIE_ECHOED) established(tcb, now)
                ChunkType.SHUTDOWN -> shutdown(tcb, p, at)
                ChunkType.SHUTDOWN_ACK -> {
                    writer.begin(localPort, tcb.peerPort, tcb.peerTag)
                    writer.bare(ChunkType.SHUTDOWN_COMPLETE)
                    sink.send(tcb.path, writer.buffer, writer.seal())
                    release(tcb)
                    return
                }
                ChunkType.SHUTDOWN_COMPLETE, ChunkType.ABORT -> { release(tcb); return }
                else -> {
                    // RFC 9260 §3.2: the upper two type bits say whether an unknown chunk stops the packet.
                    if (type ushr 6 == 0 || type ushr 6 == 1) return
                }
            }
        }
    }

    /** INIT: an INIT ACK whose cookie holds everything the association needs; no TCB yet. */
    fun answerInit(p: ByteArray, length: Int, path: SctpPath, now: Long) {
        val at = SCTP_HEADER
        if (p.chunkLength(at) < INIT_FIXED || at + INIT_FIXED > length) { dropped++; return }
        val peerTag = p.initTag(at)
        if (peerTag == 0) { dropped++; return }
        val localTag = newTag()
        val localTsn = random.nextInt()
        val c = ByteArray(COOKIE_FIELDS + COOKIE_MAC)
        c.putNet32(0, localTag)
        c.putNet32(4, peerTag)
        c.putNet32(8, localTsn)
        c.putNet32(12, p.initTsn(at))
        c.putNet32(16, p.initRwnd(at))
        c.putNet16(20, p.sourcePort())
        c.putNet16(22, agreed(p.initOutboundStreams(at), p.initInboundStreams(at)))
        c.putNet32(24, (now ushr 32).toInt())
        c.putNet32(28, now.toInt())
        hmacSha256(secret, c.copyOf(COOKIE_FIELDS)).copyInto(c, COOKIE_FIELDS, 0, COOKIE_MAC)
        writer.begin(localPort, p.sourcePort(), peerTag)
        writer.init(ChunkType.INIT_ACK, localTag, rwnd, streams, streams, localTsn, c)
        sink.send(path, writer.buffer, writer.seal())
    }

    /** COOKIE ECHO with a valid MAC and age: the TCB the cookie describes, ESTABLISHED, its COOKIE ACK queued. */
    fun acceptCookie(p: ByteArray, at: Int, len: Int, tag: VerificationTag, path: SctpPath, now: Long): SctpTcb? {
        val from = at + 4
        if (len - 4 != COOKIE_FIELDS + COOKIE_MAC) return null
        val fields = p.copyOfRange(from, from + COOKIE_FIELDS)
        val mac = hmacSha256(secret, fields)
        for (i in 0 until COOKIE_MAC) if (mac[i] != p[from + COOKIE_FIELDS + i]) return null
        if (fields.net32(0) != tag) return null
        val created = (fields.net32(24).toLong() shl 32) or (fields.net32(28).toLong() and 0xffffffffL)
        if (now - created > cookieLifeNanos) return null
        if (tags[tag] != null) return null
        val t = SctpTcb(this)
        t.localTag = tag
        t.peerTag = fields.net32(4)
        t.localInitTsn = fields.net32(8)
        t.nextTsn = t.localInitTsn
        t.ackedTsn = t.localInitTsn - 1
        t.cumTsn = fields.net32(12) - 1
        t.peerRwnd = fields.net32(16)
        t.peerPort = fields.net16(20)
        open(t, fields.net16(22))
        t.path = sink.keep(path)
        begin(t, rtoInitialNanos)
        tags.put(tag, t)
        t.state = SctpState.ESTABLISHED
        t.control = t.control or SctpTcb.SEND_COOKIE_ACK
        markDirty(t)
        upper.associated(t)
        return t
    }

    fun initAck(t: SctpTcb, p: ByteArray, at: Int, len: Int, now: Long) {
        if (t.state != SctpState.COOKIE_WAIT) return
        val found = p.stateCookie(at, len)
        if (found < 0) return
        val from = (found ushr 32).toInt()
        t.peerTag = p.initTag(at)
        t.peerRwnd = p.initRwnd(at)
        t.cumTsn = p.initTsn(at) - 1
        open(t, agreed(p.initOutboundStreams(at), p.initInboundStreams(at)))
        t.cookie = p.copyOfRange(from, from + found.toInt())
        t.state = SctpState.COOKIE_ECHOED
        begin(t, rtoInitialNanos)
        t.control = t.control or SctpTcb.SEND_COOKIE_ECHO
        arm(t, now)
        markDirty(t)
    }

    /** The streams of an association with a peer that offers [outbound] and takes [inbound]: one at least. */
    fun agreed(outbound: Int, inbound: Int): Int = maxOf(1, minOf(streams, outbound, inbound))

    /** [count] streams for [t]; a cookie from before streams were agreed says 0, which is one. */
    fun open(t: SctpTcb, count: Int) {
        t.streams = maxOf(1, minOf(streams, count))
        if (t.streams > 1) { t.ssnOut = IntArray(t.streams); t.ssnIn = IntArray(t.streams) }
    }

    fun established(t: SctpTcb, now: Long) {
        t.state = SctpState.ESTABLISHED
        t.cookie = null
        // A T1 retransmission of the COOKIE ECHO can still wait for the next flush: the COOKIE ACK ends it.
        t.control = t.control and SctpTcb.SEND_COOKIE_ECHO.inv()
        t.retransmissions = 0
        if (t.flight > 0) arm(t, now) else t.timerOn = false
        upper.associated(t)
        if (t.queued > 0) markDirty(t)
    }

    /**
     * One DATA chunk: in order it is delivered (with any held chunks it unblocks), ahead of order it is held. A stream
     * the association did not agree ends it (RFC 9260 §6.5 has an ERROR; the peer broke the handshake's terms). While
     * the layer above holds bytes ([SctpTcb.taken]), a chunk past the window that leaves is dropped and sent again.
     */
    fun data(t: SctpTcb, p: ByteArray, flags: Int, at: Int, len: Int) {
        if (len < DATA_HEADER || t.state == SctpState.COOKIE_WAIT || t.state == SctpState.CLOSED) return
        val tsn = p.dataTsn(at)
        t.sackDue = true
        markDirty(t)
        val d = tsnDistance(tsn, t.cumTsn)
        if (d <= 0) return
        val stream = p.dataStream(at)
        if (stream >= t.streams) { abort(t); return }
        val sid = if (t.streams == 1) 0 else (stream shl 16) or p.dataSsn(at)
        val n = len - DATA_HEADER
        if (t.taken > 0 && t.taken + t.oooBytes + n > rwnd) return
        if (d > 1) {
            hold(t, tsn, flags, p.dataPpid(at), sid, p, at + DATA_HEADER, n)
            if (t.streams > 1) ahead(t)
            return
        }
        deliver(t, flags, p.dataPpid(at), sid, p, at + DATA_HEADER, n)
        t.cumTsn = tsn
        while (t.state != SctpState.CLOSED && t.oooCount > 0 && t.oooTsn[0] == t.cumTsn + 1) {
            val data = t.oooData[0]!!
            t.oooBytes -= data.size
            if (data !== SctpTcb.DELIVERED) deliver(t, t.oooFlags[0], t.oooPpid[0], t.oooSid[0], data, 0, data.size)
            t.cumTsn++
            t.oooTsn.copyInto(t.oooTsn, 0, 1, t.oooCount)
            t.oooFlags.copyInto(t.oooFlags, 0, 1, t.oooCount)
            t.oooPpid.copyInto(t.oooPpid, 0, 1, t.oooCount)
            t.oooData.copyInto(t.oooData, 0, 1, t.oooCount)
            t.oooSid.copyInto(t.oooSid, 0, 1, t.oooCount)
            t.oooCount--
            t.oooData[t.oooCount] = null
        }
        if (t.streams > 1 && t.oooCount > 0 && t.state != SctpState.CLOSED) ahead(t)
    }

    /**
     * Whole messages held ahead of order whose stream has delivered every earlier one (their SSN is the next): up they
     * go, and their chunks stay as [SctpTcb.DELIVERED] until the gap below fills. Repeats while one goes up, since it
     * may make the next of its stream the next.
     */
    fun ahead(t: SctpTcb) {
        var moved = true
        while (moved && t.state != SctpState.CLOSED) {
            moved = false
            var i = 0
            while (i < t.oooCount) {
                val sid = t.oooSid[i]
                val stream = sid ushr 16
                if (t.oooData[i] === SctpTcb.DELIVERED || t.oooFlags[i] and DataFlags.B == 0 || sid and 0xffff != t.ssnIn[stream]) { i++; continue }
                var e = i
                while (t.oooFlags[e] and DataFlags.E == 0 && e + 1 < t.oooCount && t.oooTsn[e + 1] == t.oooTsn[e] + 1 && t.oooSid[e + 1] == sid) e++
                if (t.oooFlags[e] and DataFlags.E == 0) { i = e + 1; continue }
                var size = 0
                for (k in i..e) size += t.oooData[k]!!.size
                if (size > maxMessage) { abort(t); return }
                val whole = if (i == e) t.oooData[i]!! else ByteArray(size).also { m ->
                    var w = 0
                    for (k in i..e) { val c = t.oooData[k]!!; c.copyInto(m, w); w += c.size }
                }
                for (k in i..e) t.oooData[k] = SctpTcb.DELIVERED
                t.oooBytes -= size
                t.ssnIn[stream] = (t.ssnIn[stream] + 1) and 0xffff
                t.inStream = stream
                upper.message(t, t.oooPpid[i], whole, 0, size)
                moved = true
                i = e + 1
            }
        }
    }

    /**
     * The layer above holds [count] more bytes of [t]'s messages (positive) or gave them back (negative): what it holds
     * closes the advertised window, so a reader slower than the peer slows the peer rather than gathering its bytes.
     * A window that opens past a packet sends a SACK at the next flush.
     */
    fun taken(t: SctpTcb, count: Int) {
        val before = rwnd - t.oooBytes - t.taken
        t.taken = maxOf(0, t.taken + count)
        if (count < 0 && before < mtu && rwnd - t.oooBytes - t.taken >= mtu && t.state != SctpState.CLOSED) { t.sackDue = true; markDirty(t) }
    }

    /**
     * A whole message straight from the packet; fragments gather in [SctpTcb.reasm] until E. A message that would
     * pass [maxMessage] ends the association (RFC 9260 §3.3.10.4: out of resource); the bytes held are not the peer's
     * to choose.
     */
    fun deliver(t: SctpTcb, flags: Int, ppid: Ppid, sid: Int, src: ByteArray, from: Int, n: Int) {
        val b = flags and DataFlags.B != 0
        val e = flags and DataFlags.E != 0
        if (e && t.streams > 1) {
            val stream = sid ushr 16
            t.ssnIn[stream] = ((sid and 0xffff) + 1) and 0xffff
            t.inStream = stream
        }
        if (b && e) { upper.message(t, ppid, src, from, n); return }
        if (b) { t.reasmLength = 0; t.reasmPpid = ppid }
        if (t.reasmLength + n > maxMessage) { abort(t); return }
        if (t.reasm.size < t.reasmLength + n) t.reasm = t.reasm.copyOf(maxOf(t.reasm.size * 2, t.reasmLength + n, 4096))
        src.copyInto(t.reasm, t.reasmLength, from, from + n)
        t.reasmLength += n
        if (e) {
            upper.message(t, t.reasmPpid, t.reasm, 0, t.reasmLength)
            t.reasmLength = 0
        }
    }

    /**
     * A chunk ahead of order, kept sorted by TSN; a duplicate is dropped. So is a chunk the receive window or
     * [MAX_HELD] has no room for: the next SACK still reports the gap and the peer sends it again.
     */
    fun hold(t: SctpTcb, tsn: Tsn, flags: Int, ppid: Ppid, sid: Int, src: ByteArray, from: Int, n: Int) {
        var i = 0
        while (i < t.oooCount && tsnDistance(t.oooTsn[i], tsn) < 0) i++
        if (i < t.oooCount && t.oooTsn[i] == tsn) return
        if (t.oooCount >= MAX_HELD || t.oooBytes + n > rwnd) return
        if (t.oooCount == t.oooTsn.size) {
            val cap = maxOf(8, t.oooCount * 2)
            t.oooTsn = t.oooTsn.copyOf(cap); t.oooFlags = t.oooFlags.copyOf(cap)
            t.oooPpid = t.oooPpid.copyOf(cap); t.oooData = t.oooData.copyOf(cap); t.oooSid = t.oooSid.copyOf(cap)
        }
        t.oooTsn.copyInto(t.oooTsn, i + 1, i, t.oooCount)
        t.oooFlags.copyInto(t.oooFlags, i + 1, i, t.oooCount)
        t.oooPpid.copyInto(t.oooPpid, i + 1, i, t.oooCount)
        t.oooData.copyInto(t.oooData, i + 1, i, t.oooCount)
        t.oooSid.copyInto(t.oooSid, i + 1, i, t.oooCount)
        t.oooTsn[i] = tsn; t.oooFlags[i] = flags; t.oooPpid[i] = ppid; t.oooSid[i] = sid; t.oooData[i] = src.copyOfRange(from, from + n)
        t.oooCount++
        t.oooBytes += n
    }

    /**
     * SACK: the cumulative point frees the ring's head, gap blocks mark later chunks, the windows move. Fast retransmit
     * (RFC 9260 §7.2.4): a chunk still missing below the highest TSN this SACK newly acknowledges (HTNA) takes a miss
     * indication; the third marks it, and the next flush sends it ahead of new DATA. The first mark outside Fast
     * Recovery halves cwnd and starts Fast Recovery, which lasts until the cumulative TSN passes everything then in
     * flight; cwnd does not grow during it.
     */
    fun sack(t: SctpTcb, p: ByteArray, at: Int, len: Int, now: Long) {
        if (len < 16) return
        val cum = p.sackCumulative(at)
        t.peerRwnd = p.sackRwnd(at)
        val mask = t.qTsn.size - 1
        var acked = 0
        // The highest TSN this SACK newly acknowledges, valid once [fresh].
        var newest: Tsn = cum
        var fresh = false
        if (tsnDistance(cum, t.ackedTsn) > 0) {
            // To the tail, not to [sent]: after a T3 reset the peer may acknowledge chunks sent before it.
            while (t.head < t.tail && tsnDistance(t.qTsn[t.head and mask], cum) <= 0) {
                val i = t.head and mask
                if (!t.qGapAcked[i] && t.head < t.sent) { acked += t.qLen[i]; newest = t.qTsn[i]; fresh = true }
                // The chunk that ends its message: every chunk of it is behind the head now, so the array is free.
                val done = t.qMsg[i]
                if (done != null && t.qFlags[i] and DataFlags.E != 0) pool.release(done)
                t.qMsg[i] = null
                t.head++
            }
            if (t.sent < t.head) t.sent = t.head
            t.ackedTsn = cum
            if (t.timing && tsnDistance(t.timedTsn, cum) <= 0) { sample(t, now - t.timedAt); t.timing = false }
            t.retransmissions = 0
        }
        val gaps = p.sackGaps(at)
        var g = 0
        while (g < gaps && 16 + 4 * g + 4 <= len) {
            val from = p.sackGapStart(at, g)
            val to = p.sackGapEnd(at, g)
            for (c in t.head until t.sent) {
                val i = c and mask
                val off = tsnDistance(t.qTsn[i], cum)
                if (off in from..to && !t.qGapAcked[i]) {
                    t.qGapAcked[i] = true
                    acked += t.qLen[i]
                    if (!fresh || tsnDistance(t.qTsn[i], newest) > 0) { newest = t.qTsn[i]; fresh = true }
                }
            }
            g++
        }
        if (t.recovering && tsnDistance(cum, t.recoverTsn) >= 0) t.recovering = false
        var marked = false
        if (fresh && gaps > 0) {
            for (c in t.head until t.sent) {
                val i = c and mask
                if (tsnDistance(t.qTsn[i], newest) >= 0) break
                if (t.qGapAcked[i] || t.qMiss[i] < 0 || t.qMiss[i] >= SctpTcb.MARKED) continue
                if (++t.qMiss[i] == SctpTcb.MARKED) marked = true
            }
        }
        if (detectLoss(t, now)) marked = true
        if (marked) lost(t)
        if (acked > 0) {
            t.flight = maxOf(0, t.flight - acked)
            if (!t.recovering) {
                if (t.cwnd <= t.ssthresh) t.cwnd += minOf(acked, mtu)
                else {
                    t.partialAcked += acked
                    if (t.partialAcked >= t.cwnd) { t.partialAcked -= t.cwnd; t.cwnd += mtu }
                }
            }
        }
        if (t.head == t.sent) t.timerOn = false else arm(t, now)
        if (t.queued > 0 || t.closing) markDirty(t)
    }

    /**
     * Time threshold (RFC 9002 §6.1.2): a chunk below the highest one the peer holds in a gap block is lost once 9/8 of
     * max(srtt, latest RTT), at least [granularityNanos], has passed since it left; the earliest of the others sets the
     * loss timer. Chunks already fast retransmitted wait for the PTO. True when one was marked.
     */
    fun detectLoss(t: SctpTcb, now: Long): Boolean {
        t.lossOn = false
        val mask = t.qTsn.size - 1
        var top = t.sent - 1
        while (top >= t.head && !t.qGapAcked[top and mask]) top--
        if (top < t.head) return false
        val delay = maxOf(9 * maxOf(t.srtt, t.latestRtt) / 8, granularityNanos)
        var marked = false
        for (c in t.head until top) {
            val i = c and mask
            if (t.qGapAcked[i] || t.qMiss[i] < 0 || t.qMiss[i] >= SctpTcb.MARKED) continue
            val due = t.qSentAt[i] + delay
            if (now - due >= 0) { t.qMiss[i] = SctpTcb.MARKED; marked = true }
            else if (!t.lossOn || due - t.lossAt < 0) { t.lossOn = true; t.lossAt = due }
        }
        return marked
    }

    /** Marked chunks go at the next flush; the first loss outside Fast Recovery halves cwnd and starts it. */
    fun lost(t: SctpTcb) {
        t.fastPending = true
        if (t.recovering) return
        t.ssthresh = maxOf(t.cwnd / 2, 4 * mtu)
        t.cwnd = t.ssthresh
        t.partialAcked = 0
        t.recovering = true
        t.recoverTsn = t.qTsn[(t.sent - 1) and (t.qTsn.size - 1)]
    }

    /** RFC 9260 §6.3.1 smoothed RTT; the RTO is QUIC's PTO (RFC 9002 §6.2.1), with no RTO.Min beneath it. */
    fun sample(t: SctpTcb, r: Long) {
        t.latestRtt = r
        if (t.srtt == 0L) { t.srtt = r; t.rttvar = r / 2 }
        else {
            t.rttvar = (3 * t.rttvar + kotlin.math.abs(t.srtt - r)) / 4
            t.srtt = (7 * t.srtt + r) / 8
        }
        t.rto = minOf(t.srtt + maxOf(4 * t.rttvar, granularityNanos) + maxAckDelayNanos, rtoMaxNanos)
    }

    fun shutdown(t: SctpTcb, p: ByteArray, at: Int) {
        if (t.state != SctpState.ESTABLISHED && t.state != SctpState.SHUTDOWN_PENDING && t.state != SctpState.SHUTDOWN_SENT) return
        t.state = SctpState.SHUTDOWN_RECEIVED
        t.closing = true
        markDirty(t)
    }

    // ── Drain ─────────────────────────────────────────────────────────────────

    /**
     * End of the wake: the timers first, so what they mark leaves now; then for each association touched, one packet
     * or more with its control chunks, a SACK when DATA arrived, and DATA as far as min(cwnd, peer rwnd) allows.
     */
    fun flush(now: Long) {
        expire(now)
        var k = 0
        while (k < dirtyCount) {
            val t = dirty[k]!!
            dirty[k] = null
            t.dirty = false
            if (tags[t.localTag] === t) drain(t, now)
            k++
        }
        dirtyCount = 0
    }

    fun drain(t: SctpTcb, now: Long) {
        writer.begin(localPort, t.peerPort, t.peerTag)
        if (t.control and SctpTcb.SEND_COOKIE_ECHO != 0) {
            val c = t.cookie!!
            writer.cookieEcho(c, 0, c.size)
        }
        if (t.control and SctpTcb.SEND_COOKIE_ACK != 0) writer.bare(ChunkType.COOKIE_ACK)
        t.control = t.control and (SctpTcb.SEND_COOKIE_ECHO or SctpTcb.SEND_COOKIE_ACK).inv()
        if (t.sackDue) {
            writeSack(t)
            t.sackDue = false
        }
        if (t.state == SctpState.ESTABLISHED || t.state == SctpState.SHUTDOWN_PENDING || t.state == SctpState.SHUTDOWN_RECEIVED ||
            t.state == SctpState.COOKIE_ECHOED) {
            val mask = t.qTsn.size - 1
            if (t.fastPending) fastRetransmit(t, now)
            while (t.sent < t.tail) {
                val i = t.sent and mask
                val n = t.qLen[i]
                if (t.flight > 0 && (t.flight + n > t.cwnd || n > t.peerRwnd)) break
                if (!writer.room(DATA_HEADER + n)) { emit(t); writer.begin(localPort, t.peerPort, t.peerTag) }
                if (!t.qGapAcked[i]) {
                    writer.data(t.qTsn[i], t.qSid[i] ushr 16, t.qSid[i] and 0xffff, t.qPpid[i], t.qFlags[i], t.qMsg[i]!!, t.qOff[i], n)
                    t.qSentAt[i] = now
                    t.flight += n
                    t.peerRwnd = maxOf(0, t.peerRwnd - n)
                    if (!t.timing) { t.timing = true; t.timedTsn = t.qTsn[i]; t.timedAt = now }
                }
                t.sent++
            }
            if (t.sent > t.head && !t.timerOn) arm(t, now)
        }
        if (t.closing && t.head == t.tail) {
            if (t.state == SctpState.SHUTDOWN_PENDING) {
                if (!writer.room(8)) { emit(t); writer.begin(localPort, t.peerPort, t.peerTag) }
                writer.shutdown(t.cumTsn)
                t.state = SctpState.SHUTDOWN_SENT
                arm(t, now)
            } else if (t.state == SctpState.SHUTDOWN_RECEIVED) {
                if (!writer.room(4)) { emit(t); writer.begin(localPort, t.peerPort, t.peerTag) }
                writer.bare(ChunkType.SHUTDOWN_ACK)
                t.state = SctpState.SHUTDOWN_ACK_SENT
                arm(t, now)
            }
        }
        if (!writer.empty) emit(t)
    }

    /**
     * §7.2.4: the earliest [SctpTcb.MARKED] chunks, as many as one packet holds, regardless of cwnd; the rest wait for
     * the next flush (every SACK while chunks are queued brings one). T3 restarts when the first outstanding chunk goes
     * again, and Karn's rule drops a timed sample of a resent chunk.
     */
    fun fastRetransmit(t: SctpTcb, now: Long) {
        val mask = t.qTsn.size - 1
        var any = false
        var left = false
        for (c in t.head until t.sent) {
            val i = c and mask
            if (t.qMiss[i] != SctpTcb.MARKED) continue
            val n = t.qLen[i]
            if (!writer.room(DATA_HEADER + n)) {
                if (any) { left = true; break }
                emit(t)
                writer.begin(localPort, t.peerPort, t.peerTag)
            }
            writer.data(t.qTsn[i], t.qSid[i] ushr 16, t.qSid[i] and 0xffff, t.qPpid[i], t.qFlags[i], t.qMsg[i]!!, t.qOff[i], n)
            t.qMiss[i] = SctpTcb.FAST_SENT
            t.qSentAt[i] = now
            if (t.timing && t.timedTsn == t.qTsn[i]) t.timing = false
            if (c == t.head) arm(t, now)
            any = true
        }
        t.fastPending = left
    }

    /** The packet in [writer] goes to [t]'s path. */
    fun emit(t: SctpTcb) { sink.send(t.path, writer.buffer, writer.seal()) }

    /** SACK for [t]'s cumulative TSN, with gap blocks over the chunks held ahead of order. */
    fun writeSack(t: SctpTcb) {
        var blocks = 0
        val gaps = sackGaps
        var i = 0
        while (i < t.oooCount && blocks < MAX_GAP_BLOCKS) {
            val start = tsnDistance(t.oooTsn[i], t.cumTsn)
            var end = start
            while (i + 1 < t.oooCount && t.oooTsn[i + 1] == t.oooTsn[i] + 1) { i++; end++ }
            gaps[2 * blocks] = start; gaps[2 * blocks + 1] = end
            blocks++
            i++
        }
        writer.sack(t.cumTsn, maxOf(0, rwnd - t.oooBytes - t.taken), gaps, blocks)
    }

    /** T1 and T3-rtx (RFC 9260 §6.3.3): resend from the oldest unacknowledged chunk; too many and the TCB is dropped. */
    fun expire(now: Long) {
        var k = 0
        var keep = 0
        while (k < timedCount) {
            val t = timed[k]!!
            timed[k] = null
            k++
            if (!t.timerOn || tags[t.localTag] !== t) { t.timerOn = false; t.listed = false; continue }
            if (now - t.deadline < 0) { timed[keep++] = t; continue }
            if (t.lossOn && now - t.lossAt >= 0) {
                // The loss timer, not the PTO: chunks past the time threshold go again, with no backoff.
                if (detectLoss(t, now)) { lost(t); markDirty(t) }
                arm(t, now)
                timed[keep++] = t
                continue
            }
            if (++t.retransmissions > maxRetransmissions) { t.timerOn = false; t.listed = false; release(t); continue }
            t.rto = minOf(t.rto * 2, rtoMaxNanos)
            t.deadline = now + t.rto
            timed[keep++] = t
            when (t.state) {
                SctpState.COOKIE_WAIT -> sendInit(t)
                SctpState.COOKIE_ECHOED -> { t.control = t.control or SctpTcb.SEND_COOKIE_ECHO; t.sent = t.head; t.flight = 0; markDirty(t) }
                SctpState.SHUTDOWN_SENT -> { t.state = SctpState.SHUTDOWN_PENDING; markDirty(t) }
                SctpState.SHUTDOWN_ACK_SENT -> { t.state = SctpState.SHUTDOWN_RECEIVED; markDirty(t) }
                else -> {
                    // PTO (RFC 9002 §6.2): everything outstanding goes again from the oldest chunk. cwnd shrinks only on
                    // persistent congestion (§7.6), the third PTO in a row, and then to two packets.
                    if (t.retransmissions >= PERSISTENT_PTOS) {
                        t.ssthresh = maxOf(t.cwnd / 2, 4 * mtu)
                        t.cwnd = 2 * mtu
                        t.partialAcked = 0
                    }
                    t.flight = 0
                    t.timing = false
                    t.sent = t.head
                    t.recovering = false
                    t.fastPending = false
                    t.lossOn = false
                    val mask = t.qTsn.size - 1
                    for (c in t.head until t.tail) t.qMiss[c and mask] = 0
                    markDirty(t)
                }
            }
        }
        timedCount = keep
    }

    companion object {
        /** Consecutive PTOs that make persistent congestion (RFC 9002 §7.6, kPersistentCongestionThreshold). */
        const val PERSISTENT_PTOS = 3
        /** Gap blocks in one SACK. */
        const val MAX_GAP_BLOCKS = 64
        /** Chunks held ahead of order for one association, whatever their size: each takes a slot in four sorted arrays. */
        const val MAX_HELD = 4096
        /** Cookie fields: local tag, peer tag, local TSN, peer TSN, peer a_rwnd, peer port, streams agreed, creation time (8, owner's clock). */
        const val COOKIE_FIELDS = 32
        /** HMAC-SHA256 truncated to 128 bits. */
        const val COOKIE_MAC = 16
    }
}
