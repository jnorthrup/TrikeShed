package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.testTimeSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/*
 * The frames the element tests expect and send. As FrameFixture's, none was made by the code under test: each was
 * packed by Python's struct in the field order of its RFC, its checksums by that script's own RFC 1071 sum, and decoded
 * by tshark 4.6.10 with IPv4 and UDP checksum validation on, which found nothing malformed and no checksum bad.
 *
 * The two hosts are FrameFixture's: the guest 10.0.2.15 at 52:54:00:12:34:56 and the gateway 10.0.2.2 at
 * 52:55:0a:00:02:02, on 10.0.2.0/24. A stack numbers its datagrams from 1, so each literal is the n-th datagram of the
 * stack that sends it in its test, and says which.
 */

val GUEST_STATION: Mac = parseWhole("52:54:00:12:34:56") { mac() }!!
val GATEWAY_STATION: Mac = parseWhole("52:55:0a:00:02:02") { mac() }!!
val GUEST_PREFIX: Prefix = parseWhole("10.0.2.15/24") { prefix() }!!
val GATEWAY_PREFIX: Prefix = parseWhole("10.0.2.2/24") { prefix() }!!

fun ipv4(text: String): Ipv4 = parseWhole(text) { ipv4() }!!
fun prefix(text: String): Prefix = parseWhole(text) { prefix() }!!
fun station(text: String): Mac = parseWhole(text) { mac() }!!

/** The delay of every frame on a [wire] that is given no other. */
val HOP: Duration = 5.milliseconds

/**
 * A pair, the guest's station at end 0 and the gateway's at end 1, that records in [frames] each frame an end sends,
 * as "end hex" in the order sent, and then has it arrive as [arrival] says.
 */
fun CoroutineScope.wire(
    frames: MutableList<String>,
    mtu: Int = 1500,
    stations: Twin<Mac> = GUEST_STATION j GATEWAY_STATION,
    arrival: (end: Int, frame: Series<Byte>) -> Series<Duration> = { _, _ -> s_[HOP] },
): LinkPair = LinkPair.open(this, stations, mtu) { end, frame ->
    frames += "$end ${frame.hex}"
    arrival(end, frame)
}

/** A stack of one interface, en0. */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.stack(link: Link, prefix: Prefix, forwarding: Boolean = false): Nos = Nos.open(this, testTimeSource, s_["en0" j (link j prefix)], forwarding)

val Nos.en0: EthernetElement get() = ip.interfaces.rows[0]

/** The gateway's echo reply to FrameFixture's ICMP_ECHO: its first datagram. */
const val ECHO_REPLY_FIRST =
    "52540012345652550a0002020800" +
    "4500002100010000400162cb0a0002020a00020f" +
    "0000ebdc4e4f00016b6139712100000000000000000000000000"

/** The guest's second datagram: echo, identifier 0x4e4f, sequence 2, 56 bytes of data 08..3f. */
const val ECHO_SECOND =
    "52550a0002025254001234560800" +
    "4500005400020000400162970a00020f0a000202" +
    "0800d1ba4e4f000208090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f202122232425262728292a2b2c2d2e2f" +
    "303132333435363738393a3b3c3d3e3f"

/** The gateway's echo reply to [ECHO_SECOND]: its second datagram. */
const val ECHO_REPLY_SECOND =
    "52540012345652550a0002020800" +
    "4500005400020000400162970a0002020a00020f" +
    "0000d9ba4e4f000208090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f202122232425262728292a2b2c2d2e2f" +
    "303132333435363738393a3b3c3d3e3f"

/** Who has 10.0.2.99? Tell 10.0.2.15. Nobody has. */
const val ARP_REQUEST_ABSENT =
    "ffffffffffff5254001234560806" +
    "00010800060400015254001234560a00020f0000000000000a000263" +
    "000000000000000000000000000000000000"

/** Who has 10.0.2.15? Tell 10.0.2.2. */
const val GATEWAY_ARP_REQUEST =
    "ffffffffffff52550a0002020806" +
    "000108000604000152550a0002020a0002020000000000000a00020f" +
    "000000000000000000000000000000000000"

/** 10.0.2.15 is at 52:54:00:12:34:56. */
const val GUEST_ARP_REPLY =
    "52550a0002025254001234560806" +
    "00010800060400025254001234560a00020f52550a0002020a000202" +
    "000000000000000000000000000000000000"

