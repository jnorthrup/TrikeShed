package borg.trikeshed.modelica

/**
 * Modelica source (.mo) as a key: its class tree. A class starts at a kind keyword (package,
 * model, block, record, connector, type, function, operator, class) after any prefixes (partial,
 * encapsulated, pure, redeclare, ...), takes the next word as its name, and is either a short
 * definition (`model X = Y;`, a leaf) or a long one closed by `end X;`. Nested classes get their
 * parent's path. Comments (// and block) and strings are skipped, so a kind word inside one
 * starts nothing.
 */
data class ModelicaClass(val kind: String, val name: String, val path: String, val depth: Int, val short: Boolean)

private val KINDS = setOf("package", "model", "block", "record", "connector", "type", "function", "operator", "class")

/** The tokens that matter: words, single-character punctuation, and whole strings as one token. */
private fun tokens(text: String): List<String> {
    val out = ArrayList<String>()
    var at = 0
    while (at < text.length) {
        val c = text[at]
        when {
            c.isWhitespace() -> at++
            c == '/' && at + 1 < text.length && text[at + 1] == '/' -> {
                while (at < text.length && text[at] != '\n') at++
            }
            c == '/' && at + 1 < text.length && text[at + 1] == '*' -> {
                at += 2
                while (at + 1 < text.length && !(text[at] == '*' && text[at + 1] == '/')) at++
                at = minOf(text.length, at + 2)
            }
            c == '"' -> {
                val start = at
                at++
                while (at < text.length && text[at] != '"') at += if (text[at] == '\\') 2 else 1
                at = minOf(text.length, at + 1)
                out += text.substring(start, at)
            }
            c.isLetterOrDigit() || c == '_' -> {
                val start = at
                while (at < text.length && (text[at].isLetterOrDigit() || text[at] == '_')) at++
                out += text.substring(start, at)
            }
            else -> { out += c.toString(); at++ }
        }
    }
    return out
}

/** The class tree, depth first in source order. */
fun String.modelicaClasses(): List<ModelicaClass> {
    val out = ArrayList<ModelicaClass>()
    val stack = ArrayList<Pair<String, String>>() // (kind, path)
    val t = tokens(this)
    var i = 0
    while (i < t.size) {
        val word = t[i]
        if (word in KINDS && i + 1 < t.size) {
            var kind = word
            var name = t[i + 1]
            // `operator record X` and `operator function f`: the kind is the second word
            if (word == "operator" && name in KINDS && i + 2 < t.size) {
                i++
                kind = name
                name = t[i + 1]
            }
            val parent = stack.lastOrNull()?.second
            val path = if (parent.isNullOrEmpty()) name else "$parent.$name"
            val next = t.getOrElse(i + 2) { "" }
            val short = next == "="
            out += ModelicaClass(kind, name, path, stack.size, short)
            if (!short) stack += kind to path
            i += 2
            continue
        }
        if (word == "end" && stack.isNotEmpty()) {
            // `end X;` closes the matching class; a stray end pops the innermost
            val name = t.getOrElse(i + 1) { "" }
            val match = stack.indexOfLast { it.second.substringAfterLast('.') == name }
            if (match >= 0) while (stack.size > match) stack.removeAt(stack.size - 1)
            i += 2
            continue
        }
        i++
    }
    return out
}
