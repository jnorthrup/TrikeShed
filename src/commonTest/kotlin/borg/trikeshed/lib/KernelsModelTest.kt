package borg.trikeshed.lib

import borg.trikeshed.lib.intp.Comparison
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The monomorphic column kernels the SQL routing runs on (`lib/intp`, `longp`, `doublep`, `floatp`) against plain loops over a list: every comparison,
 * selection, gather, aggregate, group, join and top-k, at sizes from empty to a few hundred, with ties, repeated keys and the extremes of the types.
 * (`ColumnOperationsParityTest` holds the native kernels to these ones; nothing held these ones to the arithmetic they name.)
 */
class KernelsModelTest {
    private val ops = Comparison.entries

    /** IEEE: -0.0 equals 0.0, NaN equals nothing (a generic Comparable would order them totally). */
    private fun holds(op: Comparison, a: Double, b: Double): Boolean = when (op) {
        Comparison.LT -> a < b; Comparison.LE -> a <= b; Comparison.GT -> a > b
        Comparison.GE -> a >= b; Comparison.EQ -> a == b; Comparison.NE -> a != b
    }

    private fun <T : Comparable<T>> holds(op: Comparison, a: T, b: T): Boolean = when (op) {
        Comparison.LT -> a < b; Comparison.LE -> a <= b; Comparison.GT -> a > b
        Comparison.GE -> a >= b; Comparison.EQ -> a == b; Comparison.NE -> a != b
    }

    private fun selection(random: Random, n: Int): IntArray {
        val m = if (n == 0) 0 else random.nextInt(0, n + 1)
        return IntArray(m) { random.nextInt(n) }
    }

    private fun longs(random: Random, n: Int, range: Int) = LongArray(n) {
        when (random.nextInt(12)) { 0 -> Long.MAX_VALUE; 1 -> Long.MIN_VALUE; else -> random.nextInt(-range, range + 1).toLong() }
    }

    @Test
    fun whereRefineGatherAndSumOverLongsAreTheirLoops() {
        for (seed in 0 until 40) for (n in listOf(0, 1, 2, 7, 64, 300)) {
            val random = Random(seed * 1000 + n)
            val values = longs(random, n, 5)
            val sel = selection(random, n)
            val m = sel.size
            for (op in ops) for (operand in listOf(0L, 3L, -2L, Long.MAX_VALUE, Long.MIN_VALUE)) {
                val out = IntArray(n + 1)
                val k = borg.trikeshed.lib.longp.where(values, n, op, operand, out)
                val expected = (0 until n).filter { holds(op, values[it], operand) }
                assertEquals(expected, out.take(k), "where $op $operand")
                val refined = IntArray(m + 1)
                val r = borg.trikeshed.lib.longp.refine(values, sel, m, op, operand, refined)
                assertEquals(sel.filter { holds(op, values[it], operand) }, refined.take(r), "refine $op $operand")
                val inPlace = sel.copyOf(m + 1)
                val ri = borg.trikeshed.lib.longp.refine(values, inPlace, m, op, operand, inPlace)
                assertEquals(r, ri, "refine in place")
                assertEquals(refined.take(r), inPlace.take(ri), "refine in place")
            }
            assertContentEquals(LongArray(m) { values[sel[it]] }, borg.trikeshed.lib.longp.gather(values, sel, m))
            assertEquals(sel.fold(0L) { s, r -> s + values[r] }, borg.trikeshed.lib.longp.sum(values, sel, m))
            assertEquals(if (m == 0) Long.MAX_VALUE else sel.minOf { values[it] }, borg.trikeshed.lib.longp.min(values, sel, m))
            assertEquals(if (m == 0) Long.MIN_VALUE else sel.maxOf { values[it] }, borg.trikeshed.lib.longp.max(values, sel, m))
        }
    }

