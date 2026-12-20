package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.ubifs.*
import kotlin.jvm.JvmInline

/** An Ethernet II frame as a link hands it up: no preamble, no frame check sequence. */
@JvmInline
value class EthernetFrame(val bytes: Series<Byte>) {
    companion object {
        const val HEADER_BYTES = 14
        /** IEEE 802.3's minFrameSize, 64, less the frame check sequence. */
        const val MINIMUM_BYTES = 60
        const val IPV4 = 0x0800
        const val ARP = 0x0806
        /** The address every station on the link takes: ff:ff:ff:ff:ff:ff. */
        val BROADCAST: Series<Byte> = 6 j { _: Int -> (-1).toByte() }
    }

    val valid: Boolean get() = bytes.size >= HEADER_BYTES
    val destination: Series<Byte> get() = bytes[0 until 6]
    /** Whether the destination is [address], octet for octet. */
    fun addressedTo(address: Series<Byte>): Boolean {
        for (octet in 0 until 6) if (bytes[octet] != address[octet]) return false
        return true
    }
    val source: Series<Byte> get() = bytes[6 until 12]
    val ethertype: Int get() = bytes.be16(12)
    /** What follows the header, a short frame's padding included: the payload's own length says where it ends. */
    val payload: Series<Byte> get() = bytes[HEADER_BYTES until bytes.size]
}

/** The frame carrying [payload], padded with zeros to [EthernetFrame.MINIMUM_BYTES]. */
fun ethernetFrame(destination: Series<Byte>, source: Series<Byte>, ethertype: Int, payload: Series<Byte>): Series<Byte> = combine(
    destination, source, words16(1) { ethertype }, payload,
    maxOf(0, EthernetFrame.MINIMUM_BYTES - EthernetFrame.HEADER_BYTES - payload.size) j { _: Int -> 0.toByte() },
)
