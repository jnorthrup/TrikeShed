@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalAtomicApi::class)

package borg.trikeshed.userspace.network

import borg.trikeshed.collections.*
import borg.trikeshed.context.Drain
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.selects.*
import kotlin.concurrent.atomics.*
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * A row of TCP's demultiplexer: a connection's (local port, remote address, remote port, local address), the channel its
 * [segments] go to and its user's side; or a listener's, its port with the rest 0, and the channel its connections go to.
 */
class TcpRow(
    val localPort: Port,
    val remoteAddress: InAddr,
    val remotePort: Port,
    val localAddress: InAddr,
    val segments: SendChannel<TcpSegment>?,
    val connection: TcpConnection?,
    val listener: SendChannel<TcpConnection>?,
) {
    /** Where this sorts against the row so keyed. */
    fun order(localPort: Port, remoteAddress: InAddr, remotePort: Port, localAddress: InAddr): Int = when {
        this.localPort != localPort -> this.localPort.compareTo(localPort)
        this.remoteAddress != remoteAddress -> this.remoteAddress.compareTo(remoteAddress)
        this.remotePort != remotePort -> this.remotePort.compareTo(remotePort)
        else -> this.localAddress.compareTo(localAddress)
    }
}

/** RFC 9293's active OPEN: to [remote], from [localPort] or one SourcePorts gives; [answer] is the connection once ESTABLISHED. */
class TcpConnect(val remote: Endpoint, val localPort: Port?, val answer: CompletableDeferred<TcpConnection>)

/** RFC 9293's passive OPEN of [port], its connections to [channel]; or with no channel its CLOSE. [answer] says whether it was done. */
class TcpListen(val port: Port, val channel: Channel<TcpConnection>?, val answer: CompletableDeferred<Boolean>)

/**
 * The Transmission Control Protocol (RFC 9293) of one host.
 *
 * Its [worker] is the demultiplexer, and its rows are the worker's alone: [table], in the order (local port, remote
 * address, remote port, local address) and found by bisect, a listener by a second lookup with the remote and local
 * addresses zeroed. It reads four channels. [input] carries the segments IP delivered: one whose checksum is bad, that
 * came by broadcast, or whose source is no one host's address, is dropped; one for a connection goes to that connection's channel; a SYN for a listener makes
 * a connection, handed to the listener's channel, or dropped when that has no room; anything else is answered as RFC
 * 9293 3.10.7.1 and 3.10.7.2 say. [connects] and [listens] carry the active and passive OPENs, [ended] the rows of
 * connections that are gone.
 *
 * Each connection is a coroutine under [supervisor] whose control block is its own local state
 * ([TransmissionControlBlock]). Segments leave through [ip], with a checksum over the pseudo-header of the connection's
 * addresses. The counters are RFC 1213's tcp group by its names, and three it has none for. Between this and another
 * element nothing blocks: a row with no room where it goes is counted and dropped. Only a user's send suspends.
 */
