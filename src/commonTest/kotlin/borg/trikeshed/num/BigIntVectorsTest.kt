package borg.trikeshed.num

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [BigInt] on values worked out by hand (powers of two and ten), the same on every target. */
class BigIntVectorsTest {
    private val two32 = "4294967296"
    private val two64 = "18446744073709551616"
    private val two64m1 = "18446744073709551615"
    private val two100 = "1267650600228229401496703205376"
    private val two128 = "340282366920938463463374607431768211456"

    @Test
    fun aDecimalTextReadsAndWritesAsItself() {
        for (text in listOf("0", "1", "-1", "999999999", "1000000000", two32, two64, "-$two64", two100, two128, "-$two128", "1000000000000000000000000000"))
            assertEquals(text, BigInt(text).toString(), text)
        assertEquals("0", BigInt("-0").toString())
        assertEquals("7", BigInt("+7").toString())
    }

    @Test
    fun aLongReadsBackAndKeepsItsDecimalText() {
        for (v in listOf(0L, 1L, -1L, 4294967295L, 4294967296L, -4294967296L, Long.MAX_VALUE, Long.MIN_VALUE)) {
            assertEquals(v.toString(), BigInt(v).toString(), "$v")
            assertEquals(v, BigInt(v).toLong(), "$v")
        }
        assertEquals(Long.MAX_VALUE, BigInt("9223372036854775807").toLong())
        assertEquals(Long.MIN_VALUE, BigInt("-9223372036854775808").toLong())
        assertFailsWith<ArithmeticException> { BigInt("9223372036854775808").toLong() }
        assertFailsWith<ArithmeticException> { BigInt(two128).toLong() }
    }

    @Test
    fun sumsAndDifferencesCarryAndBorrowAcrossLimbs() {
        assertEquals(two64, (BigInt(two64m1) + BigInt(1)).toString())
        assertEquals("18446744069414584320", (BigInt(two64) - BigInt(two32)).toString())
        assertEquals("-1", (BigInt(two64) - BigInt("18446744073709551617")).toString())
        assertEquals("999999999000000000000000000", (BigInt("1000000000000000000000000000") - BigInt("1000000000000000000")).toString())
        assertEquals("-999999999000000000000000000", (BigInt("1000000000000000000") - BigInt("1000000000000000000000000000")).toString())
        assertEquals("0", (BigInt(two128) - BigInt(two128)).toString())
        assertEquals("0", (BigInt(two64) + BigInt("-$two64")).toString())
    }

    @Test
    fun orderFollowsTheValue() {
        assertEquals(1, BigInt(two64).compareTo(BigInt(two64m1)))
        assertEquals(-1, BigInt(two64m1).compareTo(BigInt(two64)))
        assertEquals(0, BigInt(two100).compareTo(BigInt(two100)))
        assertEquals(-1, BigInt("-$two64").compareTo(BigInt("-$two64m1")))
        assertEquals(-1, BigInt("-1").compareTo(BigInt(0)))
        assertEquals(1, BigInt(1).compareTo(BigInt("-$two128")))
    }

    @Test
    fun shiftsAndBitwiseOperationsMoveWholeLimbsAndBits() {
        assertEquals(two100, BigInt(1).shl(100).toString())
        assertEquals(two64, BigInt(two100).shr(36).toString())
        assertEquals(two100, BigInt(two100).shl(0).toString())
        assertEquals("1", BigInt(two64).shr(64).toString())
        assertEquals("0", BigInt(two64m1).shr(64).toString())
        assertEquals("18446744069414584320", BigInt(two64m1).xor(BigInt("4294967295")).toString())
        assertEquals("4294967295", BigInt(two64m1).and(BigInt("4294967295")).toString())
        assertEquals(two64m1, BigInt("18446744069414584320").or(BigInt("4294967295")).toString())
    }

    @Test
    fun theByteFormWritesTheSignThenTheMagnitudeMostSignificantFirstAndReadsBack() {
        val bytes = BigInt(two64).toUByteArray()
        assertEquals(listOf<UByte>(1u, 0u, 0u, 0u, 1u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u), bytes.toList())
        assertEquals(two64, BigInt(bytes).toString())
        assertEquals("-$two100", BigInt(BigInt("-$two100").toUByteArray()).toString())
        assertEquals("0", BigInt(BigInt(0).toUByteArray()).toString())
    }
}
