package borg.trikeshed.collections

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [ArraySet] is a [Set]: two sets are equal when they hold the same members, in any order, whatever kind of set holds them, and equal sets hash alike
 * (the contract of `kotlin.collections.Set`). The model for the rest is a `LinkedHashSet`: the members, the order they were added in (a removal closes its gap).
 */
class ArraySetTest {
    private fun arraySetOf(vararg members: Int) = ArraySet<Int>().also { s -> members.forEach { s.add(it) } }

    @Test
    fun setsOfTheSameMembersAreEqualInAnyOrderAndHashAlike() {
        val a = arraySetOf(1, 2, 3)
        val b = arraySetOf(3, 1, 2)
        assertTrue(a == b, "{1,2,3} == {3,1,2}")
        assertEquals(a.hashCode(), b.hashCode())
        assertTrue(arraySetOf() == arraySetOf(), "the empty sets")
        assertFalse(a == arraySetOf(1, 2), "a member short")
        assertFalse(a == arraySetOf(1, 2, 3, 4), "a member more")
        assertFalse(a == arraySetOf(1, 2, 4), "a member apart")
    }

    @Test
    fun anArraySetAndAnotherKindOfSetOfTheSameMembersAreEqualBothWaysAndHashAlike() {
        val a = arraySetOf(1, 2, 3)
        for (other in listOf<Set<Int>>(setOf(1, 2, 3), linkedSetOf(3, 2, 1), hashSetOf(2, 3, 1))) {
            assertTrue(a == other, "ArraySet == ${other::class.simpleName}")
            assertTrue(other == a, "${other::class.simpleName} == ArraySet")
            assertEquals(other.hashCode(), a.hashCode(), "hashCode against ${other::class.simpleName}")
        }
        assertFalse(a == setOf(1, 2))
        assertFalse(setOf(1, 2) == a)
    }

    @Test
    fun anArraySetIsAKeyOfAHashMapAndAMemberOfAHashSet() {
        val keys = HashSet<ArraySet<Int>>()
        keys.add(arraySetOf(1, 2)); keys.add(arraySetOf(2, 1)); keys.add(arraySetOf(1, 3))
        assertEquals(2, keys.size, "two equal sets are one member")
        val map = HashMap<ArraySet<Int>, String>()
        map[arraySetOf(1, 2)] = "x"
        assertEquals("x", map[arraySetOf(2, 1)])
        assertEquals(null, map[arraySetOf(1, 3)])
    }

    @Test
    fun anySequenceOfAddsAndRemovesAgreesWithALinkedHashSet() {
        for (seed in 0 until 300) {
            val random = Random(seed)
            val set = ArraySet<Int?>()
            val model = LinkedHashSet<Int?>()
            for (step in 0 until 80) {
                val member = if (random.nextInt(12) == 0) null else random.nextInt(30)
                val where = "seed $seed step $step member $member"
                if (random.nextInt(3) > 0) assertEquals(model.add(member), set.add(member), "add: $where")
                else assertEquals(model.remove(member), set.remove(member), "remove: $where")
                assertEquals(model.size, set.size, "size: $where")
                assertEquals(model.isEmpty(), set.isEmpty(), "isEmpty: $where")
                assertEquals(model.toList(), set.toList(), "order: $where")
                assertEquals(model.contains(member), set.contains(member), "contains: $where")
            }
        }
    }
}
