package borg.trikeshed.host

/**
 * The line as you type it: the terminal is a binding's, the editing is here. Enter keeps the
 * line in [history]; Ctrl-C abandons it and starts a new one; Ctrl-D on an empty line is the
 * end of input. Up and Down walk the history, redrawing the line.
 */
class LineEditor(
    private val terminal: Terminal,
    private val history: History = History(),
    private val prompt: String = "$ ",
) {
    /** One line, or null at the end of input. */
    fun readLine(): String? {
        val buffer = StringBuilder()
        var shown = 0
        fun draw() {
            val text = buffer.toString()
            val tail = maxOf(0, shown - text.length)
            terminal.write("\r" + prompt + text + " ".repeat(tail) + "\b".repeat(tail))
            shown = text.length
        }
        fun replace(text: String) {
            buffer.clear()
            buffer.append(text)
            draw()
        }
        terminal.write(prompt)
        while (true) {
            when (val key = terminal.read()) {
                null, Key.EndOfInput ->
                    if (buffer.isEmpty()) {
                        terminal.write("\n")
                        return null
                    }
                is Key.Typed -> {
                    buffer.append(key.c)
                    terminal.write(key.c.toString())
                    shown++
                }
                Key.Backspace ->
                    if (buffer.isNotEmpty()) {
                        buffer.deleteAt(buffer.length - 1)
                        terminal.write("\b \b")
                        shown--
                    }
                Key.Up -> history.previous(buffer.toString())?.let { replace(it) }
                Key.Down -> history.next()?.let { replace(it) }
                Key.Enter -> {
                    terminal.write("\n")
                    val line = buffer.toString()
                    history.add(line)
                    return line
                }
                Key.Interrupt -> {
                    terminal.write("^C\n" + prompt)
                    buffer.clear()
                    shown = 0
                }
            }
        }
    }
}
