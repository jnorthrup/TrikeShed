package borg.trikeshed.host

import borg.trikeshed.lib.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * One session of the nix-std shell: a virtual working directory, an environment, a virtual file
 * map and an exit code. It runs only what it can decide itself - the tier-0 builtins, their pipes and
 * substitutions, with their words expanded and their redirections into the file map - and returns
 * [ShellOutcome.Eval] for everything else, as the whole line, so a line is never half-run. The Nix
 * expression it hands back is what mlnix evaluates; nothing here makes a syscall, opens a descriptor
 * or reads the host's environment.
 *
 * A pipeline is a composition of coroutines: each command is a child of the pipeline's own SupervisorJob, a pipe is a
 * bounded channel of rows from one to the next, and the pipeline is over when all have been joined. A command that has
 * read enough lets go of its channel, which ends the one that feeds it. The session is the Element that a command finds by
 * its Key; one of several commands has a session of its own, which shares the files and nothing else. They are shared
 * without a lock, so a line runs on one thread: its caller's dispatcher is confined to one.
 *
 * Where there is no [evaluator] to have another command, a name that is no builtin is a command not
 * found, 127, when its turn comes.
 */
class ShellSession private constructor(
    cwd: String,
    env: Map<String, String>,
    /** The session's file system: a path to its text. No inode, no descriptor, no clock. */
    val files: MutableMap<String, String>,
    val evaluator: Boolean,
    var code: Int,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ShellSession>

    constructor(
        cwd: String = "/",
        env: Map<String, String> = emptyMap(),
        files: Map<String, String> = emptyMap(),
        evaluator: Boolean = true,
    ) : this(cwd, env, mutableMapOf<String, String>().apply { putAll(files) }, evaluator, 0)

    var cwd: String = normalize("/", cwd)
        private set
    val env: MutableMap<String, String> = mutableMapOf<String, String>().apply { putAll(env) }
    var exited: Boolean = false
        private set

    /** A session that begins as this one is, over the same files. */
    private fun child(): ShellSession = ShellSession(cwd, env, files, evaluator, code)

    /** The line run, and what it wrote. */
    suspend fun line(text: String): ShellOutcome {
        val out = StringBuilder()
        val err = StringBuilder()
        val outcome = line(text, { out.append(it) }, { err.append(it) })
        return if (outcome is ShellOutcome.Done) ShellOutcome.Done(outcome.code, out.toString(), err.toString()) else outcome
    }

    /** The line run, what it writes given to [out] and [err] as it comes. */
    suspend fun line(text: String, out: ShellOutput, err: ShellOutput): ShellOutcome {
        val parsed = when (val p = BashLine.parse(text)) {
            is ShellParse.Parsed -> p.line
            is ShellParse.Refused -> return ShellOutcome.Refused(p.refusal)
        }
        if (parsed.commands.isEmpty()) return ShellOutcome.Done(0)
        if (!decidable(parsed)) return ShellOutcome.Eval(NixStd.line(parsed))
        run(parsed, ShellPlan({ null }, out, err, true))
        return ShellOutcome.Done(code)
    }

    /** The line's pipelines in turn: `&&` and `||` look at the code of the one before. */
    private suspend fun run(l: ShellLine, io: ShellPlan) {
        var first = 0
        while (first < l.commands.size && !exited) {
            var last = first
            while (last < l.joins.size && l.joins[last] == ShellOp.Pipe) last++
            val join = if (first == 0) null else l.joins[first - 1]
            if (!(join == ShellOp.And && code != 0) && !(join == ShellOp.Or && code == 0)) pipeline(l.commands.subList(first, last + 1), io)
            first = last + 1
        }
    }

    /** The commands at once, each reading what the one before writes. The pipeline's code is the last one's. */
    private suspend fun pipeline(commands: List<ShellCommand>, io: ShellPlan) {
        val context = currentCoroutineContext()
        val owner = SupervisorJob(context[Job])
        val scope = CoroutineScope(context + owner)
        val stages = mutableListOf<Job>()
        var last = this
        var reads: Channel<String>? = null
        var failure: Throwable? = null
        for ((n, command) in commands.withIndex()) {
            val session = if (commands.size == 1) this else child()
            val from = reads
            val to = if (n == commands.size - 1) null else Channel<String>(ROWS)
            val rows = if (to == null) null else RowChannel(to)
            val plan = ShellPlan(
                if (from == null) io.input else ({ from.receiveCatching().getOrNull() }),
                if (rows == null) io.out else ({ rows.write(it) }),
                io.err,
                from == null && io.regular,
            )
            stages += scope.launch(session) {
                try {
                    session.run(command, plan)
                    rows?.end()
                } catch (e: CancellationException) { // nobody reads what it writes; or the line itself is to end
                    session.code = 141
                } catch (e: Exception) {
                    failure = e
                } finally {
                    from?.cancel()
                    to?.close()
                }
            }
            reads = to
            last = session
        }
        for (stage in stages) stage.join()
        owner.complete()
        owner.join()
        code = last.code
        failure?.let { throw it }
    }

    private suspend fun run(c: ShellCommand, io: ShellPlan) {
        substituted = 0
        val assignments = c.words.takeWhile { it.assigns != null }
        val argv = mutableListOf<String>()
        for (w in c.words.drop(assignments.size)) {
            if (w.assigns != null && argv.firstOrNull() == "export") argv += value(w, io)
            else for (word in ShellPattern.braces(w.parts)) argv += fields(word, io)
        }
        val was = assignments.map { env[requireNotNull(it.assigns)] }
        for (w in assignments) {
            val name = requireNotNull(w.assigns)
            env[name] = value(w, io).substring(name.length + 1)
        }
        val opened = mutableMapOf<String, StringBuilder>()
        val plan = plan(c, io, opened)
        try {
            code = if (plan == null) 1 else if (argv.isEmpty()) substituted else command(argv, plan)
        } finally {
            for ((path, text) in opened) store(path, text.toString())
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

    private suspend fun substitute(body: String, io: ShellPlan): String {
        val out = StringBuilder()
        val session = child()
        session.run((BashLine.parse(body) as ShellParse.Parsed).line, ShellPlan(io.input, { out.append(it) }, io.err, io.regular))
        substituted = session.code
        return out.toString().trimEnd('\n')
    }

    private suspend fun value(p: ShellPart, io: ShellPlan): String = when (p) {
        is ShellPart.Literal -> p.text
        is ShellPart.Variable -> requireNotNull(parameter(p.name, p.braced))
        is ShellPart.Substitution -> substitute(p.body, io)
    }

    /** The word as one text, as an assignment and a redirection read it. */
    private suspend fun value(w: ShellWord, io: ShellPlan): String {
        val out = StringBuilder()
        for (p in w.parts) out.append(value(p, io))
        return out.toString()
    }

    /**
     * The words that the word becomes: the blanks of an unquoted expansion end one, an empty one is none, and one that is a
     * pattern is the files it matches, if any.
     */
    private suspend fun fields(parts: List<ShellPart>, io: ShellPlan): List<String> {
        if (parts.isEmpty()) return listOf("")
        val all = mutableListOf<String>()
        val field = StringBuilder() // as a pattern: what is quoted is behind a backslash
        var there = false
        for (p in parts) {
            val text = value(p, io)
            if (!(p is ShellPart.Variable && p.splits || p is ShellPart.Substitution && p.splits)) {
                field.append(if (p is ShellPart.Literal && p.pattern) text else ShellPattern.literal(text))
                there = true
            } else for (c in text) {
                if (c != ' ' && c != '\t' && c != '\n') {
                    if (c == '\\') field.append(c)
                    field.append(c)
                    there = true
                } else if (there) {
                    all += matches(field.toString())
                    field.clear()
                    there = false
                }
            }
        }
        if (there) all += matches(field.toString())
        return all
    }

    /** The paths that [pattern] matches, in order, or its own text when it is none or matches nothing. */
    private fun matches(pattern: String): List<String> {
        val text = listOf(ShellPattern.text(pattern))
        if (!ShellPattern.isPattern(pattern)) return text
        val steps = pattern.split('/')
        val plain = steps.indexOfFirst { ShellPattern.isPattern(it) }
        val before = steps.take(plain).joinToString("") { ShellPattern.text(it) + "/" }
        val under = normalize(cwd, before).trimEnd('/') + "/"
        val wanted = steps.drop(plain)
        val found = mutableSetOf<String>()
        for (path in files.keys) {
            if (!path.startsWith(under)) continue
            val names = path.substring(under.length).split('/')
            if (names.size < wanted.size) continue
            var all = true
            for ((k, w) in wanted.withIndex()) if (names[k].startsWith(".") && !w.startsWith(".") || !ShellPattern.matches(w, names[k])) all = false
            if (all) found += before + names.take(wanted.size).joinToString("/")
        }
        return if (found.isEmpty()) text else found.sorted()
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

    /**
     * Where each stream goes, in the order the redirects are written (`2>&1 > f` is not `> f 2>&1`). The files
     * are opened before the command runs, so `sort f > f` sorts nothing; null when one that is read is not there. What is
     * written to a file is in [opened] by its path, until the command is over.
     */
    private suspend fun plan(c: ShellCommand, io: ShellPlan, opened: MutableMap<String, StringBuilder>): ShellPlan? {
        var input = io.input
        var regular = io.regular
        var out = io.out
        var err = io.err
        for (r in c.redirects) {
            if (r.op == ShellOp.RedirectErrToOut) {
                err = out
                continue
            }
            val name = value(requireNotNull(r.target), io)
            if (r.op == ShellOp.RedirectIn) {
                if (read(name) == null) {
                    io.err("$name: no such file\n")
                    return null
                }
                var rows: TextRows? = null // read when the first is asked for: `cat < f > f` has opened f again by then
                input = { (rows ?: TextRows(read(name) ?: "").also { rows = it }).next() }
                regular = true
                continue
            }
            val path = normalize(cwd, name)
            val append = r.op == ShellOp.RedirectAppend || r.op == ShellOp.RedirectErrAppend
            val text = opened[path] ?: StringBuilder(if (append) read(path) ?: "" else "")
            opened[path] = text
            store(path, text.toString())
            val to: ShellOutput = { text.append(it) }
            if (r.op == ShellOp.RedirectOut || r.op == ShellOp.RedirectAppend) out = to else err = to
        }
        return ShellPlan(input, out, err, regular)
    }

    /** The text of the file [name], or null when there is none. */
    internal fun read(name: String): String? {
        val path = normalize(cwd, name)
        return if (path == NOTHING) "" else files[path]
    }

    internal fun store(name: String, text: String) {
        val path = normalize(cwd, name)
        if (path != NOTHING) files[path] = text
    }

    /** A directory is there when something is in it, or the session is. */
    private fun isDirectory(name: String): Boolean {
        val path = normalize(cwd, name)
        return path == "/" || path == cwd || files.keys.any { it.startsWith("$path/") }
    }

    private suspend fun test(args: List<String>, io: ShellPlan): Int = try {
        if (TestExpression(args, { read(it) }, { isDirectory(it) }).value()) 0 else 1
    } catch (e: IllegalArgumentException) {
        io.err("test: ${e.message}\n")
        2
    }

    private suspend fun write(r: ShellOutcome.Done, io: ShellPlan): Int {
        if (r.out.isNotEmpty()) io.out(r.out)
        if (r.err.isNotEmpty()) io.err(r.err)
        return r.code
    }

    private suspend fun command(argv: List<String>, io: ShellPlan): Int {
        val name = argv[0]
        val args = argv.drop(1)
        val text = TextCommands(io)
        return when (name) {
            "cd" -> {
                cwd = normalize(cwd, args.firstOrNull() ?: "/")
                0
            }
            "pwd" -> {
                io.out(cwd + "\n")
                0
            }
            "echo" -> write(echo(args), io)
            "printf" -> write(if (args.isEmpty()) ShellOutcome.Done(2, err = "printf: needs a format\n") else Printf(args[0], args.drop(1)).run(), io)
            "true", ":" -> 0
            "false" -> 1
            "test" -> test(args, io)
            "[" -> if (args.lastOrNull() == "]") test(args.dropLast(1), io) else {
                io.err("[: missing `]'\n")
                2
            }
            "cat" -> text.cat(args)
            "head", "tail" -> text.ends(name, args)
            "wc" -> text.wc(args)
            "grep" -> text.grep(args)
            "sort" -> text.sort(args)
            "uniq" -> text.uniq(args)
            "tr" -> text.tr(args)
            "cut" -> text.cut(args)
            "sed" -> text.sed(args)
            "tee" -> text.tee(args)
            "export" -> {
                for (a in args) {
                    val eq = a.indexOf('=')
                    val key = if (eq < 0) a else a.substring(0, eq)
                    if (!identifier(key)) {
                        io.err("export: not a name: $a\n")
                        return 1
                    }
                    if (eq > 0) env[key] = a.substring(eq + 1) else if (key !in env) env[key] = ""
                }
                0
            }
            "unset" -> {
                for (a in args) env.remove(a)
                0
            }
            "exit" -> {
                exited = true
                (args.firstOrNull()?.toIntOrNull() ?: code) and 255
            }
            else -> {
                io.err("$name: command not found\n")
                127
            }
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

/** How many rows a pipe holds before the one that writes waits. */
private const val ROWS = 64

val BUILTINS = _s["cd", "pwd", "echo", "cat", "true", "false", ":", "export", "unset", "exit", "printf", "test", "[", "head", "tail", "wc", "grep", "sort", "uniq", "tr", "cut", "tee", "sed"]

internal fun identifier(name: String): Boolean =
    name.isNotEmpty() && (name[0].isLetter() || name[0] == '_') && name.all { it.isLetterOrDigit() || it == '_' }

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