    @Test
    fun whereRefineGatherAndSumOverIntsAndDoublesAreTheirLoops() {
        for (seed in 0 until 40) for (n in listOf(0, 1, 3, 64, 300)) {
            val random = Random(seed * 77 + n)
            val ints = IntArray(n) { random.nextInt(-4, 5) }
            val doubles = DoubleArray(n) { when (random.nextInt(10)) { 0 -> Double.POSITIVE_INFINITY; 1 -> Double.NEGATIVE_INFINITY; 2 -> -0.0; else -> random.nextInt(-6, 7) / 2.0 } }
            val sel = selection(random, n)
            val m = sel.size
            for (op in ops) {
                val out = IntArray(n + 1)
                assertEquals((0 until n).filter { holds(op, ints[it], 1) }, out.take(borg.trikeshed.lib.intp.where(ints, n, op, 1, out)), "int where $op")
                assertEquals((0 until n).filter { holds(op, doubles[it], 1.5) }, out.take(borg.trikeshed.lib.doublep.where(doubles, n, op, 1.5, out)), "double where $op")
                val refined = IntArray(m + 1)
                assertEquals(sel.filter { holds(op, ints[it], -1) }, refined.take(borg.trikeshed.lib.intp.refine(ints, sel, m, op, -1, refined)), "int refine $op")
                assertEquals(sel.filter { holds(op, doubles[it], 0.0) }, refined.take(borg.trikeshed.lib.doublep.refine(doubles, sel, m, op, 0.0, refined)), "double refine $op")
            }
            assertContentEquals(IntArray(m) { ints[sel[it]] }, borg.trikeshed.lib.intp.gather(ints, sel, m))
            assertEquals(sel.fold(0L) { s, r -> s + ints[r] }, borg.trikeshed.lib.intp.sum(ints, sel, m))
            assertContentEquals(DoubleArray(m) { doubles[sel[it]] }, borg.trikeshed.lib.doublep.gather(doubles, sel, m))
            // a sum in the order of the selection, as the loop adds it; min and max start at the infinities, which a column of only those keeps
            assertEquals(sel.fold(0.0) { s, r -> s + doubles[r] }.toRawBits(), borg.trikeshed.lib.doublep.sum(doubles, sel, m).toRawBits())
            assertEquals(if (m == 0) Double.POSITIVE_INFINITY else sel.minOf { doubles[it] }, borg.trikeshed.lib.doublep.min(doubles, sel, m))
            assertEquals(if (m == 0) Double.NEGATIVE_INFINITY else sel.maxOf { doubles[it] }, borg.trikeshed.lib.doublep.max(doubles, sel, m))
        }
    }

    @Test
    fun groupsAreNumberedByFirstOccurrenceAndCountedAndSummedPerGroup() {
        for (seed in 0 until 40) for (n in listOf(0, 1, 5, 64, 300)) {
            val random = Random(seed * 13 + n)
            val keys = LongArray(n) { if (random.nextInt(10) == 0) Long.MIN_VALUE else random.nextInt(0, 1 + n / 3).toLong() }
            val values = longs(random, n, 9)
            val doubles = DoubleArray(n) { random.nextInt(-9, 10) / 4.0 }
            val sel = selection(random, n)
            val m = sel.size
            val ids = IntArray(m)
            val firstRow = IntArray(m)
            val size = borg.trikeshed.lib.longp.tableSizeFor(m)
            assertTrue(size >= 16 && size >= 2 * m && size and (size - 1) == 0, "table size $size for $m")
            val groups = borg.trikeshed.lib.longp.groupIds(keys, sel, m, ids, firstRow, IntArray(size), LongArray(size))
            val order = LinkedHashMap<Long, Int>()
            val modelIds = sel.map { r -> order.getOrPut(keys[r]) { order.size } }
            assertEquals(order.size, groups)
            assertEquals(modelIds, ids.toList())
            val firsts = LinkedHashMap<Long, Int>()
            for (r in sel) firsts.getOrPut(keys[r]) { r }
            assertEquals(firsts.values.toList(), firstRow.take(groups))
            val counts = LongArray(groups)
            borg.trikeshed.lib.longp.countByGroup(ids, m, counts)
            val sums = LongArray(groups)
            borg.trikeshed.lib.longp.sumByGroup(values, sel, ids, m, sums)
            val dsums = DoubleArray(groups)
            borg.trikeshed.lib.doublep.sumByGroup(doubles, sel, ids, m, dsums)
            val dense = DoubleArray(groups)
            borg.trikeshed.lib.doublep.sumDenseByGroup(DoubleArray(m) { doubles[sel[it]] }, ids, m, dense)
            val mins = DoubleArray(groups) { Double.POSITIVE_INFINITY }
            val maxs = DoubleArray(groups) { Double.NEGATIVE_INFINITY }
            borg.trikeshed.lib.doublep.minByGroup(doubles, sel, ids, m, mins)
            borg.trikeshed.lib.doublep.maxByGroup(doubles, sel, ids, m, maxs)
            for ((key, g) in order) {
                val rows = sel.filter { keys[it] == key }
                assertEquals(rows.size.toLong(), counts[g], "count of group $g")
                assertEquals(rows.fold(0L) { s, r -> s + values[r] }, sums[g], "sum of group $g")
                assertEquals(rows.fold(0.0) { s, r -> s + doubles[r] }, dsums[g], "double sum of group $g")
                assertEquals(dsums[g], dense[g], "dense sum of group $g")
                assertEquals(rows.minOf { doubles[it] }, mins[g], "min of group $g")
                assertEquals(rows.maxOf { doubles[it] }, maxs[g], "max of group $g")
            }
        }
    }

