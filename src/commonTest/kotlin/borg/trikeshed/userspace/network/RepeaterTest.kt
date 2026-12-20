package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** "ka9q nos gossip": what the gossip literals carry. */
val GOSSIP: Series<Byte> = hex("6b613971206e6f7320676f73736970")

/**
 * Four stacks on one [repeater] in 10.9.0.0/29: the [router] 10.9.0.1 at member 0 and the [members] 10.9.0.2 to .4 at
 * 1 to 3, each with a default route by the router; and the router also on a [pair] with the [fifth] 10.9.1.2 of
 * 10.9.1.0/30, whose default route is the router's 10.9.1.1.
 */
class Hosts(val repeater: Repeater, val pair: LinkPair, val router: Nos, val members: Series<Nos>, val fifth: Nos) {
    suspend fun drain() {
        for (host in members.view) host.drain()
        router.drain()
        fifth.drain()
        repeater.drain()
        pair.drain()
    }
}

/**
 * [Hosts] that record in [medium] each frame a member puts on the repeater, as "member hex", once, when the first other
 * member is told of it, and in [link] each frame on the pair as [wire] does; every frame takes [HOP] to arrive.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.hosts(medium: MutableList<String>, link: MutableList<String>, forwarding: Boolean): Hosts {
    val stations = s_[station("02:00:00:00:09:01"), station("02:00:00:00:09:02"), station("02:00:00:00:09:03"), station("02:00:00:00:09:04")]
    val repeater = Repeater.open(this, stations) { sender, receiver, frame ->
        if (receiver == if (sender == 0) 1 else 0) medium += "$sender ${frame.hex}"
        s_[HOP]
    }
    val pair = wire(link, stations = station("02:00:00:00:19:01") j station("02:00:00:00:19:02"))
    val router = Nos.open(
        this, testTimeSource,
        s_["en0" j (repeater.members[0] j prefix("10.9.0.1/29")), "en1" j (pair.ends.a j prefix("10.9.1.1/30"))],
        forwarding,
    )
    val members = s_[stack(repeater.members[1], prefix("10.9.0.2/29")), stack(repeater.members[2], prefix("10.9.0.3/29")), stack(repeater.members[3], prefix("10.9.0.4/29"))]
    for (member in members.view) member.ip.routeAdd(prefix("0.0.0.0/0"), member.en0, ipv4("10.9.0.1"))
    val fifth = stack(pair.ends.b, prefix("10.9.1.2/30"))
    fifth.ip.routeAdd(prefix("0.0.0.0/0"), fifth.en0, ipv4("10.9.1.1"))
    return Hosts(repeater, pair, router, members, fifth)
}

/** The medium of more than two, and on it the two primitives a subnet hosts: gossip within it, and control between subnets. */
@OptIn(ExperimentalCoroutinesApi::class)
class RepeaterTest {
    @Test
    fun aFrameOneMemberSendsReachesEveryOtherAfterTheDelaysItIsGivenForThatOne() = runTest {
        val told = mutableListOf<String>()
        val repeater = Repeater.open(this, s_[GUEST_STATION, GATEWAY_STATION, station("02:00:00:00:00:0c")]) { sender, receiver, frame ->
            told += "$sender>$receiver ${frame.hex}"
            when {
                frame[0].toInt() == 1 && receiver == 2 -> emptySeries()
                frame[0].toInt() == 2 && receiver == 0 -> s_[1.milliseconds, 2.milliseconds]
                frame[0].toInt() == 3 -> s_[9.milliseconds]
                else -> s_[3.milliseconds]
            }
        }
        val arrived = s_[mutableListOf<String>(), mutableListOf(), mutableListOf()]
        val readers = (s_[0, 1, 2] α { member -> launch { for (frame in repeater.members[member].rx) arrived[member] += "$currentTime ${frame.hex}" } }).toArray()
        for (frame in s_["0155", "0255", "0355", "0455"].view) repeater.members[1].tx.send(hex(frame))
        delay(20.milliseconds)
        repeater.drain()
        for (reader in readers) reader.join()
        // lost at member 2, twice at member 0, and overtaken at both
        assertEquals(_l["1 0255", "2 0255", "3 0155", "3 0455", "9 0355"], arrived[0])
        assertEquals(_l["3 0255", "3 0455", "9 0355"], arrived[2])
        assertTrue(arrived[1].isEmpty())
        assertEquals(_l["1>0 0155", "1>2 0155", "1>0 0255", "1>2 0255", "1>0 0355", "1>2 0355", "1>0 0455", "1>2 0455"], told)
        assertEquals(0L, repeater.discards)
        assertTrue(repeater.supervisor.isCompleted)
    }

    @Test
    fun aMemberThatGivesTheRepeaterUpHearsNoMoreAndAFrameThatCannotBeReadIsCounted() = runTest {
        val repeater = Repeater.open(this, s_[GUEST_STATION, GATEWAY_STATION, station("02:00:00:00:00:0c")])
        repeater.members[2].tx.close()
        runCurrent()
        assertTrue(repeater.members[2].rx.receiveCatching().isClosed)
        repeater.members[0].tx.send(60 j { _: Int -> throw IllegalStateException("its room was given back") })
        repeater.members[0].tx.send(hex("0155"))
        assertEquals("0155", repeater.members[1].rx.receive().hex)
        runCurrent()
        // the frame that could not be read, and the one that reached the member given up
        assertEquals(2L, repeater.discards)
        assertTrue(repeater.carriers[0].isActive)
        repeater.drain()
        assertTrue(repeater.supervisor.isCompleted)
        for (carrier in repeater.carriers.view) assertTrue(carrier.isCompleted && !carrier.isCancelled)
        assertFalse(repeater.members[0].tx.trySend(hex("0255")).isSuccess)
    }

