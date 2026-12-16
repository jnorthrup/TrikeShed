package borg.trikeshed.host

/**
 * One session of the nix-std shell: a virtual working directory, an environment, a virtual file
 * map and an exit code. It runs only what it can decide itself - the tier-0 builtins with their
 * words expanded and their redirections into the file map - and returns [ShellOutcome.Eval] for
 * everything else, as the whole line, so a line is never half-run. The Nix expression it hands
 * back is what mlnix evaluates; nothing here makes a syscall, opens a descriptor or reads the
 * host's environment.
 */
class ShellSession(
    cwd: String = "/",
    env: Map<String, String> = emptyMap(),
    files: Map<String, String> = emptyMap(),
) {
    var cwd: String = normalize("/", cwd)
        private set
    val env: MutableMap<String, String> = mutableMapOf<String, String>().apply { putAll(env) }

    /** The session's file system: a path to its text. No inode, no descriptor, no clock. */
    val files: MutableMap<String, String> = mutableMapOf<String, String>().apply { putAll(files) }
    var code: Int = 0
        private set
    var exited: Boolean = false
        private set

    fun line(text: String): ShellOutcome {
        val parsed = when (val p = BashLine.parse(text)) {
            is ShellParse.Parsed -> p.line
            is ShellParse.Refused -> return ShellOutcome.Refused(p.refusal)
        }
        if (parsed.commands.isEmpty()) return ShellOutcome.Done(0)
        if (parsed.joins.any { it == ShellOp.Pipe }) return ShellOutcome.Eval(NixStd.line(parsed))
        if (parsed.commands.any { !decidable(it) }) return ShellOutcome.Eval(NixStd.line(parsed))

        val out = StringBuilder()
        val err = StringBuilder()
        for ((n, command) in parsed.commands.withIndex()) {
            val join = if (n == 0) null else parsed.joins[n - 1]
            if (join == ShellOp.And && code != 0) continue
            if (join == ShellOp.Or && code == 0) continue
            val argv = command.words.map { requireNotNull(expand(it)) }
            val plan = plan(command)
            val result = builtin(argv, plan.stdin)
            route(plan, result, out, err)
            code = result.code
            if (exited) break
        }
        return ShellOutcome.Done(code, out.toString(), err.toString())
    }

    /**
     * The word with its variables read, or null when it holds something only the Nix evaluator
     * knows: a command substitution, or a parameter form this session does not implement.
     */
    fun expand(w: ShellWord): String? {
        val out = StringBuilder()
        for (p in w.parts) {
            when (p) {
                is ShellPart.Literal -> out.append(p.text)
                is ShellPart.Variable -> out.append(parameter(p.name, p.braced) ?: return null)
                is ShellPart.Substitution -> return null
            }
        }
        return out.toString()
    }

    /**
     * Whether this session can run the command whatever its variables hold when it runs: a
     * literal builtin as the first word, redirects it can route, and only parameter forms
     * [expand] reads. Checked before anything runs, so a line is never half-run.
     */
    private fun decidable(c: ShellCommand): Boolean {
        val first = c.words.firstOrNull()?.parts?.singleOrNull()
        if (first !is ShellPart.Literal || first.text !in BUILTINS) return false
        if (!c.words.all { w -> w.parts.all { decidable(it) } }) return false
        return c.redirects.all { decidable(it) }
    }

    private fun decidable(r: ShellRedirect): Boolean = when (r.op) {
        ShellOp.RedirectErrToOut -> true
        ShellOp.RedirectOut, ShellOp.RedirectAppend, ShellOp.RedirectErr, ShellOp.RedirectErrAppend,
        ShellOp.RedirectIn,
        -> r.target?.parts?.all { decidable(it) } == true
        else -> false
    }

    private fun decidable(p: ShellPart): Boolean = when (p) {
        is ShellPart.Literal -> true
        is ShellPart.Substitution -> false
        is ShellPart.Variable -> if (p.braced) {
            val op = p.name.indexOf(":-")
            if (op >= 0) identifier(p.name.substring(0, op)) && !p.name.substring(op + 2).contains('$')
            else identifier(p.name)
        } else identifier(p.name) || p.name == "?"
    }

    private fun parameter(name: String, braced: Boolean): String? {
        if (braced) {
            val op = name.indexOf(":-")
            if (op >= 0) {
                val key = name.substring(0, op)
                val default = name.substring(op + 2)
                if (default.contains('$')) return null
                if (!identifier(key)) return null
                val value = env[key]
                return if (value.isNullOrEmpty()) default else value
            }
            if (!identifier(name)) return null
            return env[name] ?: ""
        }
        if (name == "?") return code.toString()
        if (!identifier(name)) return null
        return env[name] ?: ""
    }

    private sealed class Sink {
        data object LineOut : Sink()
        data object LineErr : Sink()
        data class File(val path: String, val append: Boolean) : Sink()
    }

    private class Plan(val stdin: String?, val out: Sink, val err: Sink)

    /** Where each stream goes, in the order the redirects are written (`2>&1 > f` is not `> f 2>&1`). */
    private fun plan(c: ShellCommand): Plan {
        var out: Sink = Sink.LineOut
        var err: Sink = Sink.LineErr
        var stdin: String? = null
        for (r in c.redirects) {
            when (r.op) {
                ShellOp.RedirectOut -> out = Sink.File(target(r), false)
                ShellOp.RedirectAppend -> out = Sink.File(target(r), true)
                ShellOp.RedirectErr -> err = Sink.File(target(r), false)
                ShellOp.RedirectErrAppend -> err = Sink.File(target(r), true)
                ShellOp.RedirectErrToOut -> err = out
                ShellOp.RedirectIn -> stdin = files[target(r)] ?: ""
                else -> error("not a redirect: ${r.op}")
            }
        }
        return Plan(stdin, out, err)
    }

    private fun target(r: ShellRedirect): String =
        normalize(cwd, requireNotNull(expand(requireNotNull(r.target))))

    private fun route(plan: Plan, result: ShellOutcome.Done, out: StringBuilder, err: StringBuilder) {
        val opened = mutableSetOf<String>()
        for (sink in listOf(plan.out, plan.err)) {
            if (sink is Sink.File && !sink.append && opened.add(sink.path)) files[sink.path] = ""
        }
        fun write(sink: Sink, text: String) {
            if (text.isEmpty()) return
            when (sink) {
                Sink.LineOut -> out.append(text)
                Sink.LineErr -> err.append(text)
                is Sink.File -> files[sink.path] = (files[sink.path] ?: "") + text
            }
        }
        write(plan.out, result.out)
        write(plan.err, result.err)
    }

    /** printf: %s, %d, %%, the escapes \n \t \\, and the format repeats while arguments remain. */
    private fun printf(args: List<String>): String {
        if (args.isEmpty()) return ""
        val fmt = args[0]
        val rest = args.drop(1).toMutableList()
        fun next(): String? = if (rest.isEmpty()) null else rest.removeAt(0)
        val b = StringBuilder()
        do {
            val before = rest.size
            var i = 0
            while (i < fmt.length) {
                val c = fmt[i]
                when {
                    c == '\\' && i + 1 < fmt.length -> {
                        when (fmt[i + 1]) {
                            'n' -> b.append('\n')
                            't' -> b.append('\t')
                            '\\' -> b.append('\\')
                            else -> b.append(fmt[i + 1])
                        }
                        i += 2
                    }
                    c == '%' && i + 1 < fmt.length && fmt[i + 1] == 's' -> {
                        b.append(next() ?: "")
                        i += 2
                    }
                    c == '%' && i + 1 < fmt.length && fmt[i + 1] == 'd' -> {
                        b.append((next() ?: "0").toIntOrNull() ?: 0)
                        i += 2
                    }
                    c == '%' && i + 1 < fmt.length && fmt[i + 1] == '%' -> {
                        b.append('%')
                        i += 2
                    }
                    else -> {
                        b.append(c)
                        i++
                    }
                }
            }
        } while (rest.isNotEmpty() && rest.size < before)
        return b.toString()
    }

    /** test/[ : 0 true, 1 false, 2 a usage error. -e and -f read the virtual file map; -d is false. */
    private fun test(a: List<String>): Int {
        if (a.isEmpty()) return 1
        if (a[0] == "!") return if (test(a.drop(1)) == 0) 1 else 0
        if (a.size == 1) return if (a[0].isEmpty()) 1 else 0
        if (a.size == 2) return when (a[0]) {
            "-z" -> if (a[1].isEmpty()) 0 else 1
            "-n" -> if (a[1].isNotEmpty()) 0 else 1
            "-e", "-f" -> if (files.containsKey(normalize(cwd, a[1]))) 0 else 1
            "-d" -> 1 // the virtual tree holds files only
            else -> 2
        }
        if (a.size == 3) {
            val x = a[0]
            val y = a[2]
            val xi = x.toIntOrNull()
            val yi = y.toIntOrNull()
            return when (a[1]) {
                "=", "==" -> if (x == y) 0 else 1
                "!=" -> if (x != y) 0 else 1
                "<" -> if (x < y) 0 else 1
                ">" -> if (x > y) 0 else 1
                "-eq" -> if (xi != null && yi != null) (if (xi == yi) 0 else 1) else 2
                "-ne" -> if (xi != null && yi != null) (if (xi != yi) 0 else 1) else 2
                "-lt" -> if (xi != null && yi != null) (if (xi < yi) 0 else 1) else 2
                "-le" -> if (xi != null && yi != null) (if (xi <= yi) 0 else 1) else 2
                "-gt" -> if (xi != null && yi != null) (if (xi > yi) 0 else 1) else 2
                "-ge" -> if (xi != null && yi != null) (if (xi >= yi) 0 else 1) else 2
                else -> 2
            }
        }
        return 2
    }

    /** The texts of the file arguments (or of [stdin] when there are none), plus what could not be read. */
    private fun inputs(args: List<String>, stdin: String?, who: String): Pair<List<Pair<String, String>>, String> {
        if (args.isEmpty()) return listOf("-" to (stdin ?: "")) to ""
        val err = StringBuilder()
        val list = args.mapNotNull { a ->
            val f = files[normalize(cwd, a)]
            if (f == null) {
                err.append("$who: $a: no such file\n")
                null
            } else a to f
        }
        return list to err.toString()
    }

    /** The lines of a text: a trailing newline does not make an empty last line. */
    private fun lines(text: String): List<String> {
        val all = text.split('\n')
        return if (all.isNotEmpty() && all.last().isEmpty()) all.dropLast(1) else all
    }

    /** wc's selected counts - lines, words, chars (UTF-16 units, not bytes) - in that order. */
    private fun wcCounts(c: IntArray, flags: String): String =
        listOf('l' to c[0], 'w' to c[1], 'c' to c[2])
            .filter { flags.isEmpty() || flags.contains(it.first) }
            .joinToString(" ") { it.second.toString() }

    private fun builtin(argv: List<String>, stdin: String?): ShellOutcome.Done {
        val name = argv[0]
        val args = argv.drop(1)
        return when (name) {
            "cd" -> {
                cwd = normalize(cwd, args.firstOrNull() ?: "/")
                ShellOutcome.Done(0)
            }
            "pwd" -> ShellOutcome.Done(0, cwd + "\n")
            "echo" -> {
                val newline = args.firstOrNull() != "-n"
                val text = args.drop(if (newline) 0 else 1).joinToString(" ")
                ShellOutcome.Done(0, text + if (newline) "\n" else "")
            }
            "cat" -> {
                if (args.isEmpty()) ShellOutcome.Done(0, stdin ?: "")
                else {
                    val text = StringBuilder()
                    val err = StringBuilder()
                    for (a in args) {
                        val f = files[normalize(cwd, a)]
                        if (f == null) err.append("cat: $a: no such file\n") else text.append(f)
                    }
                    ShellOutcome.Done(if (err.isEmpty()) 0 else 1, text.toString(), err.toString())
                }
            }
            "true", ":" -> ShellOutcome.Done(0)
            "false" -> ShellOutcome.Done(1)
            "printf" -> ShellOutcome.Done(0, printf(args))
            "test" -> ShellOutcome.Done(test(args))
            "[" -> {
                if (args.lastOrNull() != "]") ShellOutcome.Done(2, err = "[: missing `]'\n")
                else ShellOutcome.Done(test(args.dropLast(1)))
            }
            "head", "tail" -> {
                val n = if (args.size >= 2 && args[0] == "-n") args[1].toIntOrNull() ?: 10 else 10
                val rest = if (args.size >= 2 && args[0] == "-n") args.drop(2) else args
                val (ins, err) = inputs(rest, stdin, name)
                val text = StringBuilder()
                for ((_, t) in ins) {
                    val ls = lines(t)
                    val kept = if (name == "head") ls.take(n) else ls.takeLast(n)
                    for (l in kept) text.append(l).append('\n')
                }
                ShellOutcome.Done(if (err.isEmpty()) 0 else 1, text.toString(), err)
            }
            "wc" -> {
                val flags = args.takeWhile { it.startsWith("-") && it.length > 1 && it != "-" }.joinToString("")
                val rest = args.dropWhile { it.startsWith("-") && it.length > 1 && it != "-" }
                val (ins, err) = inputs(rest, stdin, name)
                val text = StringBuilder()
                val total = intArrayOf(0, 0, 0)
                for ((fname, t) in ins) {
                    val counts = intArrayOf(lines(t).size, t.split(' ', '\n', '\t').count { it.isNotEmpty() }, t.length)
                    for (k in 0..2) total[k] += counts[k]
                    text.append(wcCounts(counts, flags)).append(if (fname == "-") "" else " $fname").append('\n')
                }
                if (ins.size > 1) text.append(wcCounts(total, flags)).append(" total\n")
                ShellOutcome.Done(if (err.isEmpty()) 0 else 1, text.toString(), err)
            }
            "grep" -> {
                val invert = args.contains("-v")
                val numbered = args.contains("-n")
                val rest = args.filter { it != "-v" && it != "-n" }
                if (rest.isEmpty()) return ShellOutcome.Done(2, err = "grep: no pattern\n")
                val regex = try {
                    Regex(rest[0])
                } catch (e: IllegalArgumentException) {
                    return ShellOutcome.Done(2, err = "grep: bad pattern: ${rest[0]}\n")
                }
                val (ins, err) = inputs(rest.drop(1), stdin, name)
                val text = StringBuilder()
                var any = false
                for ((_, t) in ins) for ((k, l) in lines(t).withIndex()) {
                    if (regex.containsMatchIn(l) != invert) {
                        any = true
                        text.append(if (numbered) "${k + 1}:" else "").append(l).append('\n')
                    }
                }
                ShellOutcome.Done(
                    code = if (err.isNotEmpty()) 2 else if (any) 0 else 1,
                    out = text.toString(),
                    err = err,
                )
            }
            "sort" -> {
                val reverse = args.contains("-r")
                val numeric = args.contains("-n")
                val unique = args.contains("-u")
                val rest = args.filterNot { it.startsWith("-") && it.length > 1 }
                val (ins, err) = inputs(rest, stdin, name)
                val cmp = if (numeric) compareBy<String> { it.trim().toLongOrNull() ?: Long.MIN_VALUE } else naturalOrder()
                var all = ins.flatMap { (_, t) -> lines(t) }.sortedWith(if (reverse) cmp.reversed() else cmp)
                if (unique) all = all.distinct()
                ShellOutcome.Done(if (err.isEmpty()) 0 else 1, all.joinToString("") { it + "\n" }, err)
            }
            "uniq" -> {
                val counted = args.contains("-c")
                val onlyDups = args.contains("-d")
                val rest = args.filterNot { it.startsWith("-") && it.length > 1 }
                val (ins, err) = inputs(rest, stdin, name)
                val text = StringBuilder()
                for ((_, t) in ins) {
                    val ls = lines(t)
                    var k = 0
                    while (k < ls.size) {
                        var n = 1
                        while (k + n < ls.size && ls[k + n] == ls[k]) n++
                        if (!onlyDups || n > 1) {
                            if (counted) text.append(n.toString().padStart(7)).append(' ')
                            text.append(ls[k]).append('\n')
                        }
                        k += n
                    }
                }
                ShellOutcome.Done(if (err.isEmpty()) 0 else 1, text.toString(), err)
            }
            "tr" -> {
                val delete = args.contains("-d")
                val sets = args.filterNot { it == "-d" }
                val from = sets.firstOrNull()?.let(::expandSet)
                val to = if (delete) "" else sets.getOrNull(1)?.let(::expandSet)
                when {
                    from == null || (!delete && to.isNullOrEmpty()) ->
                        ShellOutcome.Done(1, err = "tr: needs ${if (delete) "a set" else "two sets"}\n")
                    delete -> ShellOutcome.Done(0, (stdin ?: "").filterNot { it in from })
                    else -> ShellOutcome.Done(
                        0,
                        (stdin ?: "").map { c ->
                            val i = from.indexOf(c)
                            if (i >= 0) to!!.getOrElse(i) { to.last() } else c
                        }.joinToString(""),
                    )
                }
            }
            "cut" -> {
                var delim = "\t"
                var fields: String? = null
                var chars: String? = null
                val rest = mutableListOf<String>()
                var i = 0
                while (i < args.size) {
                    val a = args[i]
                    when {
                        a == "-d" -> delim = args.getOrNull(++i) ?: ""
                        a.startsWith("-d") && a.length > 2 -> delim = a.substring(2)
                        a == "-f" -> fields = args.getOrNull(++i)
                        a.startsWith("-f") && a.length > 2 -> fields = a.substring(2)
                        a == "-c" -> chars = args.getOrNull(++i)
                        a.startsWith("-c") && a.length > 2 -> chars = a.substring(2)
                        else -> rest += a
                    }
                    i++
                }
                if (fields == null && chars == null) return ShellOutcome.Done(2, err = "cut: needs -f or -c\n")
                val keep = parseList(fields ?: chars!!)
                val (ins, err) = inputs(rest, stdin, name)
                val text = StringBuilder()
                for ((_, t) in ins) for (l in lines(t)) {
                    text.append(
                        if (chars != null) l.filterIndexed { k, _ -> (k + 1) in keep }
                        else l.split(delim).filterIndexed { k, _ -> (k + 1) in keep }.joinToString(delim),
                    ).append('\n')
                }
                ShellOutcome.Done(if (err.isEmpty()) 0 else 1, text.toString(), err)
            }
            "sed" -> {
                val script = args.firstOrNull()
                val subst = script?.let(::sedSubst)
                    ?: return ShellOutcome.Done(1, err = "sed: only 's/PATTERN/REPLACEMENT/[g]' is a script here\n")
                val (regex, replacement, global) = subst
                val (ins, err) = inputs(args.drop(1), stdin, name)
                val text = StringBuilder()
                for ((_, t) in ins) for (l in lines(t)) {
                    text.append(if (global) regex.replace(l, replacement) else regex.replaceFirst(l, replacement)).append('\n')
                }
                ShellOutcome.Done(if (err.isEmpty()) 0 else 1, text.toString(), err)
            }
            "tee" -> {
                val append = args.contains("-a")
                val text = stdin ?: ""
                for (f in args.filterNot { it == "-a" }) {
                    val path = normalize(cwd, f)
                    files[path] = if (append) (files[path] ?: "") + text else text
                }
                ShellOutcome.Done(0, text)
            }
            "export" -> {
                for (a in args) {
                    val eq = a.indexOf('=')
                    when {
                        eq > 0 -> env[a.substring(0, eq)] = a.substring(eq + 1)
                        eq < 0 && identifier(a) -> if (a !in env) env[a] = ""
                        else -> return ShellOutcome.Done(1, err = "export: not a name: $a\n")
                    }
                }
                ShellOutcome.Done(0)
            }
            "unset" -> {
                for (a in args) env.remove(a)
                ShellOutcome.Done(0)
            }
            "exit" -> {
                exited = true
                ShellOutcome.Done(args.firstOrNull()?.toIntOrNull() ?: code)
            }
            else -> error("not a builtin: $name")
        }
    }
}

