package borg.trikeshed.charstr

/**
 * XXH3-64 with seed 0 and the default secret, the hash [CharStrCached] names for equality ("canonical NFC witness + XXH3 hash"). Written from
 * xxhash.h 0.8.4 and checked against its output (`xxhsum -H3`) in `Xxh3Test`, one value per path of `XXH3_64bits`. Arithmetic wraps as the C
 * code's does; the product of two 64-bit words is folded from 32-bit halves, since common code has no 128-bit type.
 */
internal object Xxh3 {
    private const val PRIME32_1 = 0x9E3779B1L
    private const val PRIME32_2 = 0x85EBCA77L
    private const val PRIME32_3 = 0xC2B2AE3DL
    private const val PRIME64_1 = -0x61c8864e7a143579L // 0x9E3779B185EBCA87
    private const val PRIME64_2 = -0x3d4d51c2d82b14b1L // 0xC2B2AE3D27D4EB4F
    private const val PRIME64_3 = 0x165667B19E3779F9L
    private const val PRIME64_4 = -0x7a1435883d4d519dL // 0x85EBCA77C2B2AE63
    private const val PRIME64_5 = 0x27D4EB2F165667C5L
    private const val PRIME_MX1 = 0x165667919E3779F9L
    private const val PRIME_MX2 = -0x604de39ae16720dbL // 0x9FB21C651E98DF25

    private const val STRIPE = 64
    private const val SECRET_MIN = 136 // XXH3_SECRET_SIZE_MIN, where the 129 to 240 path ends its last mix
    private const val LAST_OFFSET = 17
    private const val START_OFFSET = 3
    private const val LAST_ACC_START = 7
    private const val MERGE_ACCS_START = 11

    private val secret: ByteArray = intArrayOf(
        0xb8, 0xfe, 0x6c, 0x39, 0x23, 0xa4, 0x4b, 0xbe, 0x7c, 0x01, 0x81, 0x2c, 0xf7, 0x21, 0xad, 0x1c,
        0xde, 0xd4, 0x6d, 0xe9, 0x83, 0x90, 0x97, 0xdb, 0x72, 0x40, 0xa4, 0xa4, 0xb7, 0xb3, 0x67, 0x1f,
        0xcb, 0x79, 0xe6, 0x4e, 0xcc, 0xc0, 0xe5, 0x78, 0x82, 0x5a, 0xd0, 0x7d, 0xcc, 0xff, 0x72, 0x21,
        0xb8, 0x08, 0x46, 0x74, 0xf7, 0x43, 0x24, 0x8e, 0xe0, 0x35, 0x90, 0xe6, 0x81, 0x3a, 0x26, 0x4c,
        0x3c, 0x28, 0x52, 0xbb, 0x91, 0xc3, 0x00, 0xcb, 0x88, 0xd0, 0x65, 0x8b, 0x1b, 0x53, 0x2e, 0xa3,
        0x71, 0x64, 0x48, 0x97, 0xa2, 0x0d, 0xf9, 0x4e, 0x38, 0x19, 0xef, 0x46, 0xa9, 0xde, 0xac, 0xd8,
        0xa8, 0xfa, 0x76, 0x3f, 0xe3, 0x9c, 0x34, 0x3f, 0xf9, 0xdc, 0xbb, 0xc7, 0xc7, 0x0b, 0x4f, 0x1d,
        0x8a, 0x51, 0xe0, 0x4b, 0xcd, 0xb4, 0x59, 0x31, 0xc8, 0x9f, 0x7e, 0xc9, 0xd9, 0x78, 0x73, 0x64,
        0xea, 0xc5, 0xac, 0x83, 0x34, 0xd3, 0xeb, 0xc3, 0xc5, 0x81, 0xa0, 0xff, 0xfa, 0x13, 0x63, 0xeb,
        0x17, 0x0d, 0xdd, 0x51, 0xb7, 0xf0, 0xda, 0x49, 0xd3, 0x16, 0x55, 0x26, 0x29, 0xd4, 0x68, 0x9e,
        0x2b, 0x16, 0xbe, 0x58, 0x7d, 0x47, 0xa1, 0xfc, 0x8f, 0xf8, 0xb8, 0xd1, 0x7a, 0xd0, 0x31, 0xce,
        0x45, 0xcb, 0x3a, 0x8f, 0x95, 0x16, 0x04, 0x28, 0xaf, 0xd7, 0xfb, 0xca, 0xbb, 0x4b, 0x40, 0x7e,
    ).let { words -> ByteArray(words.size) { words[it].toByte() } }

    private fun le32(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xFF) or ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or ((bytes[at + 3].toLong() and 0xFF) shl 24)

    private fun le64(bytes: ByteArray, at: Int): Long = le32(bytes, at) or (le32(bytes, at + 4) shl 32)

    private fun swap64(word: Long): Long {
        var rest = word
        var swapped = 0L
        repeat(8) { swapped = (swapped shl 8) or (rest and 0xFF); rest = rest ushr 8 }
        return swapped
    }

    private fun xorshift(word: Long, shift: Int): Long = word xor (word ushr shift)

    /** The two halves of the unsigned 128-bit product of [lhs] and [rhs], xored. */
    private fun mulFold(lhs: Long, rhs: Long): Long {
        val lowLow = (lhs and 0xFFFFFFFFL) * (rhs and 0xFFFFFFFFL)
        val highLow = (lhs ushr 32) * (rhs and 0xFFFFFFFFL)
        val lowHigh = (lhs and 0xFFFFFFFFL) * (rhs ushr 32)
        val highHigh = (lhs ushr 32) * (rhs ushr 32)
        val cross = (lowLow ushr 32) + (highLow and 0xFFFFFFFFL) + lowHigh
        val upper = (highLow ushr 32) + (cross ushr 32) + highHigh
        val lower = (cross shl 32) or (lowLow and 0xFFFFFFFFL)
        return lower xor upper
    }

