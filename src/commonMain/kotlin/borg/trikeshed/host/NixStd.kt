package borg.trikeshed.host

/**
 * nix-std: a parsed bash line as the Nix expression it means. A command is `shell.run` of a
 * record; a pipeline is `shell.pipe`; `&&`, `||` and `;` are `shell.and`, `shell.or` and
 * `shell.seq`. Precedence is bash's - `|` binds tightest, then `&&` and `||`, then `;` - so
 * `a && b | c` is `shell.and a (shell.pipe b c)`.
 *
 * `shell.*` is the host's primitive namespace; nothing here executes it. Its Nix definitions are
 * `utils/mlnix/shell.nix`: `run` is a record, and `pipe`, `and`, `or` and `seq` are plans. A word is Nix text with
 * its expansions named, and a word that mixes text with expansions is one interpolated string
 * whose non-text pieces go through `toString`.
 */
object NixStd {
    fun line(l: ShellLine): NixExpr =
        if (l.commands.isEmpty()) NixExpr.Name("shell.noop") else expr(l, 0, 0).first

    private fun expr(l: ShellLine, index: Int, min: Int): Pair<NixExpr, Int> {
        var left = command(l.commands[index])
        var k = index
        while (k < l.joins.size && precedence(l.joins[k]) >= min) {
            val op = l.joins[k]
            val (right, next) = expr(l, k + 1, precedence(op) + 1)
            left = app(combine(op), left, right)
            k = next
        }
        return left to k
    }

    private fun precedence(op: ShellOp): Int = when (op) {
        ShellOp.Pipe -> 3
        ShellOp.And, ShellOp.Or -> 2
        ShellOp.Sequence -> 1
        else -> error("not a line join: $op")
    }

    private fun combine(op: ShellOp): String = when (op) {
        ShellOp.Pipe -> "shell.pipe"
        ShellOp.And -> "shell.and"
        ShellOp.Or -> "shell.or"
        ShellOp.Sequence -> "shell.seq"
        else -> error("not a line join: $op")
    }

    fun command(c: ShellCommand): NixExpr {
        val fields = mutableListOf<Pair<String, NixExpr>>("argv" to NixExpr.ListOf(c.words.map(::word)))
        if (c.redirects.isNotEmpty()) fields += "redirects" to NixExpr.ListOf(c.redirects.map(::redirect))
        return app("shell.run", NixExpr.Attrs(fields))
    }

    fun redirect(r: ShellRedirect): NixExpr {
        val fields = mutableListOf<Pair<String, NixExpr>>()
        when (r.op) {
            ShellOp.RedirectOut, ShellOp.RedirectAppend -> fields += "fd" to NixExpr.Num(1)
            ShellOp.RedirectErr, ShellOp.RedirectErrAppend, ShellOp.RedirectErrToOut -> fields += "fd" to NixExpr.Num(2)
            ShellOp.RedirectIn, ShellOp.Heredoc -> fields += "fd" to NixExpr.Num(0)
            else -> error("not a redirect: ${r.op}")
        }
        when (r.op) {
            ShellOp.RedirectErrToOut -> fields += "to" to NixExpr.Num(1)
            ShellOp.RedirectIn -> fields += "from" to word(requireNotNull(r.target))
            ShellOp.Heredoc -> fields += "heredoc" to word(requireNotNull(r.target))
            else -> fields += "to" to word(requireNotNull(r.target))
        }
        if (r.op == ShellOp.RedirectAppend || r.op == ShellOp.RedirectErrAppend) {
            fields += "append" to NixExpr.Bool(true)
        }
        return NixExpr.Attrs(fields)
    }

    fun word(w: ShellWord): NixExpr {
        if (w.parts.isEmpty() || w.parts.all { it is ShellPart.Literal }) return NixExpr.Text(w.text)
        val pieces = w.parts.map(::part)
        val one = w.parts.singleOrNull()
        if (one != null) return pieces.single()
        return NixExpr.Interp(
            w.parts.mapIndexed { i, p -> if (p is ShellPart.Literal) pieces[i] else app("toString", pieces[i]) },
        )
    }

    fun part(p: ShellPart): NixExpr = when (p) {
        is ShellPart.Literal -> NixExpr.Text(p.text)
        is ShellPart.Variable -> if (identifier(p.name)) NixExpr.Name(p.name)
            else app("shell.var", NixExpr.Text(p.name))
        is ShellPart.Substitution -> app("shell.eval", NixExpr.Text(p.body))
    }

    private fun identifier(name: String): Boolean =
        name.isNotEmpty() && (name[0].isLetter() || name[0] == '_') &&
            name.all { it.isLetterOrDigit() || it == '_' } && name !in KEYWORDS

    private fun app(fn: String, vararg args: NixExpr): NixExpr =
        args.fold(NixExpr.Name(fn) as NixExpr) { f, a -> NixExpr.Apply(f, a) }
}

private val KEYWORDS = setOf("if", "then", "else", "assert", "with", "let", "in", "rec", "inherit", "or")
