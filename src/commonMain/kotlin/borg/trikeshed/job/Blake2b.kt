package borg.trikeshed.job

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.platform.spi.*

/** RFC 7693 2.7 SIGMA, the message word schedule of the ten distinct rounds. */
val BLAKE2B_SIGMA = _a[
    _a[0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15],
    _a[14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3],
    _a[11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4],
    _a[7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8],
    _a[9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13],
    _a[2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9],
    _a[12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11],
    _a[13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10],
    _a[6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5],
    _a[10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0],
]

/** RFC 7693 2.6 initialization vector: the SHA-512 IV. */
val BLAKE2B_IV = _a[
    0x6a09e667f3bcc908uL.toLong(), 0xbb67ae8584caa73buL.toLong(), 0x3c6ef372fe94f82buL.toLong(), 0xa54ff53a5f1d36f1uL.toLong(),
    0x510e527fade682d1uL.toLong(), 0x9b05688c2b3e6c1fuL.toLong(), 0x1f83d9abfb41bd6buL.toLong(), 0x5be0cd19137e2179uL.toLong(),
]

/** Incremental unkeyed BLAKE2b (RFC 7693) with a digest of 1 to 64 bytes. */
class Blake2b(val size: Int = 64) {
    val h = LongArray(8)
    val block = ByteArray(128)
    val v = LongArray(16)
    val m = LongArray(16)
    var filled = 0
    var counter = 0L

    init {
        require(size in 1..64) { "BLAKE2b digest size $size" }
        reset()
    }

    fun reset() {
        BLAKE2B_IV.copyInto(h)
        h[0] = h[0] xor (0x01010000L or size.toLong())
        filled = 0
        counter = 0
    }

    fun copy(): Blake2b = Blake2b(size).also {
        h.copyInto(it.h)
        block.copyInto(it.block)
        it.filled = filled
        it.counter = counter
    }

    /** The last block is held back until more input or [digest] shows it is the last. */
    fun update(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size - offset): Blake2b {
        var at = offset
        val end = offset + count
        while (at < end) {
            if (filled == 128) {
                counter += 128
                compress(false)
                filled = 0
            }
            val take = minOf(128 - filled, end - at)
            bytes.copyInto(block, filled, at, at + take)
            filled += take
            at += take
        }
        return this
    }

    /** The digest of everything updated so far; the instance is spent until [reset]. */
    fun digest(): ByteArray {
        counter += filled
        block.fill(0, filled, 128)
        compress(true)
        return ByteArray(size) { (h[it ushr 3] ushr (8 * (it and 7))).toByte() }
    }

    fun mix(a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
        v[a] = v[a] + v[b] + x
        v[d] = (v[d] xor v[a]).rotateRight(32)
        v[c] = v[c] + v[d]
        v[b] = (v[b] xor v[c]).rotateRight(24)
        v[a] = v[a] + v[b] + y
        v[d] = (v[d] xor v[a]).rotateRight(16)
        v[c] = v[c] + v[d]
        v[b] = (v[b] xor v[c]).rotateRight(63)
    }

    /** RFC 7693 3.2 F: twelve rounds over the block under the byte counter; the final block inverts v[14]. */
    fun compress(last: Boolean) {
        for (i in 0..15) m[i] = block.littleEndianGetLongAt(8 * i)
        h.copyInto(v)
        BLAKE2B_IV.copyInto(v, 8)
        v[12] = v[12] xor counter
        if (last) v[14] = v[14].inv()
        for (round in 0 until 12) {
            val s = BLAKE2B_SIGMA[round % 10]
            mix(0, 4, 8, 12, m[s[0]], m[s[1]])
            mix(1, 5, 9, 13, m[s[2]], m[s[3]])
            mix(2, 6, 10, 14, m[s[4]], m[s[5]])
            mix(3, 7, 11, 15, m[s[6]], m[s[7]])
            mix(0, 5, 10, 15, m[s[8]], m[s[9]])
            mix(1, 6, 11, 12, m[s[10]], m[s[11]])
            mix(2, 7, 8, 13, m[s[12]], m[s[13]])
            mix(3, 4, 9, 14, m[s[14]], m[s[15]])
        }
        for (i in 0..7) h[i] = h[i] xor v[i] xor v[i + 8]
    }
}
