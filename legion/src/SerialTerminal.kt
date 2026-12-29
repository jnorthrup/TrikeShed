package borg.trikeshed.legion

import borg.trikeshed.host.Key
import borg.trikeshed.host.Terminal
import borg.trikeshed.host.decodeKeys

/** A byte the serial line has received, or -1 while there is none (mlir-nix utils/mach/<machine>/machine.mlir). */
external fun serial_poll(): Int

/** The next tick, the machine asleep until it comes (mlir-nix utils/mach/runtime.mlir). */
external fun await(): Long

/** The serial line in raw mode: a new line goes out as CR LF, and an escape sequence's bytes are decoded together. */
class SerialTerminal : Terminal {
    override fun write(text: String) {
        for (c in text) {
            if (c == '\n') print('\r')
            print(c)
        }
    }

    private fun byte(): Byte {
        while (true) {
            val b = serial_poll()
            if (b >= 0) return b.toByte()
            await()
        }
    }

    /** How many bytes the character that [first] begins takes: ESC [ x is three, UTF-8 says its own length. */
    private fun extent(first: Int): Int = when {
        first == 0x1b -> 3
        first >= 0xf0 -> 4
        first >= 0xe0 -> 3
        first >= 0xc0 -> 2
        else -> 1
    }

    override fun read(): Key? {
        while (true) {
            val first = byte()
            val bytes = ByteArray(extent(first.toInt() and 0xff))
            bytes[0] = first
            for (i in 1 until bytes.size) bytes[i] = byte()
            val keys = decodeKeys(bytes)
            if (keys.isNotEmpty()) return keys[0]
        }
    }
}