/** An RFC 5227 probe: who has 10.0.2.2, asked by a sender that says it is 0.0.0.0. */
const val ARP_PROBE =
    "ffffffffffff5254001234560806" +
    "0001080006040001525400123456000000000000000000000a000202" +
    "000000000000000000000000000000000000"

/** FrameFixture's ARP_REQUEST with hardware type 3, AX.25's. */
const val ARP_AX25 =
    "ffffffffffff5254001234560806" +
    "00030800060400015254001234560a00020f0000000000000a000202" +
    "000000000000000000000000000000000000"

/** An ICMPv6 router advertisement as QEMU's user network sends them unasked: fe80::2 to ff02::1, for station 33:33:00:00:00:01. */
const val IPV6_ROUTER_ADVERTISEMENT =
    "33330000000152550a00020286dd" +
    "6000000000103afffe800000000000000000000000000002ff0200000000000000000000000000018600352640000708" +
    "0000000000000000"

/*
 * A protocol nobody registers: RFC 3692's 253, "use for experimentation and testing". UDP_ODD, UDP_SUBNET_BROADCAST and
 * UDP_FROM_ZERO with protocol 253 and the same data.
 */
const val EXPERIMENT_ODD =
    "52550a0002025254001234560800" +
    "450000290002000040fd61c60a00020f0a000202" +
    "040000070015bc2a6b613971206e6f73206563686f0000000000"

const val EXPERIMENT_SUBNET_BROADCAST =
    "ffffffffffff5254001234560800" +
    "450000290003000040fd60c80a00020f0a0002ff" +
    "040000070015bb2d6b613971206e6f73206563686f0000000000"

const val EXPERIMENT_FROM_ZERO =
    "52550a0002025254001234560800" +
    "450000290004000040fd6dd3000000000a000202" +
    "004400070015cbf56b613971206e6f73206563686f0000000000"

/** Destination unreachable, protocol: the gateway's first datagram, quoting [EXPERIMENT_ODD]. */
const val PROTOCOL_UNREACHABLE =
    "52540012345652550a0002020800" +
    "4500003800010000400162b40a0002020a00020f" +
    "03023cb700000000450000290002000040fd61c60a00020f0a000202040000070015bc2a"

/** UDP_ODD's datagram for the subnet's broadcast address 10.0.2.255, in a frame for every station. */
const val UDP_SUBNET_BROADCAST =
    "ffffffffffff5254001234560800" +
    "4500002900030000401161b40a00020f0a0002ff" +
    "040000070015bb2d6b613971206e6f73206563686f0000000000"

/** UDP from 0.0.0.0, a host that does not know its address. */
const val UDP_FROM_ZERO =
    "52550a0002025254001234560800" +
    "450000290004000040116ebf000000000a000202" +
    "004400070015cbf56b613971206e6f73206563686f0000000000"

/** Echo from the guest for 192.0.2.1, sent to the gateway with time to live 1. */
const val TTL1_ECHO =
    "52550a0002025254001234560800" +
    "45000021000500000101ebc70a00020fc0000201" +
    "0800e3d44e4f00096b6139712100000000000000000000000000"

/** Time exceeded in transit: the gateway's first datagram, quoting [TTL1_ECHO]. */
const val TIME_EXCEEDED =
    "52540012345652550a0002020800" +
    "4500003800010000400162b40a0002020a00020f" +
    "0b00bad20000000045000021000500000101ebc70a00020fc00002010800e3d44e4f0009"

/** An ICMP error, destination unreachable, for 192.0.2.1 with time to live 1. */
const val TTL1_ICMP_ERROR =
    "52550a0002025254001234560800" +
    "45000038000600000101ebaf0a00020fc0000201" +
    "03033cb6000000004500002900020000401162b20a00020f0a000202040000070015bc2a"

/** A fragment other than the first (offset 3) for 192.0.2.1 with time to live 1. */
const val TTL1_FRAGMENT =
    "52550a0002025254001234560800" +
    "45000020000700030111ebb30a00020fc0000201" +
    "6174616772616d2c203238620000000000000000000000000000"

/** UDP for the multicast address 224.0.0.251 with time to live 1, sent to the gateway's station. */
const val TTL1_MULTICAST =
    "52550a0002025254001234560800" +
    "45000020000800000111ccbb0a00020fe00000fb" +
    "04000009000c69f06b6139710000000000000000000000000000"

