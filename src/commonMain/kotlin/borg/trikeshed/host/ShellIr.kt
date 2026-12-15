package borg.trikeshed.host

/**
 * The shell dialect (`mlir-nix include/NixDialect/Shell.td`) as text, written from a parsed line:
 * the same plan [NixStd] gives as a Nix expression, in the form `mlnix-opt` parses and lowers.
 * SSA names are numbered in the order written, post-order, so every use follows its definition.
 *
 * A word is a value of its own: a literal, a variable, a substitution, or their concatenation,
 * and `shell.run` takes the words of one command. The `toString` a Nix template puts around an
 * expansion is not written: coercing a word to text is the shell prim's business.
 */
class ShellModule {
    private val ops = mutableListOf<String>()
    private var next = 0

    private fun fresh(): Int = next++

    fun run(words: List<Int>): Int = fresh().also { v ->
        ops += "%$v = shell.run ${refs(words)} : !shell.plan"
    }

    fun lit(text: String): Int = fresh().also { v -> ops += "%$v = shell.lit ${literal(text)} : !shell.word" }

    fun eval(text: String): Int = fresh().also { v -> ops += "%$v = shell.eval ${literal(text)} : !shell.word" }

    fun variable(name: String): Int = fresh().also { v -> ops += "%$v = shell.var ${literal(name)} : !shell.word" }

    fun concat(pieces: List<Int>): Int = fresh().also { v -> ops += "%$v = shell.concat ${refs(pieces)} : !shell.word" }

    fun noop(): Int = fresh().also { v -> ops += "%$v = shell.noop : !shell.plan" }

    fun join(op: String, left: Int, right: Int): Int = fresh().also { v ->
        ops += "%$v = shell.$op %$left, %$right : !shell.plan"
    }

    /** [kind] is the dialect's keyword (out, append, err, err_append, in, heredoc, err_to_out). */
    fun redirect(plan: Int, fd: Int, kind: String, target: Int? = null): Int = fresh().also { v ->
        ops += "%$v = shell.redirect %$plan $fd $kind" + (target?.let { " %$it" } ?: "") + " : !shell.plan"
    }

    fun print(plan: Int) {
        ops += "shell.print %$plan"
    }

    fun render(): String = ops.joinToString("\n") + "\n"

    private fun refs(values: List<Int>): String = values.joinToString(", ") { "%$it" }

    private fun literal(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun value(e: NixExpr): Int = when (e) {
        is NixExpr.Name -> if (e.value == "shell.noop") noop() else error("not a shell plan: ${e.render()}")
        is NixExpr.Apply -> {
            val fn = e.fn
            if (fn is NixExpr.Apply) {
                val name = (fn.fn as? NixExpr.Name)?.value ?: error("not a shell plan: ${e.render()}")
                val left = value(fn.arg)
                val right = value(e.arg)
                when (name) {
                    "shell.pipe" -> join("pipe", left, right)
                    "shell.and" -> join("and", left, right)
                    "shell.or" -> join("or", left, right)
                    "shell.seq" -> join("seq", left, right)
                    else -> error("not a shell plan: ${e.render()}")
                }
            } else if (fn is NixExpr.Name) {
                when (fn.value) {
                    "shell.run" -> plan(e.arg)
                    else -> error("not a shell plan: ${e.render()}")
                }
            } else error("not a shell plan: ${e.render()}")
        }
        else -> error("not a shell plan: ${e.render()}")
    }

    private data class Redirect(val fd: Int, val kind: String, val target: Int?)

    private fun plan(e: NixExpr): Int {
        val attrs = e as? NixExpr.Attrs ?: error("shell.run without an argv record: ${e.render()}")
        val list = attrs.fields.firstOrNull { it.first == "argv" }?.second as? NixExpr.ListOf
            ?: error("shell.run without an argv list: ${e.render()}")
        val run = run(list.items.map { word(it) })
        return redirects(attrs).fold(run) { p, r -> redirect(p, r.fd, r.kind, r.target) }
    }

    private fun redirects(attrs: NixExpr.Attrs): List<Redirect> {
        val list = attrs.fields.firstOrNull { it.first == "redirects" }?.second as? NixExpr.ListOf ?: return emptyList()
        return list.items.map { item ->
            val f = (item as? NixExpr.Attrs)?.fields?.toMap() ?: error("not a redirect record: ${item.render()}")
            val fd = (f["fd"] as? NixExpr.Num)?.value?.toInt() ?: error("a redirect without fd: ${item.render()}")
            val append = (f["append"] as? NixExpr.Bool)?.value == true
            when {
                fd == 2 && f["to"] is NixExpr.Num -> Redirect(2, "err_to_out", null)
                fd == 0 && "from" in f -> Redirect(0, "in", word(requireNotNull(f["from"])))
                fd == 0 && "heredoc" in f -> Redirect(0, "heredoc", word(requireNotNull(f["heredoc"])))
                fd == 1 -> Redirect(1, if (append) "append" else "out", word(requireNotNull(f["to"])))
                fd == 2 -> Redirect(2, if (append) "err_append" else "err", word(requireNotNull(f["to"])))
                else -> error("not a redirect record: ${item.render()}")
            }
        }
    }

    private fun word(e: NixExpr): Int = when (e) {
        is NixExpr.Text -> lit(e.value)
        is NixExpr.Name -> variable(e.value)
        is NixExpr.Interp -> concat(e.pieces.map { word(it) })
        is NixExpr.Apply -> {
            val fn = e.fn
            when {
                fn == NixExpr.Name("toString") -> word(e.arg)
                fn == NixExpr.Name("shell.eval") -> eval(text(e.arg))
                else -> error("not a shell word: ${e.render()}")
            }
        }
        else -> error("not a shell word: ${e.render()}")
    }

    private fun text(e: NixExpr): String = (e as? NixExpr.Text)?.value ?: error("not a literal: ${e.render()}")

    companion object {
        /** The plan of [line], ending in `shell.print`. */
        fun of(line: ShellLine): ShellModule {
            val m = ShellModule()
            m.print(m.value(NixStd.line(line)))
            return m
        }
    }
}