class TcpElement(
    parent: CoroutineScope,
    val timeSource: TimeSource,
    val ip: SendChannel<IpSend>,
    /** The route a datagram for an address leaves by: its interface gives the local address and the MTU. */
    val route: (destination: InAddr) -> Route?,
    /** The initial send sequence of a connection opened at a time, by default RFC 9293 3.4.1's 4 microsecond clock. */
    val initialSequence: (now: Duration) -> SequenceNumber = ::clock,
    val sourcePorts: SourcePorts = SourcePorts.configured(),
    /** RCV.BUFF: what a connection holds for its user, received in order and not taken, and so its largest window. */
    val receiveBuffer: Int = 0xffff,
    /** What a connection holds of its user's data before the user's send suspends. */
    val sendBuffer: Int = 0xffff,
    /** How long a drain lets the connections close before it aborts those still open (BSD's SO_LINGER). */
    val linger: Duration = 30.seconds,
    val capacity: Int = 64,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<TcpElement> {
        fun open(
            scope: CoroutineScope,
            timeSource: TimeSource,
            ip: SendChannel<IpSend>,
            route: (destination: InAddr) -> Route?,
            initialSequence: (now: Duration) -> SequenceNumber = ::clock,
            sourcePorts: SourcePorts = SourcePorts.configured(),
            receiveBuffer: Int = 0xffff,
            sendBuffer: Int = 0xffff,
            linger: Duration = 30.seconds,
            capacity: Int = 64,
        ): TcpElement = TcpElement(scope, timeSource, ip, route, initialSequence, sourcePorts, receiveBuffer, sendBuffer, linger, capacity)

        /** RFC 9293 3.4.1's clock for the initial sequence: one more every 4 microseconds. */
        fun clock(now: Duration): SequenceNumber = (now.inWholeMicroseconds / 4).toInt()

        /** The MTU of a passive connection whose remote address has no route: RFC 879's 576, the datagram every host takes. */
        const val MINIMUM_MTU = 576
    }

    init {
        require(receiveBuffer in 1..0xffff) { "a receive buffer of $receiveBuffer bytes: the window is 16 bits, and is not scaled" }
        require(sendBuffer > 0) { "a send buffer of $sendBuffer bytes" }
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)
    val epoch = timeSource.markNow()

    /** The time since this element was opened: what its connections' clocks and deadlines are counted in. */
    val now: Duration get() = epoch.elapsedNow()

    /** The TCP datagrams IP delivered, and whether each came by broadcast. */
    val input = Channel<IpRecv>(capacity)

    /** Active OPENs. Admission is the send; a closed channel admits nothing. */
    val connects = Channel<TcpConnect>(capacity)

    /** Passive OPENs and their CLOSEs. Admission is the send; a closed channel admits nothing. */
    val listens = Channel<TcpListen>(capacity)

    /** The rows of connections that are gone, each told once, so it never lacks room. */
    val ended = Channel<TcpRow>(Channel.UNLIMITED)

    val table = SortedSeries<TcpRow> { a, b -> a.order(b.localPort, b.remoteAddress, b.remotePort, b.localAddress) }

    val tcpActiveOpens = AtomicLong(0)
    val tcpPassiveOpens = AtomicLong(0)
    val tcpAttemptFails = AtomicLong(0)
    val tcpEstabResets = AtomicLong(0)
    val tcpInSegs = AtomicLong(0)
    val tcpOutSegs = AtomicLong(0)
    val tcpRetransSegs = AtomicLong(0)
    val tcpInErrs = AtomicLong(0)
    val tcpOutRsts = AtomicLong(0)

    /** SYNs a listener had no room for in its channel of connections. Linux's ListenDrops. */
    val tcpListenDrops = AtomicLong(0)

    /** Segments a connection had no room for in its channel. Linux's TCPBacklogDrop. */
    val tcpBacklogDrop = AtomicLong(0)

    /** Segments IP had no room for, which retransmission recovers; RFC 1213 has no name for them. */
    val tcpOutDiscards = AtomicLong(0)

    /**
     * It runs until both OPEN channels are closed and emptied, which begins the drain: every listener is closed and every
     * connection given RFC 9293's CLOSE, and segments are still demultiplexed while the connections close. Those still
     * open after [linger] are aborted, their segment channels closed. When no row is left the worker ends. However it
     * ends, it leaves its channels closed and no OPEN unanswered, one admitted and not yet taken up included.
     */
    val worker: Job = scope.launch {
        var lingerAt: Long? = null
        var aborted = false
        try {
            while (true) {
                val connecting = !connects.isClosedForReceive
                val listening = !listens.isClosedForReceive
                if (!connecting && !listening && lingerAt == null) {
                    lingerAt = now.inWholeMilliseconds + linger.inWholeMilliseconds
                    close()
                }
                if (lingerAt != null && table.size == 0) break
                val receiving = !input.isClosedForReceive
                select<Unit> {
                    if (connecting) connects.onReceiveCatching { it.getOrNull()?.let(::open) }
                    if (listening) listens.onReceiveCatching { it.getOrNull()?.let(::listen) }
                    if (receiving) input.onReceiveCatching { it.getOrNull()?.let { (datagram, broadcast) -> demultiplex(datagram, broadcast) } }
                    ended.onReceive(::remove)
                    if (lingerAt != null && !aborted) onTimeout((lingerAt - now.inWholeMilliseconds).milliseconds) {
                        aborted = true
                        for (row in table) row.segments?.close()
                    }
                }
            }
        } finally {
            connects.close()
            listens.close()
            input.close()
            while (true) (connects.tryReceive().getOrNull() ?: break).answer.completeExceptionally(TcpError(TcpError.CLOSING))
            while (true) (listens.tryReceive().getOrNull() ?: break).answer.complete(false)
            for (row in table) {
                row.listener?.close()
                row.segments?.close()
            }
        }
    }

    /**
     * RFC 9293's active OPEN: the connection once it is ESTABLISHED. Its local address is that of the interface the route
     * to [remote] leaves by, its port [localPort] or else the next SourcePorts gives that no connection to [remote]
     * holds. Fails with the cause when the open is refused or times out. Refused, by the exception a closed channel
     * throws, once the element is drained.
     */
    suspend fun connect(remote: Endpoint, localPort: Port? = null): TcpConnection {
        require(remote.a.size == 4) { "an address that is not 4 octets: this TCP is IPv4's" }
        val answer = CompletableDeferred<TcpConnection>(supervisor)
        try {
            connects.send(TcpConnect(remote, localPort, answer))
        } catch (refused: Throwable) {
            answer.cancel()
            throw refused
        }
        return answer.await()
    }

    /**
     * RFC 9293's passive OPEN of [port] on every address of this host: the channel its connections arrive on, which
     * holds [backlog] of them, or null when the port is held already. A connection is handed over when its SYN comes, in
     * SYN-RECEIVED. Refused, by the exception a closed channel throws, once the element is drained.
     */
    suspend fun listen(port: Port, backlog: Int = 8): ReceiveChannel<TcpConnection>? {
        val channel = Channel<TcpConnection>(backlog)
        return if (listening(port, channel)) channel else null
    }

    /** The passive OPEN of [port] closed: its channel is closed, so its reader takes the connections that came before. Whether it was held. */
    suspend fun unlisten(port: Port): Boolean = listening(port, null)

    suspend fun listening(port: Port, channel: Channel<TcpConnection>?): Boolean {
        val answer = CompletableDeferred<Boolean>(supervisor)
        try {
            listens.send(TcpListen(port, channel, answer))
        } catch (refused: Throwable) {
            answer.cancel()
            throw refused
        }
        return answer.await()
    }

    /** The row keyed so, or null. */
    fun find(localPort: Port, remoteAddress: InAddr, remotePort: Port, localAddress: InAddr): TcpRow? {
        val at = table.bisect { it.order(localPort, remoteAddress, remotePort, localAddress) }
        return if (at < table.size && table[at].order(localPort, remoteAddress, remotePort, localAddress) == 0) table[at] else null
    }

    fun remove(row: TcpRow) {
        val at = table.bisect { it.order(row.localPort, row.remoteAddress, row.remotePort, row.localAddress) }
        if (at < table.size && table[at] === row) table.removeAt(at)
    }

    fun listen(request: TcpListen) {
        val held = find(request.port, 0, 0, 0)
        val channel = request.channel
        when {
            channel == null -> {
                if (held != null) {
                    remove(held)
                    held.listener?.close()
                }
                request.answer.complete(held != null)
            }
            held != null -> request.answer.complete(false)
            else -> {
                table.append(TcpRow(request.port, 0, 0, 0, null, null, channel))
                request.answer.complete(true)
            }
        }
    }

    fun open(request: TcpConnect) {
        val remoteAddress = request.remote.a.toSeries().inAddr
        val remotePort = request.remote.b
        if (!remoteAddress.unicast) return fail(request, TcpError.INVALID_REMOTE)
        val route = route(remoteAddress) ?: return fail(request, TcpError.NO_ROUTE)
        if (remoteAddress == route.iface.broadcast) return fail(request, TcpError.INVALID_REMOTE)
        val localAddress = route.iface.address
        val localPort = request.localPort ?: sourcePort(localAddress, remoteAddress, remotePort) ?: return fail(request, TcpError.INSUFFICIENT_RESOURCES)
        if (find(localPort, remoteAddress, remotePort, localAddress) != null) return fail(request, TcpError.CONNECTION_EXISTS)
        val (row, channels) = connection(localPort, remoteAddress, remotePort, localAddress)
        start(row, channels, route.iface.link.mtu, null, request.answer)
    }

    fun fail(request: TcpConnect, response: String) {
        request.answer.completeExceptionally(TcpError(response))
    }

    /** The next port SourcePorts gives for [localAddress] that no connection to the remote socket holds, or null when every one does. */
    fun sourcePort(localAddress: InAddr, remoteAddress: InAddr, remotePort: Port): Port? {
        val octets = localAddress.octets.toArray()
        repeat(sourcePorts.range.last - sourcePorts.range.first + 1) {
            val port = sourcePorts.next(octets)
            if (find(port, remoteAddress, remotePort, localAddress) == null) return port
        }
        return null
    }

    /** A connection's channels: its segments, what its user receives, what its user sends, and its STATUS calls. */
    class Channels(
        val segments: Channel<TcpSegment>,
        val received: Channel<Series<Byte>>,
        val send: Channel<Series<Byte>>,
        val statuses: Channel<CompletableDeferred<TcpStatus>>,
    )

    /** A connection's row, its user's side in it, and its channels. */
    fun connection(localPort: Port, remoteAddress: InAddr, remotePort: Port, localAddress: InAddr): Join<TcpRow, Channels> {
        val channels = Channels(Channel(capacity), Channel(), Channel(), Channel(Channel.UNLIMITED))
        val connection = TcpConnection(
            localAddress.octets.toArray() j localPort, remoteAddress.octets.toArray() j remotePort,
            channels.received, channels.send, channels.statuses,
        )
        return TcpRow(localPort, remoteAddress, remotePort, localAddress, channels.segments, connection, null) j channels
    }

    /** The row joins the table and its connection's coroutine starts, active with [opened], or passive answering [syn]. */
    fun start(row: TcpRow, channels: Channels, mtu: Int, syn: TcpSegment?, opened: CompletableDeferred<TcpConnection>?) {
        table.append(row)
        scope.launch {
            TransmissionControlBlock(this@TcpElement, row, row.connection!!, channels.segments, channels.received, channels.send, channels.statuses, mtu, opened)
                .run(syn)
        }
    }

    /**
     * A segment IP delivered: the checksum, then the connection it is for by bisect, then the listener for its port.
     * A connection whose channel is closed is gone, though its row is not yet; the segment is then for no connection.
     */
    fun demultiplex(datagram: Ipv4Datagram, broadcast: Boolean) {
        tcpInSegs += 1
        val segment = TcpSegment(datagram.payload)
        // RFC 1122 4.2.3.10: a segment sent to every host belongs to no connection (tcpin.c:50-56), nor does one that no one host sent
        if (broadcast || !datagram.sourceAddress.inAddr.unicast || !segment.valid(datagram.sourceAddress, datagram.destinationAddress)) {
            tcpInErrs += 1
            return
        }
        val localAddress = datagram.destinationAddress.inAddr
        val remoteAddress = datagram.sourceAddress.inAddr
        val localPort = segment.destinationPort
        val remotePort = segment.sourcePort
        val row = find(localPort, remoteAddress, remotePort, localAddress)
        if (row != null) {
            val sent = row.segments!!.trySend(segment)
            if (sent.isSuccess) return
            if (!sent.isClosed) {
                tcpBacklogDrop += 1
                return
            }
            remove(row)
        }
        val listener = find(localPort, 0, 0, 0) ?: return refuse(localAddress, remoteAddress, segment)
        val control = segment.control
        when {
            control and TcpSegment.RST != 0 -> {}
            control and TcpSegment.ACK != 0 -> reset(localAddress, remoteAddress, localPort, remotePort, segment.acknowledgmentNumber, null)
            control and TcpSegment.SYN != 0 -> {
                val (row, channels) = connection(localPort, remoteAddress, remotePort, localAddress)
                if (!listener.listener!!.trySend(row.connection!!).isSuccess) {
                    tcpListenDrops += 1
                    return
                }
                start(row, channels, route(remoteAddress)?.iface?.link?.mtu ?: MINIMUM_MTU, segment, null)
            }
            else -> {}
        }
    }

    /**
     * RFC 9293 3.10.7.1: a segment for no connection draws a reset that the end which sent it will accept, unless it is
     * itself a reset: with its ACK's number when it has one, else at 0 acknowledging all it took.
     */
    fun refuse(localAddress: InAddr, remoteAddress: InAddr, segment: TcpSegment) {
        val control = segment.control
        if (control and TcpSegment.RST != 0) return
        val localPort = segment.destinationPort
        val remotePort = segment.sourcePort
        if (control and TcpSegment.ACK != 0) return reset(localAddress, remoteAddress, localPort, remotePort, segment.acknowledgmentNumber, null)
        val length = segment.payload.size + (if (control and TcpSegment.SYN != 0) 1 else 0) + if (control and TcpSegment.FIN != 0) 1 else 0
        reset(localAddress, remoteAddress, localPort, remotePort, 0, segment.sequenceNumber + length)
    }

    fun reset(row: TcpRow, seq: SequenceNumber, ack: SequenceNumber?) =
        reset(row.localAddress, row.remoteAddress, row.localPort, row.remotePort, seq, ack)

    /** <SEQ=[seq]><CTL=RST>, or with [ack] <SEQ=[seq]><ACK=[ack]><CTL=RST,ACK>; window 0. */
    fun reset(localAddress: InAddr, remoteAddress: InAddr, localPort: Port, remotePort: Port, seq: SequenceNumber, ack: SequenceNumber?) {
        val control = if (ack == null) TcpSegment.RST else TcpSegment.RST or TcpSegment.ACK
        emit(localAddress, remoteAddress, tcpSegment(localAddress.octets, remoteAddress.octets, localPort, remotePort, seq, ack ?: 0, control, 0, emptySeries()))
        tcpOutSegs += 1
        tcpOutRsts += 1
    }

    /** A segment to IP, from [localAddress] to [remoteAddress]; one IP has no room for is counted. */
    fun emit(localAddress: InAddr, remoteAddress: InAddr, segment: Series<Byte>) {
        if (!ip.trySend(IpSend(localAddress, remoteAddress, Ipv4Datagram.TCP, IpElement.TIME_TO_LIVE, segment)).isSuccess)
            tcpOutDiscards += 1
    }

    /** The drain begins: every listener closed, every connection given RFC 9293's CLOSE. */
    fun close() {
        for (row in table.snapshot().view) {
            if (row.listener != null) {
                remove(row)
                row.listener.close()
            }
            row.connection?.close()
        }
    }

    /**
     * No more OPENs are admitted; each connection is closed with a FIN and given [linger] to finish, then aborted; the
     * worker, the connections and every OPEN's answer are joined.
     */
    override suspend fun drain() {
        connects.close()
        listens.close()
        worker.join()
        supervisor.complete()
        supervisor.join()
    }
}

