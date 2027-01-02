package borg.trikeshed.virtio

/**
 * A GIC version 2 as far as one processor and level-triggered interrupts need it: the distributor's enable registers and the
 * processor interface's acknowledge and end, at their offsets from the distributor with the interface 64 KiB above it. Priorities,
 * targets and groups read as 0 and are not kept, so the lowest number is taken first and one is taken at a time.
 */
class Gic {
    companion object {
        /** What an acknowledge gives when nothing waits. */
        const val SPURIOUS: Int = 1023
    }

    val enabled: IntArray = IntArray(32)
    val lines: IntArray = IntArray(32)
    var active: Int = SPURIOUS

    /** Interrupt [id]'s line, up or down. */
    fun line(id: Int, up: Boolean) {
        val bit = 1 shl (id and 31)
        lines[id shr 5] = if (up) lines[id shr 5] or bit else lines[id shr 5] and bit.inv()
    }

    /** The lowest interrupt that is up and let through. */
    val waiting: Int
        get() {
            for (i in 0 until 32) {
                val up = lines[i] and enabled[i]
                if (up != 0) return 32 * i + up.countTrailingZeroBits()
            }
            return SPURIOUS
        }

    /** Whether the processor is to be interrupted. */
    val raised: Boolean get() = active == SPURIOUS && waiting != SPURIOUS

    fun read(offset: Int): Int = when {
        offset in 0x100..0x17c -> enabled[(offset - 0x100) shr 2] // GICD_ISENABLER
        offset == 0x1000c -> (if (raised) waiting else SPURIOUS).also { if (it != SPURIOUS) active = it } // GICC_IAR
        else -> 0
    }

    fun write(offset: Int, x: Int) {
        when {
            offset in 0x100..0x17c -> ((offset - 0x100) shr 2).let { enabled[it] = enabled[it] or x } // GICD_ISENABLER
            offset in 0x180..0x1fc -> ((offset - 0x180) shr 2).let { enabled[it] = enabled[it] and x.inv() } // GICD_ICENABLER
            offset == 0x10010 && x == active -> active = SPURIOUS // GICC_EOIR
        }
    }
}
