package borg.trikeshed.collections

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [TreeSet] is an AVL set of [Comparable] elements. The model is a sorted list of the distinct elements: every answer the set gives (a size, an
 * answer of add and remove, the iteration, first and last, floor, ceiling, lower, higher, pollFirst and pollLast) is the list's. The operations it
 * says it does not implement (`subSet`, `headSet`, `tailSet`, `descendingSet`, `descendingIterator`, the iterator's `remove`) refuse.
 */
class TreeSetTest {
    private fun setOf(vararg elements: Int) = TreeSet<Int>().also { s -> elements.forEach { s.add(it) } }

    @Test
    fun removingAnElementAnswersTrueAndTheSetShrinksWhicheverNodeHeldIt() {
        val leaf = setOf(2, 1, 3)
        assertTrue(leaf.remove(1)); assertEquals(2, leaf.size); assertEquals(listOf(2, 3), leaf.toList())
        val oneChild = setOf(2, 1, 3, 4)
        assertTrue(oneChild.remove(3)); assertEquals(3, oneChild.size); assertEquals(listOf(1, 2, 4), oneChild.toList())
        val twoChildren = setOf(1, 2, 3, 4, 5, 6, 7)
        assertTrue(twoChildren.remove(4)); assertEquals(6, twoChildren.size); assertEquals(listOf(1, 2, 3, 5, 6, 7), twoChildren.toList())
        val root = setOf(5)
        assertTrue(root.remove(5)); assertEquals(0, root.size); assertTrue(root.isEmpty())
    }

    @Test
    fun removingWhatIsNotThereAnswersFalseAndChangesNothing() {
        val s = setOf(2, 1, 3)
        assertFalse(s.remove(9)); assertEquals(3, s.size); assertEquals(listOf(1, 2, 3), s.toList())
        assertFalse(TreeSet<Int>().remove(1))
    }

    @Test
    fun anEmptySetRefusesFirstAndLastAndPollsNothing() {
        val s = TreeSet<Int>()
        assertTrue(s.isEmpty()); assertEquals(0, s.size)
        assertFailsWith<NoSuchElementException> { s.first() }
        assertFailsWith<NoSuchElementException> { s.last() }
        assertNull(s.pollFirst()); assertNull(s.pollLast())
        assertNull(s.floor(1)); assertNull(s.ceiling(1)); assertNull(s.lower(1)); assertNull(s.higher(1))
        assertFalse(s.iterator().hasNext())
    }

    @Test
    fun aSetThatWasFilledAndEmptiedIsEmpty() {
        val s = TreeSet<Int>()
        for (i in 0 until 100) s.add(i)
        for (i in 0 until 100) assertTrue(s.remove(i), "remove($i)")
        assertTrue(s.isEmpty()); assertEquals(0, s.size)
        assertFailsWith<NoSuchElementException> { s.first() }
    }

    @Test
    fun addAnswersWhetherTheSetChangedAndAddAllAndRemoveAllAnswerLikeIt() {
        val s = TreeSet<Int>()
        assertTrue(s.add(1)); assertFalse(s.add(1)); assertEquals(1, s.size)
        assertTrue(s.addAll(listOf(1, 2, 3))); assertFalse(s.addAll(listOf(1, 2, 3))); assertEquals(3, s.size)
        assertTrue(s.containsAll(listOf(1, 3))); assertFalse(s.containsAll(listOf(1, 4)))
        assertTrue(s.removeAll(listOf(2, 9))); assertFalse(s.removeAll(listOf(2, 9)))
        assertEquals(listOf(1, 3), s.toList()); assertEquals(2, s.size)
    }

    @Test
    fun theOperationsItDoesNotImplementRefuseRatherThanAnswer() {
        val s = setOf(1, 2, 3)
        assertFailsWith<UnsupportedOperationException> { s.subSet(1, 3) }
        assertFailsWith<UnsupportedOperationException> { s.headSet(2) }
        assertFailsWith<UnsupportedOperationException> { s.tailSet(2) }
        assertFailsWith<UnsupportedOperationException> { s.subSet(1, true, 3, true) }
        assertFailsWith<UnsupportedOperationException> { s.headSet(2, true) }
        assertFailsWith<UnsupportedOperationException> { s.tailSet(2, false) }
        assertFailsWith<UnsupportedOperationException> { s.descendingSet() }
        assertFailsWith<UnsupportedOperationException> { s.descendingIterator() }
        val it = s.iterator(); it.next()
        assertFailsWith<UnsupportedOperationException> { it.remove() }
        assertEquals(listOf(1, 2, 3), s.toList(), "a refused operation changed nothing")
    }

    @Test
    fun retainAllKeepsOnlyTheElementsOfItsArgumentAndAnswersWhetherAnythingWasRemoved() {
        val s = setOf(1, 2, 3, 4)
        assertTrue(s.retainAll(listOf(2, 4, 9)))
        assertEquals(listOf(2, 4), s.toList()); assertEquals(2, s.size)
        assertFalse(s.retainAll(listOf(2, 4, 9)), "nothing left to remove")
        assertTrue(s.retainAll(emptyList())); assertTrue(s.isEmpty()); assertEquals(0, s.size)
    }

    @Test
    fun clearEmptiesTheSetAndItIsUsableAfterwards() {
        val s = setOf(3, 1, 2)
        s.clear()
        assertEquals(0, s.size); assertTrue(s.isEmpty()); assertEquals(emptyList(), s.toList()); assertFalse(s.contains(1))
        assertTrue(s.add(1)); assertEquals(1, s.size); assertEquals(listOf(1), s.toList())
    }

    @Test
    fun addAllAnswersTrueWhenAnyElementWasNewNotOnlyTheLast() {
        val s = setOf(1, 2, 3)
        assertTrue(s.addAll(listOf(9, 1, 2, 3)), "the new element is first, the others are present")
        assertFalse(s.addAll(listOf(9, 1)), "nothing new")
        assertEquals(listOf(1, 2, 3, 9), s.toList())
    }

    @Test
    fun theTreeStaysBalancedSoSortedInsertsAndRemovalsStayFast() {
        // an unbalanced tree built from sorted keys is a list: n inserts then cost n squared steps and the recursion is n deep.
        // 200,000 sorted inserts, 100,000 removals from one end and the same again from the other end must finish and answer right.
        val n = 200_000
        val s = TreeSet<Int>()
        for (i in 0 until n) s.add(i)
        assertEquals(n, s.size)
        for (i in 0 until n / 2) assertTrue(s.remove(i), "remove($i)")
        for (i in n - 1 downTo n - n / 4) assertTrue(s.remove(i), "remove($i)")
        assertEquals(n - n / 2 - n / 4, s.size)
        assertEquals(n / 2, s.first()); assertEquals(n - n / 4 - 1, s.last())
    }

    @Test
    fun anySequenceOfOperationsAgreesWithASortedListOfTheDistinctElements() {
        var steps = 0
        for (seed in 0 until 300) {
            val random = Random(seed)
            val set = TreeSet<Int>()
            val model = ArrayList<Int>()
            fun at(k: Int): Int { var i = 0; while (i < model.size && model[i] < k) i++; return i }
            for (step in 0 until 80) {
                val k = random.nextInt(24)
                val where = "seed $seed step $step key $k"
                when (random.nextInt(9)) {
                    0, 1, 2 -> { val i = at(k); val absent = i == model.size || model[i] != k; if (absent) model.add(i, k); assertEquals(absent, set.add(k), "add: $where") }
                    3, 4 -> { val i = at(k); val present = i < model.size && model[i] == k; if (present) model.removeAt(i); assertEquals(present, set.remove(k), "remove: $where") }
                    5 -> { val i = at(k); assertEquals(i < model.size && model[i] == k, set.contains(k), "contains: $where") }
                    6 -> {
                        val i = at(k); val exact = i < model.size && model[i] == k
                        assertEquals(if (exact) k else model.getOrNull(i - 1), set.floor(k), "floor: $where")
                        assertEquals(model.getOrNull(i), set.ceiling(k), "ceiling: $where")
                        assertEquals(model.getOrNull(i - 1), set.lower(k), "lower: $where")
                        assertEquals(if (exact) model.getOrNull(i + 1) else model.getOrNull(i), set.higher(k), "higher: $where")
                    }
                    7 -> assertEquals(if (model.isEmpty()) null else model.removeAt(0), set.pollFirst(), "pollFirst: $where")
                    8 -> assertEquals(if (model.isEmpty()) null else model.removeAt(model.lastIndex), set.pollLast(), "pollLast: $where")
                }
                assertEquals(model.size, set.size, "size: $where")
                assertEquals(model.isEmpty(), set.isEmpty(), "isEmpty: $where")
                assertEquals(model, set.toList(), "iteration: $where")
                if (model.isNotEmpty()) { assertEquals(model.first(), set.first(), "first: $where"); assertEquals(model.last(), set.last(), "last: $where") }
                steps++
            }
        }
        assertEquals(300 * 80, steps)
    }
}