/**
 * RFC 862's echo service over TCP: a [worker] under its own [supervisor] that takes each connection [port] is given and,
 * in a coroutine of its own, sends back what it receives until the peer closes, and then closes. Opened on a port it
 * listens on; drained by closing that listen, so the worker takes what came before and ends, and having every echo send
 * back what has come and close, whether its peer has closed or not.
 */
class TcpEchoService(parent: CoroutineScope, val tcp: TcpElement, val port: Port, val connections: ReceiveChannel<TcpConnection>) :
    CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<TcpEchoService> {
        /** RFC 862's port. */
        const val PORT = 7

        /** The service on [port], or null when the port is held. */
        suspend fun open(scope: CoroutineScope, tcp: TcpElement, port: Port = PORT, backlog: Int = 8): TcpEchoService? =
            tcp.listen(port, backlog)?.let { TcpEchoService(scope, tcp, port, it) }
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)

    /** Completed when the drain begins: an echo that has nothing left to send back then closes. */
    val draining: CompletableJob = Job(supervisor)

    val worker: Job = scope.launch {
        for (connection in connections) scope.launch { echo(connection) }
    }

    /** What arrives goes back; when the peer has closed, or this is [draining], so does this. A connection that is reset or aborted ends it at once. */
    suspend fun echo(connection: TcpConnection) {
        try {
            while (true) connection.send.send(next(connection) ?: break)
        } catch (ended: TcpError) {
        } catch (ended: ClosedSendChannelException) {
        } finally {
            connection.close()
        }
    }

    /** What has come on [connection]; null once its peer has closed, or when nothing more has come and this is [draining]. */
    suspend fun next(connection: TcpConnection): Series<Byte>? = select {
        connection.received.onReceiveCatching { it.getOrNull() ?: it.exceptionOrNull()?.let { ended -> throw ended } }
        draining.onJoin { null }
    }

    /**
     * The listen is closed, unless TCP, drained first, has closed it already; the worker is joined, and every echo. One
     * whose peer takes nothing cannot finish: those left after TCP's linger are cancelled, which closes their connections.
     */
    override suspend fun drain() {
        try {
            tcp.unlisten(port)
        } catch (drained: ClosedSendChannelException) {
        }
        worker.join()
        draining.complete()
        supervisor.complete()
        withTimeoutOrNull(tcp.linger) { supervisor.join() } ?: supervisor.cancelChildren()
        supervisor.join()
    }
}
