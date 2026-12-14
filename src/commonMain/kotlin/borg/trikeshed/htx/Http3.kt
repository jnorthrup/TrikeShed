package borg.trikeshed.htx

import borg.trikeshed.lib.*
import borg.trikeshed.sctp.Ppid
import borg.trikeshed.sctp.SctpTcb
import borg.trikeshed.sctp.SctpTcbTable
import borg.trikeshed.sctp.SctpUdpPort
import borg.trikeshed.sctp.SctpUpper
import borg.trikeshed.userspace.nio.channels.spi.ChannelOperations
import borg.trikeshed.userspace.nio.channels.spi.ReactorOperations
import borg.trikeshed.userspace.nio.platform.spi.platformGetRandom
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlin.coroutines.CoroutineContext

/** RFC 9114 §7 frames and RFC 9000 §16 variable-length integers. */
object Http3Frame {
    const val DATA = 0x0L
    const val HEADERS = 0x1L
    const val GOAWAY = 0x7L

    fun varint(value: Long): ByteArray {
        require(value in 0..0x3FFF_FFFF_FFFF_FFFFL) { "QUIC varint $value out of range" }
        val size = when { value < 0x40 -> 1; value < 0x4000 -> 2; value < 0x4000_0000 -> 4; else -> 8 }
        val out = ByteArray(size) { (value ushr (8 * (size - 1 - it))).toByte() }
        out[0] = (out[0].toInt() or ((size.countTrailingZeroBits()) shl 6)).toByte()
        return out
    }

    /** The varint at [at] of [bytes], below [end]: its value and the index after it. */
    fun varint(bytes: ByteArray, at: Int, end: Int): Join<Long, Int> {
        require(at < end) { "HTTP/3 varint cut short" }
        val size = 1 shl (bytes[at].toInt() and 0xFF ushr 6)
        require(at + size <= end) { "HTTP/3 varint cut short" }
        var value = (bytes[at].toLong() and 0x3F)
        for (i in 1 until size) value = (value shl 8) or (bytes[at + i].toLong() and 0xFF)
        return value j at + size
    }

    fun encode(type: Long, payload: ByteArray): ByteArray = varint(type) + varint(payload.size.toLong()) + payload

    /** Each whole frame of [bytes]: its type, and where its payload starts and how long it is. */
    inline fun each(bytes: ByteArray, frame: (type: Long, at: Int, length: Int) -> Unit) {
        var at = 0
        while (at < bytes.size) {
            val (type, afterType) = varint(bytes, at, bytes.size)
            val (length, payload) = varint(bytes, afterType, bytes.size)
            require(length <= bytes.size - payload) { "HTTP/3 frame of $length bytes runs past its message" }
            frame(type, payload, length.toInt())
            at = payload + length.toInt()
        }
    }
}

/** One SCTP message of an exchange's stream: its PPID and its bytes. */
class Http3Message(val ppid: Ppid, val bytes: ByteArray)

/**
 * The SCTP side under an [Http3Session]: one [table] whose calls all run on [owner], one dispatcher that is never
 * parallel, as the table is a single-thread state machine.
 */
interface Http3Carrier {
    val owner: CoroutineContext
    val table: SctpTcbTable

    /** Asks the owner to flush what the calls queued. */
    fun wake()

    /** Stops the owner once the association is gone. */
    suspend fun stop() {}
}

/**
 * HTTP/3 framing on one SCTP association: each request takes a stream of its own, sends its HEADERS (and DATA) as one
 * message, and reads HEADERS and DATA frames from the messages that come back on that stream until one arrives with
 * [PPID_HTX3_END]. A lost chunk holds back only its own stream (the table delivers a whole message as soon as its
 * stream's earlier ones are in). Stream 0 is the control stream; a GOAWAY there stops new requests.
 *
 * QPACK runs on its static table only, and the stream ends with a PPID where QUIC has FIN: no QUIC HTTP/3 server
 * speaks this, and nothing here encrypts. A message the caller holds counts against the receive window
 * ([SctpTcbTable.taken]) until it is consumed, so the peer sends no faster than the caller takes.
 *
 * Every table call runs on the carrier's owner. Drain stops new streams, joins the open exchanges, shuts the
 * association down (aborting it after [idleTimeoutMs]), stops the carrier and completes the supervisor.
 */
