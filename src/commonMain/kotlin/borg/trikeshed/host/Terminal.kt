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
