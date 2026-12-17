package borg.trikeshed.ssh

import borg.trikeshed.context.Drain
import borg.trikeshed.lib.*
import borg.trikeshed.torrent.PeerStream
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext

/** One CHANNEL_DATA ([extended] 0) or CHANNEL_EXTENDED_DATA ([extended] 1 is stderr) payload. */
class SshData(val extended: Int, val bytes: ByteArray)

/** A CHANNEL_REQUEST (RFC 4254 5.4) delivered to [channel]; [reply] answers it when the peer asked for an answer. */
class SshRequest(val type: String, val wantReply: Boolean, val data: ByteArray, val channel: SshChannel) {
    suspend fun reply(success: Boolean) {
        if (wantReply) channel.connection.enqueue(SshWriter()
            .byte(if (success) SshMessageNumber.CHANNEL_SUCCESS.code else SshMessageNumber.CHANNEL_FAILURE.code).uint32(channel.remote).bytes())
    }
}

/** RFC 4254 6.2 pty-req fields. */
class SshPty(val term: String, val columns: Int, val rows: Int, val widthPixels: Int, val heightPixels: Int, val modes: ByteArray)

/** What a server session was asked to run: kind is exec, shell or subsystem. */
class SshCall(val kind: String, val command: String, val environment: Map<String, String>, val pty: SshPty?)

/** Runs a [SshCall] on a session channel and returns its exit status; the library then sends exit-status, EOF and CLOSE. */
fun interface SshCommandHandler {
    suspend fun run(call: SshCall, channel: SshChannel): Int
}

/** Opens the target of a direct-tcpip channel (RFC 4254 7.2); null refuses it. */
fun interface SshDirectHandler {
    suspend fun open(host: String, port: Int, originHost: String, originPort: Int): PeerStream?
}

class SshExecResult(val stdout: ByteArray, val stderr: ByteArray, val exitStatus: Int?, val exitSignal: String?)

/**
 * RFC 4254 channel. Data arrives on [inbound]; the window the peer may still fill is topped up as [read] consumes it.
 * [write] suspends while the peer's window is empty. The peer's window grants arrive on [credit], its answers to
 * [request] on [replies]; both are channels, so the reader coroutine never shares a variable with a writer.
 */
class SshChannel internal constructor(val connection: SshConnection, val id: SshChannelId, val type: String, val window: Int) {
    var remote = -1
    var remoteMaxPacket = 0
    val inbound = Channel<SshData>(Channel.UNLIMITED)
    val requests = Channel<SshRequest>(Channel.UNLIMITED)
    val credit = Channel<Long>(Channel.UNLIMITED)
    val replies = Channel<Boolean>(Channel.UNLIMITED)
    val writeLock = Mutex()
    val requestLock = Mutex()
    val windowLock = Mutex()
    val closeSent = CompletableDeferred<Unit>()

    /** Completes when the channel is closed in both directions or the connection ended. */
    val closed = CompletableDeferred<Unit>()
    var remoteWindow = 0L
    var localWindow = window
    var consumed = 0

