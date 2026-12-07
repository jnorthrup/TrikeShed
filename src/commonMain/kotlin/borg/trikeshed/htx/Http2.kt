package borg.trikeshed.htx

import borg.trikeshed.lib.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.CoroutineContext

/** RFC 9113 §6 frame types. */
enum class Http2Type(val code: Int) {
    DATA(0), HEADERS(1), PRIORITY(2), RST_STREAM(3), SETTINGS(4), PUSH_PROMISE(5), PING(6), GOAWAY(7), WINDOW_UPDATE(8), CONTINUATION(9);

    companion object {
        fun of(code: Int): Http2Type? = entries.firstOrNull { it.code == code }
    }
}

/** One frame: its 24-bit length is the payload's, its stream id 31 bits. */
class Http2Frame(val type: Int, val flags: Int, val stream: Int, val payload: ByteArray = ByteArray(0)) {
    fun has(flag: Int) = flags and flag != 0

    fun encode(): ByteArray {
        val out = ByteArray(9 + payload.size)
        out[0] = (payload.size ushr 16).toByte(); out[1] = (payload.size ushr 8).toByte(); out[2] = payload.size.toByte()
        out[3] = type.toByte(); out[4] = flags.toByte()
        out[5] = (stream ushr 24 and 0x7F).toByte(); out[6] = (stream ushr 16).toByte(); out[7] = (stream ushr 8).toByte(); out[8] = stream.toByte()
        payload.copyInto(out, 9)
        return out
    }

    companion object {
        const val END_STREAM = 0x1
        const val ACK = 0x1
        const val END_HEADERS = 0x4
        const val PADDED = 0x8
        const val PRIORITY = 0x20

        const val SETTINGS_HEADER_TABLE_SIZE = 1
        const val SETTINGS_ENABLE_PUSH = 2
        const val SETTINGS_MAX_CONCURRENT_STREAMS = 3
        const val SETTINGS_INITIAL_WINDOW_SIZE = 4
        const val SETTINGS_MAX_FRAME_SIZE = 5

        /** RFC 9113 §3.4. */
        val PREFACE = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".encodeToByteArray()

        fun int32(value: Int) = ByteArray(4) { (value ushr (24 - 8 * it)).toByte() }

        fun int32(bytes: ByteArray, at: Int) =
            (bytes[at].toInt() and 0xFF shl 24) or (bytes[at + 1].toInt() and 0xFF shl 16) or
                (bytes[at + 2].toInt() and 0xFF shl 8) or (bytes[at + 3].toInt() and 0xFF)

        fun settings(vararg pairs: Join<Int, Int>) = Http2Frame(Http2Type.SETTINGS.code, 0, 0,
            pairs.fold(ByteArray(0)) { out, (id, value) -> out + _a[(id ushr 8).toByte(), id.toByte()] + int32(value) })
    }
}

/** Frames as they come off [wire]; a frame longer than [maxSize] is a FRAME_SIZE_ERROR. */
class Http2Reader(val wire: HtxDuplex, val idleTimeoutMs: Long, var maxSize: Int = 16384) {
    var buffer = ByteArray(0)
    var at = 0

    suspend fun need(count: Int): Boolean {
        while (buffer.size - at < count) {
            val chunk = wire.read(idleTimeoutMs) ?: return false
            buffer = buffer.copyOfRange(at, buffer.size) + chunk
            at = 0
        }
        return true
    }

    /** The next frame; null once the peer closed between frames. */
    suspend fun frame(): Http2Frame? {
        if (!need(9)) return null
        val length = (buffer[at].toInt() and 0xFF shl 16) or (buffer[at + 1].toInt() and 0xFF shl 8) or (buffer[at + 2].toInt() and 0xFF)
        require(length <= maxSize) { "HTTP/2 frame of $length bytes above $maxSize" }
        check(need(9 + length)) { "the peer closed inside an HTTP/2 frame" }
        val frame = Http2Frame(buffer[at + 3].toInt() and 0xFF, buffer[at + 4].toInt() and 0xFF,
            Http2Frame.int32(buffer, at + 5) and 0x7FFFFFFF, buffer.copyOfRange(at + 9, at + 9 + length))
        at += 9 + length
        return frame
    }
}

