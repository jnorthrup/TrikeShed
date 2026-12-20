@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

package borg.trikeshed.userspace.network

import borg.trikeshed.collections.*
import borg.trikeshed.context.Drain
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.selects.*
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * RFC 791 3.3's SEND, less what this stack never varies (type of service, don't fragment, options): what an upper layer
 * hands IP. A [source] of 0 is the address of the interface the datagram leaves by. The [payload] is read when the link
 * writes the frame, so whoever sends it writes it no more.
 */
class IpSend(val source: InAddr, val destination: InAddr, val protocol: Int, val timeToLive: Int, val payload: Series<Byte>)

/**
 * RFC 791 3.3's RECV: a datagram, whole, and whether it came by broadcast (the link's or IP's), which NOS calls
 * rxbroadcast and RFC 1122 3.3.6 has every layer tell the next.
 */
typealias IpRecv = Join<Ipv4Datagram, Boolean>

/**
 * A route: the subnet [target]/[bits], the interface its datagrams leave by, and the [gateway] they are handed to; a
 * gateway of 0 is none, the destination itself being on the link (iproute.c:275-279).
 */
class Route(val target: InAddr, val bits: Int, val iface: EthernetElement, val gateway: InAddr) {
    val key: Long get() = routeKey(target, bits)
}

/** The routes' order: the longest prefix first, and among prefixes of one length by the subnet's number. */
fun routeKey(target: InAddr, bits: Int): Long = ((32 - bits).toLong() shl 32) or target

/** A datagram arriving in fragments (RFC 791 3.2): what identifies it, the fragments so far, and when they are given up. */
class Reassembly(val source: InAddr, val destination: InAddr, val protocol: Int, val identification: Int, val expires: Duration, val broadcast: Boolean) {
    /** By the place of each fragment's data in the datagram's. */
    val fragments = SortedSeries<Ipv4Datagram> { a, b -> a.fragmentOffset.compareTo(b.fragmentOffset) }

    /** The length of the datagram's data, which the last fragment tells; -1 before it has come. */
    var length = -1

    /**
     * One more fragment. It is not kept when one already held begins where it does and reaches as far, and it takes the
     * place of one there that is shorter: so a place in the datagram holds one fragment, and one that comes again adds
     * nothing to hold or to weigh.
     */
    fun take(fragment: Ipv4Datagram) {
        val at = fragments.bisect { it.fragmentOffset.compareTo(fragment.fragmentOffset) }
        if (at < fragments.size && fragments[at].fragmentOffset == fragment.fragmentOffset) {
            if (fragments[at].payload.size >= fragment.payload.size) return
            fragments.removeAt(at)
        }
        fragments.append(fragment)
    }

    /** Where this sorts against the datagram so identified. */
    fun order(source: InAddr, destination: InAddr, protocol: Int, identification: Int): Int = when {
        this.source != source -> this.source.compareTo(source)
        this.destination != destination -> this.destination.compareTo(destination)
        this.protocol != protocol -> this.protocol.compareTo(protocol)
        else -> this.identification.compareTo(identification)
    }

    /**
     * The datagram's data once the fragments cover it all, else null: each fragment's bytes past what those before it
     * covered, so a fragment that overlaps or repeats another adds only what is new, and nothing is copied.
     */
    fun payload(): Series<Byte>? {
        if (length < 0) return null
        var covered = 0
        for (fragment in fragments) {
            val start = fragment.fragmentOffset * 8
            if (start > covered) return null
            covered = maxOf(covered, start + fragment.payload.size)
        }
        if (covered < length) return null
        val parts = mutableListOf<Series<Byte>>()
        covered = 0
        for (fragment in fragments) {
            val start = fragment.fragmentOffset * 8
            val data = fragment.payload
            val end = minOf(start + data.size, length)
            if (end > covered) {
                parts.add(data[covered - start until end - start])
                covered = end
            }
        }
        return combine(parts.toSeries())
    }
}

