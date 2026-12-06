package borg.trikeshed.collections

import kotlin.jvm.JvmInline

/**
 * Binary min-heap as index arithmetic over slots the caller owns. [less] orders two slots and [swap]
 * exchanges them; both are lambda literals inlined at each call site, so every heap compiles to its
 * own monomorphic loop: no element objects, no boxing, no `Comparator` dispatch.
 */
inline fun heapUp(slot: Int, less: (Int, Int) -> Boolean, swap: (Int, Int) -> Unit) {
    var i = slot
    while (i > 0) {
        val p = (i - 1) ushr 1
        if (!less(i, p)) return
        swap(i, p); i = p
    }
}

inline fun heapDown(slot: Int, size: Int, less: (Int, Int) -> Boolean, swap: (Int, Int) -> Unit) {
    var i = slot
    while (true) {
        val l = 2 * i + 1
        if (l >= size) return
        val r = l + 1
        val c = if (r < size && less(r, l)) r else l
        if (!less(c, i)) return
        swap(i, c); i = c
    }
}

/**
 * A min-heap of (key, payload) Long pairs in one `LongArray`: slot 0 is the size, pair i sits at
 * `1 + 2i`. Ordered by key, then payload. A value class over the array: calls are static, the heap
 * is never boxed while it is used by its own type. A full heap does not grow: its owner spills
 * [popMin] into a sorted run (replacement selection) and [replaceMin] feeds the next key in place.
 */
@JvmInline
value class MinHeap(val slots: LongArray) {
    constructor(capacity: Int) : this(LongArray(1 + 2 * capacity))

    val size: Int get() = slots[0].toInt()
    val capacity: Int get() = (slots.size - 1) ushr 1
    val minKey: Long get() = slots[1]
    val minPayload: Long get() = slots[2]
    fun key(i: Int): Long = slots[1 + 2 * i]
    fun payload(i: Int): Long = slots[2 + 2 * i]

    fun push(key: Long, payload: Long) {
        val i = size
        require(i < capacity) { "heap full at $i" }
        slots[1 + 2 * i] = key; slots[2 + 2 * i] = payload; slots[0] = (i + 1).toLong()
        heapUp(i, { a, b -> before(a, b) }, { a, b -> exchange(a, b) })
    }

    /** Replaces the minimum with ([key], [payload]) and restores order: one sift, no pop/push pair. */
    fun replaceMin(key: Long, payload: Long) {
        slots[1] = key; slots[2] = payload
        heapDown(0, size, { a, b -> before(a, b) }, { a, b -> exchange(a, b) })
    }

    /** Removes the minimum; read [minKey]/[minPayload] first. */
    fun popMin() {
        val n = size - 1
        slots[1] = slots[1 + 2 * n]; slots[2] = slots[2 + 2 * n]; slots[0] = n.toLong()
        heapDown(0, n, { a, b -> before(a, b) }, { a, b -> exchange(a, b) })
    }

    private fun before(a: Int, b: Int): Boolean {
        val ka = slots[1 + 2 * a]; val kb = slots[1 + 2 * b]
        return ka < kb || ka == kb && slots[2 + 2 * a] < slots[2 + 2 * b]
    }

    private fun exchange(a: Int, b: Int) {
        val ia = 1 + 2 * a; val ib = 1 + 2 * b
        val k = slots[ia]; slots[ia] = slots[ib]; slots[ib] = k
        val p = slots[ia + 1]; slots[ia + 1] = slots[ib + 1]; slots[ib + 1] = p
    }
}

/**
 * k-way merge of sorted runs of packed keys into [out] (sized to the runs' total) through a [MinHeap]
 * of run heads, the run index as payload. Equal keys keep run order, so runs listed oldest first
 * emit their newest duplicate last. Returns the count written.
 */
fun mergeRuns(runs: Array<LongArray>, out: LongArray): Int {
    val heads = MinHeap(runs.size)
    val at = IntArray(runs.size)
    for (r in runs.indices) if (runs[r].isNotEmpty()) heads.push(runs[r][0], r.toLong())
    var n = 0
    while (heads.size > 0) {
        out[n++] = heads.minKey
        val r = heads.minPayload.toInt(); val next = ++at[r]
        if (next < runs[r].size) heads.replaceMin(runs[r][next], r.toLong()) else heads.popMin()
    }
    return n
}