    suspend fun accept(extended: Int, bytes: ByteArray) {
        windowLock.withLock {
            if (bytes.size > localWindow) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "data beyond the channel window")
            localWindow -= bytes.size
        }
        inbound.send(SshData(extended, bytes))
    }

    /** The next data, or null after the peer's EOF. */
    suspend fun read(): SshData? {
        val data = inbound.receiveCatching().getOrNull() ?: return null
        val grant = windowLock.withLock {
            consumed += data.bytes.size
            if (consumed >= window / 2) consumed.also { localWindow += it; consumed = 0 } else 0
        }
        if (grant > 0) connection.enqueue(SshWriter().byte(SshMessageNumber.CHANNEL_WINDOW_ADJUST.code).uint32(remote).uint32(grant).bytes())
        return data
    }

    suspend fun write(bytes: ByteArray, extended: Int = 0) = writeLock.withLock {
        var at = 0
        while (at < bytes.size) {
            if (remoteWindow == 0L) remoteWindow += credit.receiveCatching().getOrNull() ?: throw SshException(SshDisconnectReason.CONNECTION_LOST, "channel closed")
            while (true) remoteWindow += credit.tryReceive().getOrNull() ?: break
            val count = minOf((bytes.size - at).toLong(), remoteWindow, remoteMaxPacket.toLong(), 32768L).toInt()
            remoteWindow -= count
            val packet = SshWriter(count + 16)
            if (extended == 0) packet.byte(SshMessageNumber.CHANNEL_DATA.code).uint32(remote)
            else packet.byte(SshMessageNumber.CHANNEL_EXTENDED_DATA.code).uint32(remote).uint32(extended)
            connection.enqueue(packet.string(bytes, at, at + count).bytes())
            at += count
        }
    }

    suspend fun eof() = connection.enqueue(SshWriter().byte(SshMessageNumber.CHANNEL_EOF.code).uint32(remote).bytes())

    /** Sends CHANNEL_CLOSE once and waits for the peer's. */
    suspend fun close() {
        if (closeSent.complete(Unit)) connection.enqueue(SshWriter().byte(SshMessageNumber.CHANNEL_CLOSE.code).uint32(remote).bytes())
        closed.await()
    }

    /** CHANNEL_REQUEST; true when the peer succeeded, always true without [wantReply]. */
    suspend fun request(type: String, wantReply: Boolean = true, data: ByteArray = ByteArray(0)): Boolean = requestLock.withLock {
        connection.enqueue(SshWriter().byte(SshMessageNumber.CHANNEL_REQUEST.code).uint32(remote).string(type).boolean(wantReply).raw(data).bytes())
        if (wantReply) replies.receiveCatching().getOrNull() ?: throw SshException(SshDisconnectReason.CONNECTION_LOST, "channel closed") else true
    }

    fun shutdown() {
        inbound.close()
        requests.close()
        credit.close()
        replies.close()
        closed.complete(Unit)
    }
}

/**
 * RFC 4254 connection after authentication, for either role. Every outbound packet is a send into [outbox], drained by
 * one writer coroutine into the transport; one reader coroutine dispatches inbound packets to the channels. Both run under
 * [supervisor]. [drain] closes the outbox, joins the writer, disconnects, joins the reader and the supervisor.
 */