    @Test
    fun theHashJoinPairsEveryProbeRowWithEveryBuildRowOfItsKeyInProbeThenBuildOrder() {
        for (seed in 0 until 40) for ((np, nb) in listOf(0 to 0, 0 to 5, 5 to 0, 1 to 1, 20 to 30, 100 to 100, 300 to 40)) {
            val random = Random(seed * 31 + np + nb)
            val probeKeys = LongArray(np) { random.nextInt(0, 12).toLong() }
            val buildKeys = LongArray(nb) { if (random.nextInt(8) == 0) Long.MAX_VALUE else random.nextInt(0, 12).toLong() }
            var head = 16
            while (head < 2 * nb) head = head shl 1
            val table = IntArray(head) { -1 }
            val next = IntArray(nb)
            borg.trikeshed.lib.longp.hashBuild(buildKeys, nb, table, next)
            val expected = ArrayList<Pair<Int, Int>>()
            for (p in 0 until np) for (b in 0 until nb) if (probeKeys[p] == buildKeys[b]) expected += p to b
            val outP = IntArray(expected.size + 1)
            val outB = IntArray(expected.size + 1)
            val c = borg.trikeshed.lib.longp.probe(probeKeys, np, buildKeys, table, next, outP, outB)
            assertEquals(expected.size, c)
            assertEquals(expected, List(c) { outP[it] to outB[it] })
            if (expected.isNotEmpty()) {
                // a buffer that is too small is reported as -(pairs written) - 1, with those pairs written
                val cap = random.nextInt(0, expected.size)
                val smallP = IntArray(cap)
                val smallB = IntArray(cap)
                assertEquals(-cap - 1, borg.trikeshed.lib.longp.probe(probeKeys, np, buildKeys, table, next, smallP, smallB))
                assertEquals(expected.take(cap), List(cap) { smallP[it] to smallB[it] })
                // a buffer that fits exactly is not an overflow
                assertEquals(expected.size, borg.trikeshed.lib.longp.probe(probeKeys, np, buildKeys, table, next, IntArray(expected.size), IntArray(expected.size)))
            }
        }
    }