    private fun avalanche(word: Long): Long = xorshift(xorshift(word, 37) * PRIME_MX1, 32)

    private fun avalanche64(word: Long): Long {
        var h = word
        h = (h xor (h ushr 33)) * PRIME64_2
        h = (h xor (h ushr 29)) * PRIME64_3
        return h xor (h ushr 32)
    }

    private fun rrmxmx(word: Long, length: Long): Long {
        var h = word xor (word.rotateLeft(49) xor word.rotateLeft(24))
        h *= PRIME_MX2
        h = h xor ((h ushr 35) + length)
        h *= PRIME_MX2
        return xorshift(h, 28)
    }

    private fun mix16(input: ByteArray, at: Int, secretAt: Int): Long =
        mulFold(le64(input, at) xor le64(secret, secretAt), le64(input, at + 8) xor le64(secret, secretAt + 8))

    fun hash64(input: ByteArray): Long {
        val length = input.size
        return when {
            length <= 16 -> upTo16(input, length)
            length <= 128 -> upTo128(input, length)
            length <= 240 -> upTo240(input, length)
            else -> beyond240(input, length)
        }
    }

    private fun upTo16(input: ByteArray, length: Int): Long = when {
        length > 8 -> {
            val low = le64(input, 0) xor (le64(secret, 24) xor le64(secret, 32))
            val high = le64(input, length - 8) xor (le64(secret, 40) xor le64(secret, 48))
            avalanche(length.toLong() + swap64(low) + high + mulFold(low, high))
        }
        length >= 4 -> {
            val head = le32(input, 0)
            val tail = le32(input, length - 4)
            rrmxmx(((head shl 32) + tail) xor (le64(secret, 8) xor le64(secret, 16)), length.toLong())
        }
        length > 0 -> {
            val first = input[0].toLong() and 0xFF
            val middle = input[length shr 1].toLong() and 0xFF
            val last = input[length - 1].toLong() and 0xFF
            val combined = (first shl 16) or (middle shl 24) or last or (length.toLong() shl 8)
            avalanche64(combined xor (le32(secret, 0) xor le32(secret, 4)))
        }
        else -> avalanche64(le64(secret, 56) xor le64(secret, 64))
    }

    private fun upTo128(input: ByteArray, length: Int): Long {
        var acc = length.toLong() * PRIME64_1
        if (length > 32) {
            if (length > 64) {
                if (length > 96) {
                    acc += mix16(input, 48, 96)
                    acc += mix16(input, length - 64, 112)
                }
                acc += mix16(input, 32, 64)
                acc += mix16(input, length - 48, 80)
            }
            acc += mix16(input, 16, 32)
            acc += mix16(input, length - 32, 48)
        }
        acc += mix16(input, 0, 0)
        acc += mix16(input, length - 16, 16)
        return avalanche(acc)
    }

    private fun upTo240(input: ByteArray, length: Int): Long {
        var acc = length.toLong() * PRIME64_1
        for (i in 0 until 8) acc += mix16(input, 16 * i, 16 * i)
        var end = mix16(input, length - 16, SECRET_MIN - LAST_OFFSET)
        acc = avalanche(acc)
        for (i in 8 until length / 16) end += mix16(input, 16 * i, 16 * (i - 8) + START_OFFSET)
        return avalanche(acc + end)
    }

    private fun beyond240(input: ByteArray, length: Int): Long {
        val acc = longArrayOf(PRIME32_3, PRIME64_1, PRIME64_2, PRIME64_3, PRIME64_4, PRIME32_2, PRIME64_5, PRIME32_1)
        val stripesPerBlock = (secret.size - STRIPE) / 8
        val blockLength = STRIPE * stripesPerBlock
        val blocks = (length - 1) / blockLength
        for (block in 0 until blocks) {
            for (stripe in 0 until stripesPerBlock) accumulate(acc, input, block * blockLength + stripe * STRIPE, stripe * 8)
            scramble(acc, secret.size - STRIPE)
        }
        val stripes = ((length - 1) - blockLength * blocks) / STRIPE
        for (stripe in 0 until stripes) accumulate(acc, input, blocks * blockLength + stripe * STRIPE, stripe * 8)
        accumulate(acc, input, length - STRIPE, secret.size - STRIPE - LAST_ACC_START)
        var merged = length.toLong() * PRIME64_1
        for (pair in 0 until 4) {
            val at = MERGE_ACCS_START + 16 * pair
            merged += mulFold(acc[2 * pair] xor le64(secret, at), acc[2 * pair + 1] xor le64(secret, at + 8))
        }
        return avalanche(merged)
    }

    private fun accumulate(acc: LongArray, input: ByteArray, at: Int, secretAt: Int) {
        for (lane in 0 until 8) {
            val data = le64(input, at + lane * 8)
            val keyed = data xor le64(secret, secretAt + lane * 8)
            acc[lane xor 1] += data
            acc[lane] += (keyed and 0xFFFFFFFFL) * (keyed ushr 32)
        }
    }

    private fun scramble(acc: LongArray, secretAt: Int) {
        for (lane in 0 until 8) acc[lane] = (xorshift(acc[lane], 47) xor le64(secret, secretAt + lane * 8)) * PRIME32_1
    }
}
