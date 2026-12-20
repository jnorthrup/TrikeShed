package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*

/*
 * The frames these tests read and expect. None was made by the code under test: each was packed by Python's struct in
 * the field order of its RFC (826, 791, 792, 768, 9293), its checksums computed by that script's own RFC 1071 sum, and
 * then decoded by tshark 4.6.10 with IPv4, UDP and TCP checksum validation on (it always validates ICMP's), which
 * found every header and checksum good and no packet malformed. So a view that reads one field for field is read
 * against the RFC, and a builder that reproduces one byte for byte is checked by Wireshark's dissectors.
 *
 * The hosts are QEMU user networking's: the guest 10.0.2.15 at 52:54:00:12:34:56, the gateway 10.0.2.2 at
 * 52:55:0a:00:02:02. Each literal is the Ethernet header, then the IPv4 header or the ARP packet, then the rest.
 */

/** The bytes of a hex string. */
fun hex(text: String): Series<Byte> = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }.toSeries()

/** These bytes as a hex string: reading it drains them. */
val Series<Byte>.hex: String get() = view.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/** The first [n] of these bytes in room of their own, so a read past them throws instead of finding the rest. */
fun Series<Byte>.truncated(n: Int): Series<Byte> = this[0 until n].toArray().toSeries()

/** These bytes with the one at [at] read as [value]. */
fun Series<Byte>.patched(at: Int, value: Int): Series<Byte> = size j { i: Int -> if (i == at) value.toByte() else this[i] }

/**
 * These bytes with the checksum at [at] computed again, by the code under test, over the first [n] of them with [ahead]
 * (a pseudo-header) summed before: how a test changes one field and keeps the checksum good, so that the field's own
 * test is what refuses it. The literals test the checksum.
 */
fun Series<Byte>.resealed(at: Int, n: Int = size, ahead: Series<Byte> = emptySeries()): Series<Byte> {
    val zeroed = patched(at, 0).patched(at + 1, 0)
    val checksum = combine(ahead, zeroed[0 until n]).internetChecksum()
    return zeroed.patched(at, checksum ushr 8).patched(at + 1, checksum)
}

/** The IPv4 datagram a frame carries. */
fun datagram(frame: String): Ipv4Datagram = Ipv4Datagram(EthernetFrame(hex(frame)).payload)

val GUEST_MAC: Series<Byte> = parseWhole("52:54:00:12:34:56") { mac() }!!.toSeries()
val GATEWAY_MAC: Series<Byte> = parseWhole("52:55:0a:00:02:02") { mac() }!!.toSeries()
val BROADCAST_MAC: Series<Byte> = parseWhole("ff:ff:ff:ff:ff:ff") { mac() }!!.toSeries()
val GUEST: Series<Byte> = parseWhole("10.0.2.15") { ipv4() }!!.toSeries()
val GATEWAY: Series<Byte> = parseWhole("10.0.2.2") { ipv4() }!!.toSeries()

/** Who has 10.0.2.2? Tell 10.0.2.15. Broadcast, padded to 60 bytes. */
const val ARP_REQUEST =
    "ffffffffffff5254001234560806" +
    "00010800060400015254001234560a00020f0000000000000a000202" +
    "000000000000000000000000000000000000"

/** 10.0.2.2 is at 52:55:0a:00:02:02. */
const val ARP_REPLY =
    "52540012345652550a0002020806" +
    "000108000604000252550a0002020a0002025254001234560a00020f" +
    "000000000000000000000000000000000000"

/** Echo, identifier 0x4e4f, sequence 1, 5 bytes of data "ka9q!": a 47-byte frame padded to 60. */
const val ICMP_ECHO =
    "52550a0002025254001234560800" +
    "4500002100010000400162cb0a00020f0a000202" +
    "0800e3dc4e4f00016b6139712100000000000000000000000000"

