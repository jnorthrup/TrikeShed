package borg.trikeshed.host

/**
 * bash's line grammar, the tier-0 subset: words with their quoting, the operators `| && || ;`,
 * the redirections `> >> 2> 2>> 2>&1 < <<`, and comments. A construct outside the subset is
 * refused by kind and offset - a subshell, arithmetic, a backtick, a background job, an fd other
 * than 1 or 2 - rather than reinterpreted.
 */
object BashLine {
    fun parse(line: String): ShellParse = try {
        ShellParse.Parsed(Parser(line).line())
    } catch (r: Refuse) {
        ShellParse.Refused(ShellRefusal(r.kind, r.at))
    }
}

private class Refuse(val kind: ShellRefusalKind, val at: Int) : Exception(kind.why)

private sealed class Tok {
    data class Word(val word: ShellWord) : Tok()
    data class Op(val op: ShellOp, val at: Int) : Tok()
}

private val JOINS = setOf(ShellOp.And, ShellOp.Or, ShellOp.Sequence)

private val REDIRECTS = setOf(
    ShellOp.RedirectOut, ShellOp.RedirectAppend, ShellOp.RedirectErr, ShellOp.RedirectErrAppend,
    ShellOp.RedirectIn, ShellOp.Heredoc,
)

private class Parser(val s: String) {
    var i = 0

    fun line(): ShellLine {
        val toks = tokens()
        val segments = mutableListOf<MutableList<Tok>>()
        val segJoins = mutableListOf<ShellOp>()
        var cur = mutableListOf<Tok>()
        for (t in toks) {
            if (t is Tok.Op && t.op in JOINS) {
                segments += cur
                segJoins += t.op
                cur = mutableListOf()
            } else cur += t
        }
        segments += cur
        if (segments.size > 1 && segments.last().isEmpty()) {
            segments.removeAt(segments.lastIndex)
            segJoins.removeAt(segJoins.lastIndex)
        }
        if (segments.size == 1 && segments[0].isEmpty()) return ShellLine(emptyList(), emptyList())

        val commands = mutableListOf<ShellCommand>()
        val joins = mutableListOf<ShellOp>()
        segments.forEachIndexed { si, seg ->
            val parts = mutableListOf<MutableList<Tok>>()
            var part = mutableListOf<Tok>()
            for (t in seg) {
                if (t is Tok.Op && t.op == ShellOp.Pipe) {
                    parts += part
                    part = mutableListOf()
                } else part += t
            }
            parts += part
            parts.forEachIndexed { pi, toksOfCommand ->
                if (toksOfCommand.isEmpty()) throw Refuse(ShellRefusalKind.EmptyCommand, 0)
                commands += command(toksOfCommand)
                if (pi < parts.lastIndex) joins += ShellOp.Pipe
            }
            if (si < segJoins.size) joins += segJoins[si]
        }
        return ShellLine(commands, joins)
    }

    fun command(toks: List<Tok>): ShellCommand {
        val words = mutableListOf<ShellWord>()
        val redirects = mutableListOf<ShellRedirect>()
        var k = 0
        while (k < toks.size) {
            when (val t = toks[k]) {
                is Tok.Word -> words += t.word
                is Tok.Op -> when (t.op) {
                    ShellOp.RedirectErrToOut -> redirects += ShellRedirect(t.op, null)
                    in REDIRECTS -> {
                        val target = toks.getOrNull(k + 1)
                        if (target !is Tok.Word) throw Refuse(ShellRefusalKind.MissingRedirectTarget, t.at)
                        redirects += ShellRedirect(t.op, target.word)
                        k++
                    }
                    else -> throw Refuse(ShellRefusalKind.OperatorInCommand, t.at)
                }
            }
            k++
        }
        return ShellCommand(words, redirects)
    }

    fun tokens(): List<Tok> {
        val out = mutableListOf<Tok>()
        while (true) {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n')) i++
            if (i >= s.length) return out
            if (s[i] == '#') {
                while (i < s.length && s[i] != '\n') i++
                continue
            }
            val op = operator()
            if (op != null) {
                out += Tok.Op(op.first, i)
                i += op.second
                continue
            }
            if (s[i] == '(' || s[i] == ')') throw Refuse(ShellRefusalKind.Subshell, i)
            out += Tok.Word(word())
        }
    }

