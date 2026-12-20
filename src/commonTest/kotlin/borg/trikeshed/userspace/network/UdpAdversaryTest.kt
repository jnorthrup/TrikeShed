package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Whether a frame carries a UDP datagram. */
fun carriesUdp(frame: Series<Byte>): Boolean {
    val ethernet = EthernetFrame(frame)
    return ethernet.ethertype == EthernetFrame.IPV4 && Ipv4Datagram(ethernet.payload).protocol == Ipv4Datagram.UDP
}

/**
 * A host of two interfaces, en0 10.0.0.1/24 on repeater [a] and en1 10.0.1.1/24 on repeater [b], and on each a
 * neighbour, [nearA] 10.0.0.2 and [nearB] 10.0.1.2, whose default route is the host.
 */
class TwoNets(val a: Repeater, val b: Repeater, val host: Nos, val nearA: Nos, val nearB: Nos) {
    suspend fun drain() {
        nearA.drain()
        nearB.drain()
        host.drain()
        a.drain()
        b.drain()
    }
}

/** [TwoNets] that record each frame as "repeater sender hex" in [medium]; every frame takes [HOP]. */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.twoNets(medium: MutableList<String>): TwoNets {
    val a = Repeater.open(this, s_[station("02:00:00:00:0a:01"), station("02:00:00:00:0a:02")]) { sender, _, frame ->
        medium += "a $sender ${frame.hex}"
        s_[HOP]
    }
    val b = Repeater.open(this, s_[station("02:00:00:00:0b:01"), station("02:00:00:00:0b:02")]) { sender, _, frame ->
        medium += "b $sender ${frame.hex}"
        s_[HOP]
    }
    val host = Nos.open(this, testTimeSource, s_["en0" j (a.members[0] j prefix("10.0.0.1/24")), "en1" j (b.members[0] j prefix("10.0.1.1/24"))])
    val nearA = stack(a.members[1], prefix("10.0.0.2/24"))
    val nearB = stack(b.members[1], prefix("10.0.1.2/24"))
    nearA.ip.routeAdd(prefix("0.0.0.0/0"), nearA.en0, ipv4("10.0.0.1"))
    nearB.ip.routeAdd(prefix("0.0.0.0/0"), nearB.en0, ipv4("10.0.1.1"))
    return TwoNets(a, b, host, nearA, nearB)
}

/** UDP against floods, storms and a host on two subnets: each test aimed at a law of CONTRACT.md sections 3 and 6. */
@OptIn(ExperimentalCoroutinesApi::class)
class UdpAdversaryTest {
    /**
     * Gossip from a host on two subnets: a datagram for one subnet's broadcast leaves by that subnet's interface alone,
     * with no ARP; the limited broadcast by the interface its source names, or the first; and a datagram a neighbour
     * sends to the other subnet's broadcast is delivered by nobody and passed on to nobody, though the host forwards.
     */
    @Test
    fun aBroadcastFromAHostOnTwoSubnetsReachesThatSubnetAloneAndOneForTheOtherSubnetFromOutsideReachesNobody() = runTest {
        val medium = mutableListOf<String>()
        val nets = twoNets(medium)
        val atA = nets.nearA.udp.bind(4000)!!
        val atB = nets.nearB.udp.bind(4000)!!
        val heard = mutableListOf<String>()
        for ((to, source) in s_["10.0.1.255:4000" j "", "10.0.0.255:4000" j "", "255.255.255.255:4000" j "10.0.1.1", "255.255.255.255:4000" j ""].view) {
            nets.host.udp.send(4000, endpoint(to), GOSSIP, if (source.isEmpty()) null else ipv4(source))
            delay(50.milliseconds)
            val a = atA.tryReceive().getOrNull()?.source?.text ?: "-"
            val b = atB.tryReceive().getOrNull()?.source?.text ?: "-"
            val again = atA.tryReceive().isSuccess || atB.tryReceive().isSuccess
            heard += "$to${if (source.isEmpty()) "" else " from $source"}: A $a, B $b${if (again) ", again" else ""}"
        }
        val hostRequests = medium.count { it.split(" ")[1] == "0" && it.split(" ")[2].substring(24, 28) == "0806" && it.split(" ")[2].substring(40, 44) == "0001" }
        nets.host.ip.forwarding = true
        val atHost = nets.host.udp.bind(4000)!!
        nets.nearA.udp.send(4000, endpoint("10.0.1.255:4000"), GOSSIP)
        delay(50.milliseconds)
        heard += "10.0.0.2 to 10.0.1.255: B ${atB.tryReceive().getOrNull()?.source?.text ?: "-"}, host ${atHost.tryReceive().getOrNull()?.source?.text ?: "-"}"
        val icmp = nets.host.icmp.icmpOutMsgs + nets.nearA.icmp.icmpOutMsgs + nets.nearB.icmp.icmpOutMsgs
        nets.drain()
        assertEquals(
            _l[
                "10.0.1.255:4000: A -, B 10.0.1.1:4000",
                "10.0.0.255:4000: A 10.0.0.1:4000, B -",
                "255.255.255.255:4000 from 10.0.1.1: A -, B 10.0.1.1:4000",
                "255.255.255.255:4000: A 10.0.0.1:4000, B -",
                "10.0.0.2 to 10.0.1.255: B -, host -",
            ],
            heard,
        )
        assertEquals(0, hostRequests, "ARP requests from the host")
        assertEquals(0L, icmp, "ICMP messages sent")
    }

