package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.ubifs.*
import borg.trikeshed.userspace.nio.channels.*
import kotlin.jvm.JvmInline

/** An RFC 768 datagram. */
@JvmInline
value class UdpDatagram(val bytes: Series<Byte>) {
    companion object {
        const val HEADER_BYTES = 8
    }

    val sourcePort: Port get() = bytes.be16(0)
    val destinationPort: Port get() = bytes.be16(2)
    /** Header and data, in bytes. */
    val length: Int get() = bytes.be16(4)
    /** 0 when the sender computed none. */
    val checksum: Int get() = bytes.be16(6)
    val payload: Series<Byte> get() = bytes[HEADER_BYTES until length]

    /**
     * A whole header, a length that holds it and has arrived, and a checksum that is absent or good over the
     * pseudo-header of the datagram's two addresses.
     */
    fun valid(sourceAddress: Series<Byte>, destinationAddress: Series<Byte>): Boolean =
        bytes.size >= HEADER_BYTES && length in HEADER_BYTES..bytes.size && (checksum == 0 ||
            combine(pseudoHeader(sourceAddress, destinationAddress, Ipv4Datagram.UDP, length), bytes[0 until length]).internetChecksum() == 0)
}

/**
 * The datagram carrying [payload], checksummed; a checksum that computes to 0 is sent as 0xffff, 0 meaning none. A
 * payload that takes the datagram past what its 16-bit length counts is refused.
 */
fun udpDatagram(
    sourceAddress: Series<Byte>, destinationAddress: Series<Byte>, sourcePort: Port, destinationPort: Port, payload: Series<Byte>,
): Series<Byte> {
    val length = UdpDatagram.HEADER_BYTES + payload.size
    require(length <= 0xffff) { "a UDP datagram of $length bytes: its length is 16 bits" }
    val summed = words16(3) { w ->
        when (w) {
            0 -> sourcePort
            1 -> destinationPort
            else -> length
        }
    }
    val checksum by lazy {
        val computed = combine(pseudoHeader(sourceAddress, destinationAddress, Ipv4Datagram.UDP, length), summed, payload).internetChecksum()
        if (computed == 0) 0xffff else computed
    }
    return combine(summed, words16(1) { checksum }, payload)
}
