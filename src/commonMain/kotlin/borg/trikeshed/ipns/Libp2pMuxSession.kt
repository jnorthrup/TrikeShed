package borg.trikeshed.ipns

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.*
import kotlinx.coroutines.sync.*

/** yamux frame types and flags (https://github.com/hashicorp/yamux/blob/master/spec.md), as go-yamux speaks them. */
object Yamux {
    const val PROTOCOL = "/yamux/1.0.0"
    const val DATA = 0
    const val WINDOW_UPDATE = 1
    const val PING = 2
    const val GO_AWAY = 3
    const val SYN = 1
    const val ACK = 2
    const val FIN = 4
    const val RST = 8
    /** The initial stream window both sides start from; a peer never sends more than it was granted. */
    const val WINDOW = 262_144
    /** Largest data frame this side writes. */
    const val CHUNK = 65_536

    fun frame(type: Int, flags: Int, stream: Long, length: Long, data: ByteArray = byteArrayOf()): ByteArray {
        val bytes = ByteArray(12 + data.size)
        bytes[1] = type.toByte(); bytes[2] = (flags ushr 8).toByte(); bytes[3] = flags.toByte()
        for (i in 0..3) {
            bytes[4 + i] = (stream ushr ((3 - i) * 8)).toByte()
            bytes[8 + i] = (length ushr ((3 - i) * 8)).toByte()
        }
        data.copyInto(bytes, 12)
        return bytes
    }
}

/**
 * A yamux session over one secured connection: any number of streams in both directions, as a libp2p host needs
 * when a peer answers on a stream of its own (bitswap does). Two workers under [supervisor]: the reader takes frames
 * from [wire] and routes them to streams; the writer drains [frames] to [wire], so every frame from every stream goes
 * out whole and in admission order. Streams the peer opens are admitted to [inbound]; closing it refuses more.
 *
 * Flow control follows go-yamux: each stream starts with [Yamux.WINDOW] of credit each way; this side grants credit
 * back as its reader consumes, and a peer that sends past its grant ends the session.
 */
class Libp2pMuxSession(
    val wire: Libp2pStream,
    val initiator: Boolean,
    parentJob: Job? = null,
    val maxStreams: Int = 256,
) {
    val supervisor: CompletableJob = SupervisorJob(parentJob)
    val scope = CoroutineScope(Dispatchers.Default + supervisor)
    /** Frames to write, in order. Admission is the send; [close] closes it. */
    val frames = Channel<ByteArray>(64)
    /** Streams the peer opened, ACKed and waiting for a protocol handler. */
    val inbound = Channel<Libp2pMuxStream>(maxStreams, onUndeliveredElement = { it.reset() })
    val table = Mutex()
    val streams = LinkedHashMap<Long, Libp2pMuxStream>()
    var nextId: Long = if (initiator) 1L else 2L
    /** Completes, with the cause, when either worker stops. */
    val ended: CompletableDeferred<Throwable?> = CompletableDeferred()

    val writer: Job = scope.launch {
        try {
            for (frame in frames) wire.write(frame)
        } catch (failure: Throwable) {
            if (failure is CancellationException) throw failure
            end(failure)
        }
    }

    val reader: Job = scope.launch {
        try {
            while (receive()) Unit
            end(null)
        } catch (failure: Throwable) {
            end(failure)
            if (failure is CancellationException) throw failure
        }
    }

    suspend fun send(frame: ByteArray) {
        try { frames.send(frame) } catch (closed: ClosedSendChannelException) { error("yamux session ended") }
    }

    /** Opens a stream: its SYN goes out at once, data may follow before the peer's ACK. */
    suspend fun open(): Libp2pMuxStream {
        val stream = table.withLock {
            check(!ended.isCompleted) { "yamux session ended" }
            check(streams.size < maxStreams) { "yamux stream limit" }
            Libp2pMuxStream(this, nextId).also { nextId += 2; streams[it.id] = it }
        }
        send(Yamux.frame(Yamux.WINDOW_UPDATE, Yamux.SYN, stream.id, 0))
        return stream
    }

    /** One frame from the peer; false at its GO_AWAY, which ends the session normally. */
    suspend fun receive(): Boolean {
        val header = wire.exact(12)
        require(header[0] == 0.toByte()) { "Unsupported yamux version" }
        val type = header[1].toInt() and 255
        val flags = ((header[2].toInt() and 255) shl 8) or (header[3].toInt() and 255)
        fun uint(at: Int): Long = (0..3).fold(0L) { value, i -> (value shl 8) or (header[at + i].toLong() and 255) }
        val id = uint(4)
        val length = uint(8)
        when (type) {
            Yamux.DATA, Yamux.WINDOW_UPDATE -> {
                require(id != 0L) { "yamux stream 0 carries no data" }
                val data = if (type == Yamux.DATA) {
                    require(length <= Yamux.WINDOW) { "yamux frame exceeds the stream window" }
                    wire.exact(length.toInt())
                } else byteArrayOf()
                val stream = if (flags and Yamux.SYN != 0) accept(id) else table.withLock { streams[id] } ?: return true
                if (type == Yamux.DATA) stream.arrive(data) else if (length > 0) stream.credit.trySend(length)
                if (flags and Yamux.FIN != 0) stream.finish()
                if (flags and Yamux.RST != 0) stream.reset(IllegalStateException("peer reset yamux stream $id"))
            }
            Yamux.PING -> if (flags and Yamux.SYN != 0) send(Yamux.frame(Yamux.PING, Yamux.ACK, 0, length))
            Yamux.GO_AWAY -> return false
            else -> error("Unknown yamux frame type $type")
        }
        return true
    }

    /** A stream the peer opened; RST when it reuses an ID, opens on this side's parity or exceeds [maxStreams]. */
    suspend fun accept(id: Long): Libp2pMuxStream {
        val peerParity = if (initiator) 0L else 1L
        val stream = table.withLock {
            require(id % 2 == peerParity && id !in streams) { "peer opened yamux stream $id on the wrong parity or twice" }
            if (streams.size >= maxStreams) null else Libp2pMuxStream(this, id).also { streams[id] = it }
        }
        if (stream == null || inbound.trySend(stream).isFailure) {
            send(Yamux.frame(Yamux.WINDOW_UPDATE, Yamux.RST, id, 0))
            stream?.let { forget(it) }
            return stream ?: Libp2pMuxStream(this, id)
        }
        send(Yamux.frame(Yamux.WINDOW_UPDATE, Yamux.ACK, id, 0))
        return stream
    }

    suspend fun forget(stream: Libp2pMuxStream) = table.withLock { streams.remove(stream.id) }

    /** Stops both workers' admission and fails every open stream with [cause]. */
    suspend fun end(cause: Throwable?) {
        if (!ended.complete(cause)) return
        inbound.close()
        frames.close()
        val open = table.withLock { streams.values.toList().also { streams.clear() } }
        for (stream in open) stream.reset(cause ?: IllegalStateException("yamux session ended"))
    }

    /** GO_AWAY to the peer, the writer emptied, the wire closed and both workers joined. */
    suspend fun close() = withContext(NonCancellable) {
        runCatching { frames.trySend(Yamux.frame(Yamux.GO_AWAY, 0, 0, 0)) }
        frames.close()
        withTimeoutOrNull(1000) { writer.join() }
        end(null)
        runCatching { wire.close() }
        supervisor.cancel()
        supervisor.join()
    }
}

