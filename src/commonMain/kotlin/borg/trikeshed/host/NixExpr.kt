package borg.trikeshed.host

/**
 * The Nix expression a shell line lowers to - a small tree, not text, so a lowering is checked
 * structurally and rendered once. It holds only what nix-std writes: names, text, numbers,
 * booleans, lists, attribute sets and application.
 */
sealed class NixExpr {
    /** A double-quoted Nix string. */
    data class Text(val value: String) : NixExpr()

    /** An identifier or an attribute path such as `shell.run`. */
    data class Name(val value: String) : NixExpr()

    data class Num(val value: Long) : NixExpr()

    data class Bool(val value: Boolean) : NixExpr()

    data class ListOf(val items: List<NixExpr>) : NixExpr()

    /** `{ key = value; ... }`, fields in the order given. */
    data class Attrs(val fields: List<Pair<String, NixExpr>>) : NixExpr()

    /** Function application: `fn arg`. */
    data class Apply(val fn: NixExpr, val arg: NixExpr) : NixExpr()

    /**
     * A string with interpolations, as a word like `pre-$x` is: every piece that is not [Text] is
     * written `${...}`, so the caller wraps it in whatever coercion Nix needs.
     */
    data class Interp(val pieces: List<NixExpr>) : NixExpr()
}

/** The Nix text of [e]. Application is left-associative; an argument that is itself an application or a set is parenthesized. */
fun NixExpr.render(): String = when (this) {
    is NixExpr.Text -> "\"" + escape(value) + "\""
    is NixExpr.Name -> value
    is NixExpr.Num -> value.toString()
    is NixExpr.Bool -> value.toString()
    is NixExpr.ListOf -> "[ " + items.joinToString(" ") {
        if (it is NixExpr.Apply) "(" + it.render() + ")" else it.render()
    } + " ]"
    is NixExpr.Attrs -> "{ " + fields.joinToString(" ") { (k, v) -> "$k = ${v.render()};" } + " }"
    is NixExpr.Apply -> fn.render() + " " + when (arg) {
        is NixExpr.Apply -> "(" + arg.render() + ")"
        else -> arg.render()
    }
    is NixExpr.Interp -> "\"" + pieces.joinToString("") { p ->
        when (p) {
            is NixExpr.Text -> escape(p.value)
            else -> "\${" + p.render() + "}"
        }
    } + "\""
}

private fun escape(s: String): String = buildString {
    var i = 0
    while (i < s.length) {
        when (val c = s[i]) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '$' -> if (s.getOrNull(i + 1) == '{') {
                append("\\$")
            } else append('$')
            else -> append(c)
        }
        i++
    }
}
