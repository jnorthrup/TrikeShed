package borg.trikeshed.host

/**
 * The lines typed so far: walked backward and forward (the draft you were typing comes back
 * when you walk past the newest entry), and searched by prefix. The terminal binding keeps
 * one of these; nothing here touches a terminal.
 */
class History(lines: List<String> = emptyList()) {
    private val entries = lines.toMutableList()
    private var at = entries.size
    private var draft = ""

    /** A line worth keeping: blank lines are not history. Returns whether it was kept. */
    fun add(line: String): Boolean {
        if (line.isBlank()) return false
        entries += line
        at = entries.size
        return true
    }

    /** The entry before the cursor, or null when there is none. [current] is kept as the draft. */
    fun previous(current: String = ""): String? {
        if (entries.isEmpty() || at == 0) return null
        if (at == entries.size) draft = current
        at--
        return entries[at]
    }

    /** The entry after the cursor: the draft once past the newest. Null when already on it. */
    fun next(): String? {
        if (at >= entries.size) return null
        at++
        return if (at == entries.size) draft else entries[at]
    }

    /** The newest entry starting with [prefix], without moving the cursor; null if none. */
    fun search(prefix: String): String? = entries.lastOrNull { it.startsWith(prefix) }

    fun all(): List<String> = entries.toList()
}
