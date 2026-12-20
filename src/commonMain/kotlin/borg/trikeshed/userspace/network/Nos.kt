package borg.trikeshed.userspace.network

import borg.trikeshed.context.Drain
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.*
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.TimeSource

/** NOS's attach: an interface's name, its link, and its address with the bits of its subnet. */
typealias Attach = Join<String, Join<Link, Prefix>>

/**
 * One host's network protocols as one composition, the shape of KA9Q NOS: its interfaces, IP and what rides on IP,
 * each an element reading its own typed channels, all under this [supervisor].
 *
 *     Link.rx -frames-> EthernetElement -ArpPacket-> its resolver -frames-> Link.tx
 *                                       -datagram--> IpElement.input -by protocol-> IcmpElement.input
 *                                                                                 -> UdpElement.input -by port-> a channel per bound port
 *                                                                                 -> TcpElement.input -by connection-> a channel per connection
 *     IcmpElement, UdpElement, TcpElement -IpSend-> IpElement.output -(next hop, datagram)-> EthernetElement.output
 *     IpElement, UdpElement -IcmpError-> IcmpElement.errors
 *
 * A protocol opened later under [scope] is wired by [IpElement.protocol] with its own channel and sends through
 * [IpElement.output]; until one is, a datagram for it draws protocol unreachable. Whoever opened it drains it, and
 * before this is drained: [drain] ends by joining [supervisor], which waits for everything opened under it.
 *
 * An interface that would be refused is refused here before anything is opened, so a refusal leaves nothing running.
 */
class Nos(
    parent: CoroutineScope,
    val timeSource: TimeSource,
    attach: Series<Attach>,
    forwarding: Boolean = false,
    capacity: Int = 64,
    /** TCP's initial send sequence for a connection opened at a time. */
    initialSequence: (now: Duration) -> SequenceNumber = TcpElement::clock,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<Nos> {
        fun open(
            scope: CoroutineScope,
            timeSource: TimeSource,
            attach: Series<Attach>,
            forwarding: Boolean = false,
            capacity: Int = 64,
            initialSequence: (now: Duration) -> SequenceNumber = TcpElement::clock,
        ): Nos = Nos(scope, timeSource, attach, forwarding, capacity, initialSequence)
    }

    override val key: CoroutineContext.Key<*> get() = Key

    init {
        for ((_, on) in attach.view) EthernetElement.require(on.a, on.b)
    }

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)
    val ip = IpElement.open(scope, timeSource, forwarding, capacity)
    val icmp = IcmpElement.open(scope, timeSource, ip.output, capacity)
    val udp = UdpElement.open(scope, ip.output, ip::sourceAddress, icmp.errors, capacity)
    val tcp = TcpElement.open(scope, timeSource, ip.output, { destination -> ip.route(0, destination) }, initialSequence, capacity = capacity)

    init {
        ip.protocol(Ipv4Datagram.ICMP, icmp.input)
        ip.protocol(Ipv4Datagram.UDP, udp.input)
        ip.protocol(Ipv4Datagram.TCP, tcp.input)
        ip.errors = icmp.errors
        for ((name, on) in attach.view) ip.attach(EthernetElement.open(scope, timeSource, name, on.a, on.b, ip.input, capacity))
    }

    /**
     * From the top down, so that what an element has taken still finds the one below it open: TCP, whose connections
     * close through everything below, then UDP, then ICMP, which UDP's port unreachables go through, then IP, then each
     * interface, which gives up its link. What arrives for an element already drained is counted by the one below.
     */
    override suspend fun drain() {
        tcp.drain()
        udp.drain()
        icmp.drain()
        ip.drain()
        for (iface in ip.interfaces.rows.view) iface.drain()
        supervisor.complete()
        supervisor.join()
    }
}
