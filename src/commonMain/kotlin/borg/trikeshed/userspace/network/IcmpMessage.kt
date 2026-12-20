package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.ubifs.*
import kotlin.jvm.JvmInline

/**
 * An RFC 792 message. The four bytes after the checksum are an echo's identifier and sequence number; an error leaves
 * them unused, zero, and its payload is the offending datagram's header and first 8 bytes of data.
 */
@JvmInline
value class IcmpMessage(val bytes: Series<Byte>) {
    companion object {
        const val HEADER_BYTES = 8
        const val ECHO_REPLY = 0
        const val DESTINATION_UNREACHABLE = 3
        const val ECHO = 8
        const val TIME_EXCEEDED = 11
        /** [DESTINATION_UNREACHABLE] code. */
        const val PROTOCOL_UNREACHABLE = 2
        /** [DESTINATION_UNREACHABLE] code. */
        const val PORT_UNREACHABLE = 3
        /** [TIME_EXCEEDED] code: time to live exceeded in transit. */
        const val TIME_TO_LIVE_EXCEEDED = 0
        /** [TIME_EXCEEDED] code: fragment reassembly time exceeded. */
        const val REASSEMBLY_TIME_EXCEEDED = 1
    }

    val type: Int get() = bytes.u8(0)
    /**
     * Whether the type is one of RFC 1122 3.2.2's errors: destination unreachable (3), source quench (4), redirect (5),
     * time exceeded (11), parameter problem (12). No error is ever sent about one of these.
     */
    val error: Boolean get() = type.let { it in 3..5 || it == TIME_EXCEEDED || it == 12 }
    val code: Int get() = bytes.u8(1)
    val checksum: Int get() = bytes.be16(2)
    val identifier: Int get() = bytes.be16(4)
    val sequenceNumber: Int get() = bytes.be16(6)
    val payload: Series<Byte> get() = bytes[HEADER_BYTES until bytes.size]

    /** A whole header and a good checksum over the message; its length is the datagram's to say. */
    val valid: Boolean get() = bytes.size >= HEADER_BYTES && bytes.internetChecksum() == 0
}

fun icmpMessage(type: Int, code: Int, identifier: Int, sequenceNumber: Int, payload: Series<Byte>): Series<Byte> {
    val echo = words16(2) { w -> if (w == 0) identifier else sequenceNumber }
    val checksum by lazy { combine(words16(1) { (type shl 8) or code }, echo, payload).internetChecksum() }
    return combine(words16(2) { w -> if (w == 0) (type shl 8) or code else checksum }, echo, payload)
}