/** What a line did: a builtin's result, a Nix expression for the evaluator, or a refusal. */
sealed class ShellOutcome {
    data class Done(val code: Int, val out: String = "", val err: String = "") : ShellOutcome()
    data class Eval(val expr: NixExpr) : ShellOutcome()
    data class Refused(val refusal: ShellRefusal) : ShellOutcome()
}

private val BUILTINS = setOf("cd", "pwd", "echo", "cat", "true", "false", ":", "export", "unset", "exit", "printf", "test", "[", "head", "tail", "wc", "grep", "sort", "uniq", "tr", "cut", "tee", "sed")

private fun identifier(name: String): Boolean =
    name.isNotEmpty() && (name[0].isLetter() || name[0] == '_') && name.all { it.isLetterOrDigit() || it == '_' }

/** A tr set with its ranges expanded: "a-z" is the 26 letters. */
private fun expandSet(set: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < set.length) {
        if (i + 2 < set.length && set[i + 1] == '-') {
            for (c in set[i]..set[i + 2]) out.append(c)
            i += 3
        } else {
            out.append(set[i++])
        }
    }
    return out.toString()
}

/** A cut list ("1,3-5") as the 1-based positions it keeps; an open range stops at a sane bound. */
private fun parseList(spec: String): Set<Int> {
    val out = mutableSetOf<Int>()
    for (part in spec.split(',')) {
        val dash = part.indexOf('-')
        if (dash < 0) {
            part.trim().toIntOrNull()?.let { out += it }
        } else {
            val from = part.substring(0, dash).trim().toIntOrNull() ?: 1
            val to = part.substring(dash + 1).trim().toIntOrNull() ?: Int.MAX_VALUE
            for (k in from..minOf(to, from + 100_000)) out += k
        }
    }
    return out
}

