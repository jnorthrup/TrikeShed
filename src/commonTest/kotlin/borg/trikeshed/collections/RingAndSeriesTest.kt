package borg.trikeshed.collections

import borg.trikeshed.lib.*
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The ring, the circular queue and the copy-on-write series against the lists they stand in for. */
class RingAndSeriesTest {
    private fun <T> Series<T>.list(): List<T> = (0 until size).map { this[it] }

    /** A model of a ring: the newest [capacity] items, oldest first, and what fell out of the front. */
    private class RingModel(val capacity: Int) {
        val items = ArrayList<Int>()
        val evicted = ArrayList<Int>()
        fun append(x: Int) { if (items.size == capacity) evicted.add(items.removeAt(0)); items.add(x) }
        fun insert(index: Int, x: Int) {
            if (index == items.size) { append(x); return }
            if (items.size == capacity) {
                if (index == 0) { evicted.add(x); return }
                evicted.add(items.removeAt(0))
                items.add(index - 1, x)
                return
            }
            items.add(index, x)
        }
    }

    @Test
    fun theRingIsTheNewestCapacityItemsInOrderWhateverItIsDoneTo() {
        for (capacity in intArrayOf(1, 2, 4, 8, 16)) repeat(40) { seed ->
            val random = Random(capacity * 1000 + seed)
            val evicted = ArrayList<Int>()
            val ring = RingSeries<Int>(capacity, EvictionListener { evicted.add(it) })
            val model = RingModel(capacity)
            repeat(300) { step ->
                val at = "capacity $capacity seed $seed step $step"
                when (random.nextInt(7)) {
                    0, 1, 2 -> { val x = random.nextInt(1000); ring.append(x); model.append(x) }
                    3 -> { val x = random.nextInt(1000); val i = random.nextInt(0, model.items.size + 1); ring.insert(i, x); model.insert(i, x) }
                    4 -> if (model.items.isNotEmpty()) { val i = random.nextInt(model.items.size); assertEquals(model.items.removeAt(i), ring.removeAt(i), "removeAt $at") }
                    5 -> if (model.items.isNotEmpty()) { val i = random.nextInt(model.items.size); val x = random.nextInt(1000); ring[i] = x; model.items[i] = x }
                    else -> if (model.items.isNotEmpty()) { val x = model.items[random.nextInt(model.items.size)]; assertEquals(model.items.remove(x), ring.remove(x), "remove $at") } else assertEquals(false, ring.remove(-1), "remove from empty $at")
                }
                assertEquals(model.items, ring.list(), "contents $at")
                assertEquals(model.items.size, ring.size, "size $at")
                assertEquals(model.evicted, evicted, "evictions $at")
            }
            val out = arrayOfNulls<Int>(model.items.size + 2)
            assertEquals(model.items.size, ring.copyInto(out, 1))
            assertEquals(listOf<Int?>(null) + model.items + listOf<Int?>(null), out.toList(), "copyInto, offset 1, capacity $capacity seed $seed")
            assertEquals(model.items, ring.snapshot().list(), "snapshot")
            assertEquals(model.items, ring.iterator().asSequence().toList(), "iterator")
            ring.clear()
            assertEquals(0, ring.size)
            ring.append(7)
            assertEquals(listOf(7), ring.list(), "a cleared ring is reusable")
        }
    }

    @Test
    fun aRingRefusesACapacityThatIsNotAPowerOfTwoAndAnIndexOutsideItself() {
        assertFailsWith<IllegalArgumentException> { RingSeries<Int>(0) }
        assertFailsWith<IllegalArgumentException> { RingSeries<Int>(3) }
        assertFailsWith<IllegalArgumentException> { RingSeries<Int>(6) }
        val ring = RingSeries<Int>(4)
        ring.append(1)
        assertFailsWith<IllegalArgumentException> { ring[1] }
        assertFailsWith<IllegalArgumentException> { ring[-1] }
        assertFailsWith<IllegalArgumentException> { ring[1] = 0 }
        assertFailsWith<IllegalArgumentException> { ring.removeAt(1) }
        assertFailsWith<IllegalArgumentException> { ring.insert(2, 0) }
    }