/** What the reader hands a stream: a final or interim head, body bytes, the end, or the reason it stopped. */
class Http2Event(val head: HtxResponseHead? = null, val data: ByteArray? = null, val end: Boolean = false, val failure: Throwable? = null)

/** One request's stream: [events] from the reader, [sendWindow] what the peer lets it send. */
class Http2Stream(val id: Int, var sendWindow: Long) {
    val events = Channel<Http2Event>(Channel.UNLIMITED)
    /** Completed and replaced whenever the peer opens this stream's or the connection's window. */
    var windowOpened = CompletableDeferred<Unit>()
}

/**
 * One HTTP/2 connection over [wire] (RFC 9113), many requests on it at once. Outbound frames are admitted by a send
 * on [outbox] and written in order by one writer; one reader takes every inbound frame, answers SETTINGS and PING,
 * decodes header blocks in arrival order and hands each stream its events. Received data is acknowledged with
 * WINDOW_UPDATE as the caller consumes it, so the peer sends no faster than the caller takes. Streams wait for one of
 * the peer's `SETTINGS_MAX_CONCURRENT_STREAMS` slots (100 when it names none). After GOAWAY no stream opens and
 * those the peer did not process fail. Drain stops new streams, joins the open ones, sends GOAWAY, closes the
 * outbox, joins the writer, closes the wire, joins the reader and completes the supervisor.
 */
class Http2Session(val wire: HtxDuplex, val idleTimeoutMs: Long, parentJob: Job? = null) : CoroutineContext.Element {
    override val key: CoroutineContext.Key<*> get() = Key
    val supervisor: CompletableJob = SupervisorJob(parentJob)
    val outbox = Channel<Http2Frame>(64)
    val streams = HashMap<Int, Http2Stream>()
    /** Guards [streams], the windows and stream id order. */
    val table = Mutex()
    val decoder = Hpack()
    val reader = Http2Reader(wire, Long.MAX_VALUE / 4)
    var nextStream = 1
    var connectionSendWindow = 65535L
    var initialSendWindow = 65535L
    var peerMaxFrame = 16384
    lateinit var slots: Semaphore
    /** Completes when GOAWAY arrives or the reader stops: no stream opens after it. */
    val closing: CompletableJob = Job()
    var lastProcessed = Int.MAX_VALUE
    var writer: Job? = null
    var readerJob: Job? = null
    /** Parent of every open stream's Job; drain completes and joins it. */
    val open: CompletableJob = Job(supervisor)

    /** Our preface and SETTINGS, the peer's first SETTINGS, then the writer and reader started. */
    suspend fun start() {
        wire.write(Http2Frame.PREFACE + Http2Frame.settings(Http2Frame.SETTINGS_ENABLE_PUSH j 0,
            Http2Frame.SETTINGS_INITIAL_WINDOW_SIZE j WINDOW, Http2Frame.SETTINGS_MAX_FRAME_SIZE j 16384).encode() +
            Http2Frame(Http2Type.WINDOW_UPDATE.code, 0, 0, Http2Frame.int32(WINDOW - 65535)).encode(), idleTimeoutMs)
        val first = withTimeout(idleTimeoutMs) { reader.frame() } ?: error("the peer closed before its HTTP/2 SETTINGS")
        check(first.type == Http2Type.SETTINGS.code && !first.has(Http2Frame.ACK)) { "the peer's HTTP/2 preface is not SETTINGS" }
        var concurrent = 100
        settings(first) { id, value -> if (id == Http2Frame.SETTINGS_MAX_CONCURRENT_STREAMS) concurrent = value }
        slots = Semaphore(maxOf(1, minOf(concurrent, 256)))
        val scope = CoroutineScope(currentCoroutineContext().minusKey(Job) + supervisor + this)
        writer = scope.launch { for (frame in outbox) wire.write(frame.encode(), idleTimeoutMs) }
        outbox.send(Http2Frame(Http2Type.SETTINGS.code, Http2Frame.ACK, 0))
        readerJob = scope.launch { read() }
    }

