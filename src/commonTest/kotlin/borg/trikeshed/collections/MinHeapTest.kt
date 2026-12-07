package borg.trikeshed.collections

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * [MinHeap] is a min-heap of (key, payload) pairs in one `LongArray`, ordered by key and then payload, that does not grow; [mergeRuns] merges
 * sorted runs through it and "equal keys keep run order". The model is a list of pairs sorted by the same order, and for the merge the sorted
 * concatenation of the runs with ties in run order.
 */
class MinHeapTest {
    private val order = compareBy<Pair<Long, Long>>({ it.first }, { it.second })

    @Test
    fun anySequenceOfPushPopAndReplaceAgreesWithASortedList() {
        for (seed in 0 until 600) {
            val random = Random(seed)
            val heap = MinHeap(8)
            val model = ArrayList<Pair<Long, Long>>()
            for (step in 0 until 60) {
                val where = "seed $seed step $step"
                when (random.nextInt(4)) {
                    0, 1 -> if (model.size < 8) { val pair = random.nextInt(10).toLong() to random.nextInt(10).toLong(); heap.push(pair.first, pair.second); model.add(pair) }
                    2 -> if (model.isNotEmpty()) { model.remove(model.minWith(order)); heap.popMin() }
                    3 -> if (model.isNotEmpty()) {
                        val pair = random.nextInt(10).toLong() to random.nextInt(10).toLong()
                        model.remove(model.minWith(order)); model.add(pair); heap.replaceMin(pair.first, pair.second)
                    }
                }
                assertEquals(model.size, heap.size, "size: $where")
                if (model.isNotEmpty()) {
                    val least = model.minWith(order)
                    assertEquals(least, heap.minKey to heap.minPayload, "min: $where")
                }
            }
        }
    }

    @Test
    fun theHeapDrainsInKeyThenPayloadOrder() {
        val heap = MinHeap(6)
        for ((k, p) in listOf(5L to 9L, 1L to 4L, 5L to 3L, 3L to 8L, 1L to 2L, 5L to 7L)) heap.push(k, p)
        val out = ArrayList<Pair<Long, Long>>()
        while (heap.size > 0) { out += heap.minKey to heap.minPayload; heap.popMin() }
        assertEquals(listOf(1L to 2L, 1L to 4L, 3L to 8L, 5L to 3L, 5L to 7L, 5L to 9L), out)
    }

    @Test
    fun aFullHeapRefusesAPushAndKeepsWhatItHolds() {
        val heap = MinHeap(2)
        heap.push(2, 20); heap.push(1, 10)
        assertEquals(2, heap.capacity)
        assertFailsWith<IllegalArgumentException> { heap.push(0, 0) }
        assertEquals(2, heap.size)
        assertEquals(1L to 10L, heap.minKey to heap.minPayload)
    }

    @Test
    fun theMergeOfSortedRunsIsTheirSortedConcatenationAndEqualKeysComeOutInRunOrder() {
        for (seed in 0 until 600) {
            val random = Random(seed)
            val runs = Array(random.nextInt(0, 7)) { LongArray(random.nextInt(0, 7)) { random.nextInt(8).toLong() }.also { it.sort() } }
            val total = runs.sumOf { it.size }
            val out = LongArray(total)
            assertEquals(total, mergeRuns(runs, out), "count: seed $seed")
            assertEquals(runs.flatMap { it.toList() }.sorted(), out.toList(), "merge: seed $seed ${runs.map { it.toList() }}")
        }
    }

    @Test
    fun theHeapOfRunHeadsReleasesEqualKeysInRunOrderWhichIsHowTheMergeKeepsThem() {
        // mergeRuns writes keys only, so the order of equal keys is not in its output; it lives in the heap of run heads (key, then run index as payload). This is that loop, read through the payload.
        fun packed(key: Int, run: Int) = (key.toLong() shl 8) or run.toLong()
        val runs = arrayOf(longArrayOf(packed(1, 0), packed(2, 0)), longArrayOf(packed(1, 1), packed(2, 1)), longArrayOf(packed(2, 2)))
        // keys alone decide the merge here, so give the merge the keys and check the head order through the payload by merging pairs
        val heap = MinHeap(3)
        for (r in runs.indices) heap.push(runs[r][0] ushr 8, r.toLong())
        val order = ArrayList<Long>()
        val at = IntArray(runs.size)
        while (heap.size > 0) {
            order += heap.minPayload
            val r = heap.minPayload.toInt(); val next = ++at[r]
            if (next < runs[r].size) heap.replaceMin(runs[r][next] ushr 8, r.toLong()) else heap.popMin()
        }
        assertEquals(listOf(0L, 1L, 0L, 1L, 2L), order, "equal keys leave the heap in run order: the oldest run's first")
    }

    @Test
    fun theSlotsAreTheDocumentedLayoutSlotZeroIsTheSizeAndPairIAt1Plus2I() {
        val heap = MinHeap(3)
        heap.push(7, 70); heap.push(3, 30)
        assertEquals(listOf(2L, 3L, 30L, 7L, 70L, 0L, 0L), heap.slots.toList())
        assertEquals(3L, heap.key(0)); assertEquals(30L, heap.payload(0))
        assertEquals(7L, heap.key(1)); assertEquals(70L, heap.payload(1))
        assertEquals(3, heap.capacity)
        assertEquals(2, MinHeap(LongArray(6)).capacity, "an array of even length over-allocates by one slot: the size takes one, the pairs the rest")
    }

    @Test
    fun noRunsOrEmptyRunsMergeToNothing() {
        assertEquals(0, mergeRuns(emptyArray(), LongArray(0)))
        assertEquals(0, mergeRuns(arrayOf(LongArray(0), LongArray(0)), LongArray(0)))
        val out = LongArray(2)
        assertEquals(2, mergeRuns(arrayOf(LongArray(0), longArrayOf(1, 2), LongArray(0)), out))
        assertEquals(listOf(1L, 2L), out.toList())
    }
}
