package borg.trikeshed.host

/**
 * What the terminal can do: 256 colours and the kitty keyboard protocol, which the line editor
 * and the coloured prompt use. It is read from the environment, never by asking the terminal.
 */
data class Caps(val term: String, val kitty: Boolean, val colors256: Boolean, val truecolor: Boolean) {
    /** Why this terminal is not enough, or null when it is kitty or xterm-256color (or better). */
    val shortfall: String?
        get() = if (kitty || colors256) null else "the terminal must be kitty or xterm-256color: TERM=\"$term\""

    companion object {
        fun of(env: Map<String, String>): Caps {
            val term = env["TERM"].orEmpty()
            val colorTerm = env["COLORTERM"].orEmpty()
            val kitty = term.contains("kitty") || env["KITTY_WINDOW_ID"] != null
            val truecolor = colorTerm == "truecolor" || colorTerm == "24bit"
            val colors256 = kitty || truecolor || term.contains("256color") || term.contains("truecolor")
            return Caps(term, kitty, colors256, truecolor)
        }
    }
}