class Http3Session(
    val carrier: Http3Carrier,
    val tcb: SctpTcb,
    val idleTimeoutMs: Long,
    parentJob: Job? = null,
) : CoroutineContext.Element {
    override val key: CoroutineContext.Key<*> get() = Key
    val supervisor: CompletableJob = SupervisorJob(parentJob)
    /** Parent of every open exchange's Job; drain completes and joins it. */
    val open: CompletableJob = Job(supervisor)
    /** Completes at the COOKIE ACK, or when the association fails before it. */
    val associated: CompletableJob = Job()
    /** Completes on GOAWAY, at drain, when the association is gone or no stream is left: no exchange starts after it. */
    val closing: CompletableJob = Job()
    /** Completes when the association is gone. */
    val gone: CompletableJob = Job()
    /** Request streams not in use. */
    val free = Channel<Int>(Channel.UNLIMITED)
    /** Each request stream in use and the messages it has had; touched on the owner only. */
    val inbound = HashMap<Int, Channel<Http3Message>>()
    /** Streams given up mid-response: a late message may still come on them, so they take no new request. Owner only. */
    var retired = 0

    val usable: Boolean get() = !closing.isCompleted

    /** Waits for the association, then every agreed stream past the control stream takes requests. */
    suspend fun start() {
        withTimeout(idleTimeoutMs) { associated.join() }
        check(!gone.isCompleted) { "the SCTP association closed before it was established" }
        check(tcb.streams > 1) { "the peer agreed to one SCTP stream, which leaves none for requests" }
        for (stream in 1 until tcb.streams) free.trySend(stream)
    }

    /** [SctpUpper.message], on the owner. */
    fun message(stream: Int, ppid: Ppid, bytes: ByteArray, offset: Int, length: Int) {
        val copy = bytes.copyOfRange(offset, offset + length)
        if (stream == 0) { Http3Frame.each(copy) { type, _, _ -> if (type == Http3Frame.GOAWAY) closing.complete() }; return }
        val events = inbound[stream] ?: return
        carrier.table.taken(tcb, length)
        events.trySend(Http3Message(ppid, copy))
    }

    /** [SctpUpper.closed], on the owner. */
    fun closed() {
        closing.complete()
        val failure = IllegalStateException("the SCTP association closed")
        inbound.values.forEach { it.close(failure) }
        free.close(failure)
        gone.complete()
        associated.complete()
    }

    /** One request on a free stream: its HEADERS and DATA as one message, then the response to [sink] or into the result. */
    suspend fun exchange(request: HtxRequest, sink: HtxBodySink?, idleMs: Long): HtxResponse {
        check(usable) { "HTTP/3 session is closing" }
        val held = Job(open)
        try {
            val stream = withTimeout(idleMs) { free.receive() }
            val events = Channel<Http3Message>(Channel.UNLIMITED)
            val body = request.body.toArray()
            val fields = Http2Session.fields(request).map { if (it.a == ":scheme") ":scheme" j "http" else it }
            val message = Http3Frame.encode(Http3Frame.HEADERS, Qpack.encode(fields)) +
                if (body.isEmpty()) ByteArray(0) else Http3Frame.encode(Http3Frame.DATA, body)
            withContext(carrier.owner) {
                check(!gone.isCompleted) { "the SCTP association closed" }
                inbound[stream] = events
                carrier.table.send(tcb, PPID_HTX3_END, message, 0, message.size, stream)
            }
            carrier.wake()
            var whole = false
            try {
                return receive(events, request, sink, idleMs).also { whole = true }
            } finally {
                withContext(NonCancellable + carrier.owner) {
                    inbound.remove(stream)
                    events.close()
                    // Messages the caller never took still hold the window.
                    var untaken = 0
                    while (true) untaken += events.tryReceive().getOrNull()?.bytes?.size ?: break
                    if (untaken > 0) carrier.table.taken(tcb, -untaken)
                    if (whole) free.trySend(stream) else if (++retired == tcb.streams - 1) closing.complete()
                }
                carrier.wake()
            }
        } finally {
            held.complete()
        }
    }

    /** The stream's messages: interim heads passed over, the final head offered to [sink], the body to it or into the response. */
    suspend fun receive(events: Channel<Http3Message>, request: HtxRequest, sink: HtxBodySink?, idleMs: Long): HtxResponse {
        var head: HtxResponseHead? = null
        var streamed = false
        var gathered: HtxBodyBuffer? = null
        while (true) {
            val message = withTimeout(idleMs) { events.receive() }
            val bytes = message.bytes
            try {
                Http3Frame.each(bytes) { type, at, length ->
                    when (type) {
                        Http3Frame.HEADERS -> if (head == null) {
                            val fields = Qpack.decode(bytes.copyOfRange(at, at + length))
                            val status = checkNotNull(fields.firstOrNull { it.a == ":status" }?.b?.toIntOrNull()) { "HTTP/3 response without a :status" }
                            if (status !in 100..199) {
                                val final = HtxResponseHead(status, fields.filterNot { it.a.startsWith(":") }.toSeries())
                                head = final
                                streamed = sink != null && request.method != HtxMethod.HEAD && sink.open(final)
                                if (!streamed) gathered = HtxBodyBuffer(request.maxResponseBytes)
                            }
                        }
                        Http3Frame.DATA -> {
                            checkNotNull(head) { "HTTP/3 DATA before a response head" }
                            if (length > 0) if (streamed) sink!!.accept(bytes, at, length) else gathered!!.chunk(bytes, at, length)
                        }
                    }
                }
            } finally {
                // Consumed, or given up with the stream: either way it no longer holds the window.
                withContext(NonCancellable + carrier.owner) { carrier.table.taken(tcb, -bytes.size) }
                carrier.wake()
            }
            if (message.ppid == PPID_HTX3_END) {
                val final = checkNotNull(head) { "HTTP/3 stream ended without a response head" }
                return HtxResponse(final.status, gathered?.series() ?: emptyHtxBody(), final.headers)
            }
        }
    }

    /** Stops new streams, joins the open ones, shuts the association down, stops the carrier, then the supervisor. */
    suspend fun drain() = withContext(NonCancellable) {
        closing.complete()
        open.complete()
        open.join()
        withContext(carrier.owner) { carrier.table.close(tcb) }
        carrier.wake()
        if (withTimeoutOrNull(idleTimeoutMs) { gone.join() } == null)
            withContext(carrier.owner) { if (!gone.isCompleted) carrier.table.abort(tcb) }
        carrier.stop()
        supervisor.complete()
        supervisor.join()
    }

    companion object Key : CoroutineContext.Key<Http3Session> {
        /** Streams each association offers: the control stream and 63 request streams. */
        const val STREAMS = 64

        /**
         * A session toward [host]:[port] on an SCTP/UDP port of its own, on a free port from 49152; its owner loop runs
         * on one thread of [Dispatchers.Default]. Datagrams need [channels] that send and receive them (the native
         * targets' uring; the JVM's channel operations have none).
         */
        suspend fun open(
            channels: ChannelOperations,
            reactor: ReactorOperations,
            host: String,
            port: Int,
            idleTimeoutMs: Long,
            parentJob: Job? = null,
        ): Http3Session {
            val peer = requireNotNull(channels.resolve(host.removeSurrounding("[", "]"))) { "HTX could not resolve $host" }
            val carrier = Http3Port.bind(channels, reactor, peer.size, parentJob)
            val session = try {
                withContext(carrier.owner) {
                    val tcb = carrier.port.connect(peer j port)
                    Http3Session(carrier, tcb, idleTimeoutMs, parentJob).also { tcb.upperData = it }
                }
            } catch (failure: Throwable) {
                withContext(NonCancellable) { carrier.stop() }
                throw failure
            }
            try {
                session.start()
            } catch (failure: Throwable) {
                withContext(NonCancellable) {
                    withContext(carrier.owner) { if (!session.gone.isCompleted) carrier.table.abort(session.tcb) }
                    carrier.stop()
                }
                throw failure
            }
            return session
        }
    }
}

