package borg.trikeshed.openfoam

/**
 * OpenFOAM's case-file syntax as a key: a dictionary is a sequence of entries, each a keyword
 * with either a value text up to its `;` (lists `( ... )` and quoted strings kept whole) or a
 * `{ ... }` block of entries; `#` starts a directive that runs to the end of its line. Comments
 * (`//` and block) are dropped. This reads the text; it does not check it, as the confix scanner
 * does not.
 */
sealed class FoamEntry {
    data class Keyword(val key: String, val value: String) : FoamEntry()
    data class Dict(val key: String, val entries: List<FoamEntry>) : FoamEntry()
    data class Directive(val text: String) : FoamEntry()
}

/** The first keyword entry with [key], or null. */
fun List<FoamEntry>.keyword(key: String): String? = firstOrNull { it is FoamEntry.Keyword && it.key == key }?.let { (it as FoamEntry.Keyword).value }

/** The first block with [key], or null. */
fun List<FoamEntry>.dict(key: String): List<FoamEntry>? = firstOrNull { it is FoamEntry.Dict && it.key == key }?.let { (it as FoamEntry.Dict).entries }

private sealed class Token {
    data class Word(val text: String) : Token()
    data class Punct(val c: Char) : Token()
    data class Directive(val text: String) : Token()
}

private fun tokens(text: String): List<Token> {
    val out = ArrayList<Token>()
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
            c == '#' -> {
                val start = at
                while (at < text.length && text[at] != '\n') at++
                out += Token.Directive(text.substring(start, at).trim())
            }
            c == '{' || c == '}' || c == ';' || c == '(' || c == ')' -> { out += Token.Punct(c); at++ }
            c == '"' -> {
                val start = at
                at++
                while (at < text.length && text[at] != '"') at += if (text[at] == '\\') 2 else 1
                at = minOf(text.length, at + 1)
                out += Token.Word(text.substring(start, at))
            }
            else -> {
                val start = at
                while (at < text.length && !text[at].isWhitespace() && text[at] !in "{};()\"") at++
                out += Token.Word(text.substring(start, at))
            }
        }
    }
    return out
}

/** The dictionary a text holds: its top-level entries. */
fun String.foamDict(): List<FoamEntry> {
    val t = tokens(this)
    var i = 0
    fun parse(inside: Boolean): List<FoamEntry> {
        val out = ArrayList<FoamEntry>()
        while (i < t.size) {
            val token = t[i]
            if (token is Token.Punct && token.c == '}') {
                i++
                if (inside) return out
                continue
            }
            if (token is Token.Directive) { out += FoamEntry.Directive(token.text); i++; continue }
            if (token !is Token.Word) { i++; continue }
            val key = token.text
            i++
            val next = t.getOrNull(i)
            if (next is Token.Punct && next.c == '{') {
                i++
                out += FoamEntry.Dict(key, parse(inside = true))
            } else {
                // a value up to the ';' at parenthesis depth 0
                val value = StringBuilder()
                var depth = 0
                while (i < t.size) {
                    val v = t[i]
                    if (v is Token.Punct) {
                        if (v.c == '(') depth++
                        if (v.c == ')') depth--
                        if (v.c == ';' && depth <= 0) { i++; break }
                        if (v.c == '}' && depth <= 0) break
                    }
                    if (value.isNotEmpty()) value.append(' ')
                    value.append(if (v is Token.Word) v.text else (v as Token.Punct).c)
                    i++
                }
                out += FoamEntry.Keyword(key, value.toString())
            }
        }
        return out
    }
    return parse(inside = false)
}
