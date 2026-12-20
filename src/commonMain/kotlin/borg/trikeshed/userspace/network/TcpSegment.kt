package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.ubifs.*
import borg.trikeshed.userspace.nio.channels.*
import kotlin.jvm.JvmInline

/** RFC 9293 3.4: a place in a connection's byte stream, 32 bits, compared modulo 2^32. */
typealias SequenceNumber = Int

/** An RFC 9293 segment. */
@JvmInline
value class TcpSegment(val bytes: Series<Byte>) {
    companion object {
        /** A header without options: data offset 5. */
        const val HEADER_BYTES = 20
        const val FIN = 0x01
        const val SYN = 0x02
        const val RST = 0x04
        const val PSH = 0x08
        const val ACK = 0x10
        const val URG = 0x20
        /** Option kinds (RFC 9293 3.2): the two of one byte, and the one this stack reads and writes. */
        const val END_OF_OPTION_LIST = 0
        const val NO_OPERATION = 1
        const val MAXIMUM_SEGMENT_SIZE = 2
    }

    val sourcePort: Port get() = bytes.be16(0)
    val destinationPort: Port get() = bytes.be16(2)
    val sequenceNumber: SequenceNumber get() = bytes.be32(4).toInt()
    val acknowledgmentNumber: SequenceNumber get() = bytes.be32(8).toInt()
    /** The header's length in 32-bit words. */
    val dataOffset: Int get() = bytes.u8(12) ushr 4
    val headerBytes: Int get() = dataOffset * 4
    /** The control bits: [FIN], [SYN], [RST], [PSH], [ACK], [URG], and above them ECE and CWR. */
    val control: Int get() = bytes.u8(13)
    val window: Int get() = bytes.be16(14)
    val checksum: Int get() = bytes.be16(16)
    val urgentPointer: Int get() = bytes.be16(18)
    val options: Series<Byte> get() = bytes[HEADER_BYTES until headerBytes]
    val payload: Series<Byte> get() = bytes[headerBytes until bytes.size]

    /**
     * The maximum segment size option's value, or null when the options hold none. An option of another kind is
     * stepped over by its length; an option whose length is under 2 or runs past the options ends the walk.
     */
    val maximumSegmentSize: Int?
        get() {
            val option = ByteSeries(options)
            while (option.hasRemaining) when (val kind = option.get.toInt() and 0xff) {
                END_OF_OPTION_LIST -> return null
                NO_OPERATION -> {}
                else -> {
                    if (!option.hasRemaining) return null
                    val length = option.get.toInt() and 0xff
                    if (length < 2 || length - 2 > option.rem) return null
                    if (kind == MAXIMUM_SEGMENT_SIZE && length == 4) return option.be16(option.pos)
                    option.pos += length - 2
                }
            }
            return null
        }

    /**
     * A whole header with its options, and a good checksum over the pseudo-header of the datagram's two addresses and
     * every byte of the segment; its length is the datagram's to say.
     */
    fun valid(sourceAddress: Series<Byte>, destinationAddress: Series<Byte>): Boolean =
        bytes.size >= HEADER_BYTES && headerBytes in HEADER_BYTES..bytes.size &&
            combine(pseudoHeader(sourceAddress, destinationAddress, Ipv4Datagram.TCP, bytes.size), bytes).internetChecksum() == 0
}

/** The segment carrying [payload]; its one option, when [maximumSegmentSize] is given, is that. The urgent pointer is 0. */
fun tcpSegment(
    sourceAddress: Series<Byte>, destinationAddress: Series<Byte>, sourcePort: Port, destinationPort: Port,
    sequenceNumber: SequenceNumber, acknowledgmentNumber: SequenceNumber, control: Int, window: Int, payload: Series<Byte>,
    maximumSegmentSize: Int? = null,
): Series<Byte> {
    val options: Series<Byte> =
        if (maximumSegmentSize == null) emptySeries() else words16(2) { w -> if (w == 0) 0x0204 else maximumSegmentSize }
    val headerBytes = TcpSegment.HEADER_BYTES + options.size
    val summed = words16(8) { w ->
        when (w) {
            0 -> sourcePort
            1 -> destinationPort
            2 -> sequenceNumber ushr 16
            3 -> sequenceNumber and 0xffff
            4 -> acknowledgmentNumber ushr 16
            5 -> acknowledgmentNumber and 0xffff
            6 -> (headerBytes / 4 shl 12) or control
            else -> window
        }
    }
    val checksum by lazy {
        combine(pseudoHeader(sourceAddress, destinationAddress, Ipv4Datagram.TCP, headerBytes + payload.size), summed, options, payload)
            .internetChecksum()
    }
    return combine(summed, words16(2) { w -> if (w == 0) checksum else 0 }, options, payload)
}
