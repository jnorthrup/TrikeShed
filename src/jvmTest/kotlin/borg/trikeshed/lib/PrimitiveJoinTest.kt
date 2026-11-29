package borg.trikeshed.lib

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every ordered pair of the six packed primitive types (Boolean, Byte, Short, Char, Int, Float) built through the erased
 * `a j b` and read back through `.a` and `.b`, on the values where a hand-written bit layout fails: both signs, the
 * extremes, the bit that sits next to a neighbor's field.
 */
class PrimitiveJoinTest {
    private val values: List<List<Any>> = _l[
        _l[false, true],
        _l[Byte.MIN_VALUE, (-2).toByte(), (-1).toByte(), 0.toByte(), 1.toByte(), 0x40.toByte(), Byte.MAX_VALUE],
        _l[Short.MIN_VALUE, (-257).toShort(), (-1).toShort(), 0.toShort(), 1.toShort(), 0x0100.toShort(), 0x4000.toShort(), Short.MAX_VALUE],
        _l['\u0000', 'a', '\u00ff', '\u0100', '\u7fff', '\u8000', '\uffff'],
        _l[Int.MIN_VALUE, -65537, -65536, -257, -1, 0, 1, 255, 256, 65535, 65536, Int.MAX_VALUE],
        _l[0f, -0f, 1f, -1f, 1.5f, Float.MIN_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN],
    ]

    private fun erased(a: Any, b: Any): Join<Any, Any> = a j b

    private fun same(expected: Any, actual: Any?): Boolean = when (expected) {
        is Float -> actual is Float && expected.toRawBits() == actual.toRawBits()
        else -> expected == actual
    }

    @Test
    fun everyPairOfPackedPrimitivesReadsBackWhatWasPut() {
        val failures = mutableListOf<String>()
        var pairs = 0
        for (lefts in values) for (rights in values) for (x in lefts) for (y in rights) {
            pairs++
            val join = erased(x, y)
            if (!same(x, join.a) || !same(y, join.b))
                failures.add("${x::class.simpleName} $x j ${y::class.simpleName} $y read back as ${join.a} (${join.a?.let { it::class.simpleName }}) and ${join.b} (${join.b?.let { it::class.simpleName }}) by ${join::class.simpleName}")
        }
        assertEquals(emptyList(), failures.take(20))
    }

    @Test
    fun eachOrderedPairOfTheSixTypesIsItsOwnClassAndNoneIsJoined() {
        val names = mutableSetOf<String>()
        for (lefts in values) for (rights in values) {
            val join = erased(lefts.first(), rights.first())
            names.add(join::class.simpleName ?: "?")
        }
        assertTrue("Joined" !in names, "$names")
        assertEquals(36, names.size)
    }

    @Test
    fun aLongOrADoubleDoesNotPack() {
        assertTrue(erased(1L, 2)::class.simpleName == "Joined")
        assertTrue(erased(1, 2.0)::class.simpleName == "Joined")
        assertTrue(erased("s", 2)::class.simpleName == "Joined")
    }
}