/**
 * One yamux stream. [incoming] holds the peer's data, bounded by the credit granted; [credit] carries the peer's
 * window updates to this side's writer. [sent] completes with this side's FIN; [incoming] closes with the peer's.
 */
class Libp2pMuxStream(val session: Libp2pMuxSession, val id: Long) : Libp2pStream {
    val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    val credit = Channel<Long>(Channel.UNLIMITED)
    val sent: CompletableJob = Job()
    val writing = Mutex()
    val reading = Mutex()
    /** Send credit left; touched only under [writing]. */
    var available: Long = Yamux.WINDOW.toLong()
    /** Receive credit left to the peer and bytes consumed since the last grant; touched only under [granting]. */
    var granted: Long = Yamux.WINDOW.toLong()
    var consumed: Long = 0
    val granting = Mutex()
    var head: ByteArray = byteArrayOf()

    suspend fun arrive(data: ByteArray) {
        if (data.isEmpty()) return
        granting.withLock {
            require(data.size <= granted) { "peer exceeded yamux stream window on $id" }
            granted -= data.size
        }
        // After this side's FIN the bytes are still the peer's to send; a closed reader just drops them.
        incoming.trySend(data)
    }

    suspend fun finish() {
        incoming.close()
        if (sent.isCompleted) session.forget(this)
    }

    fun reset(cause: Throwable? = null) {
        incoming.close(cause ?: IllegalStateException("yamux stream $id reset"))
        credit.close()
        sent.complete()
    }

    override suspend fun read(maxBytes: Int): ByteArray = reading.withLock {
        require(maxBytes in 1..1_048_576)
        if (head.isEmpty()) {
            val next = incoming.receiveCatching()
            next.exceptionOrNull()?.let { throw it }
            head = next.getOrNull() ?: return@withLock byteArrayOf()
        }
        val count = minOf(maxBytes, head.size)
        val out = head.copyOfRange(0, count)
        head = head.copyOfRange(count, head.size)
        val grant = granting.withLock {
            consumed += count
            if (consumed < Yamux.WINDOW / 2) 0L else consumed.also { granted += it; consumed = 0 }
        }
        if (grant > 0 && !sent.isCompleted) runCatching { session.send(Yamux.frame(Yamux.WINDOW_UPDATE, 0, id, grant)) }
        out
    }

    override suspend fun write(bytes: ByteArray) = writing.withLock {
        check(!sent.isCompleted) { "yamux stream $id is closed for writing" }
        var at = 0
        while (at < bytes.size) {
            while (available == 0L) {
                val more = credit.receiveCatching().getOrNull() ?: error("yamux stream $id reset while writing")
                available += more
            }
            while (true) available += credit.tryReceive().getOrNull() ?: break
            val count = minOf(bytes.size - at, Yamux.CHUNK, available.toInt().coerceAtLeast(0))
            session.send(Yamux.frame(Yamux.DATA, 0, id, count.toLong(), bytes.copyOfRange(at, at + count)))
            available -= count
            at += count
        }
    }

    /** Half-closes: FIN to the peer. Reading on goes until the peer's FIN. */
    override suspend fun close() {
        writing.withLock {
            if (!sent.complete()) return
            runCatching { session.send(Yamux.frame(Yamux.WINDOW_UPDATE, Yamux.FIN, id, 0)) }
        }
        if (incoming.isClosedForSend) session.forget(this)
    }
}
