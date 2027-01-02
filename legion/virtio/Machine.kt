package borg.trikeshed.legion.virtio

import borg.trikeshed.virtio.ConsoleLine
import borg.trikeshed.virtio.Gic
import borg.trikeshed.virtio.GuestAddress
import borg.trikeshed.virtio.GuestRam
import borg.trikeshed.virtio.VirtioConsole
import borg.trikeshed.virtio.VirtioMmio

// The hypervisor and the terminal of the machine this runs on: mlir-nix utils/mach/darwin/hypervisor.mlir.

/** A stopped machine with [bytes] of memory from [ram], the image that the program's argument names in it at [entry]; 0, or why not. */
external fun vm_open(ram: Long, bytes: Long, entry: Long): Int

/** The program's end, the machine's with it, and the terminal as it was. */
external fun vm_close(status: Int)

/** The machine run until it needs its host: 1 for an exception to look at, 2 for its virtual timer, anything else the end of it. */
external fun vm_run(): Int

/** Of the exception: its syndrome (ESR_EL2), and the address in the machine's memory map that an access went to. */
external fun vm_syndrome(): Long
external fun vm_address(): Long

/** General register [i], 31 the program counter. */
external fun vm_register(i: Int): Long
external fun vm_register_set(i: Int, x: Long)

/** Whether the machine finds an interrupt when it runs again. */
external fun vm_interrupt(up: Boolean)

/** Milliseconds until the virtual timer fires, 0 if it has, -1 when it is off; and the timer let through after it has been seen to. */
external fun vm_timer(): Int
external fun vm_timer_seen()

external fun ram_read(at: Long, size: Int): Long
external fun ram_write(at: Long, size: Int, x: Long)

/** Whether the terminal has bytes, or has ended, within [milliseconds]; -1 waits for it. Then the same time with no terminal to look at. */
external fun line_await(milliseconds: Int): Boolean
external fun line_sleep(milliseconds: Int)
external fun line_read(at: Long, room: Int): Int
external fun line_write(at: Long, bytes: Int)

/** The machine's memory: [BYTES] of it from [START]. */
object Ram : GuestRam {
    const val START: Long = 0x40000000L
    const val BYTES: Long = 64L shl 20

    fun within(at: GuestAddress, size: Int): GuestAddress {
        check(at >= START && at - START <= BYTES - size) { "an address outside the machine's memory" }
        return at
    }

    override fun read(at: GuestAddress, size: Int): Long = ram_read(within(at, size), size)
    override fun write(at: GuestAddress, size: Int, x: Long) = ram_write(within(at, size), size, x)
}

/** Standard input and output, the far end of the console. */
object Terminal : ConsoleLine {
    override fun read(at: GuestAddress, room: Int): Int = line_read(Ram.within(at, room), room)
    override fun write(at: GuestAddress, bytes: Int) = line_write(Ram.within(at, bytes), bytes)
}

/**
 * The machine mlir-nix's utils/mach/aarch64 images are made for, hosted: QEMU's virt as far as they look at it. A virtio
 * console is transport 0 (interrupt 48) of 32 at 0x0a00_0000, the interrupt controller is at 0x0800_0000, the timer is the
 * virtual one (interrupt 27), and what else is read is 0.
 */
class Machine {
    val gic: Gic = Gic()
    val console: VirtioConsole = VirtioConsole(Ram, Terminal)
    val transport: VirtioMmio = VirtioMmio(console)
    var ended: Boolean = false

    fun read(at: Long): Int = when (at shr 16) {
        0x0800L, 0x0801L -> gic.read((at - 0x08000000L).toInt())
        0x0a00L -> if (at < 0x0a000200L) transport.read((at - 0x0a000000L).toInt()) else 0
        0x0900L -> if (at == 0x09000018L) 0x10 else 0 // a PL011 that has received nothing
        else -> 0
    }

    fun write(at: Long, x: Int) {
        when (at shr 16) {
            0x0800L, 0x0801L -> {
                gic.write((at - 0x08000000L).toInt(), x)
                if (at == 0x08010010L && x == 27) {
                    gic.line(27, false)
                    vm_timer_seen()
                }
            }
            0x0a00L -> if (at < 0x0a000200L) transport.write((at - 0x0a000000L).toInt(), x)
        }
    }

    /** A load or store that no memory answered: the register it names, and the instruction stepped over. */
    fun access(syndrome: Long) {
        check((syndrome shr 24) and 1L == 1L) { "an access to a device with no syndrome" }
        val register = ((syndrome shr 16) and 31L).toInt()
        val at = vm_address()
        if ((syndrome shr 6) and 1L == 1L) write(at, if (register == 31) 0 else vm_register(register).toInt())
        else read(at).let { if (register != 31) vm_register_set(register, it.toLong() and 0xffffffffL) }
        step()
    }

    fun step() = vm_register_set(31, vm_register(31) + 4)

    /** The machine waits for an interrupt, and its host for the terminal or the timer; false when neither will give one. */
    fun sleep(): Boolean {
        step()
        gic.line(48, transport.interrupt != 0)
        if (gic.raised) return true
        val timer = vm_timer()
        if (ended || !console.receives) {
            if (timer < 0) return false
            line_sleep(timer)
        } else if (line_await(timer)) {
            if (console.receive() == 0) ended = true else transport.raise()
        }
        return true
    }

    /** Until the machine turns itself off, or sleeps for good because its terminal has ended. */
    fun run() {
        while (true) {
            gic.line(48, transport.interrupt != 0)
            vm_interrupt(gic.raised)
            val why = vm_run()
            if (why == 2) gic.line(27, true)
            else {
                check(why == 1) { "the machine stopped: $why" }
                val syndrome = vm_syndrome()
                when (val exception = ((syndrome shr 26) and 63L).toInt()) {
                    0x24 -> access(syndrome)
                    0x01 -> if (!sleep()) return
                    0x16 -> if (vm_register(0) == 0x84000008L) return else vm_register_set(0, -1L) // PSCI SYSTEM_OFF; nothing else is there
                    else -> error("an exception of class $exception at ${vm_register(31)}")
                }
            }
        }
    }
}

/** `host IMAGE`: the image booted, this terminal its console. */
fun main() {
    val opened = vm_open(Ram.START, Ram.BYTES, Ram.START + (2L shl 20))
    if (opened == 0) Machine().run()
    else println("usage: host IMAGE, an image for mlir-nix's utils/mach/aarch64 of less than 62 MiB")
    vm_close(if (opened == 0) 0 else 2)
}
