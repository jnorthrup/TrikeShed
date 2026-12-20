@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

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
import kotlin.coroutines.CoroutineContext

/**
 * What a bound port receives: the datagram's [source] endpoint, the [local] address it was sent to (the address the
 * sender asked, which a reply answers from - RFC 1122 4.1.3.5), whether it arrived as [broadcast] (never answered by
 * an echo - 3.3.4.2), and its [data], a slice of the frame it came in.
 */
class UdpRecv(val source: Endpoint, val local: Ipv4, val broadcast: Boolean, val data: Series<Byte>) {
    /** Destructured as the pair the channel carried before: the source endpoint and the data. */
    operator fun component1(): Endpoint = source
    operator fun component2(): Series<Byte> = data
}

/**
 * RFC 768's SEND: [payload] from [sourcePort] to [destination], from [source] or, when it names none, from the address
 * of the interface the datagram leaves by. The [payload] is read when the link writes the frame. Refused here when
 * the destination is not IPv4's or the datagram would be longer than its 16-bit length counts.
 */
class UdpSend(val sourcePort: Port, val destination: Endpoint, val payload: Series<Byte>, val source: Ipv4? = null) {
    init {
        require(destination.a.size == 4 && (source == null || source.size == 4)) { "an address that is not 4 octets: this UDP is IPv4's" }
        require(UdpDatagram.HEADER_BYTES + payload.size <= 0xffff) { "a UDP datagram of ${UdpDatagram.HEADER_BYTES + payload.size} bytes: its length is 16 bits" }
    }
}

/** A binding asked for: [port] to [channel], or, with no channel, [port] given up; [answer] says whether it was done. */
class UdpBinding(val port: Port, val channel: Channel<UdpRecv>?, val answer: CompletableDeferred<Boolean>)

/**
 * The User Datagram Protocol (RFC 768) of one host.
 *
 * One [worker] reads three channels. [input] carries the UDP datagrams IP delivered: one whose length or checksum is
 * not good is dropped; one for a bound port goes to that port's channel as (source endpoint, data), and is lost when
 * the channel has no room; one for a port nobody holds draws port unreachable through [errors], which ICMP sends
 * within RFC 1122 3.2.2's limits, none for a datagram that came by broadcast among them. [output] carries what
 * senders give, each sent through [ip] with a checksum over the pseudo-header of its two addresses; the source address
 * named for it, or else [sourceAddress]'s for its destination. [bindings] carries the ports bound and given up.
 *
 * The bindings are the worker's alone, in port order and found by bisect. The counters are RFC 1213's udp group, by
 * its names, and one it has none for. Nothing blocks here: a row with no room where it goes is counted and dropped.
 */
