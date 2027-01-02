package borg.trikeshed.virtio

/** An address in a machine's memory, as the machine says it. */
typealias GuestAddress = Long

/** A machine's memory as its host reads and writes it: little endian, 1, 2, 4 or 8 bytes at a time. An address outside it is refused with an [IllegalStateException]. */
interface GuestRam {
    fun read(at: GuestAddress, size: Int): Long
    fun write(at: GuestAddress, size: Int, x: Long)
}

/**
 * A split virtqueue as its device sees it (virtio 1.2, 2.7), laid out for a legacy transport (2.7.2): [size] descriptors from
 * the page [page], what the driver offers behind them, and from the next multiple of [align] what the device has used. The
 * driver is not trusted: a queue, an index or a chain it cannot have is an [IllegalStateException], and the device's own
 * counts are kept here and not read back.
 */
class Virtqueue(val ram: GuestRam, val most: Int = 256) {
    var size: Int = 0
    var align: Int = 4096
    var page: Int = 0

    /** Chains taken and chains given back since the start, modulo 2^16. */
    var taken: Int = 0
    var given: Int = 0

    val descriptors: GuestAddress get() = (page.toLong() and 0xffffffffL) shl 12
    val available: GuestAddress get() = descriptors + 16L * size
    val used: GuestAddress get() = (available + 6 + 2L * size + align - 1) and (align - 1L).inv()

    /** The queue as the driver found it: no page, nothing taken. */
    fun reset() {
        size = 0
        page = 0
        taken = 0
        given = 0
    }

    /** Whether the driver has offered a chain that is not taken. */
    val offers: Boolean get() = page != 0 && size != 0 && ram.read(available + 2, 2).toInt() != taken

    /** The next offered chain, by the number of its first descriptor; [offers] must hold. */
    fun take(): Int {
        val head = ram.read(available + 4 + 2L * (taken and (size - 1)), 2).toInt()
        taken = (taken + 1) and 0xffff
        return descriptor(head)
    }

    fun descriptor(n: Int): Int {
        check(n < size) { "a descriptor outside its queue" }
        return n
    }

    /** Where the buffer of descriptor [n] is, its length, and whether the device writes it. */
    fun address(n: Int): GuestAddress = ram.read(descriptors + 16L * n, 8)
    fun length(n: Int): Int = ram.read(descriptors + 16L * n + 8, 4).toInt().also { check(it >= 0) { "a buffer of 2 GiB or more" } }
    fun writable(n: Int): Boolean = ram.read(descriptors + 16L * n + 12, 2).toInt() and 2 != 0

    /** The descriptor after [n] in its chain, or -1. */
    fun next(n: Int): Int = if (ram.read(descriptors + 16L * n + 12, 2).toInt() and 1 == 0) -1 else descriptor(ram.read(descriptors + 16L * n + 14, 2).toInt())

    /** The chain that begins at [head] given back with [written] bytes in it; whether the driver asks for an interrupt. */
    fun use(head: Int, written: Int): Boolean {
        val entry = used + 4 + 8L * (given and (size - 1))
        ram.write(entry, 4, head.toLong())
        ram.write(entry + 4, 4, written.toLong())
        given = (given + 1) and 0xffff
        ram.write(used + 2, 2, given.toLong())
        return ram.read(available, 2).toInt() and 1 == 0
    }
}