    @Test
    fun topKIsTheKBestBestFirstWithTiesByLowerOrdinal() {
        for (seed in 0 until 60) for (n in listOf(0, 1, 2, 9, 64, 250)) {
            val random = Random(seed * 17 + n)
            val scores = DoubleArray(n) { random.nextInt(-4, 5) / 2.0 }
            for (k in listOf(0, 1, 3, n, n + 5)) for (descending in listOf(true, false)) {
                val expected = (0 until n).sortedWith(compareBy<Int>({ if (descending) -scores[it] else scores[it] }, { it })).take(k.coerceAtLeast(0))
                assertEquals(expected, borg.trikeshed.lib.doublep.topK(scores, n, k, descending).toList(), "double n=$n k=$k desc=$descending")
                val floats = FloatArray(n) { scores[it].toFloat() }
                assertEquals(expected, borg.trikeshed.lib.floatp.topK(floats, n, k, descending).toList(), "float n=$n k=$k desc=$descending")
            }
        }
    }

    @Test
    fun theVectorKernelsAreTheDotTheSquaredDistanceAndTheCosine() {
        for (seed in 0 until 30) for ((n, dims) in listOf(0 to 3, 1 to 1, 5 to 4, 50 to 16, 7 to 33)) {
            val random = Random(seed * 5 + n + dims)
            val flat = FloatArray(n * dims) { random.nextInt(-8, 9) / 4f }
            val probe = FloatArray(dims) { if (seed % 7 == 0) 0f else random.nextInt(-8, 9) / 4f }
            val dot = FloatArray(n); val l2 = FloatArray(n); val cos = FloatArray(n)
            borg.trikeshed.lib.floatp.dot(flat, n, dims, probe, dot)
            borg.trikeshed.lib.floatp.l2Squared(flat, n, dims, probe, l2)
            borg.trikeshed.lib.floatp.cosine(flat, n, dims, probe, cos)
            for (r in 0 until n) {
                val row = DoubleArray(dims) { flat[r * dims + it].toDouble() }
                val p = DoubleArray(dims) { probe[it].toDouble() }
                val d = row.indices.sumOf { row[it] * p[it] }
                val q = row.indices.sumOf { (row[it] - p[it]) * (row[it] - p[it]) }
                val norm = sqrt(row.sumOf { it * it }) * sqrt(p.sumOf { it * it })
                fun near(expected: Double, actual: Float, what: String) =
                    assertTrue(abs(expected - actual) <= 1e-4 * maxOf(1.0, abs(expected)), "$what row $r of $n x $dims: expected $expected, got $actual")
                near(d, dot[r], "dot")
                near(q, l2[r], "l2Squared")
                near(if (norm == 0.0) 0.0 else d / norm, cos[r], "cosine")
            }
        }
    }

    @Test
    fun theElementwiseDoubleKernelsAreTheirOperators() {
        val random = Random(3)
        val a = DoubleArray(40) { random.nextInt(-9, 10) / 2.0 }
        val b = DoubleArray(40) { random.nextInt(-9, 10) / 2.0 }
        val out = DoubleArray(40)
        borg.trikeshed.lib.doublep.add(a, b, 40, out); assertContentEquals(DoubleArray(40) { a[it] + b[it] }, out)
        borg.trikeshed.lib.doublep.sub(a, b, 40, out); assertContentEquals(DoubleArray(40) { a[it] - b[it] }, out)
        borg.trikeshed.lib.doublep.div(a, b, 40, out)
        for (i in 0 until 40) assertEquals((a[i] / b[i]).toRawBits(), out[i].toRawBits(), "div $i ${a[i]} / ${b[i]}")
        val sel = selection(random, 40)
        val m = sel.size
        val mul = DoubleArray(m)
        borg.trikeshed.lib.doublep.mul(a, b, sel, m, mul); assertContentEquals(DoubleArray(m) { a[sel[it]] * b[sel[it]] }, mul)
        val affine = DoubleArray(m)
        borg.trikeshed.lib.doublep.affine(a, 0.75, -2.0, sel, m, affine); assertContentEquals(DoubleArray(m) { a[sel[it]] * 0.75 + -2.0 }, affine)
        val inPlace = DoubleArray(m) { it + 1.0 }
        val factor = DoubleArray(m) { 2.0 - it }
        borg.trikeshed.lib.doublep.mulInPlace(inPlace, factor, m); assertContentEquals(DoubleArray(m) { (it + 1.0) * (2.0 - it) }, inPlace)
    }
}
