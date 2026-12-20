package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * IP through the pair: the receive test, the routes, fragments, forwarding. Where one stack is under test it is the
 * gateway at end 1, and the test plays the guest at end 0 with literal frames.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IpElementTest {
    @Test
    fun aSubnetIsItsPrefixFromEveryAddressDownToOne() {
        val address = ipv4("10.20.30.77").toSeries().inAddr
        assertEquals("00000000", network(address, 0).octets.hex)
        assertEquals("0a000000", network(address, 8).octets.hex)
        assertEquals("0a141e00", network(address, 24).octets.hex)
        assertEquals("0a141e4c", network(address, 30).octets.hex)
        assertEquals("0a141e4c", network(address, 31).octets.hex)
        assertEquals("0a141e4d", network(address, 32).octets.hex)
        assertEquals("ffffffff", subnetBroadcast(address, 0).octets.hex)
        assertEquals("0affffff", subnetBroadcast(address, 8).octets.hex)
        assertEquals("0a141eff", subnetBroadcast(address, 24).octets.hex)
        assertEquals("0a141e4f", subnetBroadcast(address, 30).octets.hex)
        // RFC 3021: two addresses, both hosts; and one address alone
        assertEquals("ffffffff", subnetBroadcast(address, 31).octets.hex)
        assertEquals("ffffffff", subnetBroadcast(address, 32).octets.hex)
    }

    @Test
    fun aRouteIsFoundByTheLongestPrefixTheDestinationLiesIn() = runTest {
        val large = LinkPair.open(this, station("02:00:00:00:00:0a") j station("02:00:00:00:00:b1"))
        val snug = LinkPair.open(this, station("02:00:00:00:00:b2") j station("02:00:00:00:00:0c"))
        val host = Nos.open(this, testTimeSource, s_["en0" j (large.ends.a j prefix("10.1.2.3/8")), "en1" j (snug.ends.a j prefix("192.168.7.1/30"))])
        val ip = host.ip
        val en0 = ip.interfaces.rows[0]
        val en1 = ip.interfaces.rows[1]
        assertEquals("en0 en1", (ip.interfaces.rows α { it.name }).view.joinToString(" "))
        ip.routeAdd(prefix("10.20.0.0/16"), en0, ipv4("10.0.0.2"))
        ip.routeAdd(prefix("10.20.30.77/24"), en0, ipv4("10.0.0.3"))
        ip.routeAdd(prefix("10.20.30.40/30"), en0, ipv4("10.0.0.4"))
        ip.routeAdd(prefix("10.20.30.41"), en0, ipv4("10.0.0.5"))
        ip.routeAdd(prefix("0.0.0.0/0"), en1, ipv4("192.168.7.2"))
        fun routes() = (ip.routes.rows α { "${inet_ntop(it.target.octets.toArray())}/${it.bits}" }).view.joinToString(" ")
        fun gateway(destination: String) = ip.routeLookup(ipv4(destination).toSeries().inAddr)?.let { inet_ntop(it.gateway.octets.toArray()) }
        assertEquals("10.20.30.41/32 10.20.30.40/30 192.168.7.0/30 10.20.30.0/24 10.20.0.0/16 10.0.0.0/8 0.0.0.0/0", routes())
        assertEquals("10.0.0.5", gateway("10.20.30.41"))
        assertEquals("10.0.0.4", gateway("10.20.30.42"))
        assertEquals("10.0.0.3", gateway("10.20.30.44"))
        assertEquals("10.0.0.2", gateway("10.20.31.1"))
        assertEquals("0.0.0.0", gateway("10.99.0.1"))
        assertEquals("0.0.0.0", gateway("192.168.7.2"))
        assertEquals("192.168.7.2", gateway("192.168.7.4"))
        assertEquals("192.168.7.2", gateway("172.16.0.1"))
        assertEquals(en1, ip.routeLookup(ipv4("192.168.7.2").toSeries().inAddr)!!.iface)
        // a route added for a prefix that has one takes its place
        ip.routeAdd(prefix("10.20.0.0/16"), en0, ipv4("10.0.0.9"))
        assertEquals(7, ip.routes.rows.size)
        assertEquals("10.0.0.9", gateway("10.20.31.1"))
        assertTrue(ip.routeDrop(prefix("10.20.30.0/24")))
        assertFalse(ip.routeDrop(prefix("10.20.30.0/24")))
        assertEquals("10.0.0.9", gateway("10.20.30.44"))
        assertTrue(ip.routeDrop(prefix("0.0.0.0/0")))
        assertNull(gateway("172.16.0.1"))
        assertEquals("10.20.30.41/32 10.20.30.40/30 192.168.7.0/30 10.20.0.0/16 10.0.0.0/8", routes())
        host.drain()
        large.drain()
        snug.drain()
    }

    @Test
    fun theTwoAddressesOfA31BitSubnetAreBothHosts() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val low = stack(pair.ends.a, prefix("192.168.9.0/31"))
        val high = stack(pair.ends.b, prefix("192.168.9.1/31"))
        assertEquals(20.milliseconds, low.icmp.echo(ipv4("192.168.9.1"), 1, 1, emptySeries(), 1.seconds)!!.a)
        assertEquals(10.milliseconds, high.icmp.echo(ipv4("192.168.9.0"), 1, 1, emptySeries(), 1.seconds)!!.a)
        low.drain()
        high.drain()
        pair.drain()
    }

    @Test
    fun aDatagramWhoseHeaderIsNotGoodIsDroppedAndCounted() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val guest = pair.ends.a.tx
        val echo = hex(ICMP_ECHO)
        fun changed(change: (Series<Byte>) -> Series<Byte>) = echo[0 until 14] + change(echo[14 until 60])
        guest.send(changed { it.patched(8, 0x3f) })                    // the time to live changed under the checksum
        guest.send(changed { it.patched(0, 0x65).resealed(10, 20) })   // version 6
        guest.send(changed { it.patched(0, 0x44).resealed(10, 20) })   // a header of 4 words
        guest.send(changed { it.patched(3, 0x2f).resealed(10, 20) })   // a total length of 47, one more than arrived
        guest.send(echo[0 until 14 + 19])                              // cut inside the header
        delay(100.milliseconds)
        assertEquals(5L, gateway.ip.ipInReceives)
        assertEquals(5L, gateway.ip.ipInHdrErrors)
        assertEquals(0L, gateway.ip.ipInDelivers)
        assertTrue(frames.none { it.startsWith("1 ") }, "the gateway sent $frames")
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDatagramForAProtocolNobodyRegisteredDrawsProtocolUnreachable() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val guest = pair.ends.a.tx
        guest.send(hex(ARP_REQUEST))
        delay(100.milliseconds)
        // RFC 1122 3.2.2: none for a datagram that came by broadcast, none to a source that is not one host
        guest.send(hex(EXPERIMENT_SUBNET_BROADCAST))
        guest.send(hex(EXPERIMENT_FROM_ZERO))
        delay(100.milliseconds)
        assertEquals(2L, gateway.ip.ipInUnknownProtos)
        assertEquals(0L, gateway.icmp.icmpOutMsgs)
        guest.send(hex(EXPERIMENT_ODD))
        delay(100.milliseconds)
        assertEquals(
            _l["0 $ARP_REQUEST", "1 $ARP_REPLY", "0 $EXPERIMENT_SUBNET_BROADCAST", "0 $EXPERIMENT_FROM_ZERO", "0 $EXPERIMENT_ODD", "1 $PROTOCOL_UNREACHABLE"],
            frames,
        )
        assertEquals(3L, gateway.ip.ipInUnknownProtos)
        assertEquals(1L, gateway.icmp.icmpOutDestUnreachs)
        // a protocol wired later takes what is for it: the datagram, and whether it came by broadcast
        val experiment = Channel<IpRecv>(4)
        gateway.ip.protocol(253, experiment)
        guest.send(hex(EXPERIMENT_ODD))
        guest.send(hex(EXPERIMENT_SUBNET_BROADCAST))
        delay(100.milliseconds)
        val (datagram, broadcast) = experiment.receive()
        assertEquals("040000070015bc2a6b613971206e6f73206563686f", datagram.payload.hex)
        assertFalse(broadcast)
        assertTrue(experiment.receive().b)
        assertEquals(3L, gateway.ip.ipInUnknownProtos)
        assertEquals(2L, gateway.ip.ipInDelivers)
        assertEquals(2, frames.count { it.startsWith("1 ") })
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDatagramForAnotherHostIsForwardedOnlyWhenForwardingIsOnAndTimeExceededKeepsRfc1122Limits() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val guest = pair.ends.a.tx
        guest.send(hex(ARP_REQUEST))
        guest.send(hex(TTL1_ECHO))
        delay(100.milliseconds)
        assertEquals(1L, gateway.ip.ipInAddrErrors)
        assertEquals(0L, gateway.ip.ipForwDatagrams)
        gateway.ip.forwarding = true
        // none about an ICMP error, a fragment other than the first, or a datagram for a multicast address
        guest.send(hex(TTL1_ICMP_ERROR))
        guest.send(hex(TTL1_FRAGMENT))
        guest.send(hex(TTL1_MULTICAST))
        // and a frame for every station is not forwarded at all
        guest.send(EthernetFrame.BROADCAST + hex(TTL1_ECHO)[6 until 60])
        delay(100.milliseconds)
        assertEquals(3L, gateway.ip.ipForwDatagrams)
        assertEquals(2L, gateway.ip.ipInAddrErrors)
        assertEquals(0L, gateway.icmp.icmpOutMsgs)
        guest.send(hex(TTL1_ECHO))
        delay(100.milliseconds)
        assertEquals("1 $TIME_EXCEEDED", frames.last())
        assertEquals(2, frames.count { it.startsWith("1 ") })
        assertEquals(1L, gateway.icmp.icmpOutTimeExcds)
        assertEquals(4L, gateway.ip.ipInHdrErrors)
        // with time to live to spare, and no route for 192.0.2.1
        guest.send(hex(TTL1_ECHO).patched(22, 9).let { it[0 until 14] + it[14 until 60].resealed(10, 20) })
        delay(100.milliseconds)
        assertEquals(1L, gateway.ip.ipOutNoRoutes)
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDatagramLargerThanTheMtuGoesAsFragmentsAndIsReassembled() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames, mtu = 576)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        // one datagram waits for a next hop being resolved, so a small one goes first
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 0, emptySeries(), 1.seconds))
        val answer = guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, PATTERN, 1.seconds)!!
        assertEquals(10.milliseconds, answer.a)
        assertEquals(1028, answer.b.totalLength)
        assertEquals(PATTERN.hex, IcmpMessage(answer.b.payload).payload.hex)
        assertTrue(IcmpMessage(answer.b.payload).valid)
        // the ARP exchange, the small echo and its reply, the echo's two fragments, the reply's two; and of each of
        // those four "end ", 14 bytes of Ethernet, 20 of IPv4, then the data
        assertEquals("60 60 60 60 586 490 586 490", frames.joinToString(" ") { "${(it.length - 2) / 2}" })
        assertEquals("0 " + GATEWAY_MAC.hex + GUEST_MAC.hex + "0800" + FRAGMENT_ECHO_FIRST_HEADER, frames[4].substring(0, 70))
        assertEquals(FRAGMENT_ECHO_ICMP_HEADER + PATTERN[0 until 544].hex, frames[4].substring(70))
        assertEquals("0 " + GATEWAY_MAC.hex + GUEST_MAC.hex + "0800" + FRAGMENT_ECHO_LAST_HEADER, frames[5].substring(0, 70))
        assertEquals(PATTERN[544 until 1000].hex, frames[5].substring(70))
        assertEquals("1 " + GUEST_MAC.hex + GATEWAY_MAC.hex + "0800" + FRAGMENT_REPLY_FIRST_HEADER, frames[6].substring(0, 70))
        assertEquals(FRAGMENT_REPLY_ICMP_HEADER + PATTERN[0 until 544].hex, frames[6].substring(70))
        assertEquals("1 " + GUEST_MAC.hex + GATEWAY_MAC.hex + "0800" + FRAGMENT_REPLY_LAST_HEADER, frames[7].substring(0, 70))
        assertEquals(PATTERN[544 until 1000].hex, frames[7].substring(70))
        for (host in s_[guest, gateway].view) {
            assertEquals(2L, host.ip.ipFragCreates)
            assertEquals(1L, host.ip.ipFragOKs)
            assertEquals(2L, host.ip.ipReasmReqds)
            assertEquals(1L, host.ip.ipReasmOKs)
            assertEquals(0, host.ip.reassemblies.size)
            assertEquals(0, host.ip.expiring.size)
        }
        // a datagram that fits goes whole
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 2, PATTERN[0 until 548], 1.seconds))
        assertEquals(590, (frames[8].length - 2) / 2)
        assertEquals(2L, guest.ip.ipFragCreates)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun onlyTheFirstFragmentWaitsForANextHopBeingResolved() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames, mtu = 576)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        assertNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, PATTERN, 1.seconds))
        assertEquals(1L, guest.en0.arpUnresolvedDiscards)
        assertEquals("60 60 586", frames.joinToString(" ") { "${(it.length - 2) / 2}" })
        assertEquals(1, gateway.ip.reassemblies.size)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDatagramWhoseLastFragmentIsLostIsGivenUpAfter30SecondsAndDrawsTimeExceeded() = runTest {
        val frames = mutableListOf<String>()
        var lose = false
        val pair = wire(frames, mtu = 576) { end, frame ->
            val taken = EthernetFrame(frame)
            if (lose && end == 0 && taken.ethertype == EthernetFrame.IPV4 && Ipv4Datagram(taken.payload).fragmentOffset != 0) emptySeries() else s_[HOP]
        }
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 0, emptySeries(), 1.seconds))
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, PATTERN, 1.seconds))
        lose = true
        val lost = async { guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 2, PATTERN, 40.seconds) }
        delay(29.seconds)
        assertEquals(1, gateway.ip.reassemblies.size)
        assertEquals(0L, gateway.ip.ipReasmFails)
        delay(2.seconds)
        assertEquals(0, gateway.ip.reassemblies.size)
        assertEquals(0, gateway.ip.expiring.size)
        assertEquals(1L, gateway.ip.ipReasmFails)
        assertEquals(1L, gateway.icmp.icmpOutTimeExcds)
        assertEquals(1L, guest.icmp.icmpInTimeExcds)
        assertEquals("1 $REASSEMBLY_TIME_EXCEEDED", frames.last())
        assertNull(lost.await())
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun fragmentsThatArriveOutOfOrderAndTwiceAreReassembledOnce() = runTest {
        val frames = mutableListOf<String>()
        var late = false
        val pair = wire(frames, mtu = 576) { end, frame ->
            val taken = EthernetFrame(frame)
            when {
                end != 0 || taken.ethertype != EthernetFrame.IPV4 -> s_[HOP]
                Ipv4Datagram(taken.payload).fragmentOffset == 0 -> s_[9.milliseconds]
                late -> s_[2.milliseconds, 12.milliseconds]
                else -> s_[2.milliseconds, 3.milliseconds]
            }
        }
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 0, emptySeries(), 1.seconds))
        // the last fragment, the last again, then the first
        val answer = guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, PATTERN, 1.seconds)!!
        assertEquals(PATTERN.hex, IcmpMessage(answer.b.payload).payload.hex)
        assertEquals(3L, gateway.ip.ipReasmReqds)
        assertEquals(1L, gateway.ip.ipReasmOKs)
        assertEquals(0, gateway.ip.reassemblies.size)
        // the last, the first, and the last again when the datagram is already whole: a reassembly of its own that
        // nothing completes, and that draws no time exceeded because the first fragment is not in it
        late = true
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 2, PATTERN, 1.seconds))
        delay(29.seconds)
        assertEquals(1, gateway.ip.reassemblies.size)
        delay(2.seconds)
        assertEquals(0, gateway.ip.reassemblies.size)
        assertEquals(1L, gateway.ip.ipReasmFails)
        assertEquals(2L, gateway.ip.ipReasmOKs)
        assertEquals(0L, gateway.icmp.icmpOutTimeExcds)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aDrainGivesUpTheReassembliesItHolds() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        pair.ends.a.tx.send(hex(FRAGMENT_FIRST))
        delay(100.milliseconds)
        assertEquals(1, gateway.ip.reassemblies.size)
        gateway.drain()
        assertEquals(1L, gateway.ip.ipReasmFails)
        assertTrue(gateway.ip.supervisor.isCompleted)
        pair.drain()
    }

    @Test
    fun aDatagramForTheBroadcastOfAnotherInterfacesSubnetDrawsNoErrorAndOnePassedOnKeepsItsTypeOfService() = runTest {
        val near = mutableListOf<String>()
        val far = mutableListOf<String>()
        val large = wire(near, stations = station("02:00:00:00:00:0a") j station("02:00:00:00:00:b1"))
        val snug = wire(far, stations = station("02:00:00:00:00:b2") j station("02:00:00:00:00:0c"))
        val gateway = Nos.open(
            this, testTimeSource,
            s_["en0" j (large.ends.b j prefix("10.0.0.1/8")), "en1" j (snug.ends.a j prefix("192.168.7.1/30"))],
            forwarding = true,
        )
        val a = large.ends.a.tx
        val c = snug.ends.b.tx
        // 192.168.7.3 is every host of en1's subnet: with time to live to spare it is not passed on, and with none
        // left it is still a broadcast, which draws no time exceeded
        a.send(hex(TTL1_OTHER_SUBNET_BROADCAST).patched(22, 5).let { it[0 until 14] + it[14 until 60].resealed(10, 20) })
        a.send(hex(TTL1_OTHER_SUBNET_BROADCAST))
        delay(100.milliseconds)
        assertEquals(2L, gateway.ip.ipForwDatagrams)
        assertEquals(2L, gateway.ip.ipInAddrErrors)
        assertEquals(0L, gateway.ip.ipInHdrErrors)
        assertEquals(0L, gateway.icmp.icmpOutMsgs)
        assertTrue(near.none { it.startsWith("1 ") } && far.isEmpty(), "the gateway sent $near $far")
        // a datagram passed on has its time to live one less and its type of service as it came
        c.send(hex(C_ARP_REQUEST))
        delay(100.milliseconds)
        a.send(hex(TOS_DATAGRAM))
        delay(100.milliseconds)
        assertEquals(_l["1 $C_ARP_REQUEST", "0 $EN1_ARP_REPLY", "0 $TOS_FORWARDED"], far)
        gateway.drain()
        large.drain()
        snug.drain()
    }

    @Test
    fun aDatagramWhoseSourceIsABroadcastAddressIsDiscardedAndDrawsNoAnswer() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val guest = pair.ends.a.tx
        // from a host the first would draw protocol unreachable and the other two an echo reply, each to every station
        guest.send(hex(UDP_FROM_SUBNET_BROADCAST))
        guest.send(hex(ECHO_FROM_SUBNET_BROADCAST))
        guest.send(hex(ECHO_FROM_LIMITED_BROADCAST))
        delay(100.milliseconds)
        assertEquals(3L, gateway.ip.ipInReceives)
        assertEquals(3L, gateway.ip.ipInHdrErrors)
        assertEquals(0L, gateway.ip.ipInUnknownProtos)
        assertEquals(0L, gateway.icmp.icmpInMsgs)
        assertEquals(0L, gateway.ip.ipOutRequests)
        assertTrue(frames.none { it.startsWith("1 ") }, "the gateway sent $frames")
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aTrainOfFragmentsLongerThanTheInterfaceHasRoomForIsGivenUpWhereItFindsNone() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames, mtu = 576)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 0, emptySeries(), 1.seconds))
        // the interface's channel holds 64 rows and its resolver takes one: the 66th fragment of 73 finds no room
        assertNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, TRAIN, 1.seconds))
        assertEquals(65L, guest.ip.ipFragCreates)
        assertEquals(0L, guest.ip.ipFragOKs)
        assertEquals(1L, guest.ip.ipOutDiscards)
        assertEquals(4 + 65, frames.size)
        assertEquals(0L, gateway.ip.ipReasmOKs)
        guest.drain()
        gateway.drain()
        pair.drain()
    }

    @Test
    fun aTrainOfFragmentsPassesWhereEveryChannelOnItsWayHoldsIt() = runTest {
        val pair = LinkPair.open(this, GUEST_STATION j GATEWAY_STATION, mtu = 576, capacity = 128)
        val guest = Nos.open(this, testTimeSource, s_["en0" j (pair.ends.a j GUEST_PREFIX)], capacity = 128)
        val gateway = Nos.open(this, testTimeSource, s_["en0" j (pair.ends.b j GATEWAY_PREFIX)], capacity = 128)
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 0, emptySeries(), 1.seconds))
        val answer = guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, TRAIN, 1.seconds)!!
        assertEquals(40028, answer.b.totalLength)
        assertTrue(IcmpMessage(answer.b.payload).valid)
        assertEquals(TRAIN.hex, IcmpMessage(answer.b.payload).payload.hex)
        for (host in s_[guest, gateway].view) {
            assertEquals(73L, host.ip.ipFragCreates)
            assertEquals(1L, host.ip.ipFragOKs)
            assertEquals(73L, host.ip.ipReasmReqds)
            assertEquals(1L, host.ip.ipReasmOKs)
            assertEquals(0L, host.ip.ipOutDiscards)
        }
        guest.drain()
        gateway.drain()
        pair.drain()
        assertEquals(0L, pair.discards)
    }

    @Test
    fun aFragmentThatComesAgainIsNotKeptAgainAndALongerOneTakesTheShortersPlace() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val udp = Channel<IpRecv>(4)
        gateway.ip.protocol(Ipv4Datagram.UDP, udp)
        val guest = pair.ends.a.tx
        guest.send(hex(FRAGMENT_FIRST_SHORT))
        for (copy in 1..3) guest.send(hex(FRAGMENT_FIRST))
        guest.send(hex(FRAGMENT_FIRST_SHORT))
        delay(100.milliseconds)
        assertEquals(5L, gateway.ip.ipReasmReqds)
        assertEquals(1, gateway.ip.reassemblies.size)
        assertEquals(1, gateway.ip.reassemblies[0].fragments.size)
        assertEquals(24, gateway.ip.reassemblies[0].fragments[0].payload.size)
        guest.send(hex(FRAGMENT_LAST))
        delay(100.milliseconds)
        assertEquals(FRAGMENT_WHOLE, udp.receive().a.payload.hex)
        assertEquals(1L, gateway.ip.ipReasmOKs)
        assertEquals(0, gateway.ip.reassemblies.size)
        assertEquals(0, gateway.ip.expiring.size)
        gateway.drain()
        pair.drain()
    }

    @Test
    fun reassembliesDueTogetherAreGivenUpTogetherAndOneNotYetDueIsKept() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val guest = pair.ends.a.tx
        fun first(identification: Int) = hex(FRAGMENT_FIRST).patched(19, identification).let { it[0 until 14] + it[14 until 60].resealed(10, 20) }
        guest.send(hex(ARP_REQUEST))
        for (identification in 4..6) guest.send(first(identification))
        delay(10.seconds)
        guest.send(first(7))
        delay(20100.milliseconds)
        assertEquals(1, gateway.ip.reassemblies.size)
        assertEquals(1, gateway.ip.expiring.size)
        assertEquals(7, gateway.ip.reassemblies[0].identification)
        assertEquals(3L, gateway.ip.ipReasmFails)
        assertEquals(3L, gateway.icmp.icmpOutTimeExcds)
        // the ARP reply, and time exceeded for each of the three
        assertEquals(4, frames.count { it.startsWith("1 ") })
        delay(10.seconds)
        assertEquals(0, gateway.ip.reassemblies.size)
        assertEquals(0, gateway.ip.expiring.size)
        assertEquals(4L, gateway.ip.ipReasmFails)
        assertEquals(5, frames.count { it.startsWith("1 ") })
        gateway.drain()
        pair.drain()
    }

    /**
     * On threads, where a caller that changes a table and the worker that reads it run at once: the operator says
     * "route add default" again and again while a far peer's echoes are answered, each reply routed by that route.
     */
    @Test
    fun aRouteReplacedFromAnotherThreadWhileDatagramsAreRoutedIsAlwaysFoundWhole() = runTest {
        withContext(Dispatchers.Default) {
            val rx = Channel<Series<Byte>>(1024)
            val tx = Channel<Series<Byte>>(1024)
            // a link nobody is on the far side of: what is sent is dropped, and its receive side closes once it is given up
            val medium = launch {
                for (dropped in tx) {}
                rx.close()
            }
            val host = Nos.open(
                this, TimeSource.Monotonic,
                s_["en0" j (Link(station("02:00:00:00:00:01"), 1500, rx, tx) j prefix("10.0.0.1/8"))],
                capacity = 1024,
            )
            val default = prefix("0.0.0.0/0")
            val router = ipv4("10.0.0.254")
            host.ip.routeAdd(default, host.en0, router)
            rx.send(hex(ROUTER_ARP_REQUEST))
            val echo = hex(FAR_ECHO)
            val operator = launch { repeat(20_000) { host.ip.routeAdd(default, host.en0, router) } }
            val peer = launch { repeat(20_000) { rx.send(echo) } }
            operator.join()
            peer.join()
            host.drain()
            medium.join()
            assertTrue(host.ip.worker.isCompleted && !host.ip.worker.isCancelled)
            assertTrue(host.ip.ipOutRequests > 0)
            assertEquals(0L, host.ip.ipOutNoRoutes)
            assertEquals(2, host.ip.routes.rows.size)
        }
    }
}
