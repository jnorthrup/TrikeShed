package borg.trikeshed.num

import java.math.BigInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [BigInt] against `java.math.BigInteger` over random values of 0 to 6 limbs, both signs, and the values at the limb and Long edges. */
class BigIntDifferentialTest {
    private val random = Random(20261202)

    private val edges = listOf(
        "0", "1", "-1", "4294967295", "4294967296", "-4294967296", "4294967297", "9223372036854775807", "-9223372036854775808",
        "9223372036854775808", "18446744073709551615", "18446744073709551616", "1000000000", "999999999", "1000000000000000000",
    ).map { BigInteger(it) }

    private fun big(): BigInteger {
        val bits = random.nextInt(0, 193)
        val magnitude = if (bits == 0) BigInteger.ZERO else BigInteger(bits, java.util.Random(random.nextLong()))
        return if (random.nextBoolean()) magnitude else magnitude.negate()
    }

    private fun values(n: Int = 1_500): List<BigInteger> = edges + List(n) { big() }

    private fun BigInteger.mine() = BigInt(toString())

    @Test
    fun aDecimalTextReadsAndWritesAsItself() {
        for (v in values()) assertEquals(v.toString(), v.mine().toString())
    }

    @Test
    fun aLongReadsBackAndKeepsItsDecimalText() {
        val longs = listOf(0L, 1L, -1L, Long.MAX_VALUE, Long.MIN_VALUE, 4294967295L, 4294967296L) + List(2_000) { random.nextLong() }
        for (v in longs) {
            assertEquals(v.toString(), BigInt(v).toString())
            assertEquals(v, BigInt(v).toLong())
        }
    }

    @Test
    fun toLongAgreesWithinLongAndRefusesOutside() {
        for (v in values()) {
            if (v.bitLength() <= 63) assertEquals(v.toLong(), v.mine().toLong(), v.toString())
            else assertFailsWith<ArithmeticException>(v.toString()) { v.mine().toLong() }
        }
    }

    @Test
    fun sumsDifferencesAndOrderAgree() {
        val vs = values()
        repeat(4_000) {
            val a = vs[random.nextInt(vs.size)]
            val b = vs[random.nextInt(vs.size)]
            assertEquals(a.add(b).toString(), (a.mine() + b.mine()).toString(), "$a + $b")
            assertEquals(a.subtract(b).toString(), (a.mine() - b.mine()).toString(), "$a - $b")
            assertEquals(a.compareTo(b), a.mine().compareTo(b.mine()).coerceIn(-1, 1), "$a <=> $b")
        }
    }

    @Test
    fun shiftsAgreeForTheValuesTheyAreDefinedOn() {
        for (v in values()) {
            val k = random.nextInt(0, 140)
            assertEquals(v.shiftLeft(k).toString(), v.mine().shl(k).toString(), "$v shl $k")
            if (v.signum() >= 0) assertEquals(v.shiftRight(k).toString(), v.mine().shr(k).toString(), "$v shr $k")
        }
    }

    @Test
    fun bitwiseOperationsAgreeOnNonNegativeValues() {
        val vs = values().filter { it.signum() >= 0 }
        repeat(3_000) {
            val a = vs[random.nextInt(vs.size)]
            val b = vs[random.nextInt(vs.size)]
            assertEquals(a.xor(b).toString(), a.mine().xor(b.mine()).toString(), "$a xor $b")
            assertEquals(a.and(b).toString(), a.mine().and(b.mine()).toString(), "$a and $b")
            assertEquals(a.or(b).toString(), a.mine().or(b.mine()).toString(), "$a or $b")
        }
    }

    @Test
    fun theByteFormReadsBack() {
        for (v in values()) assertEquals(v.toString(), BigInt(v.mine().toUByteArray()).toString(), v.toString())
    }
}