    /** [frame]'s settings applied to what we send; [each] sees every id and value. */
    suspend fun settings(frame: Http2Frame, each: (Int, Int) -> Unit = { _, _ -> }) {
        require(frame.payload.size % 6 == 0) { "HTTP/2 SETTINGS of ${frame.payload.size} bytes" }
        for (at in frame.payload.indices step 6) {
            val id = (frame.payload[at].toInt() and 0xFF shl 8) or (frame.payload[at + 1].toInt() and 0xFF)
            val value = Http2Frame.int32(frame.payload, at + 2)
            when (id) {
                Http2Frame.SETTINGS_INITIAL_WINDOW_SIZE -> table.withLock {
                    require(value >= 0) { "HTTP/2 initial window above 2^31-1" }
                    val delta = value - initialSendWindow
                    initialSendWindow = value.toLong()
                    streams.values.forEach { it.sendWindow += delta; it.windowOpened.complete(Unit) }
                }
                Http2Frame.SETTINGS_MAX_FRAME_SIZE -> peerMaxFrame = value
            }
            each(id, value)
        }
    }

    /** The reader: every frame in order, until the peer closes or breaks the protocol; then every stream fails. */
    suspend fun read() {
        var block: Join<Int, ByteArray>? = null
        var blockEnds = false
        val failure = try {
            while (true) {
                val frame = reader.frame() ?: break
                if (block != null) check(frame.type == Http2Type.CONTINUATION.code && frame.stream == block.a) { "HTTP/2 header block interrupted" }
                when (Http2Type.of(frame.type)) {
                    Http2Type.SETTINGS -> if (!frame.has(Http2Frame.ACK)) {
                        settings(frame)
                        outbox.send(Http2Frame(Http2Type.SETTINGS.code, Http2Frame.ACK, 0))
                    }
                    Http2Type.PING -> if (!frame.has(Http2Frame.ACK)) outbox.send(Http2Frame(Http2Type.PING.code, Http2Frame.ACK, 0, frame.payload))
                    Http2Type.GOAWAY -> {
                        lastProcessed = Http2Frame.int32(frame.payload, 0) and 0x7FFFFFFF
                        closing.complete()
                        table.withLock { streams.filterKeys { it > lastProcessed }.values }.forEach {
                            it.events.trySend(Http2Event(failure = IllegalStateException("HTTP/2 GOAWAY before stream ${it.id} was processed")))
                        }
                    }
                    Http2Type.WINDOW_UPDATE -> table.withLock {
                        val increment = Http2Frame.int32(frame.payload, 0) and 0x7FFFFFFF
                        if (frame.stream == 0) { connectionSendWindow += increment; streams.values.forEach { it.windowOpened.complete(Unit) } }
                        else streams[frame.stream]?.let { it.sendWindow += increment; it.windowOpened.complete(Unit) }
                    }
                    Http2Type.RST_STREAM -> stream(frame.stream)?.events?.trySend(Http2Event(failure =
                        IllegalStateException("HTTP/2 stream ${frame.stream} reset, error ${Http2Frame.int32(frame.payload, 0)}")))
                    Http2Type.HEADERS, Http2Type.CONTINUATION -> {
                        var payload = frame.payload
                        if (frame.type == Http2Type.HEADERS.code) {
                            payload = unpad(frame)
                            if (frame.has(Http2Frame.PRIORITY)) payload = payload.copyOfRange(5, payload.size)
                            blockEnds = frame.has(Http2Frame.END_STREAM)
                        }
                        val gathered = (block?.b ?: ByteArray(0)) + payload
                        if (!frame.has(Http2Frame.END_HEADERS)) { block = frame.stream j gathered; continue }
                        block = null
                        val fields = decoder.decode(gathered)
                        val status = fields.firstOrNull { it.a == ":status" }?.b?.toIntOrNull()
                        val head = status?.let { HtxResponseHead(it, fields.filterNot { f -> f.a.startsWith(":") }.toSeries()) }
                        stream(frame.stream)?.events?.trySend(Http2Event(head = head, end = blockEnds))
                    }
                    Http2Type.DATA -> {
                        val data = unpad(frame)
                        val stream = stream(frame.stream)
                        if (stream != null && stream.events.trySend(Http2Event(data = data, end = frame.has(Http2Frame.END_STREAM))).isFailure)
                            outbox.send(Http2Frame(Http2Type.WINDOW_UPDATE.code, 0, 0, Http2Frame.int32(data.size)))
                        // Padding and data of a stream already gone still count against the connection window.
                        val unseen = frame.payload.size - if (stream != null) data.size else 0
                        if (unseen > 0) outbox.send(Http2Frame(Http2Type.WINDOW_UPDATE.code, 0, 0, Http2Frame.int32(unseen)))
                    }
                    Http2Type.PUSH_PROMISE -> error("HTTP/2 PUSH_PROMISE with push disabled")
                    else -> Unit
                }
            }
            IllegalStateException("the peer closed the HTTP/2 connection")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (broken: Exception) {
            broken
        }
        closing.complete()
        table.withLock { streams.values.toList() }.forEach { it.events.trySend(Http2Event(failure = failure)) }
    }

    suspend fun stream(id: Int): Http2Stream? = table.withLock { streams[id] }

    fun unpad(frame: Http2Frame): ByteArray {
        if (!frame.has(Http2Frame.PADDED)) return frame.payload
        val pad = frame.payload[0].toInt() and 0xFF
        require(pad < frame.payload.size) { "HTTP/2 padding longer than its frame" }
        return frame.payload.copyOfRange(1, frame.payload.size - pad)
    }

    /** True while new streams may open here. */
    val usable: Boolean get() = !closing.isCompleted

    /** One request as a stream: HEADERS, DATA within the peer's windows, then the response to [sink] or into the result. */
    suspend fun exchange(request: HtxRequest, sink: HtxBodySink?, idleMs: Long): HtxResponse = slots.withPermit {
        check(usable) { "HTTP/2 connection is closing" }
        val body = request.body.toArray()
        val held = Job(open)
        val stream = table.withLock {
            val stream = Http2Stream(nextStream, initialSendWindow)
            nextStream += 2
            streams[stream.id] = stream
            outbox.send(Http2Frame(Http2Type.HEADERS.code, Http2Frame.END_HEADERS or if (body.isEmpty()) Http2Frame.END_STREAM else 0,
                stream.id, Hpack.encode(fields(request))))
            stream
        }
        try {
            send(stream, body)
            receive(stream, request, sink, idleMs)
        } catch (failure: Throwable) {
            if (failure is CancellationException || failure is TimeoutCancellationException)
                withContext(NonCancellable) { outbox.trySend(Http2Frame(Http2Type.RST_STREAM.code, 0, stream.id, Http2Frame.int32(CANCEL))) }
            throw failure
        } finally {
            withContext(NonCancellable) {
                table.withLock { streams.remove(stream.id) }
                // Data the caller never took still counts against the connection window.
                stream.events.close()
                var untaken = 0
                for (event in stream.events) untaken += event.data?.size ?: 0
                if (untaken > 0) outbox.trySend(Http2Frame(Http2Type.WINDOW_UPDATE.code, 0, 0, Http2Frame.int32(untaken)))
                held.complete()
            }
        }
    }

    /** The request body as DATA frames, each no larger than the peer's frame size and both send windows. */
    suspend fun send(stream: Http2Stream, body: ByteArray) {
        var at = 0
        while (at < body.size) {
            val opened = table.withLock {
                val room = minOf(stream.sendWindow, connectionSendWindow, peerMaxFrame.toLong(), (body.size - at).toLong()).toInt()
                if (room <= 0) { stream.windowOpened = CompletableDeferred(); return@withLock stream.windowOpened }
                stream.sendWindow -= room; connectionSendWindow -= room
                outbox.send(Http2Frame(Http2Type.DATA.code, if (at + room == body.size) Http2Frame.END_STREAM else 0, stream.id, body.copyOfRange(at, at + room)))
                at += room
                null
            }
            opened?.await()
        }
    }

    /** The stream's events: interim heads passed over, the final head offered to [sink], the body to it or into the response. */
    suspend fun receive(stream: Http2Stream, request: HtxRequest, sink: HtxBodySink?, idleMs: Long): HtxResponse {
        var head: HtxResponseHead? = null
        var streamed = false
        var gathered: HtxBodyBuffer? = null
        while (true) {
            val event = withTimeout(idleMs) { stream.events.receive() }
            event.failure?.let { throw it }
            event.head?.let {
                if (it.status in 100..199 || head != null) return@let
                head = it
                streamed = sink != null && request.method != HtxMethod.HEAD && sink.open(it)
                if (!streamed) gathered = HtxBodyBuffer(request.maxResponseBytes)
            }
            event.data?.let { data ->
                val final = checkNotNull(head) { "HTTP/2 DATA before a response head" }
                if (data.isNotEmpty()) {
                    if (streamed) sink!!.accept(data, 0, data.size) else gathered!!.chunk(data, 0, data.size)
                    outbox.send(Http2Frame(Http2Type.WINDOW_UPDATE.code, 0, 0, Http2Frame.int32(data.size)))
                    if (!event.end) outbox.send(Http2Frame(Http2Type.WINDOW_UPDATE.code, 0, stream.id, Http2Frame.int32(data.size)))
                }
                check(final.status > 0)
            }
            if (event.end) {
                val final = checkNotNull(head) { "HTTP/2 stream ended without a response head" }
                return HtxResponse(final.status, gathered?.series() ?: emptyHtxBody(), final.headers)
            }
        }
    }

    /** Stops new streams, joins the open ones, then GOAWAY, the writer, the wire, the reader and the supervisor. */
    suspend fun drain() = withContext(NonCancellable) {
        closing.complete()
        open.complete()
        open.join()
        outbox.trySend(Http2Frame(Http2Type.GOAWAY.code, 0, 0, Http2Frame.int32(0) + Http2Frame.int32(0)))
        outbox.close()
        writer?.join()
        wire.close()
        readerJob?.join()
        supervisor.complete()
        supervisor.join()
    }

    companion object Key : CoroutineContext.Key<Http2Session> {
        /** The receive window we offer each stream and the connection. */
        const val WINDOW = 1 shl 24
        const val CANCEL = 0x8

        /** The request's pseudo-headers and fields; connection-specific fields are left out (RFC 9113 §8.2.2). */
        fun fields(request: HtxRequest): List<HtxHeader> {
            val target = request.target
            val authority = if (target.port == target.transportProtocol.defaultPort()) target.host else "${target.host}:${target.port}"
            val out = ArrayList<HtxHeader>()
            out += ":method" j request.method.wireToken()
            out += ":scheme" j target.transportProtocol.name.lowercase()
            out += ":authority" j authority
            out += ":path" j target.requestPath
            request.headers.view.filterNot { it.a.lowercase() in CONNECTION_FIELDS || it.a.equals("Host", true) }.forEach { out += it }
            request.range?.let { out += "range" j "bytes=${it.startInclusive}-${it.endInclusive}" }
            val length = request.body.rem
            if (length > 0 && request.headerValue("Content-Length") == null) out += "content-length" j "$length"
            return out
        }

        val CONNECTION_FIELDS = _s["connection", "keep-alive", "proxy-connection", "transfer-encoding", "upgrade", "te"]

        /** [wire] as an opened session: preface and SETTINGS exchanged, writer and reader running under [parentJob]. */
        suspend fun open(wire: HtxDuplex, idleTimeoutMs: Long, parentJob: Job? = null): Http2Session =
            Http2Session(wire, idleTimeoutMs, parentJob).also { it.start() }
    }
}