/**
 * An echo of 1000 bytes of data ([PATTERN]) is an ICMP message of 1008, which a 576 MTU carries as 552 bytes and 456.
 * One datagram waits while its next hop is resolved, so a small echo goes first, each stack's first datagram. These
 * are the IPv4 headers of the guest's two fragments (its second datagram) and of the gateway's two for the reply (its
 * second), and the 8 bytes each message begins with.
 */
const val FRAGMENT_ECHO_FIRST_HEADER = "4500023c00022000400140af0a00020f0a000202"
const val FRAGMENT_ECHO_LAST_HEADER = "450001dc00020045400160ca0a00020f0a000202"
const val FRAGMENT_REPLY_FIRST_HEADER = "4500023c00022000400140af0a0002020a00020f"
const val FRAGMENT_REPLY_LAST_HEADER = "450001dc00020045400160ca0a0002020a00020f"
const val FRAGMENT_ECHO_ICMP_HEADER = "0800878f4e4f0001"
const val FRAGMENT_REPLY_ICMP_HEADER = "00008f8f4e4f0001"

/** Byte i is i mod 251. */
val PATTERN: Series<Byte> = 1000 j { i: Int -> (i % 251).toByte() }

/**
 * Time exceeded in reassembly: the gateway's third datagram, quoting the first fragment of the guest's third (the echo
 * of sequence 2 and the same data), whose last fragment never came.
 */
const val REASSEMBLY_TIME_EXCEEDED =
    "52540012345652550a0002020800" +
    "4500003800030000400162b20a0002020a00020f" +
    "0b01171f000000004500023c00032000400140ae0a00020f0a0002020800878e4e4f0002"

/*
 * A gateway of two interfaces, the one the forwarding tests open: en0 is 10.0.0.1/8 at 02:00:00:00:00:b1, on a link
 * with 10.1.2.3 at 02:00:00:00:00:0a; en1 is 192.168.7.1/30 at 02:00:00:00:00:b2, on a link with 192.168.7.2 at
 * 02:00:00:00:00:0c.
 */

/** UDP from 10.1.2.3 for 192.168.7.3, every host of en1's subnet, with time to live 1, in a frame for en0's station. */
const val TTL1_OTHER_SUBNET_BROADCAST =
    "0200000000b102000000000a0800" +
    "45000029012d00000111e4e80a010203c0a80703" +
    "040000070015008c6b613971206e6f73206563686f0000000000"

/** UDP from 10.1.2.3 for 192.168.7.2: type of service 0xb8 (expedited forwarding), identification 300, time to live 9. */
const val TOS_DATAGRAM =
    "0200000000b102000000000a0800" +
    "45b80029012c00000911dc320a010203c0a80702" +
    "040000070015008d6b613971206e6f73206563686f0000000000"

/** [TOS_DATAGRAM] as the gateway passes it on from en1: time to live 8, and nothing else of it changed. */
const val TOS_FORWARDED =
    "02000000000c0200000000b20800" +
    "45b80029012c00000811dd320a010203c0a80702" +
    "040000070015008d6b613971206e6f73206563686f0000000000"

/** Who has 192.168.7.1? Tell 192.168.7.2. */
const val C_ARP_REQUEST =
    "ffffffffffff02000000000c0806" +
    "000108000604000102000000000cc0a80702000000000000c0a80701" +
    "000000000000000000000000000000000000"

/** 192.168.7.1 is at 02:00:00:00:00:b2. */
const val EN1_ARP_REPLY =
    "02000000000c0200000000b20806" +
    "00010800060400020200000000b2c0a8070102000000000cc0a80702" +
    "000000000000000000000000000000000000"

/** [UDP_ODD]'s data from 10.0.2.255, the subnet's broadcast address, which no host has: in a frame for the gateway's station. */
const val UDP_FROM_SUBNET_BROADCAST =
    "52550a0002025254001234560800" +
    "4500002900090000401161bb0a0002ff0a000202" +
    "040000070015bb3a6b613971206e6f73206563686f0000000000"

/** [ICMP_ECHO]'s message from 10.0.2.255. */
const val ECHO_FROM_SUBNET_BROADCAST =
    "52550a0002025254001234560800" +
    "45000021000a0000400161d20a0002ff0a000202" +
    "0800e3dc4e4f00016b6139712100000000000000000000000000"