class UdpElement(
    parent: CoroutineScope,
    val ip: SendChannel<IpSend>,
    val sourceAddress: (destination: InAddr) -> InAddr,
    val errors: SendChannel<IcmpError>,
    capacity: Int = 64,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<UdpElement> {
        fun open(
            scope: CoroutineScope,
            ip: SendChannel<IpSend>,
            sourceAddress: (destination: InAddr) -> InAddr,
            errors: SendChannel<IcmpError>,
            capacity: Int = 64,
        ): UdpElement = UdpElement(scope, ip, sourceAddress, errors, capacity)
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)

    /** The UDP datagrams IP delivered, and whether each came by broadcast. */
    val input = Channel<IpRecv>(capacity)

    /** What senders give. Admission is the send; a closed channel admits nothing. */
    val output = Channel<UdpSend>(capacity)

    /** The ports bound and given up. Admission is the send; a closed channel admits nothing. */
    val bindings = Channel<UdpBinding>(capacity)

    /** Each bound port and the channel its datagrams go to. */
    val ports = SortedSeries<Join<Port, Channel<UdpRecv>>> { a, b -> a.a.compareTo(b.a) }

    var udpInDatagrams = 0L
    var udpNoPorts = 0L
    var udpInErrors = 0L
    var udpOutDatagrams = 0L

    /** What the element below had no room for: datagrams IP did not take and port unreachables ICMP did not. Linux's SndbufErrors. */
    var udpSndbufErrors = 0L

    /**
     * It runs until its channels are closed and emptied. However it ends, it leaves its channels closed, every bound
     * port's closed, and no binding unanswered, one admitted and not yet taken up included.
     */
    val worker: Job = scope.launch {
        try {
            while (true) {
                val binding = !bindings.isClosedForReceive
                val sending = !output.isClosedForReceive
                val receiving = !input.isClosedForReceive
                if (!binding && !sending && !receiving) break
                select<Unit> {
                    if (binding) bindings.onReceiveCatching { it.getOrNull()?.let { row -> bind(row) } }
                    if (sending) output.onReceiveCatching { it.getOrNull()?.let { row -> send(row) } }
                    if (receiving) input.onReceiveCatching { it.getOrNull()?.let { (datagram, broadcast) -> receive(datagram, broadcast) } }
                }
            }
        } finally {
            bindings.close()
            output.close()
            input.close()
            while (true) (bindings.tryReceive().getOrNull() ?: break).answer.complete(false)
            for (port in ports) port.b.close()
        }
    }

    /**
     * [port] bound: the channel its datagrams arrive on, which holds [capacity] of them, or null when the port is held
     * already. Refused, by the exception a closed channel throws, once the element is drained.
     */
    suspend fun bind(port: Port, capacity: Int = 64): ReceiveChannel<UdpRecv>? {
        val channel = Channel<UdpRecv>(capacity)
        return if (binding(port, channel)) channel else null
    }

    /** [port] given up: its channel is closed, so its reader takes what came before and then ends. Whether it was held. */
    suspend fun unbind(port: Port): Boolean = binding(port, null)

    suspend fun binding(port: Port, channel: Channel<UdpRecv>?): Boolean {
        val answer = CompletableDeferred<Boolean>(supervisor)
        try {
            bindings.send(UdpBinding(port, channel, answer))
        } catch (refused: Throwable) {
            answer.cancel()
            throw refused
        }
        return answer.await()
    }

    /** RFC 768's SEND. Admission is the send; refused, by the exception a closed channel throws, once the element is drained. */
    suspend fun send(sourcePort: Port, destination: Endpoint, payload: Series<Byte>, source: Ipv4? = null) =
        output.send(UdpSend(sourcePort, destination, payload, source))

    fun bind(row: UdpBinding) {
        val at = ports.bisect { it.a.compareTo(row.port) }
        val held = at < ports.size && ports[at].a == row.port
        val channel = row.channel
        when {
            channel == null -> {
                if (held) ports.removeAt(at).b.close()
                row.answer.complete(held)
            }
            held -> row.answer.complete(false)
            else -> {
                ports.append(row.port j channel)
                row.answer.complete(true)
            }
        }
    }

    /** The datagram goes to IP with its checksum, from the source address named for it or else the outgoing interface's. */
    fun send(row: UdpSend) {
        val destination = row.destination.a.toSeries().inAddr
        val source = row.source?.toSeries()?.inAddr ?: sourceAddress(destination)
        val datagram = udpDatagram(source.octets, destination.octets, row.sourcePort, row.destination.b, row.payload)
        if (ip.trySend(IpSend(source, destination, Ipv4Datagram.UDP, IpElement.TIME_TO_LIVE, datagram)).isSuccess) udpOutDatagrams++
        else udpSndbufErrors++
    }

    /**
     * RFC 768's receive: the length test, the checksum when there is one, then the port. A datagram that came by
     * broadcast and finds no port draws no error: ICMP refuses one, as it does for IP's errors, where NOS tests it here
     * (udp.c:221). A port whose channel has no room loses the datagram, counted in udpInErrors: RFC 1213's count of
     * those not delivered for a reason other than no port.
     */
    fun receive(datagram: Ipv4Datagram, broadcast: Boolean) {
        val udp = UdpDatagram(datagram.payload)
        if (!udp.valid(datagram.sourceAddress, datagram.destinationAddress)) { udpInErrors++; return }
        val port = udp.destinationPort
        val at = ports.bisect { it.a.compareTo(port) }
        when {
            at == ports.size || ports[at].a != port -> {
                udpNoPorts++
                val error = (IcmpMessage.DESTINATION_UNREACHABLE j IcmpMessage.PORT_UNREACHABLE) j (datagram j broadcast)
                if (!errors.trySend(error).isSuccess) udpSndbufErrors++
            }
            ports[at].b.trySend(UdpRecv(datagram.sourceAddress.toArray() j udp.sourcePort, datagram.destinationAddress.toArray(), broadcast, udp.payload)).isSuccess -> udpInDatagrams++
            else -> udpInErrors++
        }
    }

    override suspend fun drain() {
        bindings.close()
        output.close()
        input.close()
        worker.join()
        supervisor.complete()
        supervisor.join()
    }
}

/**
 * RFC 862's echo service over UDP, NOS's "start echo": a [worker] under its own [supervisor] that sends each datagram
 * [port] receives back to its source, the same data from the same port, from the address the datagram was sent to
 * (RFC 1122 4.1.3.5). A datagram that came by broadcast is never answered (3.3.4.2): an echo to a broadcast is an
 * echo loop. Opened on a port it binds; drained by giving the port up, so the worker answers what came before and
 * ends. What it does not answer, a broadcast or what UDP has no room for, is counted in [discards].
 */
class UdpEchoService(parent: CoroutineScope, val udp: UdpElement, val port: Port, val received: ReceiveChannel<UdpRecv>) :
    CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<UdpEchoService> {
        /** RFC 862's port. */
        const val PORT = 7

        /** The service on [port], or null when the port is held. */
        suspend fun open(scope: CoroutineScope, udp: UdpElement, port: Port = PORT): UdpEchoService? =
            udp.bind(port)?.let { UdpEchoService(scope, udp, port, it) }
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)

    /** Datagrams not answered: a broadcast, or what UDP had no room to send back. */
    var discards = 0L

    val worker: Job = scope.launch {
        for (rec in received) {
            if (rec.broadcast || !udp.output.trySend(UdpSend(port, rec.source, rec.data, rec.local)).isSuccess) discards++
        }
    }

    /** The port is given up, unless UDP, drained first, has closed it already; the worker empties it and is joined. */
    override suspend fun drain() {
        try {
            udp.unbind(port)
        } catch (drained: ClosedSendChannelException) {
        }
        worker.join()
        supervisor.complete()
        supervisor.join()
    }
}
