@file:OptIn(ExperimentalAtomicApi::class)
@file:Suppress("UNCHECKED_CAST")

package borg.trikeshed.userspace.network

import borg.trikeshed.collections.*
import borg.trikeshed.lib.*
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * A table kept in key order is found by bisect, as Reiser4 finds a key in a node: the first position whose row [order]
 * does not put before the key sought (negative: before it). It is [SortedSeries.lower] for a key that is not a row.
 */
inline fun <T> Series<T>.bisect(order: (T) -> Int): Int {
    var lo = 0
    var hi = size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (order(this[mid]) < 0) lo = mid + 1 else hi = mid
    }
    return lo
}

/**
 * A table in key order that others than its reader change. Its [rows] are one Series that is never written: a change
 * is made in a copy, which then takes their place whole. So a worker that bisects the rows it took is not disturbed by
 * a caller changing the table on another thread, it never finds a change half made, and of two callers changing the
 * table at once neither's change is lost.
 */
class KeyTable<T>(val order: (T, T) -> Int) {
    val current = AtomicReference<Series<T>>(emptySeriesOf())

    /** The rows as they now stand. A reader takes them once for each thing it looks up. */
    val rows: Series<T> get() = current.load()

    /** [edit] changes a copy of the rows, which takes their place unless another change did so first, when it is made again. */
    inline fun change(edit: (SortedSeries<T>) -> Unit) {
        while (true) {
            val rows = current.load()
            val next = SortedSeries(order)
            for (row in rows.view) next.buffer.append(row)
            edit(next)
            if (current.compareAndSet(rows, next.buffer.drain())) return
        }
    }
}

/**
 * The rows [kept] says to keep, closed up in one pass: what removing many at once costs together, where
 * [SeriesBuffer.removeAt] moves every row after it for each.
 */
inline fun <T> SeriesBuffer<T>.retain(kept: (T) -> Boolean) {
    var next = 0
    for (at in 0 until count) {
        val row = buf[at] as T
        if (kept(row)) buf[next++] = row
    }
    buf.fill(null, next, count)
    count = next
}

/** This heap of deadlines with room for one more: itself, or when it is full its pairs in room twice the size. */
fun MinHeap.withRoom(): MinHeap = if (size < capacity) this else MinHeap(slots.copyOf(1 + 4 * capacity))
