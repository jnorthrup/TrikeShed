package borg.trikeshed.collections

import borg.trikeshed.lib.*
import kotlin.random.Random
import kotlin.test.*

class MinMaxHeapTest {
    @Test fun bothEndsDrainInOrderUnderMixedPushAndPop() {
        val r = Random(7)
        val heap = MinMaxHeap(512)
        val held = mutableListOf<Long>()
        repeat(4000) {
            when {
                held.size < 400 && r.nextInt(3) != 0 -> r.nextLong(1000).let { heap.push(it, it * 3); held.add(it) }
                held.isNotEmpty() && r.nextBoolean() -> {
                    val min = held.min(); assertEquals(min, heap.minKey); assertEquals(min * 3, heap.minPayload)
                    heap.popMin(); held.remove(min)
                }
                held.isNotEmpty() -> {
                    val max = held.max(); assertEquals(max, heap.maxKey); assertEquals(max * 3, heap.maxPayload)
                    heap.popMax(); held.remove(max)
                }
            }
            assertEquals(held.size, heap.size)
            val probe = r.nextLong(1000)
            val at = heap.indexOf(probe)
            if (probe in held) assertEquals(probe, heap.key(at)) else assertEquals(-1, at)
        }
    }

    @Test fun equalKeysOrderByPayload() {
        val heap = MinMaxHeap(4)
        for (p in s_[5L, 1L, 9L].view) heap.push(2, p)
        assertEquals(1L, heap.minPayload)
        assertEquals(9L, heap.maxPayload)
    }
}