    @Test
    fun theCircularQueueHoldsTheNewestMaxSizeItemsAndEvictsTheOldest() {
        for (maxSize in 1..9) {
            val evicted = ArrayList<Int>()
            val queue = CirQlar<Int>(maxSize, evict = { evicted.add(it) })
            val model = ArrayList<Int>()
            for (n in 0 until maxSize * 5 + 3) {
                queue.offer(n)
                model.add(n)
                if (model.size > maxSize) assertEquals(model.removeAt(0), evicted.last(), "the item that fell out at $n, maxSize $maxSize")
                assertEquals(model, queue.toList(), "toList after $n, maxSize $maxSize")
                assertEquals(model.size, queue.size, "size after $n, maxSize $maxSize")
                assertEquals(model.size == maxSize, queue.full, "full after $n, maxSize $maxSize")
                val view = queue.toVect0r()
                assertEquals(model, (0 until view.size).map { view.b(it) }, "toVect0r after $n, maxSize $maxSize")
            }
            assertEquals((0 until maxSize * 5 + 3 - maxSize).toList(), evicted, "every eviction in order, maxSize $maxSize")
        }
    }

    @Test
    fun theCopyOnWriteSeriesKeepsItsSnapshotsWhatTheyWere() {
        repeat(60) { seed ->
            val random = Random(seed)
            val series = COWArrayBackend<Int>()
            val model = ArrayList<Int>()
            val snapshots = ArrayList<Pair<Series<Int>, List<Int>>>()
            repeat(200) { step ->
                val at = "seed $seed step $step"
                when (random.nextInt(7)) {
                    0, 1, 2 -> { val x = random.nextInt(1000); series.append(x); model.add(x) }
                    3 -> { val x = random.nextInt(1000); val i = random.nextInt(0, model.size + 1); series.insert(i, x); model.add(i, x) }
                    4 -> if (model.isNotEmpty()) { val i = random.nextInt(model.size); assertEquals(model.removeAt(i), series.removeAt(i), "removeAt $at") }
                    5 -> if (model.isNotEmpty()) { val i = random.nextInt(model.size); val x = random.nextInt(1000); series[i] = x; model[i] = x }
                    else -> snapshots.add(series.snapshot() to ArrayList(model))
                }
                assertEquals(model, series.list(), "contents $at")
            }
            for ((snapshot, expected) in snapshots) assertEquals(expected, snapshot.list(), "a snapshot taken earlier still reads what it read then, seed $seed")
            series.clear()
            assertEquals(emptyList(), series.list())
            for ((snapshot, expected) in snapshots) assertEquals(expected, snapshot.list(), "and after a clear, seed $seed")
        }
    }

    @Test
    fun aFrozenSeriesRefusesEveryWriteAndKeepsItsViewAndThawsToACopy() {
        val series = mutableSeriesOf(1, 2, 3)
        val view = series.freeze()
        assertEquals(listOf(1, 2, 3), view.list())
        assertFailsWith<IllegalStateException> { series.append(4) }
        assertFailsWith<IllegalStateException> { series.insert(0, 4) }
        assertFailsWith<IllegalStateException> { series[0] = 4 }
        assertFailsWith<IllegalStateException> { series.removeAt(0) }
        assertFailsWith<IllegalStateException> { series.clear() }
        assertEquals(listOf(1, 2, 3), series.list(), "refused writes change nothing")
        val thawed = (view as FrozenArray<Int>).thaw()
        thawed.append(4)
        thawed[0] = 9
        assertEquals(listOf(9, 2, 3, 4), thawed.list())
        assertEquals(listOf(1, 2, 3), view.list(), "the frozen view does not see the thawed copy")
    }

    @Test
    fun anObserverIsToldTheStateBeforeAndTheSeriesAfterEveryWriteUntilItUnsubscribes() {
        val series = mutableSeriesOf(1, 2, 3)
        val seen = ArrayList<Pair<List<Int>, List<Int>>>()
        val stop = series.subscribe { change -> seen.add(change.a.list() to change.b.list()) }
        series.append(4)
        series.insert(0, 0)
        series[1] = 9
        series.removeAt(2)
        series.clear()
        assertEquals(
            listOf(
                listOf(1, 2, 3) to listOf(1, 2, 3, 4),
                listOf(1, 2, 3, 4) to listOf(0, 1, 2, 3, 4),
                listOf(0, 1, 2, 3, 4) to listOf(0, 9, 2, 3, 4),
                listOf(0, 9, 2, 3, 4) to listOf(0, 9, 3, 4),
                listOf(0, 9, 3, 4) to emptyList(),
            ),
            seen,
        )
        assertEquals(5L, series.version())
        stop()
        series.append(5)
        assertEquals(5, seen.size, "no more calls once unsubscribed")
        assertTrue(series.version() == 6L)
    }
}