/**
 * The sed script `s/PATTERN/REPLACEMENT/[g]` as its regex, replacement and global flag. The
 * pattern is a Kotlin regex (a superset of the sed one), the replacement is Kotlin's (`$1`,
 * not `\1`), and a backslash escapes the delimiter. Only the s command is understood.
 */
private fun sedSubst(script: String): Triple<Regex, String, Boolean>? {
    if (script.length < 4 || script[0] != 's') return null
    val delim = script[1]
    val parts = mutableListOf(StringBuilder())
    var i = 2
    while (i < script.length) {
        val c = script[i]
        when {
            c == '\\' && i + 1 < script.length -> {
                val next = script[i + 1]
                if (next == delim) parts.last().append(delim) else parts.last().append('\\').append(next)
                i += 2
            }
            c == delim -> { parts.add(StringBuilder()); i++ }
            else -> { parts.last().append(c); i++ }
        }
    }
    if (parts.size < 2) return null
    return try {
        Triple(Regex(parts[0].toString()), parts[1].toString(), parts.getOrNull(2)?.contains('g') == true)
    } catch (e: IllegalArgumentException) {
        null
    }
}

/**
 * [target] read from [base], as a virtual path: `.` and `..` and empty segments settled, no
 * filesystem consulted. `~` is a segment like any other until a host binding expands it.
 */
fun normalize(base: String, target: String): String {
    val raw = if (target.startsWith("/")) target else base.trimEnd('/') + "/" + target
    val out = mutableListOf<String>()
    for (segment in raw.split('/')) {
        when (segment) {
            "", "." -> {}
            ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex)
            else -> out += segment
        }
    }
    return "/" + out.joinToString("/")
}