    /** The operator at [i], and its length, or null when a word starts here. */
    fun operator(): Pair<ShellOp, Int>? {
        val c = s[i]
        fun m(prefix: String, op: ShellOp): Pair<ShellOp, Int>? =
            if (s.startsWith(prefix, i)) op to prefix.length else null

        if (c.isDigit()) {
            return m("2>&1", ShellOp.RedirectErrToOut)
                ?: m("2>>", ShellOp.RedirectErrAppend)
                ?: m("2>", ShellOp.RedirectErr)
                ?: m("1>>", ShellOp.RedirectAppend)
                ?: m("1>", ShellOp.RedirectOut)
                ?: if (s.getOrNull(i + 1) == '>') throw Refuse(ShellRefusalKind.ForeignDescriptor, i) else null
        }
        return when (c) {
            '|' -> when {
                s.startsWith("|&", i) -> throw Refuse(ShellRefusalKind.PipeAnd, i)
                s.startsWith("||", i) -> ShellOp.Or to 2
                else -> ShellOp.Pipe to 1
            }
            '&' -> when {
                s.startsWith("&>", i) -> throw Refuse(ShellRefusalKind.AmpersandRedirect, i)
                s.startsWith("&&", i) -> ShellOp.And to 2
                else -> throw Refuse(ShellRefusalKind.BackgroundJob, i)
            }
            ';' -> if (s.startsWith(";;", i) || s.startsWith(";&", i)) throw Refuse(ShellRefusalKind.CaseTerminator, i)
                else ShellOp.Sequence to 1
            '>' -> if (s.startsWith(">>", i)) ShellOp.RedirectAppend to 2 else ShellOp.RedirectOut to 1
            '<' -> when {
                s.startsWith("<<<", i) -> throw Refuse(ShellRefusalKind.HereString, i)
                s.startsWith("<<-", i) -> throw Refuse(ShellRefusalKind.HeredocStrip, i)
                s.startsWith("<<", i) -> ShellOp.Heredoc to 2
                else -> ShellOp.RedirectIn to 1
            }
            else -> null
        }
    }

    fun word(): ShellWord {
        val w = WordBuilder()
        while (i < s.length) {
            val c = s[i]
            if (c == ' ' || c == '\t' || c == '\n' || c in "|&;<>()") break
            when (c) {
                '\\' -> {
                    if (i + 1 >= s.length) throw Refuse(ShellRefusalKind.TrailingBackslash, i)
                    w.quote()
                    w.quoted = true
                    w.literal(s[i + 1])
                    w.quoted = false
                    i += 2
                }
                '\'' -> {
                    val at = i
                    i++
                    w.quote()
                    w.quoted = true
                    while (i < s.length && s[i] != '\'') w.literal(s[i++])
                    w.quoted = false
                    if (i >= s.length) throw Refuse(ShellRefusalKind.UnclosedSingleQuote, at)
                    i++
                }
                '"' -> {
                    w.quote()
                    w.quoted = true
                    dquote(w)
                    w.quoted = false
                }
                '`' -> throw Refuse(ShellRefusalKind.Backtick, i)
                '$' -> dollar(w)
                else -> {
                    if (c == '=') w.assign()
                    w.literal(c)
                    i++
                }
            }
        }
        return w.done()
    }

    fun dquote(w: WordBuilder) {
        val at = i
        i++
        while (true) {
            if (i >= s.length) throw Refuse(ShellRefusalKind.UnclosedDoubleQuote, at)
            when (val c = s[i]) {
                '"' -> {
                    i++
                    return
                }
                '\\' -> {
                    val n = s.getOrNull(i + 1)
                    if (n != null && n in "\$`\"\\\n") {
                        if (n != '\n') w.literal(n)
                        i += 2
                    } else {
                        w.literal('\\')
                        i++
                    }
                }
                '`' -> throw Refuse(ShellRefusalKind.Backtick, i)
                '$' -> dollar(w)
                else -> {
                    w.literal(c)
                    i++
                }
            }
        }
    }

