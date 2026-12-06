package borg.trikeshed.ipns

import borg.trikeshed.context.Drain
import borg.trikeshed.lib.*
import borg.trikeshed.reactor.TlsCodecBackend
import borg.trikeshed.userspace.nio.channels.spi.ChannelOperations
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*

/** A protocol handler: the connection the stream arrived on, the negotiated protocol and the stream. */
typealias Libp2pHandler = suspend (Libp2pConnection, String, Libp2pStream) -> Unit

/** Turns a raw connection into an authenticated one for [peerId]; its multistream negotiation is its own. */
typealias Libp2pSecurity = suspend (wire: Libp2pStream, peerId: ByteArray, address: Libp2pTcpAddress) -> Libp2pStream

/**
 * A libp2p host as Kubo runs one for bitswap: connections are dialled once per peer and kept, each a yamux session,
 * so this side opens any number of streams on it and the peer opens its own back (bitswap answers that way; identify
 * and ping arrive that way). TCP runs on the HTX reactor's [ChannelOperations] ([Libp2pReactorTcpStream]) and TLS on
 * the reactor's TLS codec ([Libp2pTlsStream]).
 *
 * As a [Libp2pDialer] it serves [IpnsDht] too: each RPC is one stream on the pooled connection.
 * Each connection's inbound streams are dispatched by a worker under its own supervisor, a child of [supervisor].
 */
class Libp2pHost(
    val operations: ChannelOperations,
    val security: Libp2pSecurity,
    /** This host's libp2p public key, protobuf-encoded, as identify sends it. */
    val publicKey: ByteArray,
    parentJob: Job? = null,
    val timeoutMillis: Long = 15_000,
    val agentVersion: String = "trikeshed",
) : Libp2pDialer, Drain {
    override val key get() = Libp2pDialer.Key
    val supervisor: CompletableJob = SupervisorJob(parentJob)
    /** Completes at [drain]; dialling refuses after it. */
    val admission: CompletableJob = Job()
    val registry = Mutex()
    val handlers = LinkedHashMap<String, Libp2pHandler>()
    val connections = LinkedHashMap<String, Deferred<Libp2pConnection>>()

    init {
        handlers[Libp2pIdentify.PROTOCOL] = { connection, _, stream -> Libp2pIdentify.answer(this, connection, stream) }
        handlers[Libp2pIdentify.PUSH] = { _, _, stream -> while (stream.read(65_536).isNotEmpty()) Unit }
        handlers[Libp2pPing.PROTOCOL] = { _, _, stream -> Libp2pPing.answer(stream) }
    }

    suspend fun handle(protocol: String, handler: Libp2pHandler) = registry.withLock { handlers[protocol] = handler }

    suspend fun protocols(): Set<String> = registry.withLock { handlers.keys.toSet() }

    /** The pooled connection to [peer], dialled on first use: each permitted TCP address in turn until one authenticates. */
    suspend fun connect(peer: Libp2pPeer): Libp2pConnection {
        val id = IpnsEncoding.base58(peer.id)
        val pending = registry.withLock {
            check(admission.isActive) { "libp2p host is draining" }
            connections[id]?.takeIf { !it.isCompleted || it.getCompletionExceptionOrNull() == null && !it.getCompleted().ended }
                ?: CoroutineScope(supervisor).async(start = CoroutineStart.LAZY) { dial(peer) }.also { connections[id] = it }
        }
        return try { pending.await() } catch (failure: Throwable) {
            registry.withLock { if (connections[id] === pending) connections.remove(id) }
            throw failure
        }
    }

    suspend fun dial(peer: Libp2pPeer): Libp2pConnection = withTimeout(timeoutMillis) {
        require(peer.id.isNotEmpty() && peer.addresses.size in 1..64) { "a peer to dial needs 1..64 addresses" }
        var last: Throwable? = null
        for (address in peer.addresses.view) {
            var wire: Libp2pStream? = null
            try {
                val tcpAddress = Libp2pTcpAddress.decode(address, peer.id)
                val tcp = Libp2pReactorTcpStream.connect(operations, tcpAddress, timeoutMillis)
                wire = tcp
                val secured = security(tcp, peer.id, tcpAddress)
                wire = secured
                Libp2pMultistream.select(secured, Yamux.PROTOCOL)
                return@withTimeout attach(peer.id, secured, initiator = true, address = address)
            } catch (failure: Throwable) {
                withContext(NonCancellable) { runCatching { wire?.close() }.exceptionOrNull()?.let(failure::addSuppressed) }
                if (failure is CancellationException) throw failure
                last = failure
            }
        }
        throw IllegalStateException("No libp2p TCP address of ${IpnsEncoding.base58(peer.id)} authenticated: ${last?.message}", last)
    }

    /**
     * A session over [secured], already authenticated as [peerId] with yamux negotiated: a dialled connection, an
     * accepted one, or any other transport. It joins the pool, replacing an ended connection to the same peer.
     */
    suspend fun attach(peerId: ByteArray, secured: Libp2pStream, initiator: Boolean, address: ByteArray? = null): Libp2pConnection {
        val connection = Libp2pConnection(this, peerId, Libp2pMuxSession(secured, initiator, supervisor), address)
        registry.withLock {
            check(admission.isActive) { "libp2p host is draining" }
            connections[IpnsEncoding.base58(peerId)] = CompletableDeferred(connection)
        }
        return connection
    }

    override suspend fun open(peer: Libp2pPeer, protocol: String): Libp2pStream = connect(peer).open(s_[protocol]).b

    /** Stops dialling, closes every connection and joins their workers. */
    override suspend fun drain() = withContext(NonCancellable) {
        val open = registry.withLock { admission.complete(); connections.values.toList().also { connections.clear() } }
        for (pending in open) if (pending.isCompleted && pending.getCompletionExceptionOrNull() == null) pending.getCompleted().close()
            else pending.cancel()
        supervisor.complete()
        supervisor.join()
    }

    companion object {
        /** libp2p TLS 1.3 (/tls/1.0.0) with a codec that checks the peer's certificate names [peerId]. */
        fun tls(backend: (ByteArray) -> TlsCodecBackend): Libp2pSecurity = { wire, peerId, address ->
            Libp2pMultistream.select(wire, "/tls/1.0.0")
            Libp2pTlsStream.open(wire, backend(peerId), address.host, address.port)
        }
    }
}

