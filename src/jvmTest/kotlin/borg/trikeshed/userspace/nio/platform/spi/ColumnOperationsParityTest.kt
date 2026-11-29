package borg.trikeshed.userspace.nio.platform.spi

import borg.trikeshed.lib._a
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotEquals

/** The native column kernels answer as [KotlinColumnOperations] does: the same selections and the same bits. */
class ColumnOperationsParityTest {
    private val random = Random(20261127)
    private val rows = 1000
    private val picked = 700
    private val doubles = DoubleArray(rows) { i ->
        when (i % 50) {
            0 -> Double.NaN
            1 -> Double.POSITIVE_INFINITY
            2 -> Double.NEGATIVE_INFINITY
            3 -> -0.0
            4 -> 0.0
            5 -> Double.MIN_VALUE
            else -> random.nextDouble(-1e6, 1e6)
        }
    }
    private val finite = DoubleArray(rows) { random.nextDouble(-1e6, 1e6) }
    private val longs = LongArray(rows) { i ->
        when (i % 40) {
            0 -> Long.MAX_VALUE
            1 -> Long.MIN_VALUE
            else -> random.nextLong(-50, 50)
        }
    }
    private val sel = IntArray(picked) { (it * 7) % rows }

    /** Runs [check] on the Kotlin kernels and on the native ones and requires the same longs; skipped where the library is not built. */
    private fun parity(check: (ColumnOperations) -> LongArray) {
        val native = JvmColumnOperations.available()
        assumeTrue(native != null, "libtrikeshed_kernels is not built on this host")
        assertNotEquals(KotlinColumnOperations.identity, native!!.identity)
        assertContentEquals(check(KotlinColumnOperations), check(native))
    }

    private fun selected(count: Int, out: IntArray) = LongArray(count + 1) { if (it == 0) count.toLong() else out[it - 1].toLong() }
    private fun bits(a: DoubleArray) = LongArray(a.size) { a[it].toRawBits() }
    private fun bits(a: FloatArray) = LongArray(a.size) { a[it].toRawBits().toLong() }

    @Test
    fun whereAndRefineOverDoubles() {
        for (op in 0..5) for (operand in _a[0.0, -0.0, 1.5, Double.NaN, Double.POSITIVE_INFINITY]) {
            parity { ops -> IntArray(rows).let { selected(ops.whereF64(doubles, rows, op, operand, it), it) } }
            parity { ops -> IntArray(picked).let { selected(ops.refineF64(doubles, sel, picked, op, operand, it), it) } }
        }
    }

    @Test
    fun whereAndRefineOverLongs() {
        for (op in 0..5) for (operand in _a[0L, 7L, Long.MIN_VALUE, Long.MAX_VALUE]) {
            parity { ops -> IntArray(rows).let { selected(ops.whereI64(longs, rows, op, operand, it), it) } }
            parity { ops -> IntArray(picked).let { selected(ops.refineI64(longs, sel, picked, op, operand, it), it) } }
        }
    }

    @Test
    fun sums() {
        parity { ops -> _a[ops.sumF64(doubles, sel, picked).toRawBits()] }
        parity { ops -> _a[ops.sumF64(finite, sel, picked).toRawBits()] }
        parity { ops -> _a[ops.sumI64(longs, sel, picked)] }
    }

    @Test
    fun productsAndAffine() {
        parity { ops -> bits(DoubleArray(picked).also { ops.mulF64(doubles, finite, sel, picked, it) }) }
        parity { ops -> bits(DoubleArray(picked).also { ops.affineF64(doubles, 0.1, -3.25, sel, picked, it) }) }
    }

    @Test
    fun grouping() {
        val keys = LongArray(rows) { random.nextLong(0, 90) }
        parity { ops ->
            val ids = IntArray(picked)
            val firstRow = IntArray(picked)
            val table = IntArray(2048)
            val tableKeys = LongArray(2048)
            val groups = ops.groupIdsI64(keys, sel, picked, ids, firstRow, table, tableKeys)
            val sums = DoubleArray(groups).also { ops.sumByGroupF64(finite, sel, ids, picked, it) }
            val longSums = LongArray(groups).also { ops.sumByGroupI64(longs, sel, ids, picked, it) }
            val counts = LongArray(groups).also { ops.countByGroup(ids, picked, it) }
            _a[groups.toLong()] + LongArray(picked) { ids[it].toLong() } + LongArray(groups) { firstRow[it].toLong() } +
                bits(sums) + longSums + counts + LongArray(2048) { table[it].toLong() } + tableKeys
        }
    }

    @Test
    fun vectorKernels() {
        val dims = 16
        val n = 100
        val flat = FloatArray(n * dims) { random.nextFloat() * 4f - 2f }
        val probe = FloatArray(dims) { random.nextFloat() * 4f - 2f }
        parity { ops -> bits(FloatArray(n).also { ops.cosineF32(flat, n, dims, probe, it) }) }
        parity { ops -> bits(FloatArray(n).also { ops.dotF32(flat, n, dims, probe, it) }) }
        parity { ops -> bits(FloatArray(n).also { ops.l2SquaredF32(flat, n, dims, probe, it) }) }
    }
}
