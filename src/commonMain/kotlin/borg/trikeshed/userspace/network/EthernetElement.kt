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
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * An ARP cache row: an address on the link, the hardware address it answered with, and when the row dies. The hardware
 * address is the slice of the packet that told it.
 */
class ArpEntry(val address: InAddr, var hardwareAddress: Series<Byte>, var expires: Duration)

/** A next hop being resolved: the one datagram that waits for it, and when the wait is given up. */
class ArpPending(val address: InAddr, val datagram: Series<Byte>, val expires: Duration)

/**
 * One interface: a [name], an address with the bits of its subnet ([prefix]), and through its [link] a hardware
 * address and an MTU.
 *
 * The [receiver] reads the link: a frame for this station or for every station goes by its ethertype to ARP or, with
 * RFC 1122 3.3.6's flag saying whether it was a broadcast, to [ip]. The [resolver] is the ARP worker (RFC 826). It
 * alone holds the [cache] and the [pending] resolutions, both in address order, and it turns each (next hop, datagram)
 * row of [output] into a frame: at once when the hop is cached, else after the one request it broadcasts is answered.
 * A resolution takes at most [ARP_PENDING] and holds one datagram; a cache row lives [ARP_LIFE] past the last packet
 * that confirmed it.
 *
 * The counters are RFC 1213's where it has one (if...), NOS's Arp_stat (arp.h:98-106) for ARP, and three it has none
 * for. Nothing blocks here: a row with no room where it goes is counted and dropped.
 */