/**
 * One connection of a [Libp2pHost]: a yamux session with [peerId] and the worker dispatching the streams the peer opens
 * to the host's handlers. [address] is the multiaddr it was dialled on, when it was dialled.
 */
class Libp2pConnection(val host: Libp2pHost, val peerId: ByteArray, val session: Libp2pMuxSession, val address: ByteArray?) {
    val ended: Boolean get() = session.ended.isCompleted

    val dispatcher: Job = session.scope.launch {
        for (stream in session.inbound) launch {
            try {
                val handlers = host.registry.withLock { host.handlers.toMap() }
                val protocol = withTimeout(host.timeoutMillis) { Libp2pMultistream.respond(stream, handlers.keys) }
                if (protocol != null) handlers.getValue(protocol)(this@Libp2pConnection, protocol, stream)
            } catch (failure: Throwable) {
                if (failure is CancellationException && !isActive) throw failure
            } finally {
                withContext(NonCancellable) { runCatching { stream.close() } }
            }
        }
    }

    /** A new stream speaking the first of [protocols] the peer accepts: that protocol and the stream. */
    suspend fun open(protocols: Series<String>): Join<String, Libp2pStream> {
        val stream = session.open()
        try {
            return withTimeout(host.timeoutMillis) { Libp2pMultistream.selectOneOf(stream, protocols) } j stream
        } catch (failure: Throwable) {
            withContext(NonCancellable) { runCatching { stream.close() } }
            throw failure
        }
    }

    suspend fun close() = session.close()
}

/** /ipfs/id/1.0.0: the listener answers with one length-prefixed Identify message and closes. */
object Libp2pIdentify {
    const val PROTOCOL = "/ipfs/id/1.0.0"
    const val PUSH = "/ipfs/id/push/1.0.0"
    const val PROTOCOL_VERSION = "ipfs/0.1.0"

    /** Identify fields: publicKey 1, listenAddrs 2, protocols 3, observedAddr 4, protocolVersion 5, agentVersion 6. */
    fun encode(publicKey: ByteArray, protocols: Iterable<String>, observed: ByteArray?, agentVersion: String): ByteArray {
        var message = IpnsProtobuf.bytes(1, publicKey)
        for (protocol in protocols) message += IpnsProtobuf.bytes(3, protocol.encodeToByteArray())
        if (observed != null) message += IpnsProtobuf.bytes(4, observed)
        message += IpnsProtobuf.bytes(5, PROTOCOL_VERSION.encodeToByteArray()) + IpnsProtobuf.bytes(6, agentVersion.encodeToByteArray())
        return message
    }

    suspend fun answer(host: Libp2pHost, connection: Libp2pConnection, stream: Libp2pStream) {
        val message = encode(host.publicKey, host.protocols(), connection.address?.let { withoutPeer(it) }, host.agentVersion)
        stream.write(IpnsEncoding.varint(message.size.toULong()) + message)
    }

    /** The multiaddr less its /p2p component: what the peer is observed at, not who it is. */
    fun withoutPeer(address: ByteArray): ByteArray? = runCatching {
        val parsed = IpnsDhtAddresses.decode(address)
        IpnsEncoding.varint(if (parsed.ip.size == 4) 4uL else 41uL) + parsed.ip + IpnsEncoding.varint(6uL) +
            byteArrayOf((parsed.port shr 8).toByte(), parsed.port.toByte())
    }.getOrNull()
}

/** /ipfs/ping/1.0.0: every 32 bytes read are written back until the dialler closes. */
object Libp2pPing {
    const val PROTOCOL = "/ipfs/ping/1.0.0"
    const val SIZE = 32

    suspend fun answer(stream: Libp2pStream) {
        while (true) {
            val probe = try { stream.exact(SIZE) } catch (eof: IllegalStateException) { return }
            stream.write(probe)
        }
    }
}