/**
 * The Internet Protocol (RFC 791) of one host or gateway: its interfaces, its routes, the protocols above it.
 *
 * One [worker] reads two channels. [input] carries what the interfaces took: a datagram whose header is good is
 * delivered when it is for an address of ours or a broadcast, forwarded when [forwarding] is on, and otherwise
 * dropped. A delivered datagram, reassembled first when it came in fragments, goes to the channel its protocol
 * registered. [output] carries what the protocols send: each is given the next identification and time to live, routed
 * by the longest prefix its destination lies in or, a broadcast, to its link's every station ([route]), fragmented when
 * it is larger than the interface's MTU, and handed to that interface as a (next hop, datagram) row.
 *
 * The tables are in key order and found by bisect: [interfaces] by address, [routes] by prefix length descending and
 * then subnet, [protocols] by number, [reassemblies] by source, destination, protocol and identification. The
 * reassemblies are the worker's alone. The other three are the wiring's and the operator's to change, by [attach],
 * [protocol] and the route functions, from whatever coroutine they run in: each is a [KeyTable], whose rows the worker
 * takes whole for each lookup. The counters are RFC 1213's ip group, by its names. Nothing blocks here: a row with no
 * room where it goes is counted and dropped.
 */
class IpElement(
    parent: CoroutineScope,
    val timeSource: TimeSource,
    @Volatile var forwarding: Boolean = false,
    capacity: Int = 64,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<IpElement> {
        fun open(scope: CoroutineScope, timeSource: TimeSource, forwarding: Boolean = false, capacity: Int = 64): IpElement =
            IpElement(scope, timeSource, forwarding, capacity)

        /** How long a datagram's first fragment to come waits for its last. */
        val REASSEMBLY: Duration = 30.seconds

        /** The time to live of a datagram that names none. */
        const val TIME_TO_LIVE = 64

        /** The most data a datagram carries: what its 16-bit total length counts, less the header. */
        const val MAXIMUM_PAYLOAD = 0xffff - Ipv4Datagram.HEADER_BYTES
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)
    val epoch = timeSource.markNow()

    /** The time since this element was opened: what its deadlines are counted in. */
    val now: Duration get() = epoch.elapsedNow()

    /** What the interfaces took: the interface, the datagram, and whether its frame was a broadcast. */
    val input = Channel<Join<EthernetElement, IpRecv>>(capacity)

    /** What the protocols send. Admission is the send; a closed channel admits nothing. */
    val output = Channel<IpSend>(capacity)

    val interfaces = KeyTable<EthernetElement> { a, b -> a.address.compareTo(b.address) }
    val routes = KeyTable<Route> { a, b -> a.key.compareTo(b.key) }
    val protocols = KeyTable<Join<Int, SendChannel<IpRecv>>> { a, b -> a.a.compareTo(b.a) }
    val reassemblies = SortedSeries<Reassembly> { a, b -> a.order(b.source, b.destination, b.protocol, b.identification) }

    /** The reassemblies again, the soonest to be given up first: each waits the same time, so in the order they began. */
    val expiring = SeriesBuffer<Reassembly>()

    /** Where a datagram that draws an ICMP error is reported, wired when ICMP is opened; until then it draws none. */
    @Volatile var errors: SendChannel<IcmpError>? = null

    /** RFC 791's identification of the next datagram sent from here: 16 bits, one more for each. */
    var identification = 1

    var ipInReceives = 0L
    var ipInHdrErrors = 0L
    var ipInAddrErrors = 0L
    var ipForwDatagrams = 0L
    var ipInUnknownProtos = 0L
    var ipInDiscards = 0L
    var ipInDelivers = 0L
    var ipOutRequests = 0L
    var ipOutDiscards = 0L
    var ipOutNoRoutes = 0L
    var ipReasmReqds = 0L
    var ipReasmOKs = 0L
    var ipReasmFails = 0L
    var ipFragOKs = 0L
    var ipFragFails = 0L
    var ipFragCreates = 0L

    /**
     * What is to be sent is taken before what has arrived, so that under load what was admitted is finished before
     * more is taken on. Each turn begins with the reassemblies whose time is up, so a channel that is never empty
     * delays none of them. When both channels are closed and emptied, the reassemblies still held are given up.
     * However it ends, it leaves both channels closed: nothing is admitted that nobody will read.
     */
    val worker: Job = scope.launch {
        try {
            while (true) {
                if (expiring.size > 0) expire()
                val sending = !output.isClosedForReceive
                val receiving = !input.isClosedForReceive
                if (!sending && !receiving) break
                select<Unit> {
                    if (sending) output.onReceiveCatching { it.getOrNull()?.let(::send) }
                    if (receiving) input.onReceiveCatching { it.getOrNull()?.let { (iface, recv) -> receive(iface, recv.a, recv.b) } }
                    if (expiring.size > 0) onTimeout(expiring[0].expires - now) {}
                }
            }
            ipReasmFails += reassemblies.size
        } finally {
            output.close()
            input.close()
        }
    }

    /** An interface joins: its addresses become ours, and its subnet a route with no gateway. */
    fun attach(iface: EthernetElement) {
        interfaces.change { it.append(iface) }
        routeAdd(iface.prefix, iface)
    }

    /** A protocol's channel, registered by its number: what [Ipv4Datagram.protocol] says a delivered datagram is for. */
    fun protocol(number: Int, channel: SendChannel<IpRecv>) = protocols.change { table ->
        val at = table.bisect { it.a.compareTo(number) }
        if (at < table.size && table[at].a == number) table.removeAt(at)
        table.append(number j channel)
    }

    /** NOS's route add: the route of [prefix], in place of any it had, in one change. 0.0.0.0/0 is the default. */
    fun routeAdd(prefix: Prefix, iface: EthernetElement, gateway: Ipv4? = null) {
        val route = Route(network(prefix.a.toSeries().inAddr, prefix.b), prefix.b, iface, gateway?.toSeries()?.inAddr ?: 0)
        routes.change { table ->
            table.remove(route)
            table.append(route)
        }
    }

    /** NOS's route drop: whether [prefix] had a route. */
    fun routeDrop(prefix: Prefix): Boolean {
        val key = routeKey(network(prefix.a.toSeries().inAddr, prefix.b), prefix.b)
        var had = false
        routes.change { table ->
            val at = table.bisect { it.key.compareTo(key) }
            had = at < table.size && table[at].key == key
            if (had) table.removeAt(at)
        }
        return had
    }

    /**
     * NOS's route lookup: the route of the longest prefix [destination] lies in, or null. Each prefix length the table
     * holds is tried once, by bisect, from the longest; where rt_lookup tries 32 bits down to 1 and then the default
     * (iproute.c:696-720), a length no route has costs nothing here.
     */
    fun routeLookup(destination: InAddr): Route? {
        val table = routes.rows
        var at = 0
        while (at < table.size) {
            val bits = table[at].bits
            val key = routeKey(network(destination, bits), bits)
            val found = table.bisect { it.key.compareTo(key) }
            if (found < table.size && table[found].key == key) return table[found]
            val shorter = routeKey(0, bits - 1)
            at = table.bisect { it.key.compareTo(shorter) }
        }
        return null
    }

    fun ours(address: InAddr): Boolean = iface(address) != null

    /** NOS's ismyaddr (iface.c:527-536): the interface whose address [address] is, or null. */
    fun iface(address: InAddr): EthernetElement? {
        val table = interfaces.rows
        val at = table.bisect { it.address.compareTo(address) }
        return if (at < table.size && table[at].address == address) table[at] else null
    }

    /**
     * The route a datagram from [source] for [destination] leaves by, or null. A broadcast goes to every station of
     * its link and never to a gateway (RFC 1122 3.3.6). The limited broadcast is no subnet's: it leaves by the
     * interface that holds [source], or, with the source still to be chosen, by the interface NOS's locaddr would
     * choose (iproute.c:637-677): the one its route names, else the first in address order. A subnet's broadcast
     * leaves by its subnet's interface, directly, whatever gateway a longer route names.
     */
    fun route(source: InAddr, destination: InAddr): Route? {
        if (destination == LIMITED_BROADCAST) {
            val table = interfaces.rows
            val iface = if (source != 0L) iface(source) else routeLookup(destination)?.iface ?: if (table.size > 0) table[0] else null
            return iface?.let { Route(destination, 32, it, 0) }
        }
        val route = routeLookup(destination) ?: return null
        return if (route.gateway != 0L && destination == route.iface.broadcast) Route(route.target, route.bits, route.iface, 0) else route
    }

    /**
     * NOS's locaddr: the address of the interface a datagram for [destination] would leave by, which an upper layer
     * that sums a pseudo-header names before IP is handed the datagram; 0 where there is no route.
     */
    fun sourceAddress(destination: InAddr): InAddr = route(0, destination)?.iface?.address ?: 0

    /** Whether [address] is every host's and no one host's: the limited broadcast, or the broadcast of the subnet it is routed to. */
    fun broadcast(address: InAddr): Boolean = address == LIMITED_BROADCAST || routeLookup(address)?.iface?.broadcast == address

    /**
     * RFC 791's receive test, then delivery here, forwarding, or neither. A frame sent to every station is never
     * forwarded. A datagram whose source is a broadcast address is discarded (RFC 1122 3.2.1.3): no host sent it, and
     * whatever answered it, an echo reply or an ICMP error, would go to every station.
     */
    fun receive(iface: EthernetElement, datagram: Ipv4Datagram, linkBroadcast: Boolean) {
        ipInReceives++
        if (!datagram.valid || broadcast(datagram.sourceAddress.inAddr)) { ipInHdrErrors++; return }
        val destination = datagram.destinationAddress.inAddr
        val broadcast = destination == LIMITED_BROADCAST || destination == iface.broadcast
        when {
            broadcast || ours(destination) -> deliver(datagram, broadcast || linkBroadcast)
            forwarding && !linkBroadcast -> forward(datagram)
            else -> ipInAddrErrors++
        }
    }

    /** A datagram for this host goes, whole, to its protocol's channel; one for no protocol here draws protocol unreachable. */
    fun deliver(datagram: Ipv4Datagram, broadcast: Boolean) {
        val whole =
            if (datagram.flags and Ipv4Datagram.MORE_FRAGMENTS != 0 || datagram.fragmentOffset != 0) reassemble(datagram, broadcast) ?: return
            else datagram
        val table = protocols.rows
        val at = table.bisect { it.a.compareTo(whole.protocol) }
        when {
            at == table.size || table[at].a != whole.protocol -> {
                ipInUnknownProtos++
                icmp(IcmpMessage.DESTINATION_UNREACHABLE, IcmpMessage.PROTOCOL_UNREACHABLE, whole, broadcast)
            }
            table[at].b.trySend(whole j broadcast).isSuccess -> ipInDelivers++
            else -> ipInDiscards++
        }
    }

    /**
     * One more fragment of a datagram; the datagram when this completes it. The whole is a datagram of its own: the
     * first fragment's addresses, protocol, identification and time to live over the fragments' data in order.
     */
    fun reassemble(fragment: Ipv4Datagram, broadcast: Boolean): Ipv4Datagram? {
        ipReasmReqds++
        val source = fragment.sourceAddress.inAddr
        val destination = fragment.destinationAddress.inAddr
        val data = fragment.payload
        val end = fragment.fragmentOffset * 8 + data.size
        if (end > MAXIMUM_PAYLOAD) { ipReasmFails++; return null }
        val at = reassemblies.bisect { it.order(source, destination, fragment.protocol, fragment.identification) }
        val entry =
            if (at < reassemblies.size && reassemblies[at].order(source, destination, fragment.protocol, fragment.identification) == 0) reassemblies[at]
            else Reassembly(source, destination, fragment.protocol, fragment.identification, now + REASSEMBLY, broadcast).also {
                reassemblies.append(it)
                expiring.append(it)
            }
        entry.take(fragment)
        if (fragment.flags and Ipv4Datagram.MORE_FRAGMENTS == 0) entry.length = end
        val payload = entry.payload() ?: return null
        reassemblies.remove(entry)
        expiring.remove(entry)
        ipReasmOKs++
        val first = entry.fragments[0]
        return Ipv4Datagram(
            ipv4Datagram(first.sourceAddress, first.destinationAddress, first.protocol, first.identification, payload, timeToLive = first.timeToLive),
        )
    }

    /**
     * The reassemblies whose time is up are dropped; one that holds its datagram's first fragment draws time exceeded
     * (RFC 1122 3.3.2). However many are due together, both tables are closed up once.
     */
    fun expire() {
        val now = now
        if (expiring[0].expires > now) return
        for (entry in expiring.view) {
            if (entry.expires > now) break
            ipReasmFails++
            val first = entry.fragments[0]
            if (first.fragmentOffset == 0) icmp(IcmpMessage.TIME_EXCEEDED, IcmpMessage.REASSEMBLY_TIME_EXCEEDED, first, entry.broadcast)
        }
        expiring.retain { it.expires > now }
        reassemblies.buffer.retain { it.expires > now }
    }

    /**
     * A datagram for another host is sent on with its time to live one less, its header written anew without its
     * options and with its type of service. A subnet's broadcast is not passed on to it, and being a broadcast draws
     * no error; any other whose time to live would reach 0 draws time exceeded.
     */
    fun forward(datagram: Ipv4Datagram) {
        ipForwDatagrams++
        val destination = datagram.destinationAddress.inAddr
        val route = routeLookup(destination)
        if (destination == route?.iface?.broadcast) { ipInAddrErrors++; return }
        if (datagram.timeToLive <= 1) {
            ipInHdrErrors++
            icmp(IcmpMessage.TIME_EXCEEDED, IcmpMessage.TIME_TO_LIVE_EXCEEDED, datagram, false)
            return
        }
        if (route == null) { ipOutNoRoutes++; return }
        emit(
            route, datagram.sourceAddress, datagram.destinationAddress, datagram.protocol, datagram.identification,
            datagram.flags and Ipv4Datagram.DONT_FRAGMENT, datagram.fragmentOffset, datagram.flags and Ipv4Datagram.MORE_FRAGMENTS,
            datagram.timeToLive - 1, datagram.typeOfService, datagram.payload,
        )
    }

    /** A datagram of our own: the next identification, and the address of the interface it leaves by when it names no source. */
    fun send(row: IpSend) {
        ipOutRequests++
        val route = route(row.source, row.destination) ?: run { ipOutNoRoutes++; return }
        if (row.payload.size > MAXIMUM_PAYLOAD) { ipOutDiscards++; return }
        val source = if (row.source == 0L) route.iface.address else row.source
        emit(route, source.octets, row.destination.octets, row.protocol, identification, 0, 0, 0, row.timeToLive, 0, row.payload)
        identification = (identification + 1) and 0xffff
    }

    /**
     * The datagram to [route]'s interface: for the route's gateway, or for the destination itself when it has none.
     * One larger than the MTU goes as fragments (RFC 791 3.2), each carrying a multiple of 8 bytes but the last, each
     * placed [fragmentOffset] past its own place, the last saying [moreFragments] as the whole did; unless it may not
     * be fragmented, when it is dropped. The fragments are a train of rows, and the interface takes as many at once as
     * it has room for: a datagram one of whose fragments finds none is given up there, counted discarded and not
     * fragmented, since what followed could complete nothing.
     */
    fun emit(
        route: Route, source: Series<Byte>, destination: Series<Byte>, protocol: Int, identification: Int,
        dontFragment: Int, fragmentOffset: Int, moreFragments: Int, timeToLive: Int, typeOfService: Int, payload: Series<Byte>,
    ) {
        val nextHop = if (route.gateway == 0L) destination.inAddr else route.gateway
        val room = route.iface.link.mtu - Ipv4Datagram.HEADER_BYTES
        if (payload.size <= room) {
            hand(
                route.iface, nextHop,
                ipv4Datagram(source, destination, protocol, identification, payload, dontFragment or moreFragments, fragmentOffset, timeToLive, typeOfService),
            )
            return
        }
        if (dontFragment != 0) { ipFragFails++; return }
        val step = room and 7.inv()
        for (at in 0 until payload.size step step) {
            val end = minOf(at + step, payload.size)
            val flags = if (end < payload.size) Ipv4Datagram.MORE_FRAGMENTS else moreFragments
            val fragment =
                ipv4Datagram(source, destination, protocol, identification, payload[at until end], flags, fragmentOffset + at / 8, timeToLive, typeOfService)
            if (!hand(route.iface, nextHop, fragment)) return
            ipFragCreates++
        }
        ipFragOKs++
    }

    /** Whether the interface had room for the datagram; one it had none for is counted. */
    fun hand(iface: EthernetElement, nextHop: InAddr, datagram: Series<Byte>): Boolean {
        val taken = iface.output.trySend(nextHop j datagram).isSuccess
        if (!taken) ipOutDiscards++
        return taken
    }

    fun icmp(type: Int, code: Int, datagram: Ipv4Datagram, broadcast: Boolean) {
        if (errors?.trySend((type j code) j (datagram j broadcast))?.isSuccess == false) ipOutDiscards++
    }

    override suspend fun drain() {
        output.close()
        input.close()
        worker.join()
        supervisor.complete()
        supervisor.join()
    }
}
