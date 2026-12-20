package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.ubifs.*
import kotlin.jvm.JvmInline

/** An RFC 826 packet resolving IPv4 addresses to Ethernet ones; the field names are the RFC's ar$ fields spelled out. */
@JvmInline
value class ArpPacket(val bytes: Series<Byte>) {
    companion object {
        const val BYTES = 28
        const val ETHERNET = 1
        const val REQUEST = 1
        const val REPLY = 2
    }

    val hardwareType: Int get() = bytes.be16(0)
    val protocolType: Int get() = bytes.be16(2)
    val hardwareLength: Int get() = bytes.u8(4)
    val protocolLength: Int get() = bytes.u8(5)
    val operation: Int get() = bytes.be16(6)
    val senderHardwareAddress: Series<Byte> get() = bytes[8 until 14]
    val senderProtocolAddress: Series<Byte> get() = bytes[14 until 18]
    val targetHardwareAddress: Series<Byte> get() = bytes[18 until 24]
    val targetProtocolAddress: Series<Byte> get() = bytes[24 until 28]

    /** Ethernet and IPv4, whole: the only packet whose addresses lie where this view reads them. */
    val valid: Boolean
        get() = bytes.size >= BYTES && hardwareType == ETHERNET && protocolType == EthernetFrame.IPV4 &&
            hardwareLength == 6 && protocolLength == 4
}

fun arpPacket(
    operation: Int,
    senderHardwareAddress: Series<Byte>, senderProtocolAddress: Series<Byte>,
    targetHardwareAddress: Series<Byte>, targetProtocolAddress: Series<Byte>,
): Series<Byte> = combine(
    words16(4) { w ->
        when (w) {
            0 -> ArpPacket.ETHERNET
            1 -> EthernetFrame.IPV4
            2 -> 0x0604
            else -> operation
        }
    },
    senderHardwareAddress, senderProtocolAddress, targetHardwareAddress, targetProtocolAddress,
)
