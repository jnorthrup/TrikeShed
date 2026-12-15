package borg.trikeshed.host

/** One keypress, as a terminal binding reads it. */
sealed class Key {
    data class Typed(val c: Char) : Key()
    data object Backspace : Key()
    data object Up : Key()
    data object Down : Key()
    data object Enter : Key()
    data object Interrupt : Key()
    data object EndOfInput : Key()
}

/**
 * What a terminal binding provides: write text and read one key. The editing is
 * [LineEditor]'s; a real tty, a pty or a socket is the binding's.
 */
interface Terminal {
    fun write(text: String)
    fun read(): Key?
}

/**
 * The keys in terminal input bytes: text runs are decoded as UTF-8, `ESC [ A`/`B` are Up and
 * Down, and Enter, Backspace, Ctrl-C and Ctrl-D are their own keys. Other escape sequences are
 * dropped, one escape at a time, as a terminal in raw mode sends them.
 */
fun decodeKeys(bytes: ByteArray): List<Key> {
    val keys = mutableListOf<Key>()
    var i = 0
    while (i < bytes.size) {
        val b = bytes[i].toInt() and 0xff
        when {
            b == 0x1b -> {
                if (i + 2 < bytes.size && (bytes[i + 1].toInt() and 0xff) == '['.code) {
                    when (bytes[i + 2].toInt().toChar()) {
                        'A' -> keys += Key.Up
                        'B' -> keys += Key.Down
                    }
                    i += 3
                } else {
                    i++
                }
            }
            b == 0x0a || b == 0x0d -> { keys += Key.Enter; i++ }
            b == 0x7f || b == 0x08 -> { keys += Key.Backspace; i++ }
            b == 0x03 -> { keys += Key.Interrupt; i++ }
            b == 0x04 -> { keys += Key.EndOfInput; i++ }
            else -> {
                // a run of text up to the next control byte, decoded together so UTF-8 holds
                val start = i
                while (i < bytes.size && (bytes[i].toInt() and 0xff) >= 0x20) i++
                bytes.decodeToString(start, i).forEach { keys += Key.Typed(it) }
            }
        }
    }
    return keys
}