    /**
     * RFC 1122 3.3.4.2 (1) and 4.1.3.5: on a host of several addresses, the answer to a request comes from the address
     * the request was sent to. The neighbour on en0's subnet asks the echo service at the host's other address, 10.0.1.1,
     * and then at 10.0.0.1.
     */
    @Test
    fun anEchoOnAHostOfTwoAddressesAnswersFromTheAddressItWasAskedAt() = runTest {
        val medium = mutableListOf<String>()
        val nets = twoNets(medium)
        val echo = UdpEchoService.open(this, nets.host.udp)!!
        val port = nets.nearA.udp.bind(1024)!!
        val answers = mutableListOf<String>()
        for (asked in s_["10.0.1.1:7", "10.0.0.1:7"].view) {
            nets.nearA.udp.send(1024, endpoint(asked), hex(ECHO_DATA))
            delay(50.milliseconds)
            answers += "$asked answered by ${port.tryReceive().getOrNull()?.source?.text ?: "nobody"}"
        }
        echo.drain()
        nets.drain()
        assertEquals(_l["10.0.1.1:7 answered by 10.0.1.1:7", "10.0.0.1:7 answered by 10.0.0.1:7"], answers)
    }

    /**
     * The echo service flooded past its port's room (64): 300 datagrams reach the gateway at once over a link and a stack
     * with room for 1024. Each is answered or counted where it was dropped, and each answer the service gave is sent
     * or counted.
     */
    @Test
    fun anEchoServiceFloodedPastItsPortsRoomAnswersOrCountsEveryDatagram() = runTest {
        val frames = mutableListOf<String>()
        val pair = LinkPair.open(this, GUEST_STATION j GATEWAY_STATION, capacity = 1024) { end, frame ->
            frames += "$end ${frame.hex}"
            s_[HOP]
        }
        val gateway = Nos.open(this, testTimeSource, s_["en0" j (pair.ends.b j GATEWAY_PREFIX)], capacity = 1024)
        val echo = UdpEchoService.open(this, gateway.udp)!!
        // the guest's request for the gateway, so the gateway has the guest's station
        pair.ends.a.tx.send(hex(ARP_REQUEST))
        delay(10.milliseconds)
        val n = 300
        for (k in 0 until n) pair.ends.a.tx.send(
            ethernetFrame(GATEWAY_MAC, GUEST_MAC, EthernetFrame.IPV4, ipv4Datagram(GUEST, GATEWAY, Ipv4Datagram.UDP, 0x0400 + k, udpDatagram(GUEST, GATEWAY, 1024, 7, pattern(20, k)))),
        )
        delay(1.seconds)
        val answered = frames.count { it.end == 1 && carriesUdp(hex(it.substring(2))) }.toLong()
        val udp = gateway.udp
        val ip = gateway.ip
        val en0 = gateway.en0
        val inbound = "taken ${udp.udpInDatagrams}, port full ${udp.udpInErrors}, link ${pair.discards}, interface ${en0.ifInDiscards}, IP ${ip.ipInDiscards}, no port ${udp.udpNoPorts}"
        val outbound = "answered $answered, echo ${echo.discards}, UDP ${udp.udpSndbufErrors}, IP ${ip.ipOutDiscards}, interface ${en0.ifOutDiscards}, ARP ${en0.arpUnresolvedDiscards}"
        echo.drain()
        gateway.drain()
        pair.drain()
        assertTrue(udp.udpInErrors > 0, "the flood did not pass the port's room: $inbound")
        assertEquals(n.toLong(), udp.udpInDatagrams + udp.udpInErrors + pair.discards + en0.ifInDiscards + ip.ipInDiscards + udp.udpNoPorts, inbound)
        assertEquals(udp.udpInDatagrams, answered + echo.discards + udp.udpSndbufErrors + ip.ipOutDiscards + en0.ifOutDiscards + en0.arpUnresolvedDiscards, outbound)
    }

