package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.ubifs.*

/*
 * The Internet's headers on the wire. Every number is big-endian. A header is a view: a value class over the bytes it
 * lies in, each field read where it is, each address and the payload a slice of those bytes, nothing copied. A view is
 * made over any bytes at all; its `valid` test (lengths, version, checksum) is what makes a field safe to read. A
 * header to send is a lazy Series: its bytes are computed, and its payload's read, when the Series is, so the one copy
 * is the link's. Its checksum is summed once, at the first read of it, and kept, so whoever built it writes its payload
 * no more after that: read again over other bytes, it sends them under the old sum. An address is its octets, most
 * significant first.
 */

/**
 * RFC 1071: the complement of the ones-complement sum of the 16-bit words of these bytes, an odd last byte padded with
 * a zero on its right, the carries folded back in. Bytes that carry their own good checksum read 0.
 */
fun Series<Byte>.internetChecksum(): Int {
    var sum = 0L
    for (at in 0 until size - 1 step 2) sum += be16(at)
    if (size and 1 != 0) sum += u8(size - 1) shl 8
    while (sum ushr 16 != 0L) sum = (sum and 0xffff) + (sum ushr 16)
    return sum.toInt().inv() and 0xffff
}

/** [n] 16-bit words as their 2n bytes; [word] is asked for word w each time one of its two bytes is read. */
inline fun words16(n: Int, crossinline word: (Int) -> Int): Series<Byte> =
    2 * n j { i: Int -> (word(i ushr 1) ushr (8 - 8 * (i and 1))).toByte() }

/**
 * The pseudo-header UDP (RFC 768) and TCP (RFC 9293 3.1) sum ahead of their own bytes and never send: source address,
 * destination address, zero, protocol, and the [length] of the header and data that follow.
 */
fun pseudoHeader(sourceAddress: Series<Byte>, destinationAddress: Series<Byte>, protocol: Int, length: Int): Series<Byte> =
    combine(sourceAddress, destinationAddress, words16(2) { w -> if (w == 0) protocol else length })
