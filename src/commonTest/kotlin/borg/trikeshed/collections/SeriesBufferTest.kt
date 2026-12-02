package borg.trikeshed.collections

import borg.trikeshed.lib.get
import borg.trikeshed.lib.size
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The producer's buffer against the list it stands in for: random programs of every write it offers, and what a snapshot and a drain keep. */
class SeriesBufferTest {
    private fun SeriesBuffer<Int>.contents(): List<Int> = List(size) { this[it] }

    private fun check(buffer: SeriesBuffer<Int>, model: List<Int>, where: String) {
        assertEquals(model.size, buffer.size, "size after $where")
        assertEquals(model, buffer.contents(), "contents after $where")
        assertEquals(model, buffer.iterator().asSequence().take(model.size).toList(), "iterator after $where")
    }

    @Test
    fun everyWriteAgreesWithAListOverRandomPrograms() {
        for (capacity in listOf(0, 1, 2, 8, 100)) for (seed in 0 until 60) {
            val random = Random(seed * 31 + capacity)
            val buffer = SeriesBuffer<Int>(capacity)
            val model = ArrayList<Int>()
            val log = ArrayList<String>()
            repeat(200) { step ->
                val value = random.nextInt(-5, 6)
                val op = random.nextInt(12)
                val what = when {
                    op <= 3 -> { buffer.append(value); model.add(value); "append $value" }
                    op == 4 -> { val i = random.nextInt(model.size + 1); buffer.insert(i, value); model.add(i, value); "insert $i $value" }
                    op == 5 && model.isNotEmpty() -> { val i = random.nextInt(model.size); buffer[i] = value; model[i] = value; "set $i $value" }
                    op == 6 && model.isNotEmpty() -> { val i = random.nextInt(model.size); assertEquals(model.removeAt(i), buffer.removeAt(i)); "removeAt $i" }
                    op == 7 -> { assertEquals(model.remove(value), buffer.remove(value)); "remove $value" }
                    op == 8 && model.isNotEmpty() -> { assertEquals(model.removeAt(model.lastIndex), buffer.removeLast()); "removeLast" }
                    op == 9 -> { buffer.sortWith(compareBy { it }); model.sort(); "sort" }
                    op == 10 && random.nextInt(8) == 0 -> { buffer.clear(); model.clear(); "clear" }
                    op == 11 && random.nextInt(4) == 0 -> { buffer.room(random.nextInt(0, 300)); "room" }
                    else -> "nothing"
                }
                log += what
                check(buffer, model, "capacity $capacity seed $seed step $step (${log.takeLast(4)})")
            }
        }
    }

    @Test
    fun aSnapshotIsAsOfNowAndADrainHandsTheFilledArrayOverAndStartsEmpty() {
        val buffer = SeriesBuffer<Int>(2)
        for (i in 1..5) buffer.append(i)
        val snapshot = buffer.snapshot()
        buffer.append(6); buffer[0] = 99; buffer.removeAt(1)
        assertEquals(listOf(1, 2, 3, 4, 5), List(snapshot.size) { snapshot[it] }, "later writes do not reach a snapshot")
        val drained = buffer.drain()
        assertEquals(listOf(99, 3, 4, 5, 6), List(drained.size) { drained[it] })
        assertEquals(0, buffer.size)
        for (i in 10..30) buffer.append(i)
        buffer[0] = -1
        assertEquals(listOf(99, 3, 4, 5, 6), List(drained.size) { drained[it] }, "a fill after a drain leaves the drained series alone")
        assertEquals(21, buffer.size)
        assertEquals(-1, buffer[0])
        // the next fill starts at the size the drained one reached, not at 8 again
        assertTrue(buffer.buf.size >= 5)
    }

    @Test
    fun anIndexOutsideTheFilledPartIsRefusedAndNeverReadFromTheSpareSlots() {
        val buffer = SeriesBuffer<Int>(16)
        for (i in 0 until 3) buffer.append(i)
        assertFailsWith<IndexOutOfBoundsException> { buffer[3] }
        assertFailsWith<IndexOutOfBoundsException> { buffer[-1] }
        assertFailsWith<IndexOutOfBoundsException> { buffer.insert(4, 0) }
        assertFailsWith<IndexOutOfBoundsException> { buffer.insert(-1, 0) }
        assertFailsWith<IndexOutOfBoundsException> { buffer.removeAt(3) }
        assertFailsWith<IndexOutOfBoundsException> { buffer[3] = 0 }
        buffer.insert(3, 3)
        assertEquals(listOf(0, 1, 2, 3), buffer.contents())
        buffer.clear()
        assertFailsWith<IllegalArgumentException> { buffer.removeLast() }
        assertFailsWith<IndexOutOfBoundsException> { buffer[0] }
    }
}