    /**
     * A storm: six members of 10.9.0.0/29 each send 100 datagrams to the subnet's broadcast at once. No member hears its
     * own or any datagram twice, none draws an ICMP error or an ARP request, and every frame the repeater was to carry
     * is taken by a member or counted where it was dropped, at the repeater, the interface, IP or UDP.
     */
    @Test
    fun aBroadcastStormOnTheRepeaterLosesOnlyWhatItCountsAndNoMemberHearsItselfOrAnythingTwice() = runTest {
        val n = 6
        var told = 0L
        val stations = mutableListOf<Mac>()
        for (k in 1..n) stations += station("02:00:00:00:09:0$k")
        val repeater = Repeater.open(this, stations.toSeries()) { _, _, _ ->
            told++
            s_[HOP]
        }
        val hosts = mutableListOf<Nos>()
        for (k in 0 until n) hosts += stack(repeater.members[k], prefix("10.9.0.${k + 1}/29"))
        val heard = mutableListOf<MutableList<String>>()
        val readers = mutableListOf<Job>()
        for (host in hosts) {
            val port: ReceiveChannel<UdpRecv> = host.udp.bind(4000, capacity = 1000)!!
            val into = mutableListOf<String>()
            heard += into
            readers += launch { for ((source, data) in port) into += "${source.text} ${data.hex}" }
        }
        for ((k, host) in hosts.withIndex()) launch {
            for (s in 0 until 100) host.udp.send(4000, endpoint("10.9.0.7:4000"), s_[k.toByte(), s.toByte()])
        }
        delay(1.seconds)
        val faults = mutableListOf<String>()
        var sent = 0L
        var taken = 0L
        for ((k, host) in hosts.withIndex()) {
            val own = "10.9.0.${k + 1}:4000"
            if (heard[k].any { it.startsWith("$own ") }) faults += "member $k heard itself"
            if (heard[k].distinct().size != heard[k].size) faults += "member $k heard ${heard[k].size - heard[k].distinct().size} twice"
            val ip = host.ip
            val udp = host.udp
            val en0 = host.en0
            if (ip.ipInReceives != ip.ipInDelivers + ip.ipInDiscards + ip.ipInHdrErrors + ip.ipInAddrErrors + ip.ipInUnknownProtos)
                faults += "member $k: IP took ${ip.ipInReceives}, accounted ${ip.ipInDelivers + ip.ipInDiscards + ip.ipInHdrErrors + ip.ipInAddrErrors + ip.ipInUnknownProtos}"
            if (ip.ipInDelivers != udp.udpInDatagrams + udp.udpInErrors + udp.udpNoPorts)
                faults += "member $k: IP delivered ${ip.ipInDelivers}, UDP accounted ${udp.udpInDatagrams + udp.udpInErrors + udp.udpNoPorts}"
            if (udp.udpInDatagrams != heard[k].size.toLong()) faults += "member $k: UDP delivered ${udp.udpInDatagrams}, read ${heard[k].size}"
            if (udp.udpOutDatagrams + udp.udpSndbufErrors != 100L) faults += "member $k: UDP sent ${udp.udpOutDatagrams} and dropped ${udp.udpSndbufErrors} of 100"
            if (host.icmp.icmpOutMsgs != 0L || en0.arpOutreq != 0L) faults += "member $k: ICMP ${host.icmp.icmpOutMsgs}, ARP requests ${en0.arpOutreq}"
            sent += ip.ipOutRequests - ip.ipOutDiscards - ip.ipOutNoRoutes - en0.ifOutDiscards
            taken += en0.ifInErrors + en0.ifInOtherHost + en0.ifInUnknownProtos + en0.ifInDiscards + en0.arpRecv + ip.ipInReceives
        }
        if (told != sent * (n - 1)) faults += "the repeater was given ${told} deliveries for $sent frames sent"
        if (told != taken + repeater.discards) faults += "of ${told} deliveries the members took $taken and the repeater dropped ${repeater.discards}"
        val summary = "$told deliveries, ${repeater.discards} dropped at the repeater, ${heard.map { it.size }} heard"
        println("k3-adversary storm: $summary")
        for (host in hosts) host.drain()
        repeater.drain()
        for (reader in readers) reader.join()
        assertTrue(faults.isEmpty(), "$faults; $summary")
    }

    /**
     * RFC 862's echo on every member, and one datagram from port 7 to the subnet's broadcast port 7: each member echoes
     * it to the sender's port 7, whose echo answers back. The exchange is given 10 s to end.
     */
    @Test
    fun aDatagramFromPortSevenToTheSubnetsBroadcastStartsNoEchoThatNeverEnds() = runTest {
        val times = mutableListOf<Long>()
        val stations = s_[station("02:00:00:00:09:01"), station("02:00:00:00:09:02"), station("02:00:00:00:09:03")]
        val repeater = Repeater.open(this, stations) { sender, receiver, frame ->
            if (receiver == (sender + 1) % 3 && carriesUdp(frame)) times += currentTime
            s_[HOP]
        }
        val hosts = mutableListOf<Nos>()
        for (k in 0 until 3) hosts += stack(repeater.members[k], prefix("10.9.0.${k + 1}/29"))
        val echoes = mutableListOf<UdpEchoService>()
        for (host in hosts) echoes += UdpEchoService.open(this, host.udp)!!
        hosts[0].udp.send(7, endpoint("10.9.0.7:7"), GOSSIP)
        delay(10.seconds)
        val late = times.count { it >= 9_000 }
        val summary = "${times.size} UDP frames in 10 s, $late of them in the last second"
        println("k3-adversary echo loop: $summary")
        for (echo in echoes) echo.drain()
        for (host in hosts) host.drain()
        repeater.drain()
        assertEquals(0, late, summary)
    }
}
