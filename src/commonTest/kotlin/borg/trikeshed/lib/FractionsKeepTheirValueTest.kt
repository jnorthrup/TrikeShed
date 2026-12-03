package borg.trikeshed.lib

import borg.trikeshed.cursor.RowVec
import borg.trikeshed.cursor.cellsToRowVec
import borg.trikeshed.isam.meta.IOMemento
import borg.trikeshed.job.CanonicalCbor
import borg.trikeshed.parse.confix.Item
import borg.trikeshed.parse.confix.toAny
import borg.trikeshed.parse.confix.toItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A number keeps its value wherever the kernel carries it. Kotlin/JS has one number type at run time and compiles `is Int` to
 * `typeof x === 'number'`, so there a fraction passes every `is Int` test: a pair, a cell's type and a CBOR item read from a number are
 * decided by what the number holds, not by the type the source gave it. Off JS the boxed types are disjoint and these hold of themselves.
 * Whether a whole-valued Double reads as an Int is not asked: on JS it cannot be told from one.
 */
class FractionsKeepTheirValueTest {
    private val fractions: List<Double> = listOf(0.5, 0.25, -2.5, 0.7, 0.1, 3.14, 1e-9, 4294967296.5, 1e10, -1e10, 1e300, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)

    private fun sameNumber(expected: Double, actual: Any?) {
        assertTrue(actual is Number, "a number, not $actual")
        val value = (actual as Number).toDouble()
        if (expected.isNaN()) assertTrue(value.isNaN(), "NaN, not $value") else assertEquals(expected, value)
    }

    @Test
    fun aPairHoldsTheFractionOfItsNumberWhateverItIsPairedWith() {
        val partners: List<Any> = listOf(5, 'c', true, 2.5f, -7)
        for (x in fractions) {
            val boxed: Any = x
            for (p in partners) {
                sameNumber(x, (boxed j p).a)
                assertEquals(p, (boxed j p).b, "the partner of $x")
                sameNumber(x, (p j boxed).b)
                assertEquals(p, (p j boxed).a, "the partner of $x")
            }
        }
        val kNearestShape: Join<Int, Double> = 5 j 0.7
        assertEquals(5, kNearestShape.a)
        assertEquals(0.7, kNearestShape.b)
        val both: Join<Double, Double> = 0.5 j 0.25
        assertEquals(0.5, both.a)
        assertEquals(0.25, both.b)
    }

    @Test
    fun aFloatThatHoldsAFractionKeepsItInAPairToo() {
        val half: Any = 1.5f
        for (p in listOf<Any>(2, 'c', true, 3.5f)) {
            assertEquals(1.5f, (half j p).a, "1.5f paired with $p")
            assertEquals(1.5f, (p j half).b, "1.5f paired with $p")
        }
    }

    @Test
    fun theWholeNumbersOfARangeStillPackAsTheyDid() {
        val packed: List<Any> = listOf(0, 1, -1, 7, 200, 40_000, Int.MAX_VALUE, Int.MIN_VALUE, 'x', true)
        for (a in packed) for (b in packed) {
            val pair: Join<Any, Any> = a j b
            assertEquals(a, pair.a)
            assertEquals(b, pair.b)
        }
    }

    @Test
    fun aCellsTypeIsWhatItsNumberHolds() {
        val cells: Series<Any?> = listOf<Any?>(0.5, 0.7, 4294967296.5, 1e10, 1e300, Double.NaN, 2, -3, Int.MAX_VALUE, 3L, 1L shl 40, 1.5f, null, "s", true).toSeries()
        val keys: Series<CharSequence> = (0 until cells.size).map { "c$it" as CharSequence }.toSeries()
        val row: RowVec = cellsToRowVec(cells, keys)
        fun typeOf(i: Int) = row.b(i).b().type
        for (i in 0..5) assertEquals(IOMemento.IoDouble, typeOf(i), "cell $i, ${cells[i]}")
        for (i in 6..8) assertEquals(IOMemento.IoInt, typeOf(i), "cell $i, ${cells[i]}")
        assertEquals(IOMemento.IoLong, typeOf(9))
        assertEquals(IOMemento.IoLong, typeOf(10))
        assertNotEquals(IOMemento.IoInt, typeOf(11), "a Float with a fraction is not an Int")
        assertEquals(IOMemento.IoNothing, typeOf(12))
        assertEquals(IOMemento.IoString, typeOf(13))
        assertEquals(IOMemento.IoBoolean, typeOf(14))
    }

    @Test
    fun aCborItemMadeFromANumberHoldsTheNumber() {
        for (x in fractions) {
            val item = (x as Any).toItem()
            assertTrue(item is Item.Flt, "$x is a float item, not $item")
            sameNumber(x, item.toAny())
        }
        for (n in listOf(0, 1, -1, 23, 24, 255, 65_536, Int.MAX_VALUE, Int.MIN_VALUE)) assertEquals(Item.Num(n.toLong()), n.toItem(), "$n")
        assertEquals(Item.Num(1L shl 40), (1L shl 40).toItem())
        sameNumber(2.0, (2.0 as Any).toItem().toAny())
    }

    @Test
    fun aMapOfNumbersComesBackFromItsCanonicalBytesWithTheValuesItWentInWith() {
        val fields = mapOf<String, Any?>("half" to 0.5, "pi" to 3.14, "tenth" to 0.1, "huge" to 1e300, "big" to 1e10, "wholeBig" to 4294967296.5, "n" to 7, "m" to -7, "long" to (1L shl 40), "inf" to Double.POSITIVE_INFINITY)
        val back = CanonicalCbor.decodeMap(CanonicalCbor.encodeMap(fields))
        assertEquals(fields.keys, back.keys)
        for ((k, v) in fields) sameNumber((v as Number).toDouble(), back[k])
        assertTrue(CanonicalCbor.encodeMap(fields).contentEquals(CanonicalCbor.encodeMap(back)), "a decoded map encodes to the bytes it came from")
    }
}