class EthernetElement(
    parent: CoroutineScope,
    val timeSource: TimeSource,
    val name: String,
    val link: Link,
    val prefix: Prefix,
    val ip: SendChannel<Join<EthernetElement, IpRecv>>,
    capacity: Int = 64,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<EthernetElement> {
        fun open(
            scope: CoroutineScope,
            timeSource: TimeSource,
            name: String,
            link: Link,
            prefix: Prefix,
            ip: SendChannel<Join<EthernetElement, IpRecv>>,
            capacity: Int = 64,
        ): EthernetElement = EthernetElement(scope, timeSource, name, link, prefix, ip, capacity)

        /** NOS's ARPLIFE (arp.h:20). */
        val ARP_LIFE: Duration = 900.seconds

        /** NOS's pending time for Ethernet (config.c:609). */
        val ARP_PENDING: Duration = 1.seconds

        /** A timer's payload is an address; with this bit, a pending resolution's, without it a cache row's. */
        const val PENDING = 1L shl 32

        /**
         * What an interface is refused for, apart from its opening, so that whoever opens several things together can
         * be refused before it has opened any.
         */
        fun require(link: Link, prefix: Prefix) {
            require(link.mtu >= 68) { "an MTU of ${link.mtu}: RFC 791 has every module take 68 bytes unfragmented" }
            require(prefix.b in 0..32) { "a prefix of ${prefix.b} bits" }
        }
    }

    init {
        require(link, prefix)
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)
    val epoch = timeSource.markNow()

    /** The time since this interface was opened: what its deadlines are counted in. */
    val now: Duration get() = epoch.elapsedNow()

    val mac: Series<Byte> = link.mac.toSeries()
    val address: InAddr = prefix.a.toSeries().inAddr
    val bits: Int get() = prefix.b

    /** The subnet's broadcast address; the limited broadcast where the subnet has none. */
    val broadcast: InAddr = subnetBroadcast(address, bits)

    /** The ARP packets the receiver took. */
    val arp = Channel<ArpPacket>(capacity)

    /** IP's (next hop, datagram) rows. Admission is the send; a closed channel admits nothing. */
    val output = Channel<Join<InAddr, Series<Byte>>>(capacity)

    val cache = SortedSeries<ArpEntry> { a, b -> a.address.compareTo(b.address) }
    val pending = SortedSeries<ArpPending> { a, b -> a.address.compareTo(b.address) }

    /** Deadlines, soonest first: one for each cache row and one for each resolution begun. */
    var timers = MinHeap(16)

    /** Frames shorter than an Ethernet header. */
    var ifInErrors = 0L

    /** Frames whose destination is another station's. */
    var ifInOtherHost = 0L

    /** Frames of an ethertype that is neither ARP nor IPv4. */
    var ifInUnknownProtos = 0L

    /** Frames taken that ARP or IP had no room for. */
    var ifInDiscards = 0L

    /** Frames the link had no room for, or that came after it was given up. */
    var ifOutDiscards = 0L
    var arpRecv = 0L

    /** ARP packets that are not whole, or not Ethernet's and IPv4's. */
    var arpBadtype = 0L

    /** ARP packets whose sender is 0.0.0.0. */
    var arpBadaddr = 0L
    var arpInreq = 0L
    var arpReplies = 0L
    var arpOutreq = 0L

    /** Resolutions no reply came for, each dropped with the datagram that waited. */
    var arpResolutionsFailed = 0L

    /** Datagrams dropped because one already waited for their next hop. */
    var arpUnresolvedDiscards = 0L

    /** It runs until the link closes its receive side, which the link does once this interface has given it up. */
    val receiver: Job = scope.launch {
        try {
            for (bytes in link.rx) receive(EthernetFrame(bytes))
        } finally {
            arp.close()
        }
    }

    /**
     * It runs until [output] is closed and emptied and no resolution is pending, and then takes no more ARP packets.
     * Each turn begins with the deadlines that have come, so a channel that is never empty delays none of them.
     * However it ends, it leaves both channels closed: nothing is admitted that nobody will read.
     */
    val resolver: Job = scope.launch {
        try {
            while (true) {
                if (timers.size > 0) expire()
                val hearing = !arp.isClosedForReceive
                val sending = !output.isClosedForReceive
                if (!sending && pending.size == 0) break
                select<Unit> {
                    if (hearing) arp.onReceiveCatching { it.getOrNull()?.let(::resolve) }
                    if (sending) output.onReceiveCatching { it.getOrNull()?.let { (nextHop, datagram) -> send(nextHop, datagram) } }
                    if (timers.size > 0) onTimeout(timers.minKey.nanoseconds - now) {}
                }
            }
        } finally {
            output.close()
            arp.close()
        }
    }

    /** The destination test and the ethertype demultiplex. */
    fun receive(frame: EthernetFrame) {
        if (!frame.valid) { ifInErrors++; return }
        val toEveryStation = frame.addressedTo(EthernetFrame.BROADCAST)
        when {
            !toEveryStation && !frame.addressedTo(mac) -> ifInOtherHost++
            frame.ethertype == EthernetFrame.ARP -> if (!arp.trySend(ArpPacket(frame.payload)).isSuccess) ifInDiscards++
            frame.ethertype == EthernetFrame.IPV4 -> if (!ip.trySend(this j (Ipv4Datagram(frame.payload) j toEveryStation)).isSuccess) ifInDiscards++
            else -> ifInUnknownProtos++
        }
    }

    /**
     * RFC 826's packet reception: a sender already in the cache has its hardware address replaced; when the target is
     * this interface the sender is added if absent, a request is answered to the sender's hardware address, and the
     * datagram waiting for the sender goes out.
     */
    fun resolve(packet: ArpPacket) {
        arpRecv++
        if (!packet.valid) { arpBadtype++; return }
        val sender = packet.senderProtocolAddress.inAddr
        if (sender == 0L) { arpBadaddr++; return }
        val at = cache.bisect { it.address.compareTo(sender) }
        val known = at < cache.size && cache[at].address == sender
        if (known) cache[at].let { it.hardwareAddress = packet.senderHardwareAddress; it.expires = now + ARP_LIFE }
        if (packet.targetProtocolAddress.inAddr != address) return
        if (!known) {
            val expires = now + ARP_LIFE
            cache.append(ArpEntry(sender, packet.senderHardwareAddress, expires))
            timer(expires, sender)
        }
        if (packet.operation == ArpPacket.REQUEST) {
            arpInreq++
            frame(
                packet.senderHardwareAddress, EthernetFrame.ARP,
                arpPacket(ArpPacket.REPLY, mac, address.octets, packet.senderHardwareAddress, packet.senderProtocolAddress),
            )
            arpReplies++
        }
        val waiting = pending.bisect { it.address.compareTo(sender) }
        if (waiting < pending.size && pending[waiting].address == sender)
            frame(packet.senderHardwareAddress, EthernetFrame.IPV4, pending.removeAt(waiting).datagram)
    }

    /** A datagram to its next hop: every station when the hop is a broadcast address, else the hop's station, asked for when not cached. */
    fun send(nextHop: InAddr, datagram: Series<Byte>) {
        if (nextHop == LIMITED_BROADCAST || nextHop == broadcast) return frame(EthernetFrame.BROADCAST, EthernetFrame.IPV4, datagram)
        val at = cache.bisect { it.address.compareTo(nextHop) }
        if (at < cache.size && cache[at].address == nextHop) return frame(cache[at].hardwareAddress, EthernetFrame.IPV4, datagram)
        val waiting = pending.bisect { it.address.compareTo(nextHop) }
        if (waiting < pending.size && pending[waiting].address == nextHop) { arpUnresolvedDiscards++; return }
        val expires = now + ARP_PENDING
        pending.append(ArpPending(nextHop, datagram, expires))
        timer(expires, nextHop or PENDING)
        frame(
            EthernetFrame.BROADCAST, EthernetFrame.ARP,
            arpPacket(ArpPacket.REQUEST, mac, address.octets, 6 j { _: Int -> 0.toByte() }, nextHop.octets),
        )
        arpOutreq++
    }

    fun frame(destination: Series<Byte>, ethertype: Int, payload: Series<Byte>) {
        if (!link.tx.trySend(ethernetFrame(destination, mac, ethertype, payload)).isSuccess) ifOutDiscards++
    }

    fun timer(expires: Duration, payload: Long) {
        timers = timers.withRoom()
        timers.push(expires.inWholeNanoseconds, payload)
    }

    /**
     * Every deadline that has come. A resolution still pending is dropped with its datagram. A cache row is dropped
     * when its life is over; one confirmed since its deadline was set is given the deadline of its new life.
     */
    fun expire() {
        val now = now
        while (timers.size > 0 && timers.minKey <= now.inWholeNanoseconds) {
            val payload = timers.minPayload
            timers.popMin()
            val due = payload and LIMITED_BROADCAST
            if (payload and PENDING != 0L) {
                val at = pending.bisect { it.address.compareTo(due) }
                if (at < pending.size && pending[at].address == due && pending[at].expires <= now) {
                    pending.removeAt(at)
                    arpResolutionsFailed++
                }
            } else {
                val at = cache.bisect { it.address.compareTo(due) }
                if (at < cache.size && cache[at].address == due) if (cache[at].expires <= now) cache.removeAt(at) else timer(cache[at].expires, due)
            }
        }
    }

    /**
     * No more rows are admitted; the resolver sends what it holds, waiting out a resolution that is pending; the link
     * is given up, so it closes its receive side and the receiver ends.
     */
    override suspend fun drain() {
        output.close()
        resolver.join()
        link.tx.close()
        receiver.join()
        supervisor.complete()
        supervisor.join()
    }
}
