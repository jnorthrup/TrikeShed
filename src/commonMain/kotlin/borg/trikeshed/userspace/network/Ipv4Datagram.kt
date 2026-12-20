package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.ubifs.*
import kotlin.jvm.JvmInline

/** An RFC 791 datagram, or a fragment of one. */
@JvmInline
value class Ipv4Datagram(val bytes: Series<Byte>) {
    companion object {
        /** A header without options: IHL 5. */
        const val HEADER_BYTES = 20
        const val ICMP = 1
        const val TCP = 6
        const val UDP = 17
        /** [flags] bit: this datagram may not be fragmented. */
        const val DONT_FRAGMENT = 2
        /** [flags] bit: this is not the datagram's last fragment. */
        const val MORE_FRAGMENTS = 1
    }

    val version: Int get() = bytes.u8(0) ushr 4
    /** The header's length in 32-bit words. */
    val ihl: Int get() = bytes.u8(0) and 0xf
    val headerBytes: Int get() = ihl * 4
    val typeOfService: Int get() = bytes.u8(1)
    /** Header and data, in bytes. */
    val totalLength: Int get() = bytes.be16(2)
    val identification: Int get() = bytes.be16(4)
    /** The three flag bits: reserved, [DONT_FRAGMENT], [MORE_FRAGMENTS]. */
    val flags: Int get() = bytes.u8(6) ushr 5
    /** Where this fragment's data lies in its datagram's, in units of 8 bytes. */
    val fragmentOffset: Int get() = bytes.be16(6) and 0x1fff
    val timeToLive: Int get() = bytes.u8(8)
    val protocol: Int get() = bytes.u8(9)
    val headerChecksum: Int get() = bytes.be16(10)
    val sourceAddress: Series<Byte> get() = bytes[12 until 16]
    val destinationAddress: Series<Byte> get() = bytes[16 until 20]
    val options: Series<Byte> get() = bytes[HEADER_BYTES until headerBytes]
    /** The header alone, options included: what an ICMP error quotes and what the checksum covers. */
    val header: Series<Byte> get() = bytes[0 until headerBytes]
    /** The data: what follows the header up to the total length, so bytes the link added after it are left out. */
    val payload: Series<Byte> get() = bytes[headerBytes until totalLength]

    /** Version 4, a whole header with a good checksum, and a total length that holds the header and has arrived. */
    val valid: Boolean
        get() = bytes.size >= HEADER_BYTES && version == 4 && ihl >= 5 && totalLength in headerBytes..bytes.size &&
            header.internetChecksum() == 0
}

/**
 * The datagram carrying [payload], or with [flags] and [fragmentOffset] one fragment of it: IHL 5 (options are never
 * sent), type of service 0 unless it is another's datagram passed on, which keeps its own. A payload that takes it
 * past what its 16-bit total length counts is refused.
 */
fun ipv4Datagram(
    sourceAddress: Series<Byte>, destinationAddress: Series<Byte>, protocol: Int, identification: Int, payload: Series<Byte>,
    flags: Int = 0, fragmentOffset: Int = 0, timeToLive: Int = 64, typeOfService: Int = 0,
): Series<Byte> {
    val totalLength = Ipv4Datagram.HEADER_BYTES + payload.size
    require(totalLength <= 0xffff) { "an IPv4 datagram of $totalLength bytes: its total length is 16 bits" }
    val summed = words16(5) { w ->
        when (w) {
            0 -> 0x4500 or typeOfService
            1 -> totalLength
            2 -> identification
            3 -> (flags shl 13) or fragmentOffset
            else -> (timeToLive shl 8) or protocol
        }
    }
    val headerChecksum by lazy { combine(summed, sourceAddress, destinationAddress).internetChecksum() }
    return combine(summed, words16(1) { headerChecksum }, sourceAddress, destinationAddress, payload)
}
