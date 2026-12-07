package borg.trikeshed.torrent

/**
 * Pure Kotlin implementation of SHA-1 (FIPS 180-1).
 */
internal object Sha1 {
    fun digest(bytes: ByteArray): ByteArray = Sha1Stream().update(bytes).digest()

    /** One 64-byte block from [offset] folded into [h]; [w] is the message schedule. */
    fun compress(h: IntArray, w: IntArray, block: ByteArray, offset: Int) {
        for (j in 0..15) {
            val i = offset + j * 4
            w[j] = ((block[i].toInt() and 0xFF) shl 24) or ((block[i + 1].toInt() and 0xFF) shl 16) or
                ((block[i + 2].toInt() and 0xFF) shl 8) or (block[i + 3].toInt() and 0xFF)
        }
        for (j in 16..79) w[j] = (w[j - 3] xor w[j - 8] xor w[j - 14] xor w[j - 16]).rotateLeft(1)
        var a = h[0]
        var b = h[1]
        var c = h[2]
        var d = h[3]
        var e = h[4]
        for (j in 0..79) {
            val f: Int
            val k: Int
            when (j) {
                in 0..19 -> { f = (b and c) or (b.inv() and d); k = 0x5A827999 }
                in 20..39 -> { f = b xor c xor d; k = 0x6ED9EBA1 }
                in 40..59 -> { f = (b and c) or (b and d) or (c and d); k = -0x70E44324 } // 0x8F1BBCDC
                else -> { f = b xor c xor d; k = -0x359D3E2A } // 0xCA62C1D6
            }
            val temp = a.rotateLeft(5) + f + e + k + w[j]
            e = d
            d = c
            c = b.rotateLeft(30)
            b = a
            a = temp
        }
        h[0] += a
        h[1] += b
        h[2] += c
        h[3] += d
        h[4] += e
    }

    fun Int.rotateLeft(bits: Int): Int = (this shl bits) or (this ushr (32 - bits))
}

/** SHA-1 over bytes given in pieces, as [borg.trikeshed.job.Sha256] is for SHA-256. */
internal class Sha1Stream {
    val h = intArrayOf(0x67452301, -0x10325477, -0x67452302, 0x10325476, -0x3C2D1E10)
    val w = IntArray(80)
    val block = ByteArray(64)
    var filled = 0
    var length = 0L

    fun update(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size - offset): Sha1Stream {
        var at = offset
        val end = offset + count
        length += count
        if (filled > 0) {
            val take = minOf(64 - filled, end - at)
            bytes.copyInto(block, filled, at, at + take)
            filled += take
            at += take
            if (filled < 64) return this
            Sha1.compress(h, w, block, 0)
            filled = 0
        }
        while (end - at >= 64) {
            Sha1.compress(h, w, bytes, at)
            at += 64
        }
        bytes.copyInto(block, 0, at, end)
        filled = end - at
        return this
    }

    /** The digest of everything updated so far; the instance is spent afterwards. */
    fun digest(): ByteArray {
        val bits = length * 8
        block[filled++] = 0x80.toByte()
        if (filled > 56) {
            block.fill(0, filled, 64)
            Sha1.compress(h, w, block, 0)
            filled = 0
        }
        block.fill(0, filled, 56)
        for (i in 0 until 8) block[56 + i] = (bits ushr (56 - 8 * i)).toByte()
        Sha1.compress(h, w, block, 0)
        return ByteArray(20) { i -> (h[i / 4] ushr (24 - (i % 4) * 8)).toByte() }
    }
}