/** Routes a table's callbacks to the [Http3Session] its association carries; an association with none is shut down. */
object Http3Upper : SctpUpper {
    override fun associated(tcb: SctpTcb) {
        val session = tcb.upperData as? Http3Session
        if (session == null) tcb.table.close(tcb) else session.associated.complete()
    }

    override fun message(tcb: SctpTcb, ppid: Ppid, bytes: ByteArray, offset: Int, length: Int) {
        (tcb.upperData as? Http3Session)?.message(tcb.inStream, ppid, bytes, offset, length)
    }

    override fun closed(tcb: SctpTcb) {
        (tcb.upperData as? Http3Session)?.closed()
    }
}

/**
 * An [SctpUdpPort] as an [Http3Carrier]: its owner loop on [owner]. The reactor is seen through [ReactorOperations.poll]
 * alone, so the loop suspends between wakes rather than park the thread the session's calls also run on.
 */
class Http3Port(val port: SctpUdpPort, override val owner: CoroutineContext, val loop: Job) : Http3Carrier {
    override val table: SctpTcbTable get() = port.table

    override fun wake() { port.kick.trySend(Unit) }

    /** Ends the owner loop; the port closes its ring and socket on the owner as the loop returns. */
    override suspend fun stop() {
        port.stop()
        loop.join()
    }

    companion object {
        /** A port on a free local port from 49152, for a peer address of [family] octets, its loop started under [parentJob]. */
        suspend fun bind(channels: ChannelOperations, reactor: ReactorOperations, family: Int, parentJob: Job?): Http3Port {
            val owner = Dispatchers.Default.limitedParallelism(1)
            val polled = object : ReactorOperations by reactor {}
            val port = withContext(owner) {
                var failure: Throwable? = null
                repeat(8) {
                    val random = ByteArray(34).also { platformGetRandom(it) }
                    val local = (random[32].toInt() and 0xFF shl 8 or (random[33].toInt() and 0xFF)) % 16384 + 49152
                    val port = SctpUdpPort(channels, polled, ByteArray(family) j local, Http3Upper, random.copyOf(32),
                        streams = Http3Session.STREAMS)
                    try {
                        return@withContext port.open()
                    } catch (refused: IllegalStateException) {
                        failure = refused
                        if (port.fd >= 0) channels.close(port.fd)
                        port.handle.close()
                    }
                }
                throw checkNotNull(failure)
            }
            val loop = CoroutineScope(owner + Job(parentJob)).launch {
                try { port.run() } finally { port.close() }
            }
            return Http3Port(port, owner, loop)
        }
    }
}