class SshConnection internal constructor(
    val transport: SshTransport,
    val user: String,
    val sessions: SshCommandHandler?,
    val direct: SshDirectHandler?,
    context: CoroutineContext,
    val window: Int = 1 shl 21,
    val maxPacket: Int = 1 shl 15,
) : CoroutineContext.Element, Drain {
    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(context[Job])
    val scope = CoroutineScope(context.minusKey(Job) + supervisor)
    val outbox = Channel<ByteArray>(64)
    val table = HashMap<Int, SshChannel>()
    val pending = HashMap<Int, CompletableDeferred<SshChannel>>()
    val tableLock = Mutex()
    var nextId = 0

    val writer: Job = scope.launch {
        try {
            for (payload in outbox) transport.send(payload)
        } catch (failure: Throwable) {
            outbox.close(failure)
            withContext(NonCancellable) { transport.closeWire() }
            if (failure is CancellationException) throw failure
        }
    }

    val reader: Job = scope.launch {
        try {
            while (true) dispatch(transport.receive())
        } catch (failure: Throwable) {
            if (failure is SshException && failure.reason == SshDisconnectReason.PROTOCOL_ERROR) withContext(NonCancellable) { transport.disconnect(failure.reason, failure.message ?: "") }
            if (failure is CancellationException) throw failure
        } finally {
            outbox.close()
            withContext(NonCancellable) {
                transport.closeWire()
                tableLock.withLock {
                    for (channel in table.values) channel.shutdown()
                    for (open in pending.values) open.completeExceptionally(SshException(SshDisconnectReason.CONNECTION_LOST, "connection closed"))
                    table.clear()
                    pending.clear()
                }
                supervisor.complete()
            }
        }
    }

    suspend fun enqueue(payload: ByteArray) = outbox.send(payload)

    /** Suspends until the connection has ended. */
    suspend fun join() = reader.join()

    suspend fun lookup(id: Int): SshChannel? = tableLock.withLock { table[id] }

    suspend fun allocate(type: String): SshChannel = tableLock.withLock {
        val channel = SshChannel(this, SshChannelId(nextId++), type, window)
        table[channel.id.id] = channel
        channel
    }

    /** RFC 4254 5.1 CHANNEL_OPEN of [type]; [extra] are the type-specific fields. */
    suspend fun open(type: String, extra: ByteArray = ByteArray(0)): SshChannel {
        val channel = allocate(type)
        val answer = CompletableDeferred<SshChannel>()
        tableLock.withLock { pending[channel.id.id] = answer }
        enqueue(SshWriter().byte(SshMessageNumber.CHANNEL_OPEN.code).string(type).uint32(channel.id.id).uint32(window).uint32(maxPacket).raw(extra).bytes())
        return answer.await()
    }

    suspend fun openSession(): SshChannel = open("session")

    /** RFC 4254 7.2: a channel to [host]:[port] through the server. */
    suspend fun openDirect(host: String, port: Int, originHost: String = "127.0.0.1", originPort: Int = 0): SshChannel =
        open("direct-tcpip", SshWriter().string(host).uint32(port).string(originHost).uint32(originPort).bytes())

    /** RFC 4254 6.5: [command] on a session, [input] to its stdin, its output and exit status when it closes. */
    suspend fun exec(command: String, input: ByteArray = ByteArray(0)): SshExecResult {
        val channel = openSession()
        if (!channel.request("exec", true, SshWriter().string(command).bytes())) {
            channel.close()
            throw SshException(SshDisconnectReason.SERVICE_NOT_AVAILABLE, "server refused exec")
        }
        // The input goes out while the output is read: a command that echoes more than the window holds would
        // otherwise wait for the client to read while the client waits for the write to finish.
        val sending = scope.launch {
            try {
                if (input.isNotEmpty()) channel.write(input)
                channel.eof()
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Throwable) {
                // the channel ended before the input did: the read below reports what the peer sent
            }
        }
        val out = SshWriter()
        val err = SshWriter()
        while (true) {
            val data = channel.read() ?: break
            (if (data.extended == 0) out else err).raw(data.bytes)
        }
        channel.closed.await()
        sending.join()
        var status: Int? = null
        var signal: String? = null
        for (request in channel.requests) when (request.type) {
            "exit-status" -> status = SshReader(request.data).uint32()
            "exit-signal" -> signal = SshReader(request.data).text()
        }
        return SshExecResult(out.bytes(), err.bytes(), status, signal)
    }

    suspend fun dispatch(packet: ByteArray) {
        val r = SshReader(packet, 1)
        when (packet[0].toInt()) {
            SshMessageNumber.CHANNEL_OPEN.code -> incoming(r)
            SshMessageNumber.CHANNEL_OPEN_CONFIRMATION.code -> {
                val local = r.uint32()
                val channel = lookup(local) ?: return
                channel.remote = r.uint32()
                val grant = r.uint32().toLong() and 0xFFFFFFFFL
                channel.remoteMaxPacket = minOf(r.uint32().toLong() and 0xFFFFFFFFL, Int.MAX_VALUE.toLong()).toInt()
                channel.credit.send(grant)
                tableLock.withLock { pending.remove(local) }?.complete(channel)
            }
            SshMessageNumber.CHANNEL_OPEN_FAILURE.code -> {
                val local = r.uint32()
                val reason = r.uint32()
                val text = r.text()
                tableLock.withLock { table.remove(local); pending.remove(local) }
                    ?.completeExceptionally(SshException(SshDisconnectReason.SERVICE_NOT_AVAILABLE, "channel open refused ($reason): $text"))
            }
            SshMessageNumber.CHANNEL_WINDOW_ADJUST.code -> lookup(r.uint32())?.credit?.send(r.uint32().toLong() and 0xFFFFFFFFL)
            SshMessageNumber.CHANNEL_DATA.code -> lookup(r.uint32())?.accept(0, r.string())
            SshMessageNumber.CHANNEL_EXTENDED_DATA.code -> lookup(r.uint32())?.let { it.accept(r.uint32(), r.string()) }
            SshMessageNumber.CHANNEL_EOF.code -> lookup(r.uint32())?.inbound?.close()
            SshMessageNumber.CHANNEL_CLOSE.code -> {
                val channel = lookup(r.uint32()) ?: return
                if (channel.closeSent.complete(Unit)) enqueue(SshWriter().byte(SshMessageNumber.CHANNEL_CLOSE.code).uint32(channel.remote).bytes())
                tableLock.withLock { table.remove(channel.id.id) }
                channel.shutdown()
            }
            SshMessageNumber.CHANNEL_REQUEST.code -> {
                val channel = lookup(r.uint32()) ?: return
                val type = r.text()
                val wantReply = r.boolean()
                val request = SshRequest(type, wantReply, r.rest(), channel)
                if (channel.requests.trySend(request).isFailure) request.reply(false)
            }
            SshMessageNumber.CHANNEL_SUCCESS.code -> lookup(r.uint32())?.replies?.send(true)
            SshMessageNumber.CHANNEL_FAILURE.code -> lookup(r.uint32())?.replies?.send(false)
            SshMessageNumber.GLOBAL_REQUEST.code -> {
                r.text()
                if (r.boolean()) enqueue(_a[SshMessageNumber.REQUEST_FAILURE.code.toByte()])
            }
            SshMessageNumber.REQUEST_SUCCESS.code, SshMessageNumber.REQUEST_FAILURE.code -> Unit
            else -> enqueue(SshWriter().byte(SshMessageNumber.UNIMPLEMENTED.code).uint32(transport.lastInbound).bytes())
        }
    }

    /** A handler coroutine ends quietly when the connection under it has gone: the outbox is closed or the wire is dead. */
    suspend fun guarded(block: suspend () -> Unit) {
        try { block() } catch (failure: CancellationException) { throw failure } catch (_: Throwable) { }
    }

    suspend fun refuse(sender: Int, reason: Int, text: String) =
        enqueue(SshWriter().byte(SshMessageNumber.CHANNEL_OPEN_FAILURE.code).uint32(sender).uint32(reason).string(text).string("").bytes())

    suspend fun confirm(channel: SshChannel) =
        enqueue(SshWriter().byte(SshMessageNumber.CHANNEL_OPEN_CONFIRMATION.code).uint32(channel.remote).uint32(channel.id.id).uint32(window).uint32(maxPacket).bytes())

    /** A peer CHANNEL_OPEN: a session when this side serves commands, a direct-tcpip when a handler is set, otherwise refused. */
    suspend fun incoming(r: SshReader) {
        val type = r.text()
        val sender = r.uint32()
        val grant = r.uint32().toLong() and 0xFFFFFFFFL
        val max = minOf(r.uint32().toLong() and 0xFFFFFFFFL, Int.MAX_VALUE.toLong()).toInt()
        val session = type == "session" && sessions != null
        val tunnel = type == "direct-tcpip" && direct != null
        if (!session && !tunnel) return refuse(sender, if (type == "session" || type == "direct-tcpip") SshOpenFailure.ADMINISTRATIVELY_PROHIBITED else SshOpenFailure.UNKNOWN_CHANNEL_TYPE, "channel type $type refused")
        val channel = allocate(type)
        channel.remote = sender
        channel.remoteMaxPacket = max
        channel.credit.send(grant)
        if (session) {
            confirm(channel)
            scope.launch { guarded { serveSession(channel, requireNotNull(sessions)) } }
        } else {
            val host = r.text()
            val port = r.uint32()
            val originHost = r.text()
            val originPort = r.uint32()
            scope.launch {
                guarded {
                    val target = try { requireNotNull(direct).open(host, port, originHost, originPort) } catch (failure: CancellationException) { throw failure } catch (_: Throwable) { null }
                    if (target == null) {
                        tableLock.withLock { table.remove(channel.id.id) }
                        channel.shutdown()
                        refuse(sender, SshOpenFailure.CONNECT_FAILED, "connect failed")
                    } else {
                        confirm(channel)
                        tunnel(channel, target)
                    }
                }
            }
        }
    }

    /** Request loop of one session channel: env and pty-req accumulate, exec, shell or subsystem runs [handler] and ends the channel. */
    suspend fun serveSession(channel: SshChannel, handler: SshCommandHandler) {
        val environment = mutableMapOf<String, String>()
        var pty: SshPty? = null
        var status = 1
        try {
            for (request in channel.requests) {
                val fields = SshReader(request.data)
                when (request.type) {
                    "env" -> { environment[fields.text()] = fields.text(); request.reply(true) }
                    "pty-req" -> {
                        pty = SshPty(fields.text(), fields.uint32(), fields.uint32(), fields.uint32(), fields.uint32(), fields.string())
                        request.reply(true)
                    }
                    "exec", "shell", "subsystem" -> {
                        val command = if (request.type == "shell") "" else fields.text()
                        request.reply(true)
                        status = handler.run(SshCall(request.type, command, environment, pty), channel)
                        break
                    }
                    else -> request.reply(false)
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Throwable) {
            status = 1
        } finally {
            withContext(NonCancellable) {
                runCatching {
                    if (!channel.closeSent.isCompleted) {
                        channel.request("exit-status", false, SshWriter().uint32(status).bytes())
                        channel.eof()
                    }
                    channel.close()
                }
            }
        }
    }

    /**
     * The channel against [target] both ways until either side ends. A [PeerStream] cannot half-close, so the client's EOF ends
     * the tunnel with the target closed; the target's EOF sends EOF and CLOSE after the data it delivered.
     */
    suspend fun tunnel(channel: SshChannel, target: PeerStream) = coroutineScope {
        val up = launch {
            while (true) target.write((channel.read() ?: break).bytes)
        }
        val down = launch {
            while (true) {
                val bytes = target.read(32768)
                if (bytes.isEmpty()) break
                channel.write(bytes)
            }
        }
        try {
            select<Unit> {
                up.onJoin { }
                down.onJoin { }
            }
        } finally {
            withContext(NonCancellable) {
                up.cancel()
                down.cancel()
                runCatching { target.close() }
                runCatching {
                    channel.eof()
                    channel.close()
                }
                up.join()
                down.join()
            }
        }
    }

    override suspend fun drain() {
        outbox.close()
        writer.join()
        transport.disconnect(SshDisconnectReason.BY_APPLICATION, "closed by application")
        reader.join()
        supervisor.complete()
        supervisor.join()
    }

    companion object Key : CoroutineContext.Key<SshConnection> {
        /** TCP or in-memory [wire] to a server: identification, key exchange, authentication as [user], then an opened connection. */
        suspend fun connect(
            scope: CoroutineScope, wire: PeerStream, user: String, credentials: List<SshCredential>, hostKeyPolicy: SshHostKeyPolicy,
            preference: SshPreference = SshPreference(), rekeyBytes: Long = 1L shl 30, direct: SshDirectHandler? = null,
        ): SshConnection {
            val transport = SshTransport(wire, false, preference, hostKeyPolicy = hostKeyPolicy, rekeyBytes = rekeyBytes)
            try {
                transport.handshake()
                transport.authenticate(user, credentials)
            } catch (failure: Throwable) {
                withContext(NonCancellable) { transport.disconnect((failure as? SshException)?.reason ?: SshDisconnectReason.BY_APPLICATION, failure.message ?: "") }
                throw failure
            }
            return SshConnection(transport, user, null, direct, scope.coroutineContext)
        }

        /** How long an accepted wire may take to authenticate, as OpenSSH's `LoginGraceTime`. */
        const val LOGIN_GRACE_MILLIS = 120_000L

        /**
         * A server's side of one accepted [wire]: key exchange under [hostKeys], authentication by [authenticator], then an opened connection.
         * The key exchange and the authentication wait on the peer for as long as it likes, and a wire that is still waiting there holds a
         * descriptor and a coroutine: one that has not authenticated in [loginGraceMillis] is disconnected.
         */
        suspend fun accept(
            scope: CoroutineScope, wire: PeerStream, hostKeys: List<SshSigner>, authenticator: SshAuthenticator, sessions: SshCommandHandler,
            direct: SshDirectHandler? = null, preference: SshPreference = SshPreference(), rekeyBytes: Long = 1L shl 30,
            loginGraceMillis: Long = LOGIN_GRACE_MILLIS,
        ): SshConnection {
            val transport = SshTransport(wire, true, preference, hostKeys = hostKeys, rekeyBytes = rekeyBytes)
            val user: String
            try {
                user = try {
                    withTimeout(loginGraceMillis) {
                        transport.handshake()
                        transport.serveAuthentication(authenticator)
                    }
                } catch (late: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive() // a cancellation of the caller's own is not this wire's refusal
                    throw SshException(SshDisconnectReason.BY_APPLICATION, "login grace time of $loginGraceMillis ms exceeded", late)
                }
            } catch (failure: Throwable) {
                withContext(NonCancellable) { transport.disconnect((failure as? SshException)?.reason ?: SshDisconnectReason.BY_APPLICATION, failure.message ?: "") }
                throw failure
            }
            return SshConnection(transport, user, sessions, direct, scope.coroutineContext)
        }
    }
}