/** [ICMP_ECHO]'s message from 255.255.255.255. */
const val ECHO_FROM_LIMITED_BROADCAST =
    "52550a0002025254001234560800" +
    "45000021000b000040016ed0ffffffff0a000202" +
    "0800e3dc4e4f00016b6139712100000000000000000000000000"

/** The first 8 bytes of [FRAGMENT_WHOLE], more fragments set: what [FRAGMENT_FIRST] begins with, and no more. */
const val FRAGMENT_FIRST_SHORT =
    "52550a0002025254001234560800" +
    "4500001c00042000401142bd0a00020f0a000202" +
    "0400000700243a2f000000000000000000000000000000000000"

/** Who has 10.0.0.1? Tell 10.0.0.254, a router at 02:00:00:00:00:09. */
const val ROUTER_ARP_REQUEST =
    "ffffffffffff0200000000090806" +
    "00010800060400010200000000090a0000fe0000000000000a000001" +
    "000000000000000000000000000000000000"

/** Echo from 192.0.2.7, beyond that router, for 10.0.0.1 at 02:00:00:00:00:01: identifier 1, sequence 1, 8 bytes of zero. */
const val FAR_ECHO =
    "0200000000010200000000090800" +
    "45000024000100003f01afd0c00002070a000001" +
    "0800f7fd00010001000000000000000000000000000000000000"

/** 40000 bytes, byte i being i mod 251: with ICMP's 8 they are 73 fragments on a 576 MTU. */
val TRAIN: Series<Byte> = 40000 j { i: Int -> (i % 251).toByte() }

fun endpoint(text: String): Endpoint = parseWhole(text) { endpoint() }!!

/** An endpoint as the grammar writes it. */
val Endpoint.text: String get() = "${inet_ntop(a)}:$b"

/** UDP 10.0.2.15:1024 to 10.0.2.2:7, "ka9q nos echo": the guest's first datagram. */
const val UDP_TO_ECHO =
    "52550a0002025254001234560800" +
    "4500002900010000401162b30a00020f0a000202" +
    "040000070015bc2a6b613971206e6f73206563686f0000000000"

/** The echo service's answer to [UDP_TO_ECHO]: the gateway's first datagram. */
const val UDP_ECHO_REPLY =
    "52540012345652550a0002020800" +
    "4500002900010000401162b30a0002020a00020f" +
    "000704000015bc2a6b613971206e6f73206563686f0000000000"

/** Destination unreachable, port: the gateway's first datagram, quoting [UDP_TO_ECHO]'s header and 8 bytes. */
const val PORT_UNREACHABLE =
    "52540012345652550a0002020800" +
    "4500003800010000400162b40a0002020a00020f" +
    "03033cb6000000004500002900010000401162b30a00020f0a000202040000070015bc2a"

/*
 * The gossip proof's: 10.9.0.0/29 on a repeater, the member 10.9.0.2 at 02:00:00:00:09:02 sending from port 4000 the
 * 15 bytes "ka9q nos gossip", its n-th datagram for n = 1 to 4; and the router, 10.9.1.1/30 at 02:00:00:00:19:01 on
 * its other link, its first.
 */
const val GOSSIP_SUBNET_BROADCAST =
    "ffffffffffff0200000009020800" +
    "4500002b00010000401166a70a0900020a090007" +
    "0fa00fa00017246d6b613971206e6f7320676f73736970000000"

const val GOSSIP_SUBNET_BROADCAST_UNHELD =
    "ffffffffffff0200000009020800" +
    "4500002b00020000401166a60a0900020a090007" +
    "0fa00fa10017246c6b613971206e6f7320676f73736970000000"

const val GOSSIP_LIMITED_BROADCAST =
    "ffffffffffff0200000009020800" +
    "4500002b00030000401170b50a090002ffffffff" +
    "0fa00fa000172e7d6b613971206e6f7320676f73736970000000"

const val GOSSIP_LIMITED_BROADCAST_UNHELD =
    "ffffffffffff0200000009020800" +
    "4500002b00040000401170b40a090002ffffffff" +
    "0fa00fa100172e7c6b613971206e6f7320676f73736970000000"

const val GOSSIP_ROUTER_LIMITED_BROADCAST =
    "ffffffffffff0200000019010800" +
    "4500002b0001000040116fb80a090101ffffffff" +
    "0fa00fa000172d7e6b613971206e6f7320676f73736970000000"
