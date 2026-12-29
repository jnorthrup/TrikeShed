package borg.trikeshed.host

import borg.trikeshed.lib.*

/**
 * One session of the nix-std shell: a virtual working directory, an environment, a virtual file
 * map and an exit code. It runs only what it can decide itself - the tier-0 builtins, their pipes and
 * substitutions, with their words expanded and their redirections into the file map - and returns
 * [ShellOutcome.Eval] for everything else, as the whole line, so a line is never half-run. The Nix
 * expression it hands back is what mlnix evaluates; nothing here makes a syscall, opens a descriptor
 * or reads the host's environment.
 *
 * Where there is no [evaluator] to have another command, a name that is no builtin is a command not
 * found, 127, when its turn comes.
 */
class ShellSession(
    cwd: String = "/",
    env: Map<String, String> = emptyMap(),
    files: Map<String, String> = emptyMap(),
    val evaluator: Boolean = true,
) {
    var cwd: String = normalize("/", cwd)
        private set
    val env: MutableMap<String, String> = mutableMapOf<String, String>().apply { putAll(env) }

    /** The session's file system: a path to its text. No inode, no descriptor, no clock. */
    val files: MutableMap<String, String> = mutableMapOf<String, String>().apply { putAll(files) }
    var code: Int = 0
    var exited: Boolean = false
        private set

    fun line(text: String): ShellOutcome {
        val parsed = when (val p = BashLine.parse(text)) {
            is ShellParse.Parsed -> p.line
            is ShellParse.Refused -> return ShellOutcome.Refused(p.refusal)
        }
        if (parsed.commands.isEmpty()) return ShellOutcome.Done(0)
        if (!decidable(parsed)) return ShellOutcome.Eval(NixStd.line(parsed))
        val out = StringBuilder()
        val err = StringBuilder()
        run(parsed, null, out, err)
        return ShellOutcome.Done(code, out.toString(), err.toString())
    }

    /** The line's pipelines in turn: `&&` and `||` look at the code of the one before, a pipeline's is its last command's. */
    private fun run(l: ShellLine, stdin: String?, out: StringBuilder, err: StringBuilder) {
        var first = 0
        while (first < l.commands.size && !exited) {
            var last = first
            while (last < l.joins.size && l.joins[last] == ShellOp.Pipe) last++
            val join = if (first == 0) null else l.joins[first - 1]
            if (!(join == ShellOp.And && code != 0) && !(join == ShellOp.Or && code == 0)) {
                if (first == last) run(l.commands[first], stdin, out, err)
                else pipe(l.commands.subList(first, last + 1), stdin, out, err)
            }
            first = last + 1
        }
    }

    /** Each command's output is the next one's input, and each has a session of its own but for the files. */
    private fun pipe(commands: List<ShellCommand>, stdin: String?, out: StringBuilder, err: StringBuilder) {
        val before = code
        var text = stdin
        for ((n, command) in commands.withIndex()) {
            val to = if (n == commands.lastIndex) out else StringBuilder()
            val input = text
            code = before
            apart { run(command, input, to, err) }
            text = to.toString()
        }
    }

    /** What [run] does to the directory, the environment and the session's life ends with it; its code stays. */
    private fun apart(run: () -> Unit) {
        val cwdWas = cwd
        val exitedWas = exited
        val envWas = mutableMapOf<String, String>().apply { putAll(env) }
        run()
        cwd = cwdWas
        exited = exitedWas
        env.clear()
        env.putAll(envWas)
    }

    private fun run(c: ShellCommand, stdin: String?, out: StringBuilder, err: StringBuilder) {
        substituted = 0
        val assignments = c.words.takeWhile { it.assigns != null }
        val argv = mutableListOf<String>()
        for (w in c.words.drop(assignments.size)) {
            if (w.assigns != null && argv.firstOrNull() == "export") argv += value(w, stdin, err)
            else argv += fields(w, stdin, err)
        }
        val was = assignments.map { env[requireNotNull(it.assigns)] }
        for (w in assignments) {
            val name = requireNotNull(w.assigns)
            env[name] = value(w, stdin, err).substring(name.length + 1)
        }
        val plan = plan(c, stdin, err)
        code = if (plan == null) 1 else {
            val result = if (argv.isEmpty()) ShellOutcome.Done(substituted) else builtin(argv, plan.stdin)
            write(plan.out, result.out, out, err)
            write(plan.err, result.err, out, err)
            result.code
        }
        // before a command an assignment is the command's alone
        if (argv.isNotEmpty()) for ((n, w) in assignments.withIndex()) {
            val name = requireNotNull(w.assigns)
            val old = was[n]
            if (old == null) env.remove(name) else env[name] = old
        }
    }

    /** The code of the last substitution in the words of the command that is being run. */
    private var substituted: Int = 0

    private fun substitute(body: String, stdin: String?, err: StringBuilder): String {
        val line = (BashLine.parse(body) as ShellParse.Parsed).line
        val out = StringBuilder()
        val before = code
        apart { run(line, stdin, out, err) }
        substituted = code
        code = before
        return out.toString().trimEnd('\n')
    }

    private fun value(p: ShellPart, stdin: String?, err: StringBuilder): String = when (p) {
        is ShellPart.Literal -> p.text
        is ShellPart.Variable -> requireNotNull(parameter(p.name, p.braced))
        is ShellPart.Substitution -> substitute(p.body, stdin, err)
    }

    /** The word as one text, as an assignment and a redirection read it. */
    private fun value(w: ShellWord, stdin: String?, err: StringBuilder): String {
        val out = StringBuilder()
        for (p in w.parts) out.append(value(p, stdin, err))
        return out.toString()
    }

    /** The words that the word becomes: the blanks of an unquoted expansion end one, and an empty one is none. */
    private fun fields(w: ShellWord, stdin: String?, err: StringBuilder): List<String> {
        if (w.parts.isEmpty()) return listOf("")
        val all = mutableListOf<String>()
        val field = StringBuilder()
        var there = false
        for (p in w.parts) {
            val text = value(p, stdin, err)
            if (!(p is ShellPart.Variable && p.splits || p is ShellPart.Substitution && p.splits)) {
                field.append(text)
                there = true
            } else for (c in text) {
                if (c != ' ' && c != '\t' && c != '\n') {
                    field.append(c)
                    there = true
                } else if (there) {
                    all += field.toString()
                    field.clear()
                    there = false
                }
            }
        }
        if (there) all += field.toString()
        return all
    }

    private fun decidable(l: ShellLine): Boolean = l.commands.all { decidable(it) }

    /**
     * Whether this session can run the command whatever its variables hold when it runs: a
     * literal builtin as the first word after the assignments (any word, where nobody else has
     * another command), redirects it can route, and only parameter forms [parameter] reads.
     * Checked before anything runs, so a line is never half-run.
     */
    private fun decidable(c: ShellCommand): Boolean {
        val name = c.words.firstOrNull { it.assigns == null }
        val first = name?.parts?.singleOrNull()
        if (evaluator && name != null && (first !is ShellPart.Literal || first.text !in BUILTINS)) return false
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
        is ShellPart.Substitution -> (BashLine.parse(p.body) as? ShellParse.Parsed)?.let { decidable(it.line) } == true
        is ShellPart.Variable -> if (p.braced) {
            val op = p.name.indexOf(":-")
            if (op >= 0) identifier(p.name.substring(0, op)) && p.name.substring(op + 2).none { it in "\$'\"\\" }
            else identifier(p.name)
        } else identifier(p.name) || p.name == "?"
    }

    private fun parameter(name: String, braced: Boolean): String? {
        if (braced) {
            val op = name.indexOf(":-")
            if (op >= 0) {
                val key = name.substring(0, op)
                val default = name.substring(op + 2)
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
        data class File(val path: String) : Sink()
    }

    private class Plan(val stdin: String?, val out: Sink, val err: Sink)

    /**
     * Where each stream goes, in the order the redirects are written (`2>&1 > f` is not `> f 2>&1`). The files
     * are opened before the command runs, so `sort f > f` sorts nothing; null when one that is read is not there.
     */
    private fun plan(c: ShellCommand, stdin: String?, errors: StringBuilder): Plan? {
        var out: Sink = Sink.LineOut
        var err: Sink = Sink.LineErr
        var from: String? = null
        for (r in c.redirects) {
            if (r.op == ShellOp.RedirectErrToOut) {
                err = out
                continue
            }
            val name = value(requireNotNull(r.target), stdin, errors)
            val path = normalize(cwd, name)
            when (r.op) {
                ShellOp.RedirectOut, ShellOp.RedirectAppend -> out = open(path, r.op == ShellOp.RedirectAppend)
                ShellOp.RedirectErr, ShellOp.RedirectErrAppend -> err = open(path, r.op == ShellOp.RedirectErrAppend)
                ShellOp.RedirectIn -> {
                    if (read(path) == null) {
                        errors.append("$name: no such file\n")
                        return null
                    }
                    from = path
                }
                else -> error("not a redirect: ${r.op}")
            }
        }
        return Plan(if (from == null) stdin else read(from), out, err)
    }

    private fun open(path: String, append: Boolean): Sink {
        if (!append || read(path) == null) store(path, "")
        return Sink.File(path)
    }

    private fun read(path: String): String? = if (path == NOTHING) "" else files[path]

    private fun store(path: String, text: String) {
        if (path != NOTHING) files[path] = text
    }

    private fun write(sink: Sink, text: String, out: StringBuilder, err: StringBuilder) {
        if (text.isEmpty()) return
        when (sink) {
            Sink.LineOut -> out.append(text)
            Sink.LineErr -> err.append(text)
            is Sink.File -> store(sink.path, (read(sink.path) ?: "") + text)
        }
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
            "-e", "-f" -> if (read(normalize(cwd, a[1])) != null) 0 else 1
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
            val f = read(normalize(cwd, a))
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
                        val f = read(normalize(cwd, a))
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
                        if (chars != null) l.filterIndexed { k, _ -> keep.any { k + 1 in it } }
                        else l.split(delim).filterIndexed { k, _ -> keep.any { k + 1 in it } }.joinToString(delim),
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
                    store(path, if (append) (read(path) ?: "") + text else text)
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
            else -> ShellOutcome.Done(127, err = "$name: command not found\n")
        }
    }
}

/** What a line did: a builtin's result, a Nix expression for the evaluator, or a refusal. */
sealed class ShellOutcome {
    data class Done(val code: Int, val out: String = "", val err: String = "") : ShellOutcome()
    data class Eval(val expr: NixExpr) : ShellOutcome()
    data class Refused(val refusal: ShellRefusal) : ShellOutcome()
}

/** The file that holds nothing, whatever is written to it. */
private const val NOTHING = "/dev/null"

val BUILTINS = _s["cd", "pwd", "echo", "cat", "true", "false", ":", "export", "unset", "exit", "printf", "test", "[", "head", "tail", "wc", "grep", "sort", "uniq", "tr", "cut", "tee", "sed"]

internal fun identifier(name: String): Boolean =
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

/** A cut list ("1,3-5") as the ranges of 1-based positions it keeps; one with no end has none. */
private fun parseList(spec: String): List<IntRange> = spec.split(',').mapNotNull { part ->
    val dash = part.indexOf('-')
    if (dash < 0) part.trim().toIntOrNull()?.let { it..it }
    else (part.substring(0, dash).trim().toIntOrNull() ?: 1)..(part.substring(dash + 1).trim().toIntOrNull() ?: Int.MAX_VALUE)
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
