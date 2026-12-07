@file:OptIn(ExperimentalUnsignedTypes::class)

package borg.trikeshed.num

import borg.trikeshed.lib.CZero.nz
import borg.trikeshed.lib.CZero.z
import borg.trikeshed.lib.Series
import borg.trikeshed.lib.emptySeries
import borg.trikeshed.lib.get
import borg.trikeshed.lib.size
import borg.trikeshed.lib.toSeries
import borg.trikeshed.lib.α
import kotlin.math.absoluteValue
import kotlin.math.max


/**
 * A signed integer of any size, made immutable by series. The magnitude is base 2^32, **least significant limb first** (index 0 is the
 * low 32 bits), with no high limb of zero; zero has no sign and no limb. `shr` and the bitwise operations act on the magnitude and keep
 * the sign, so they are the integer operations on non-negative values.
 */
class BigInt internal constructor(internal val sign: Boolean?, internal val magnitude: Series<UInt>) : Number(),
    Comparable<BigInt> {


    // Constructor from Long
    constructor(value: Long) : this(
        sign = if (value.z) null else value > 0,
        magnitude = if (value.z) emptySeries() else {
            value.absoluteValue.let { absValue ->
                val low = (absValue and 0xFFFF_FFFFL).toUInt() // Lower 32 bits
                val high = ((absValue ushr 32) and 0xFFFF_FFFFL).toUInt() // Upper 32 bits
                if (high.nz) uintArrayOf(low, high) else uintArrayOf(low)
            }.toSeries()
        }
    )

    private constructor(
        value: ULong,
        /**This parameter is not used within the constructor but
         *  ensures that the method signatures for ULong and Long
         *  constructors do not clash when compiled in Java.*/
        javaCannotCompileULongAndLongMethodsThatConflict: String = ""
    ) : this(
        sign = if (value.z) null else true,
        magnitude = if (value.z) emptySeries() else value.let { absValue ->
            val low = (absValue and 0xFFFF_FFFFUL).toUInt()
            val high = ((absValue shr 32) and 0xFFFF_FFFFUL).toUInt()
            if (high.nz) uintArrayOf(low, high) else uintArrayOf(low)
        }.toSeries()
    )

    /** A decimal integer: an optional `-` or `+`, then digits. The empty text is zero. */
    constructor(value: String) : this(
        sign = if (decimalMagnitude(value).isEmpty()) null else value[0] != '-',
        magnitude = decimalMagnitude(value).toSeries()
    )

    private fun limbs(): UIntArray = UIntArray(magnitude.size) { magnitude[it] }

    private fun signum(): Int = when (sign) { null -> 0; true -> 1; false -> -1 }

    /** The sign byte (1 positive, 255 negative, 0 zero), then the magnitude as network-endian (most significant first) groups of 4 bytes. */
    fun toUByteArray(): UByteArray {
        if (sign == null || magnitude.size == 0) return ubyteArrayOf(0u)
        val limbs = limbs()
        val result = UByteArray(1 + 4 * limbs.size)
        result[0] = if (sign) 1u else 255u
        var p = 1
        for (k in limbs.indices.reversed()) {
            val v = limbs[k]
            result[p++] = (v shr 24).toUByte()
            result[p++] = (v shr 16).toUByte()
            result[p++] = (v shr 8).toUByte()
            result[p++] = v.toUByte()
        }
        return result
    }

    /**
    from network-endian Ubyte[]
    the first byte is the sign (1 positive, 255 negative, 0 zero)
    the rest are the magnitude in network-endian order (big endian) (most significant byte first), of any length:
    the missing bytes of the first group of four are leading zeros
     */
    @OptIn(ExperimentalUnsignedTypes::class)
    constructor(value: UByteArray) : this(
        sign = if (value.isEmpty() || bytesMagnitude(value, 1).isEmpty()) null else value[0] == 1.toUByte(),
        magnitude = if (value.isEmpty()) emptySeries() else bytesMagnitude(value, 1).toSeries()
    )

    override fun compareTo(other: BigInt): Int {
        val s = signum()
        if (s != other.signum()) return s.compareTo(other.signum())
        if (s == 0) return 0
        val c = compareMagnitudes(limbs(), other.limbs())
        return if (s > 0) c else -c
    }

    /** The same number: a [BigInt] the order puts level with this one, so a map or a set keeps one entry for a value however it was built. */
    override fun equals(other: Any?): Boolean = other is BigInt && compareTo(other) == 0

    /** Over the sign and the limbs without their high zeros, the form [compareTo] reads: numbers that are equal hash alike. */
    override fun hashCode(): Int = 31 * trimmed(limbs()).contentHashCode() + signum()

    /** inverts the bits (but not xor?).  Assumes that the sign of the result should be opposite of the current instance's sign */
    operator fun not(): BigInt = BigInt(sign?.let(Boolean::not), magnitude α UInt::inv)

    private fun bitwise(other: BigInt, op: (UInt, UInt) -> UInt): BigInt {
        val a = limbs()
        val b = other.limbs()
        return of(sign ?: other.sign, UIntArray(max(a.size, b.size)) { op(if (it < a.size) a[it] else 0u, if (it < b.size) b[it] else 0u) })
    }

    fun or(bigInt: BigInt): BigInt = bitwise(bigInt) { x, y -> x or y }

    fun and(bigInt: BigInt): BigInt = bitwise(bigInt) { x, y -> x and y }

    fun xor(bigInt: BigInt): BigInt = bitwise(bigInt) { x, y -> x xor y }


    /** The decimal text, `-` before a negative number. */
    override fun toString(): String {
        if (sign == null) return "0"
        var work = trimmed(limbs())
        val chunks = ArrayList<UInt>()
        while (work.isNotEmpty()) {
            var rem = 0uL
            for (i in work.size - 1 downTo 0) {
                val v = (rem shl 32) or work[i].toULong()
                work[i] = (v / 1_000_000_000uL).toUInt()
                rem = v % 1_000_000_000uL
            }
            chunks.add(rem.toUInt())
            work = trimmed(work)
        }
        val sb = StringBuilder()
        if (sign == false) sb.append('-')
        sb.append(chunks[chunks.size - 1].toString())
        for (i in chunks.size - 2 downTo 0) sb.append(chunks[i].toString().padStart(9, '0'))
        return sb.toString()
    }

    override fun toByte(): Byte = toInt().toByte()

    @Deprecated(
        "Direct conversion to Char is deprecated. Use toInt().toChar() or Char constructor instead.\nIf you override toChar() function in your Number inheritor, it's recommended to gradually deprecate the overriding function and then remove it.\nSee https://youtrack.jetbrains.com/issue/KT-46465 for details about the migration",
        replaceWith = ReplaceWith("this.toInt().toChar()"),
        level = DeprecationLevel.ERROR
    )
    override fun toChar(): Char = toInt().toChar()
    override fun toDouble(): Double = toLong().toDouble()
    override fun toFloat(): Float = toLong().toFloat()
    override fun toInt(): Int = toLong().toInt()

    /** The value as a Long; an [ArithmeticException] when it does not fit. */
    override fun toLong(): Long {
        if (sign == null) return 0L
        val m = trimmed(limbs())
        if (m.size > 2) throw ArithmeticException("Overflow")
        val v = (if (m.size > 1) m[1].toULong() shl 32 else 0uL) or (if (m.isNotEmpty()) m[0].toULong() else 0uL)
        return if (sign) {
            if (v > Long.MAX_VALUE.toULong()) throw ArithmeticException("Overflow")
            v.toLong()
        } else {
            if (v > (1uL shl 63)) throw ArithmeticException("Overflow")
            (0uL - v).toLong()
        }
    }

    override fun toShort(): Short = toInt().toShort()

    fun shl(i: Int): BigInt {
        if (i < 0) throw IllegalArgumentException("Shift amount must be positive")
        if (sign == null || i == 0) return this

        val shift = i % 32
        val shiftAmount = i / 32
        val src = limbs()
        val out = UIntArray(src.size + shiftAmount + 1)
        for (k in src.indices) {
            val v = src[k].toULong() shl shift
            out[k + shiftAmount] = out[k + shiftAmount] or v.toUInt()
            out[k + shiftAmount + 1] = (v shr 32).toUInt()
        }
        return of(sign, out)
    }

    /** Shifts the magnitude right, dropping the low bits: toward zero, whatever the sign. */
    fun shr(i: Int): BigInt {
        if (i < 0) throw IllegalArgumentException("Shift amount must be positive")
        if (sign == null || i == 0) return this

        val shift = i % 32
        val shiftAmount = i / 32
        val src = limbs()
        if (shiftAmount >= src.size) return ZERO
        val out = UIntArray(src.size - shiftAmount) { k ->
            val lo = src[k + shiftAmount].toULong()
            val hi = if (k + shiftAmount + 1 < src.size) src[k + shiftAmount + 1].toULong() else 0uL
            (((hi shl 32) or lo) shr shift).toUInt()
        }
        return of(sign, out)
    }

    operator fun plus(addend: BigInt): BigInt = when {
        sign == null -> addend
        addend.sign == null -> this
        sign == addend.sign -> of(sign, addMagnitudes(limbs(), addend.limbs()))
        else -> when (val c = compareMagnitudes(limbs(), addend.limbs())) {
            0 -> ZERO
            else -> if (c > 0) of(sign, subtractMagnitudes(limbs(), addend.limbs()))
            else of(addend.sign, subtractMagnitudes(addend.limbs(), limbs()))
        }
    }

    operator fun minus(subtrahend: BigInt): BigInt {
        val negatedSubtrahend = BigInt(subtrahend.sign?.not(), subtrahend.magnitude)
        return plus(negatedSubtrahend)
    }

    /** The limbs of the sum of the magnitudes, or, when [addition] is false, of their difference, which must not be negative: this at least [addend]. */
    internal fun processMagnitudes(addend: BigInt, addition: Boolean): Series<UInt> =
        (if (addition) addMagnitudes(limbs(), addend.limbs()) else subtractMagnitudes(limbs(), addend.limbs())).toSeries()


    companion object {
        /** Creates a [BigInt] from a [UByteArray] in big-endian byte order. The sign bit is encoded as the first byte 1,0,-1; buyer beware. */
        @ExperimentalUnsignedTypes
        fun fromUByteArray(uByteArray: UByteArray): BigInt {
            if (uByteArray.isEmpty()) {
                throw IllegalArgumentException("UByte array must not be empty")
            }
            val signUByte = uByteArray[0]
            if (signUByte.toUInt() == 0u) return BigInt(0)
            return of(signUByte.toUInt() == 1u, bytesMagnitude(uByteArray, 1))
        }

        const val BASE = 1L shl 32 //   Base value of 2^32
        val ZERO = BigInt(null, emptySeries())
        val ONE = BigInt(1)
        val TWO = BigInt(2UL)
        val TEN = BigInt(10U)

        /** A number of this sign from the limbs, least significant first, high zero limbs dropped; no limb is zero. */
        internal fun of(sign: Boolean?, limbs: UIntArray): BigInt {
            val t = trimmed(limbs)
            return if (t.isEmpty()) ZERO else BigInt(sign ?: true, t.toSeries())
        }

        private fun trimmed(a: UIntArray): UIntArray {
            var n = a.size
            while (n > 0 && a[n - 1] == 0u) n--
            return if (n == a.size) a else a.copyOf(n)
        }

        private fun compareMagnitudes(a: UIntArray, b: UIntArray): Int {
            val x = trimmed(a)
            val y = trimmed(b)
            if (x.size != y.size) return x.size.compareTo(y.size)
            for (i in x.size - 1 downTo 0) if (x[i] != y[i]) return x[i].compareTo(y[i])
            return 0
        }

        private fun addMagnitudes(a: UIntArray, b: UIntArray): UIntArray {
            val n = max(a.size, b.size)
            val out = UIntArray(n + 1)
            var carry = 0uL
            for (i in 0 until n) {
                // Widen before combining: UInt + UInt wraps at 32 bits and would drop the carry out of the limb.
                val s = (if (i < a.size) a[i].toULong() else 0uL) + (if (i < b.size) b[i].toULong() else 0uL) + carry
                out[i] = s.toUInt()
                carry = s shr 32
            }
            out[n] = carry.toUInt()
            return out
        }

        /** a minus b, for a at least b */
        private fun subtractMagnitudes(a: UIntArray, b: UIntArray): UIntArray {
            val out = UIntArray(a.size)
            var borrow = 0L
            for (i in a.indices) {
                var d = a[i].toLong() - (if (i < b.size) b[i].toLong() else 0L) - borrow
                if (d < 0) { d += BASE; borrow = 1 } else borrow = 0
                out[i] = d.toUInt()
            }
            return out
        }

        /** the limbs of the unsigned number written big-endian from byte [from] on */
        private fun bytesMagnitude(bytes: UByteArray, from: Int): UIntArray {
            val length = bytes.size - from
            if (length <= 0) return UIntArray(0)
            val out = UIntArray((length + 3) / 4)
            for (k in 0 until length) out[k / 4] = out[k / 4] or (bytes[bytes.size - 1 - k].toUInt() shl (8 * (k % 4)))
            return trimmed(out)
        }

        /** the limbs of the digits of a decimal text, an optional sign first; the empty text is no limb */
        private fun decimalMagnitude(text: String): UIntArray {
            if (text.isEmpty()) return UIntArray(0)
            val start = if (text[0] == '-' || text[0] == '+') 1 else 0
            require(start < text.length) { "not a decimal integer: $text" }
            var limbs = UIntArray(0)
            var p = start
            while (p < text.length) {
                val n = minOf(9, text.length - p)
                var chunk = 0u
                var scale = 1u
                for (k in 0 until n) {
                    val c = text[p + k]
                    require(c in '0'..'9') { "not a decimal integer: $text" }
                    chunk = chunk * 10u + (c - '0').toUInt()
                    scale *= 10u
                }
                limbs = multiplyAdd(limbs, scale, chunk)
                p += n
            }
            return limbs
        }

        private fun multiplyAdd(a: UIntArray, factor: UInt, addend: UInt): UIntArray {
            val out = UIntArray(a.size + 1)
            var carry = addend.toULong()
            for (i in a.indices) {
                val t = a[i].toULong() * factor.toULong() + carry
                out[i] = t.toUInt()
                carry = t shr 32
            }
            out[a.size] = carry.toUInt()
            return trimmed(out)
        }

        fun multiplyAdd(accumulator: MutableList<UInt>, a: UInt, b: UInt, carryIn: UInt, index: Int): UInt {
            val product = a.toULong() * b.toULong()
            val high = (product shr 32).toUInt()
            val low = (product and 0xFFFF_FFFFUL).toUInt()
            val sum = low.toULong() + carryIn.toULong() + accumulator[index].toULong()
            accumulator[index] = sum.toUInt()
            return (sum shr 32).toUInt() + high
        }

        operator fun <Primitive : Comparable<Primitive>> invoke(primitive: Primitive): BigInt = when (primitive) {
            is Byte -> invoke(primitive.toLong())
            is Short -> invoke(primitive.toLong())
            is Int -> BigInt(primitive.toLong())
//            is Long -> BigInt(primitive)
            is UByte -> invoke(primitive.toULong())
            is UShort -> invoke(primitive.toULong())
            is UInt -> invoke(primitive.toULong())
//            is String -> invoke(primitive.toLong())
            else -> throw IllegalArgumentException("Unsupported type ${primitive::class}")
        }
    }
}
