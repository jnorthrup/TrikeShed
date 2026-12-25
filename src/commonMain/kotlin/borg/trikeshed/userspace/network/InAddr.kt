package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.ubifs.*

/**
 * An IPv4 address as the number its four octets spell, most significant first: BSD's in_addr_t read in network order.
 * A table is ordered by it and a prefix masks it; on the wire and in the grammar an address is its octets.
 */
typealias InAddr = Long

/** 255.255.255.255: every host on the link, never forwarded (RFC 1122 3.2.1.3). */
const val LIMITED_BROADCAST: InAddr = 0xffffffffL

/** The address whose octets these four are. */
val Series<Byte>.inAddr: InAddr get() = be32(0)

/** Whether this can be one host's address: not the unspecified, nor a multicast or a class E one, 255.255.255.255 among them (RFC 1122 3.2.1.3). A subnet's broadcast only its subnet tells. */
val InAddr.unicast: Boolean get() = this in 1L until 0xe0000000L

/** The address's four octets, most significant first. */
val InAddr.octets: Series<Byte> get() = 4 j { octet: Int -> (this ushr (24 - 8 * octet)).toByte() }

/**
 * A subnet is a prefix: the [bits] leading bits of [address], which this keeps, zeroing the rest. Each bit more halves
 * the addresses the prefix names, from every address at 0 bits to the one address at 32, so a subnet inside another is
 * a longer prefix whose first bits are the shorter one's.
 */
fun network(address: InAddr, bits: Int): InAddr = address and (LIMITED_BROADCAST shl (32 - bits)) and LIMITED_BROADCAST

/**
 * The address a subnet's every host takes: its prefix, and every bit after it set (RFC 922). A prefix of 31 or 32 bits
 * leaves no address to spare for one (RFC 3021), so there it is the limited broadcast.
 */
fun subnetBroadcast(address: InAddr, bits: Int): InAddr = if (bits > 30) LIMITED_BROADCAST else address or (LIMITED_BROADCAST ushr bits)
