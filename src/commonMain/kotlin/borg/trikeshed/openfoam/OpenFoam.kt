package borg.trikeshed.openfoam

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * OpenFOAM's case-file syntax as a key: a dictionary is a sequence of entries, each a keyword
 * with either a value text up to its `;` (lists `( ... )` and quoted strings kept whole) or a
 * `{ ... }` block of entries; `#` starts a directive that runs to the end of its line. Comments
 * (`//` and block) are dropped. This reads the text; it does not check it, as the confix scanner
 * does not.
 *
 * The text is a Series<Char>, the tokens and the entries stay Series (drained from
 * SeriesBuffers), and a value's text is drained into room reserved for its tokens.
 */

sealed class FoamEntry {
    data class Keyword(val key: String, val value: String) : FoamEntry()
    data class Dict(val key: String, val entries: Series<FoamEntry>) : FoamEntry()
    data class Directive(val text: String) : FoamEntry()
}

/** The first keyword entry with [key], or null. */
fun Series<FoamEntry>.keyword(key: String): String? =
    (filter { it is FoamEntry.Keyword && it.key == key }.firstOrNull() as? FoamEntry.Keyword)?.value

/** The first block with [key], or null. */
fun Series<FoamEntry>.dict(key: String): Series<FoamEntry>? =
    (filter { it is FoamEntry.Dict && it.key == key }.firstOrNull() as? FoamEntry.Dict)?.entries

sealed class FoamToken {
    data class Word(val text: String) : FoamToken()
    data class Punct(val c: Char) : FoamToken()
    data class Directive(val text: String) : FoamToken()
}

/** The punctuation the value grammar walks: the set as the `_s` literal. */
val FOAM_PUNCT = _s['{', '}', ';', '(', ')']

/** The tokens of the text in order, comments skipped by the walk. */
fun Chars.foamTokens(): Series<FoamToken> {
    val out = SeriesBuffer<FoamToken>()
    var at = 0
    while (at < size) {
        val c = this[at]
        when {
            c.isWhitespace() -> at++
            c == '/' && at + 1 < size && this[at + 1] == '/' -> while (at < size && this[at] != '\n') at++
            c == '/' && at + 1 < size && this[at + 1] == '*' -> {
                at += 2
                while (at + 1 < size && !(this[at] == '*' && this[at + 1] == '/')) at++
                at = minOf(size, at + 2)
            }
            c == '#' -> {
                val start = at
                while (at < size && this[at] != '\n') at++
                out.append(FoamToken.Directive(CharSeries(this[start until at]).asString().trim()))
            }
            c in FOAM_PUNCT -> {
                out.append(FoamToken.Punct(c))
                at++
            }
            c == '"' -> {
                val start = at
                at++
                while (at < size && this[at] != '"') at += if (this[at] == '\\') 2 else 1
                at = minOf(size, at + 1)
                out.append(FoamToken.Word(CharSeries(this[start until at]).asString()))
            }
            else -> {
                val start = at
                while (at < size && !this[at].isWhitespace() && this[at] !in FOAM_PUNCT && this[at] != '"') at++
                out.append(FoamToken.Word(CharSeries(this[start until at]).asString()))
            }
        }
    }
    return out.drain()
}

/** The dictionary a text holds: its top-level entries. */
fun Chars.foamDict(): Series<FoamEntry> {
    val t = foamTokens()
    var i = 0

    fun parse(inside: Boolean): Series<FoamEntry> {
        val out = SeriesBuffer<FoamEntry>()
        while (i < t.size) {
            val token = t[i]
            if (token is FoamToken.Punct && token.c == '}') {
                i++
                if (inside) return out.drain()
                continue
            }
            if (token is FoamToken.Directive) {
                out.append(FoamEntry.Directive(token.text))
                i++
                continue
            }
            if (token !is FoamToken.Word) {
                i++
                continue
            }
            val key = token.text
            i++
            val next = t.getOrNull(i)
            if (next is FoamToken.Punct && next.c == '{') {
                i++
                out.append(FoamEntry.Dict(key, parse(inside = true)))
            } else {
                // a value up to the ';' at parenthesis depth 0, drained into room for its tokens
                val from = i
                var depth = 0
                while (i < t.size) {
                    val v = t[i]
                    if (v is FoamToken.Punct) {
                        if (v.c == '(') depth++
                        if (v.c == ')') depth--
                        if (v.c == ';' && depth <= 0) {
                            i++
                            break
                        }
                        if (v.c == '}' && depth <= 0) break
                    }
                    i++
                }
                var room = 0
                for (k in from until i) {
                    val v = t[k]
                    if (v is FoamToken.Punct && v.c == ';') break
                    room += (if (v is FoamToken.Word) v.text.length else 1) + 1
                }
                val into = CharArray(room)
                var written = 0
                for (k in from until i) {
                    val v = t[k]
                    if (v is FoamToken.Punct && v.c == ';') break
                    if (written > 0) into[written++] = ' '
                    val s = if (v is FoamToken.Word) v.text else (v as FoamToken.Punct).c.toString()
                    for (ch in s) into[written++] = ch
                }
                out.append(FoamEntry.Keyword(key, CharSeries(into.toSeries()[0 until written]).asString()))
            }
        }
        return out.drain()
    }
    return parse(inside = false)
}

/** The String bridge. */
fun String.foamDict(): Series<FoamEntry> = toSeries().foamDict()