/**
 * A min-max heap (Atkinson et al. 1986) of (key, payload) Long pairs in the [MinHeap] layout: slot 0 is the size,
 * pair i sits at `1 + 2i`. Even depths are min levels and odd depths max levels, so both ends are O(1) to read
 * and O(log n) to remove. Ordered by key, then payload.
 */
@JvmInline
value class MinMaxHeap(val slots: LongArray) {
    constructor(capacity: Int) : this(LongArray(1 + 2 * capacity))

    val size: Int get() = slots[0].toInt()
    val capacity: Int get() = (slots.size - 1) ushr 1
    val minKey: Long get() = slots[1]
    val minPayload: Long get() = slots[2]
    val maxKey: Long get() = slots[1 + 2 * maxSlot()]
    val maxPayload: Long get() = slots[2 + 2 * maxSlot()]
    fun key(i: Int): Long = slots[1 + 2 * i]
    fun payload(i: Int): Long = slots[2 + 2 * i]

    fun push(key: Long, payload: Long) {
        val i = size
        require(i < capacity) { "heap full at $i" }
        slots[1 + 2 * i] = key; slots[2 + 2 * i] = payload; slots[0] = (i + 1).toLong()
        if (i == 0) return
        val p = (i - 1) ushr 1
        if (minLevel(i)) { if (before(p, i)) { exchange(i, p); up(p, false) } else up(i, true) }
        else { if (before(i, p)) { exchange(i, p); up(p, true) } else up(i, false) }
    }

    /** Removes the minimum; read [minKey]/[minPayload] first. */
    fun popMin(): Unit = remove(0)

    /** Removes the maximum; read [maxKey]/[maxPayload] first. */
    fun popMax(): Unit = remove(maxSlot())

    fun clear() { slots[0] = 0 }

    /** The slot holding [key], or -1: a walk that skips a min-level subtree above [key] and a max-level one below it. */
    fun indexOf(key: Long, slot: Int = 0): Int {
        if (slot >= size) return -1
        val k = key(slot)
        if (k == key) return slot
        if (if (minLevel(slot)) key < k else key > k) return -1
        val left = indexOf(key, 2 * slot + 1)
        return if (left >= 0) left else indexOf(key, 2 * slot + 2)
    }

    fun maxSlot(): Int = when (size) { 0, 1 -> 0; 2 -> 1; else -> if (before(1, 2)) 2 else 1 }

    fun remove(slot: Int) {
        val n = size - 1
        slots[1 + 2 * slot] = slots[1 + 2 * n]; slots[2 + 2 * slot] = slots[2 + 2 * n]; slots[0] = n.toLong()
        if (slot < n) down(slot)
    }

    fun minLevel(i: Int): Boolean = (31 - (i + 1).countLeadingZeroBits()) and 1 == 0

    /** Sifts [i] toward the root along its own kind of level: grandparents. */
    fun up(slot: Int, min: Boolean) {
        var i = slot
        while (i > 2) {
            val g = (((i - 1) ushr 1) - 1) ushr 1
            if (if (min) before(i, g) else before(g, i)) { exchange(i, g); i = g } else return
        }
    }

    fun down(slot: Int) {
        val min = minLevel(slot)
        var i = slot
        while (true) {
            val first = 2 * i + 1
            if (first >= size) return
            var m = first
            var c = first + 1
            while (c <= 2 * first + 4 && c < size) {
                if (if (min) before(c, m) else before(m, c)) m = c
                c = if (c == first + 1) 2 * first + 1 else c + 1
            }
            if (if (min) !before(m, i) else !before(i, m)) return
            exchange(m, i)
            if (m <= first + 1) return
            val p = (m - 1) ushr 1
            if (if (min) before(p, m) else before(m, p)) exchange(m, p)
            i = m
        }
    }

    fun before(a: Int, b: Int): Boolean {
        val ka = slots[1 + 2 * a]; val kb = slots[1 + 2 * b]
        return ka < kb || ka == kb && slots[2 + 2 * a] < slots[2 + 2 * b]
    }

    fun exchange(a: Int, b: Int) {
        val ia = 1 + 2 * a; val ib = 1 + 2 * b
        val k = slots[ia]; slots[ia] = slots[ib]; slots[ib] = k
        val p = slots[ia + 1]; slots[ia + 1] = slots[ib + 1]; slots[ib + 1] = p
    }
}
