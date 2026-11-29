package borg.trikeshed.collections.bits

import borg.trikeshed.lib.*
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** RoaringSeries against the sorted sets of the standard library, over sparse, run-shaped and dense chunks. */
class RoaringSeriesTest {
    /** A set that lands in one of the three containers at random: scattered, in a few runs, or past 4,096 members in a chunk; one to three chunks. */
    private fun sample(random: Random): Set<Int> {
        val out = mutableSetOf<Int>()
        repeat(random.nextInt(1, 4)) {
            val base = random.nextInt(0, 6) shl 16
            when (random.nextInt(3)) {
                0 -> repeat(random.nextInt(1, 300)) { out.add(base + random.nextInt(0, 65536)) }
                1 -> repeat(random.nextInt(1, 5)) { val start = random.nextInt(0, 60000); repeat(random.nextInt(1, 2000)) { out.add(base + (start + it).coerceAtMost(65535)) } }
                else -> repeat(random.nextInt(4200, 9000)) { out.add(base + random.nextInt(0, 65536)) }
            }
        }
        return out
    }

    private fun RoaringSeries.list(): List<Int> { val out = mutableListOf<Int>(); forEach { out.add(it) }; return out }

    @Test
    fun aSetReadsBackEveryWayItsMembersCanBeAsked() {
        val shapes = mutableSetOf<String>()
        repeat(120) { seed ->
            val random = Random(seed)
            val expected = sample(random)
            val set = RoaringSeries.of(expected)
            val sorted = expected.sorted()
            val at = "seed $seed"
            assertEquals(sorted.size, set.cardinality, "cardinality $at")
            assertEquals(sorted, set.list(), "forEach $at")
            assertEquals(sorted, set.toIntArray().toList(), "toIntArray $at")
            val members = set.members
            assertEquals(sorted.size, members.size, "members size $at")
            for (k in sorted.indices step maxOf(1, sorted.size / 40)) assertEquals(sorted[k], members[k], "members[$k] $at")
            assertEquals(sorted.last(), members[sorted.size - 1], "last member $at")
            assertEquals(sorted.first(), set.first(), "first $at")
            for (probe in sorted.indices step maxOf(1, sorted.size / 30)) {
                assertTrue(set.contains(sorted[probe]), "contains ${sorted[probe]} $at")
                assertEquals(sorted[probe] + 1 in expected, set.contains(sorted[probe] + 1), "contains next $at")
                assertEquals(sorted[probe] - 1 in expected, set.contains(sorted[probe] - 1), "contains previous $at")
            }
            assertFalse(set.contains(-1), "negative $at")
            assertEquals(RoaringSeries.of(sorted.reversed() + sorted), set, "order and duplicates do not matter $at")
            assertEquals(set.hashCode(), RoaringSeries.of(sorted).hashCode(), "hashCode $at")
            set.shapeHistogram().forEach { (shape, count) -> if (count > 0) shapes.add(shape) }
        }
        assertEquals(setOf("array", "run", "bitmap"), shapes, "the samples reach all three container shapes")
    }

    @Test
    fun theSetAlgebraIsTheSortedSetAlgebra() {
        repeat(120) { seed ->
            val random = Random(1000 + seed)
            val left = sample(random)
            val right = if (seed % 4 == 0) left.sorted().filterIndexed { i, _ -> i % 3 != 0 }.toSet() else sample(random)
            val a = RoaringSeries.of(left); val b = RoaringSeries.of(right)
            val at = "seed $seed"
            assertEquals((left + right).sorted(), (a or b).list(), "or $at")
            assertEquals(left.intersect(right).sorted(), (a and b).list(), "and $at")
            assertEquals((left - right).sorted(), (a andNot b).list(), "andNot $at")
            assertEquals(left.intersect(right).isNotEmpty(), a.intersects(b), "intersects $at")
            assertEquals(left.intersect(right).isNotEmpty(), b.intersects(a), "intersects reversed $at")
            assertEquals(a, a or a, "or itself $at")
            assertEquals(RoaringSeries.EMPTY, a andNot a, "andNot itself $at")
            assertTrue((a andNot b and b).isEmpty(), "disjoint $at")
        }
    }

    @Test
    fun rangesSingletonsAndTheEmptySetAreMembers() {
        assertEquals((100 until 70000).toList(), RoaringSeries.range(100, 70000).list())
        assertTrue(RoaringSeries.range(5, 5).isEmpty())
        assertTrue(RoaringSeries.range(9, 5).isEmpty())
        assertEquals(listOf(65535, 65536), RoaringSeries.ofAll(65536, 65535).list())
        assertEquals(listOf(7), RoaringSeries.singleton(7).list())
        assertEquals(0, RoaringSeries.EMPTY.cardinality)
        assertFalse(RoaringSeries.EMPTY.contains(0))
        assertEquals(RoaringSeries.EMPTY, RoaringSeries.of(IntArray(0)))
        assertEquals(listOf(Int.MAX_VALUE), RoaringSeries.singleton(Int.MAX_VALUE).list())
    }

    @Test
    fun theAccumulatorKeepsInsertionOrderAndBuildsTheSet() {
        val acc = IntAccumulator(1)
        for (v in intArrayOf(5, 3, 5, 70000, 1)) acc.add(v)
        acc.addAll(RoaringSeries.ofAll(2, 3))
        assertEquals(listOf(5, 3, 5, 70000, 1, 2, 3), acc.toIntArray().toList())
        assertEquals(listOf(1, 2, 3, 5, 70000), acc.toRoaring().list())
    }
}