    /**
     * Gossip: a datagram for the subnet's broadcast, or the limited broadcast, reaches every member once and nobody
     * outside, leaves in a frame for every station with no ARP, is never forwarded and draws no ICMP error. Each frame
     * is also printed, one "k3a-gossip medium sender hex" line each, so that the run's own bytes can be handed to a
     * decoder that is not ours.
     */
    @Test
    fun aDatagramForTheSubnetsBroadcastReachesEveryMemberOnceAndNobodyOutsideIt() = runTest {
        val medium = mutableListOf<String>()
        val link = mutableListOf<String>()
        val hosts = hosts(medium, link, forwarding = true)
        val sender = hosts.members[0]
        val listeners = s_[hosts.router, hosts.members[1], hosts.members[2]]
        val ports = s_[hosts.router.udp.bind(4000)!!, hosts.members[1].udp.bind(4000)!!, hosts.members[2].udp.bind(4000)!!]
        val beyond = hosts.fifth.udp.bind(4000)!!
        for (address in s_["10.9.0.7", "255.255.255.255"].view) {
            sender.udp.send(4000, endpoint("$address:4000"), GOSSIP)
            delay(100.milliseconds)
            for (port in ports.view) {
                val (source, data) = port.tryReceive().getOrNull()!!.let { it.source to it.data }
                assertEquals("10.9.0.2:4000", source.text)
                assertEquals(GOSSIP.hex, data.hex)
                assertTrue(port.tryReceive().isFailure, "more than once for $address")
            }
            // a port nobody holds
            sender.udp.send(4000, endpoint("$address:4001"), GOSSIP)
            delay(100.milliseconds)
        }
        // every frame on the medium is the sender's, for every station; none is an ARP request or an ICMP error
        assertEquals(
            _l["1 $GOSSIP_SUBNET_BROADCAST", "1 $GOSSIP_SUBNET_BROADCAST_UNHELD", "1 $GOSSIP_LIMITED_BROADCAST", "1 $GOSSIP_LIMITED_BROADCAST_UNHELD"],
            medium,
        )
        assertEquals(0L, sender.en0.arpOutreq)
        for (listener in listeners.view) {
            assertEquals(2L, listener.udp.udpInDatagrams)
            assertEquals(2L, listener.udp.udpNoPorts)
            assertEquals(0L, listener.icmp.icmpOutMsgs)
        }
        // the router took each for itself and passed none on: nothing on its other link, nothing at the fifth
        assertEquals(4L, hosts.router.ip.ipInDelivers)
        assertEquals(0L, hosts.router.ip.ipForwDatagrams)
        assertTrue(link.isEmpty())
        assertEquals(0L, hosts.fifth.ip.ipInReceives)
        assertTrue(beyond.tryReceive().isFailure)
        // what the router counts as not passed on: the broadcast of the fifth's subnet, sent to it by its route
        sender.udp.send(4000, endpoint("10.9.1.3:4000"), GOSSIP)
        delay(100.milliseconds)
        assertEquals(1L, hosts.router.ip.ipInAddrErrors)
        assertTrue(link.isEmpty())
        assertTrue(beyond.tryReceive().isFailure)
        // and the limited broadcast leaves by the interface that holds its source: the router's from 10.9.1.1 reaches
        // the fifth alone
        val before = medium.size
        hosts.router.udp.send(4000, endpoint("255.255.255.255:4000"), GOSSIP, source = ipv4("10.9.1.1"))
        delay(100.milliseconds)
        assertEquals(_l["0 $GOSSIP_ROUTER_LIMITED_BROADCAST"], link)
        assertEquals("10.9.1.1:4000", beyond.tryReceive().getOrNull()!!.source.text)
        assertEquals(before, medium.size)
        for (port in ports.view) assertTrue(port.tryReceive().isFailure)
        for (frame in medium) println("k3a-gossip repeater $frame")
        for (frame in link) println("k3a-gossip pair $frame")
        hosts.drain()
    }

    /** Control: a datagram passes from one subnet to another only through a host on both, and only while it forwards. */
    @Test
    fun aDatagramForAnotherSubnetPassesOnlyThroughARouterThatForwards() = runTest {
        val medium = mutableListOf<String>()
        val link = mutableListOf<String>()
        val hosts = hosts(medium, link, forwarding = true)
        val member = hosts.members[0]
        val beyond = hosts.fifth.udp.bind(4000)!!
        member.udp.send(4000, endpoint("10.9.1.2:4000"), GOSSIP)
        delay(100.milliseconds)
        val (source, data) = beyond.tryReceive().getOrNull()!!.let { it.source to it.data }
        assertEquals("10.9.0.2:4000", source.text)
        assertEquals(GOSSIP.hex, data.hex)
        assertEquals(1L, hosts.router.ip.ipForwDatagrams)
        // the operator turns forwarding off: the router counts what it does not pass on
        hosts.router.ip.forwarding = false
        member.udp.send(4000, endpoint("10.9.1.2:4000"), GOSSIP)
        delay(100.milliseconds)
        assertTrue(beyond.tryReceive().isFailure)
        assertEquals(1L, hosts.router.ip.ipInAddrErrors)
        assertEquals(1L, hosts.router.ip.ipForwDatagrams)
        assertEquals(1L, hosts.fifth.udp.udpInDatagrams)
        // and the member still reaches the router itself
        val near = hosts.router.udp.bind(4000)!!
        member.udp.send(4000, endpoint("10.9.0.1:4000"), GOSSIP)
        delay(100.milliseconds)
        assertEquals("10.9.0.2:4000", near.tryReceive().getOrNull()!!.source.text)
        hosts.drain()
    }
}
