package borg.trikeshed.num

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [BigInt] as a key: the DHT's routing table finds and removes a route by its id in a map, so equal numbers must be one key. The same on every target. */
@OptIn(ExperimentalUnsignedTypes::class)
class BigIntEqualityTest {
    private val two100 = "1267650600228229401496703205376"
    private val two64 = "18446744073709551616"

    /** the same values, each written by a different route: Long, text, bytes, a sum, a difference */
    private fun fives(): List<BigInt> = listOf(
        BigInt(5L),
        BigInt("5"),
        BigInt("+5"),
        BigInt(ubyteArrayOf(1u, 0u, 0u, 0u, 5u)),
        BigInt(2L) + BigInt(3L),
        BigInt(9L) - BigInt(4L),
        BigInt(two100) + BigInt(5L) - BigInt(two100),
    )

    private fun zeros(): List<BigInt> = listOf(
        BigInt.ZERO,
        BigInt(0L),
        BigInt("0"),
        BigInt("-0"),
        BigInt(5L) - BigInt(5L),
        BigInt(two64) - BigInt(two64),
        BigInt(-5L) + BigInt(5L),
    )

    @Test
    fun equalValuesFromDifferentRoutesAreEqualAndHashAlike() {
        for (group in listOf(fives(), zeros(), listOf(BigInt("-7"), BigInt(-7L), BigInt(3L) - BigInt(10L)), listOf(BigInt(two100), BigInt(two100), BigInt(two100) + BigInt(1L) - BigInt(1L))))
            for (a in group) for (b in group) {
                assertEquals(a, b, "$a == $b")
                assertEquals(a.hashCode(), b.hashCode(), "hash of $a and $b")
            }
        assertEquals(BigInt(1L), BigInt(1L))
    }

    @Test
    fun differentValuesAreNotEqual() {
        assertNotEquals(BigInt(5L), BigInt(-5L), "the same digits, the other sign")
        assertNotEquals(BigInt(5L), BigInt(6L))
        assertNotEquals(BigInt(two64), BigInt("18446744073709551615"))
        assertNotEquals(BigInt(4294967296L), BigInt(0L))
        assertNotEquals(BigInt(two100), BigInt(0L) - BigInt(two100), "the same digits of a number of four limbs, the other sign")
        assertFalse(BigInt(5L).equals(5), "a number of another class")
        assertFalse(BigInt(5L).equals(5L))
        assertFalse(BigInt(5L).equals(null))
    }

    @Test
    fun equalsAgreesWithCompareToAcrossAGrid() {
        val texts = listOf("0", "1", "-1", "4294967295", "4294967296", "-4294967296", "4294967297", two64, "-$two64", two100, "-$two100", "9223372036854775807", "-9223372036854775808")
        // each value twice, the second built by a sum and a difference: a different object, the same number
        val grid = texts.flatMap { listOf(BigInt(it), BigInt(it) + BigInt(1L) - BigInt(1L)) }
        for (a in grid) for (b in grid) {
            assertEquals(a.compareTo(b) == 0, a == b, "$a against $b")
            if (a == b) assertEquals(a.hashCode(), b.hashCode(), "hash of $a and $b")
        }
        assertEquals(texts.size, grid.map { it.hashCode() }.toSet().size, "distinct numbers hash apart on this grid")
    }

    @Test
    fun aMapFindsAndRemovesARouteByAnEqualId() {
        // what RoutingTable.addRoute and rmRoute do with buckets[i]: getOrPut(id, route) and remove(id)
        val bucket = linkedMapOf<BigInt, String>()
        assertEquals("first", bucket.getOrPut(BigInt(two100)) { "first" })
        assertEquals("first", bucket.getOrPut(BigInt(two100) + BigInt(7L) - BigInt(7L)) { "second" }, "the same id again finds the entry")
        assertEquals(1, bucket.size)
        assertEquals("first", bucket[BigInt(two100)])
        assertEquals("first", bucket.remove(BigInt(two100)), "an equal id removes it")
        assertTrue(bucket.isEmpty())
        assertNull(bucket.remove(BigInt(two100)))
    }

    @Test
    fun aSetCollapsesEqualNumbers() {
        assertEquals(1, (fives()).toSet().size)
        assertEquals(1, zeros().toHashSet().size)
        assertEquals(3, (fives() + zeros() + BigInt(-5L)).toSet().size)
    }
}
