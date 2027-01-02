package borg.trikeshed.virtio

/** What a console's port is connected to: bytes straight to and from the machine's memory. */
interface ConsoleLine {
    /** At most [room] bytes the line has, put at [at]; how many, 0 at its end. Asked only when it has some, or has ended. */
    fun read(at: GuestAddress, room: Int): Int
    fun write(at: GuestAddress, bytes: Int)
}

/** A virtio console without features, which is its port 0 (virtio 1.2, 5.3): queue 0 receives, queue 1 transmits. */
class VirtioConsole(ram: GuestRam, val line: ConsoleLine) : VirtioDevice {
    override val id: Int get() = 3
    override val queues: Array<Virtqueue> = arrayOf(Virtqueue(ram), Virtqueue(ram))

    override fun notified(which: Int): Boolean {
        if (which != 1) return false
        val transmit = queues[1]
        var asks = false
        while (transmit.offers) {
            val head = transmit.take()
            var n = head
            var left = transmit.size
            while (n >= 0) {
                check(left > 0) { "a chain that does not end" }
                left--
                check(!transmit.writable(n)) { "a transmit buffer for the device to write" }
                line.write(transmit.address(n), transmit.length(n))
                n = transmit.next(n)
            }
            asks = transmit.use(head, 0) || asks
        }
        return asks
    }

    /** Whether the driver has room for what the line has. */
    val receives: Boolean get() = queues[0].offers

    /** What the line has, in the next buffer the driver has offered: how many bytes, 0 at the line's end, when the buffer goes back empty. */
    fun receive(): Int {
        val receive = queues[0]
        val head = receive.take()
        check(receive.writable(head)) { "a receive buffer the device cannot write" }
        return line.read(receive.address(head), receive.length(head)).also { receive.use(head, it) }
    }
}
