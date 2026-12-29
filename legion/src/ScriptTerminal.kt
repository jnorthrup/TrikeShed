package borg.trikeshed.legion

import borg.trikeshed.host.Key
import borg.trikeshed.host.Terminal
import borg.trikeshed.host.decodeKeys

/** A terminal whose output is text kept and whose input is the keys of a script (decodeKeys: text, enter, backspace, esc [ A). */
class ScriptTerminal(val script: ByteArray) : Terminal {
    val out: StringBuilder = StringBuilder()
    private val keys: List<Key> = decodeKeys(script)
    private var at: Int = 0
    override fun write(text: String) { out.append(text) }
    override fun read(): Key? {
        if (at < keys.size) { val k = keys[at]; at = at + 1; return k }
        return Key.EndOfInput
    }
}

/** The lines of a text as a Sequence, for Init.run. */
class ScriptLines(val text: String) : Sequence<String> {
    override fun iterator(): Iterator<String> = text.split('\n').iterator()
}