    fun dollar(w: WordBuilder) {
        val at = i
        i++
        if (i >= s.length) {
            w.literal('$')
            return
        }
        when (val c = s[i]) {
            '(' -> {
                if (s.getOrNull(i + 1) == '(') throw Refuse(ShellRefusalKind.Arithmetic, at)
                i++
                w.substitution(balanced(at))
            }
            '{' -> {
                i++
                val start = i
                var depth = 1
                while (i < s.length) {
                    when (s[i]) {
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) break
                        }
                    }
                    i++
                }
                if (i >= s.length) throw Refuse(ShellRefusalKind.UnclosedParameter, at)
                val inner = s.substring(start, i)
                i++
                w.variable(inner, braced = true)
            }
            else -> when {
                c.isLetter() || c == '_' -> {
                    val start = i
                    while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                    w.variable(s.substring(start, i), braced = false)
                }
                c.isDigit() || c in "?!#@*$-" -> {
                    i++
                    w.variable(c.toString(), braced = false)
                }
                else -> w.literal('$')
            }
        }
    }

    /** The text of a `$(...)` body, its closing parenthesis consumed. Quotes are respected. */
    fun balanced(at: Int): String {
        val start = i
        var depth = 1
        while (i < s.length) {
            when (s[i]) {
                '\\' -> i += 2
                '\'' -> {
                    i++
                    while (i < s.length && s[i] != '\'') i++
                    if (i >= s.length) throw Refuse(ShellRefusalKind.UnclosedQuoteInSubstitution, at)
                    i++
                }
                '"' -> {
                    i++
                    while (i < s.length && s[i] != '"') {
                        if (s[i] == '\\') i++
                        i++
                    }
                    if (i >= s.length) throw Refuse(ShellRefusalKind.UnclosedQuoteInSubstitution, at)
                    i++
                }
                '(' -> {
                    depth++
                    i++
                }
                ')' -> {
                    depth--
                    if (depth == 0) {
                        val body = s.substring(start, i)
                        i++
                        return body
                    }
                    i++
                }
                else -> i++
            }
        }
        throw Refuse(ShellRefusalKind.UnclosedSubstitution, at)
    }
}

/** A word as it is read: [text] keeps the expansions, [parts] names them. */
private class WordBuilder {
    val text = StringBuilder()
    val parts = mutableListOf<ShellPart>()
    private val lit = StringBuilder()
    var quoted = false
    private var bare = true
    private var assigns: String? = null

    /** A quote opens: the word is there though nothing stands in the quote, and a name before `=` is none. */
    fun quote() {
        bare = false
        flush()
        parts += ShellPart.Literal("")
    }

    /** The word's first `=`: a name before it, unquoted, is assigned. */
    fun assign() {
        if (bare && parts.isEmpty() && identifier(lit.toString())) assigns = lit.toString()
        bare = false
    }

    fun literal(c: Char) {
        if (!quoted && c in "*?[]{},") {
            flush()
            parts += ShellPart.Literal(c.toString(), true)
        } else lit.append(c)
        text.append(c)
    }

    fun flush() {
        if (lit.isNotEmpty()) {
            parts += ShellPart.Literal(lit.toString())
            lit.clear()
        }
    }

    fun variable(name: String, braced: Boolean) {
        flush()
        parts += ShellPart.Variable(name, braced, !quoted)
        text.append(if (braced) "\${$name}" else "$$name")
    }

    fun substitution(body: String) {
        flush()
        parts += ShellPart.Substitution(body, !quoted)
        text.append("\$($body)")
    }

    fun done(): ShellWord {
        flush()
        val splits = parts.any { it is ShellPart.Variable && it.splits || it is ShellPart.Substitution && it.splits }
        val whole = mutableListOf<ShellPart>()
        for (p in parts) {
            val last = whole.lastOrNull()
            if (p is ShellPart.Literal && last is ShellPart.Literal && p.pattern == last.pattern) whole[whole.lastIndex] = ShellPart.Literal(last.text + p.text, p.pattern)
            // an empty quote says that the word is there, which a part that splits does not
            else if (splits || p !is ShellPart.Literal || p.text.isNotEmpty()) whole += p
        }
        return ShellWord(text.toString(), whole, assigns)
    }
}
