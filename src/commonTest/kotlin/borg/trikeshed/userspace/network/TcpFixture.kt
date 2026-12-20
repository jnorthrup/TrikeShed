package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.assertTrue
import kotlin.time.Duration

/*
 * The TCP tests' frames. As NosFixture's, none was made by the code under test: each was packed by Python's struct in
 * the field order of RFC 791 and RFC 9293, its checksums by that script's own RFC 1071 sum over the pseudo-header, and
 * decoded by tshark 4.6.10 with IPv4 and TCP checksum validation on, which found nothing malformed and no checksum bad.
 *
 * The handshake's: the guest 10.0.2.15:1024 opens to the gateway's listener on 4000; the guest's initial sequence is
 * "ka9q" (0x6b613971) and the gateway's "nos!" (0x6e6f7321); the guest sends "ka9q!" and the gateway "nos!!"; the
 * guest closes first. Each window is 65535 less what has come since the right edge last moved.
 */

const val GUEST_ISS: SequenceNumber = 0x6b613971
const val GATEWAY_ISS: SequenceNumber = 0x6e6f7321

/** SYN, MSS 1460 (1500 - 40): the guest's first datagram. */
const val TCP_SYN_OUT =
    "52550a0002025254001234560800" +
    "4500002c00010000400662bb0a00020f0a000202" +
    "04000fa06b613971000000006002ffffc7a30000020405b40000"

const val TCP_SYN_ACK =
    "52540012345652550a0002020800" +
    "4500002c00010000400662bb0a0002020a00020f" +
    "0fa004006e6f73216b6139726012ffffe6010000020405b40000"

const val TCP_HANDSHAKE_ACK =
    "52550a0002025254001234560800" +
    "4500002800020000400662be0a00020f0a000202" +
    "04000fa06b6139726e6f73225010fffffdbe0000000000000000"

const val TCP_GUEST_DATA =
    "52550a0002025254001234560800" +
    "4500002d00030000400662b80a00020f0a000202" +
    "04000fa06b6139726e6f73225018ffff37df00006b6139712100"

const val TCP_GATEWAY_ACK =
    "52540012345652550a0002020800" +
    "4500002800020000400662be0a0002020a00020f" +
    "0fa004006e6f73226b6139775010fffafdbe0000000000000000"

const val TCP_GATEWAY_DATA =
    "52540012345652550a0002020800" +
    "4500002d00030000400662b80a0002020a00020f" +
    "0fa004006e6f73226b6139775018fffafb2000006e6f73212100"

const val TCP_GUEST_ACK =
    "52550a0002025254001234560800" +
    "4500002800040000400662bc0a00020f0a000202" +
    "04000fa06b6139776e6f73275010fffafdb90000000000000000"

const val TCP_GUEST_FIN =
    "52550a0002025254001234560800" +
    "4500002800050000400662bb0a00020f0a000202" +
    "04000fa06b6139776e6f73275011fffafdb80000000000000000"

const val TCP_GATEWAY_FIN_ACK =
    "52540012345652550a0002020800" +
    "4500002800040000400662bc0a0002020a00020f" +
    "0fa004006e6f73276b6139785010fff9fdb90000000000000000"

const val TCP_GATEWAY_FIN =
    "52540012345652550a0002020800" +
    "4500002800050000400662bb0a0002020a00020f" +
    "0fa004006e6f73276b6139785011fff9fdb80000000000000000"

const val TCP_GUEST_LAST_ACK =
    "52550a0002025254001234560800" +
    "4500002800060000400662ba0a00020f0a000202" +
    "04000fa06b6139786e6f73285010fff9fdb80000000000000000"

/* RFC 9293 3.10.7.1: segments from the gateway's port 6000 to the guest's 5000, which nobody holds, and the answers. */

const val TCP_RST_IN =
    "52540012345652550a0002020800" +
    "4500002801010000400661bf0a0002020a00020f" +
    "1770138811223344000000005004000028720000000000000000"

const val TCP_SYN_IN =
    "52540012345652550a0002020800" +
    "4500002801020000400661be0a0002020a00020f" +
    "1770138801020304000000005002200048d40000000000000000"

/** <SEQ=0><ACK=SEG.SEQ+SEG.LEN><CTL=RST,ACK> to [TCP_SYN_IN]: the guest's first datagram. */
const val TCP_RST_ACK_OUT =
    "52550a0002025254001234560800" +
    "4500002800010000400662bf0a00020f0a000202" +
    "1388177000000000010203055014000068c10000000000000000"

