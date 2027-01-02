package borg.trikeshed.virtio

/** What stands behind a transport: its device type [id] (virtio 1.2, 5) and its queues. */
interface VirtioDevice {
    val id: Int
    val queues: Array<Virtqueue>

    /** The driver has offered something on queue [which]; whether it asks for an interrupt for what has been used since. */
    fun notified(which: Int): Boolean
}

/**
 * A legacy virtio-mmio transport, Version 1 (virtio 1.2, 4.2.4), with [device] behind it: its registers as the machine reads
 * and writes them, 4 bytes at a time, and its interrupt, up while [interrupt] is not 0. No feature is offered.
 */
class VirtioMmio(val device: VirtioDevice) {
    var selected: Int = 0
    var status: Int = 0
    var interrupt: Int = 0

    val queue: Virtqueue? get() = if (selected >= 0 && selected < device.queues.size) device.queues[selected] else null

    fun read(offset: Int): Int = when (offset) {
        0x000 -> 0x74726976 // MagicValue, "virt"
        0x004 -> 1 // Version
        0x008 -> device.id // DeviceID
        0x034 -> queue?.most ?: 0 // QueueNumMax
        0x040 -> queue?.page ?: 0 // QueuePFN
        0x060 -> interrupt // InterruptStatus
        0x070 -> status // Status
        else -> 0
    }

    fun write(offset: Int, x: Int) {
        when (offset) {
            0x028 -> check(x == 4096) { "a guest page of $x bytes" } // GuestPageSize
            0x030 -> selected = x // QueueSel
            0x038 -> queue?.let { // QueueNum
                check(x > 0 && x <= it.most && x and (x - 1) == 0) { "a queue of $x" }
                it.size = x
            }
            0x03c -> queue?.let { // QueueAlign
                check(x > 0 && x and (x - 1) == 0) { "a queue aligned to $x" }
                it.align = x
            }
            0x040 -> queue?.let { if (x == 0) it.reset() else it.page = x } // QueuePFN
            0x050 -> if (x >= 0 && x < device.queues.size && device.notified(x)) raise() // QueueNotify
            0x064 -> interrupt = interrupt and x.inv() // InterruptACK
            0x070 -> { // Status, 0 a reset
                status = x
                if (x == 0) {
                    interrupt = 0
                    for (q in device.queues) q.reset()
                }
            }
        }
    }

    /** A used buffer to be looked at. */
    fun raise() {
        interrupt = interrupt or 1
    }
}
