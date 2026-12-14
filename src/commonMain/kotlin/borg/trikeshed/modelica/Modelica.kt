package borg.trikeshed.modelica

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * Modelica source (.mo) as a key: its class tree.
 *
 * The text is a Series<Char>; the token walk keeps it a Series and drains into a SeriesBuffer,
 * and the classes come out as a Series in source order. A class starts at a kind keyword
 * (package, model, block, record, connector, type, function, operator, class) after any prefixes
 * (partial, encapsulated, pure, redeclare, ...), takes the next word as its name, and is either a
 * short definition (`model X = Y;`, a leaf) or a long one closed by `end X;`. Nested classes get
 * their parent's path. Comments (// and block) and strings are skipped, so a kind word inside one
 * starts nothing.
 */

/** The class kinds Modelica declares. */
enum class ModelicaKind(val word: String) {
    PACKAGE("package"),
    MODEL("model"),
    BLOCK("block"),
    RECORD("record"),
    CONNECTOR("connector"),
    TYPE("type"),
    FUNCTION("function"),
    OPERATOR("operator"),
    CLASS("class");

    companion object {
        fun of(word: String): ModelicaKind? = entries.firstOrNull { it.word == word }
    }
}

data class ModelicaClass(val kind: ModelicaKind, val name: String, val path: String, val depth: Int, val short: Boolean)

/** A token that matters: a word, a whole string literal (quotes kept), or one punctuation character. */
sealed class ModelicaToken {
    data class Word(val text: String) : ModelicaToken()
    data class Literal(val text: String) : ModelicaToken()
    data class Punct(val c: Char) : ModelicaToken()
}

/** The tokens of the text in order, comments and whitespace skipped by the walk. */
fun Chars.modelicaTokens(): Series<ModelicaToken> {
    val out = SeriesBuffer<ModelicaToken>()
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
            c == '"' -> {
                val start = at
                at++
                while (at < size && this[at] != '"') at += if (this[at] == '\\') 2 else 1
                at = minOf(size, at + 1)
                out.append(ModelicaToken.Literal(CharSeries(this[start until at]).asString()))
            }
            c.isLetterOrDigit() || c == '_' -> {
                val start = at
                while (at < size && (this[at].isLetterOrDigit() || this[at] == '_')) at++
                out.append(ModelicaToken.Word(CharSeries(this[start until at]).asString()))
            }
            else -> {
                out.append(ModelicaToken.Punct(c))
                at++
            }
        }
    }
    return out.drain()
}

/** The class tree, depth first in source order. */
fun Chars.modelicaClasses(): Series<ModelicaClass> {
    val out = SeriesBuffer<ModelicaClass>()
    val stack = SeriesBuffer<Join<ModelicaKind, String>>() // (kind, path), the open long classes
    val t = modelicaTokens()
    var i = 0
    while (i < t.size) {
        val word = (t[i] as? ModelicaToken.Word)?.text
        val kind = word?.let { ModelicaKind.of(it) }
        if (kind != null && i + 1 < t.size) {
            var k = kind
            var name = (t[i + 1] as? ModelicaToken.Word)?.text ?: ""
            // `operator record X` and `operator function f`: the kind is the second word
            if (k == ModelicaKind.OPERATOR && i + 2 < t.size) {
                val second = (t[i + 1] as? ModelicaToken.Word)?.text?.let { ModelicaKind.of(it) }
                if (second != null) {
                    i++
                    k = second
                    name = (t[i + 1] as? ModelicaToken.Word)?.text ?: ""
                }
            }
            val parent = if (stack.size == 0) "" else stack[stack.size - 1].b
            val path = if (parent.isEmpty()) name else "$parent.$name"
            val next = if (i + 2 < t.size) t[i + 2] else null
            val short = next is ModelicaToken.Punct && next.c == '='
            out.append(ModelicaClass(k, name, path, stack.size, short))
            if (!short) stack.append(k j path)
            i += 2
            continue
        }
        if (word == "end" && stack.size > 0) {
            // `end X;` closes the matching class; a stray end pops the innermost
            val name = if (i + 1 < t.size) (t[i + 1] as? ModelicaToken.Word)?.text ?: "" else ""
            var match = -1
            for (k in 0 until stack.size) if (stack[k].b.substringAfterLast('.') == name) match = k
            while (match >= 0 && stack.size > match) stack.removeLast()
            i += 2
            continue
        }
        i++
    }
    return out.drain()
}

/** The String bridges. */
fun String.modelicaTokens(): Series<ModelicaToken> = toSeries().modelicaTokens()
fun String.modelicaClasses(): Series<ModelicaClass> = toSeries().modelicaClasses()