const val TCP_ACK_IN =
    "52540012345652550a0002020800" +
    "4500002b01030000400661ba0a0002020a00020f" +
    "177013880a0b0c0d5566778850182000a5570000616263000000"

/** <SEQ=SEG.ACK><CTL=RST> to [TCP_ACK_IN]: the guest's second datagram. */
const val TCP_RST_OUT =
    "52550a0002025254001234560800" +
    "4500002800020000400662be0a00020f0a000202" +
    "138817705566778800000000500400009fe90000000000000000"

/**
 * A pair, the guest's station at end 0 and the gateway's at end 1, that records each frame an end sends as "end hex" in
 * [frames] and the virtual time it was sent in [times], and then has it arrive as [arrival] says.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.tcpWire(
    frames: MutableList<String>,
    times: MutableList<Long> = mutableListOf(),
    mtu: Int = 1500,
    arrival: (end: Int, frame: Series<Byte>) -> Series<Duration> = { _, _ -> s_[HOP] },
): LinkPair = LinkPair.open(this, GUEST_STATION j GATEWAY_STATION, mtu) { end, frame ->
    frames += "$end ${frame.hex}"
    times += currentTime
    arrival(end, frame)
}

/** A stack of one interface, en0, whose TCP begins every connection's sequence at [iss]. */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.tcpStack(link: Link, prefix: Prefix, iss: SequenceNumber): Nos =
    Nos.open(this, testTimeSource, s_["en0" j (link j prefix)], initialSequence = { iss })

/** The TCP segment a frame carries, or null when it carries none. */
fun segmentIn(frame: Series<Byte>): TcpSegment? {
    val ethernet = EthernetFrame(frame)
    if (ethernet.ethertype != EthernetFrame.IPV4) return null
    val datagram = Ipv4Datagram(ethernet.payload)
    return if (datagram.protocol == Ipv4Datagram.TCP) TcpSegment(datagram.payload) else null
}

/** The TCP segment a recorded frame carries, or null when it carries none. */
fun segmentOf(frame: String): TcpSegment? = segmentIn(hex(frame.substring(2)))

/** The end that sent a recorded frame. */
val String.end: Int get() = this[0] - '0'

/**
 * No segment on the pair carries more data than the MSS its receiver named in its SYN, or 536 when it named none
 * (RFC 9293 3.7.1).
 */
fun assertWithinMss(frames: List<String>) {
    val named = intArrayOf(536, 536)
    for (frame in frames) {
        val segment = segmentOf(frame) ?: continue
        if (segment.control and TcpSegment.SYN != 0) named[frame.end] = segment.maximumSegmentSize ?: 536
        val limit = named[1 - frame.end]
        assertTrue(segment.payload.size <= limit, "a segment of ${segment.payload.size} bytes to a peer whose MSS is $limit: $frame")
    }
}

/** [n] bytes, byte i being (7 i + [salt]) mod 251. */
fun pattern(n: Int, salt: Int = 0): Series<Byte> = n j { i: Int -> ((7L * i + salt) % 251).toInt().toByte() }

/** Everything [TcpConnection.received] gives until it ends, in one array. */
suspend fun TcpConnection.readAll(): ByteArray {
    val chunks = mutableListOf<Series<Byte>>()
    for (data in received) chunks += data
    return combine(chunks.toSeries()).toArray()
}

/** The segment an end sends, built by the code under test as the peer a test plays, in a frame for the other end's station. */
fun tcpFrame(
    sourceAddress: Series<Byte>, destinationAddress: Series<Byte>, sourcePort: Port, destinationPort: Port,
    seq: SequenceNumber, ack: SequenceNumber, control: Int, window: Int, data: Series<Byte> = emptySeries(), identification: Int = 0x0200,
    maximumSegmentSize: Int? = null,
): Series<Byte> {
    val toGuest = destinationAddress.hex == GUEST.hex
    return ethernetFrame(
        if (toGuest) GUEST_MAC else GATEWAY_MAC, if (toGuest) GATEWAY_MAC else GUEST_MAC, EthernetFrame.IPV4,
        ipv4Datagram(
            sourceAddress, destinationAddress, Ipv4Datagram.TCP, identification,
            tcpSegment(sourceAddress, destinationAddress, sourcePort, destinationPort, seq, ack, control, window, data, maximumSegmentSize),
        ),
    ).toArray().toSeries()
}