/** Echo reply, sequence 2, 56 bytes of data 08..3f, time to live 255. */
const val ICMP_ECHO_REPLY =
    "52540012345652550a0002020800" +
    "450000540d050000ff0196930a0002020a00020f" +
    "0000d9ba4e4f000208090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f2021222324252627" +
    "28292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f"

/** UDP 10.0.2.15:1024 to 10.0.2.2:7, 13 bytes "ka9q nos echo". */
const val UDP_ODD =
    "52550a0002025254001234560800" +
    "4500002900020000401162b20a00020f0a000202" +
    "040000070015bc2a6b613971206e6f73206563686f0000000000"

/** UDP 10.0.2.2:7 to 10.0.2.15:1024 whose checksum computes to 0 and is sent as 0xffff: "zero" and the word f6e5. */
const val UDP_CHECKSUM_ZERO =
    "52540012345652550a0002020800" +
    "450000220d060000401155b50a0002020a00020f" +
    "00070400000effff7a65726ff6e5000000000000000000000000"

/** UDP 10.0.2.2:50000 to 10.0.2.15:1024 that its sender did not checksum: the field is 0. 32 bytes 40..5f. */
const val UDP_UNCHECKED =
    "52540012345652550a0002020800" +
    "4500003c0d0700004011559a0a0002020a00020f" +
    "c350040000280000404142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f"

/** An IPv4 header with an option, IHL 6: router alert (RFC 2113). UDP 10.0.2.2:1024 to 10.0.2.15:9, "options!". */
const val IPV4_OPTIONS =
    "52540012345652550a0002020800" +
    "460000280d0800004011c0a80a0002020a00020f94040000" +
    "0400000900101d4b6f7074696f6e7321000000000000"

/** Destination unreachable, port: the answer to [IPV4_OPTIONS], quoting its 24-byte header and its first 8 bytes. */
const val ICMP_PORT_UNREACHABLE =
    "52550a0002025254001234560800" +
    "4500003c00050000400162ac0a00020f0a000202" +
    "0303db9800000000460000280d0800004011c0a80a0002020a00020f940400000400000900101d4b"

/** SYN 10.0.2.2:49152 to 10.0.2.15:7, sequence 0x1d2c3b4a, window 65535, one option: maximum segment size 1460. */
const val TCP_SYN =
    "52540012345652550a0002020800" +
    "4500002c0d090000400655b30a0002020a00020f" +
    "c00000071d2c3b4a000000006002ffff67980000020405b40000"

/** SYN from port 49153 whose options are no-operation, window scale 7 (3, 3, 7), maximum segment size 1460. */
const val TCP_SYN_WINDOW_SCALE =
    "52540012345652550a0002020800" +
    "450000300d0a0000400655ae0a0002020a00020f" +
    "c00100077a6b5c4d000000007002faf0da55000001030307020405b4"

/** PSH, ACK 10.0.2.15:7 to 10.0.2.2:49152, sequence 0xfffffff0, 13 bytes "ka9q nos echo"; the datagram says don't fragment. */
const val TCP_DATA =
    "52550a0002025254001234560800" +
    "4500003500034000400622b00a00020f0a000202" +
    "0007c000fffffff01d2c3b4b50180b684c5500006b613971206e6f73206563686f"

/** The first 24 bytes of [FRAGMENT_WHOLE], more fragments set. */
const val FRAGMENT_FIRST =
    "52550a0002025254001234560800" +
    "4500002c00042000401142ad0a00020f0a000202" +
    "0400000700243a2f667261676d656e7465642075647020640000"

/** The last 12 bytes of [FRAGMENT_WHOLE], fragment offset 3. */
const val FRAGMENT_LAST =
    "52550a0002025254001234560800" +
    "4500002000040003401162b60a00020f0a000202" +
    "6174616772616d2c203238620000000000000000000000000000"

/** UDP 10.0.2.15:1024 to 10.0.2.2:7, 28 bytes "fragmented udp datagram, 28b": what tshark reassembled from the two. */
const val FRAGMENT_WHOLE = "0400000700243a2f667261676d656e7465642075647020646174616772616d2c20323862"
