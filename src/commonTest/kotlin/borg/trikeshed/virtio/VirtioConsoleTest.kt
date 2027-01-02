package borg.trikeshed.virtio

import kotlin.test.*

/** [VirtioConsole] behind [VirtioMmio] with a driver that keeps the rings, then with drivers that do not. */
class VirtioConsoleTest {
    val bytes = ByteArray(0x8000)
    val ram = object : GuestRam {
        fun at(at: GuestAddress, size: Int): Int = at.toInt().also { check(at >= 0 && at <= bytes.size - size) { "outside" } }
        override fun read(at: GuestAddress, size: Int): Long = at(at, size).let { a -> (0 until size).fold(0L) { x, i -> x or ((bytes[a + i].toLong() and 0xff) shl (8 * i)) } }
        override fun write(at: GuestAddress, size: Int, x: Long) = at(at, size).let { a -> for (i in 0 until size) bytes[a + i] = (x shr (8 * i)).toByte() }
    }
    val sent = StringBuilder()
    var typed = ""
    val console = VirtioConsole(ram, object : ConsoleLine {
        override fun read(at: GuestAddress, room: Int): Int = typed.take(room).also { typed = typed.drop(room); it.forEachIndexed { i, c -> ram.write(at + i, 1, c.code.toLong()) } }.length
        override fun write(at: GuestAddress, bytes: Int) { for (i in 0 until bytes) sent.append(ram.read(at + i, 1).toInt().toChar()) }
    })
    val transport = VirtioMmio(console)

    /** Queue [which] at page 1 + 2 [which], of 4. */
    fun queue(which: Int) = 0x1000L * (1 + 2 * which)
    fun descriptor(which: Int, n: Int, address: Long, length: Int, flags: Int = 0, next: Int = 0) {
        val at = queue(which) + 16 * n
        ram.write(at, 8, address); ram.write(at + 8, 4, length.toLong()); ram.write(at + 12, 2, flags.toLong()); ram.write(at + 14, 2, next.toLong())
    }
    fun offer(which: Int, count: Int, head: Int) {
        ram.write(queue(which) + 64 + 4 + 2 * (count and 3), 2, head.toLong())
        ram.write(queue(which) + 64 + 2, 2, (count + 1).toLong() and 0xffff)
    }
    fun used(which: Int): Int = ram.read(queue(which) + 0x1000 + 2, 2).toInt()
    fun start() {
        transport.write(0x28, 4096)
        for (which in 0..1) for ((register, x) in listOf(0x30 to which, 0x38 to 4, 0x3c to 4096, 0x40 to (queue(which) shr 12).toInt())) transport.write(register, x)
    }

    @Test fun bytesPassBothWaysPastTheEndOfTheIndex() {
        start()
        assertEquals(listOf(0x74726976, 1, 3), listOf(0x000, 0x004, 0x008).map { transport.read(it) })
        descriptor(0, 0, 0x6000, 8, flags = 2)
        descriptor(1, 2, 0x6100, 1, flags = 1, next = 3) // a chain of two
        descriptor(1, 3, 0x6200, 2)
        for (i in 0 until 70_000) {
            val c = 'a' + i % 26
            offer(0, i, 0)
            typed = "$c!"
            assertTrue(console.receives)
            assertEquals(2, console.receive())
            transport.raise()
            assertEquals(1, transport.read(0x60))
            transport.write(0x64, 1)
            assertEquals(0, transport.read(0x60))
            ram.write(0x6100, 1, ram.read(0x6000, 1))
            ram.write(0x6200, 2, 0x0a00L or '.'.code.toLong())
            offer(1, i, 2)
            transport.write(0x50, 1)
            assertEquals((i + 1) and 0xffff, used(1))
            assertEquals(used(0), used(1))
            transport.write(0x64, 1)
        }
        assertFalse(console.receives)
        assertEquals((0 until 70_000).joinToString("") { "${'a' + it % 26}.\n" }, sent.toString())
        assertEquals(0, console.also { offer(0, 70_000, 0) }.receive()) // the line has ended: the buffer goes back empty
    }

    @Test fun aDriverIsAnsweredOnlyWithinItsMemoryAndItsQueues() {
        fun refused(driver: () -> Unit) {
            transport.write(0x70, 0)
            start()
            assertFailsWith<IllegalStateException> { driver() }
        }
        fun notify() { offer(1, 0, 0); transport.write(0x50, 1) }
        for (size in listOf(0, 3, -4, 512)) refused { transport.write(0x30, 0); transport.write(0x38, size) }
        refused { transport.write(0x40, 0x7fffffff); notify() }
        refused { descriptor(1, 0, 0x7fff, 2); notify() }
        refused { descriptor(1, 0, -1, 1); notify() }
        refused { descriptor(1, 0, 0x6000, -1); notify() }
        refused { descriptor(1, 0, 0x6000, 1, flags = 2); notify() }
        refused { descriptor(1, 0, 0x6000, 1, flags = 1, next = 0); notify() } // a chain that is a ring
        refused { descriptor(1, 0, 0x6000, 1, flags = 1, next = 4); notify() }
        refused { offer(1, 0, 4); transport.write(0x50, 1) }
        refused { descriptor(0, 0, 0x6000, 8); offer(0, 0, 0); console.receive() }
        transport.write(0x50, 2) // a queue that is not there
    }

    @Test fun theLowestInterruptIsTakenAndEndedBeforeTheNext() {
        val gic = Gic()
        gic.line(48, true)
        assertFalse(gic.raised)
        gic.write(0x104, 1 shl 16)
        gic.write(0x100, 1 shl 27)
        gic.line(27, true)
        assertEquals(listOf(27, Gic.SPURIOUS), List(2) { gic.read(0x1000c) })
        gic.line(27, false)
        assertFalse(gic.raised)
        gic.write(0x10010, 27)
        assertEquals(48, gic.read(0x1000c))
        gic.write(0x10010, 48)
        gic.write(0x184, 1 shl 16)
        assertEquals(Gic.SPURIOUS, gic.read(0x1000c))
    }
}
