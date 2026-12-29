package borg.trikeshed.host

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext

/** The next row of a text, or null at its end: a line with its newline, which the last may lack. */
internal typealias ShellInput = suspend () -> String?

/** Where text goes, in pieces of any length. */
typealias ShellOutput = suspend (String) -> Unit

/** What a command reads and writes. [regular]: its input is a file, so its length is known. */
internal class ShellPlan(val input: ShellInput, val out: ShellOutput, val err: ShellOutput, val regular: Boolean)

/** The rows of [text], one after the other. */
internal class TextRows(private val text: String) {
    private var at = 0

    fun next(): String? {
        if (at >= text.length) return null
        val end = text.indexOf('\n', at)
        val from = at
        at = if (end < 0) text.length else end + 1
        return text.substring(from, at)
    }
}

/** A pipe's end that is written to: whatever pieces come, rows go in. */
internal class RowChannel(private val to: Channel<String>) {
    private val rest = StringBuilder()

    suspend fun write(text: String) {
        var from = 0
        while (true) {
            val end = text.indexOf('\n', from)
            if (end < 0) break
            val row = text.substring(from, end + 1)
            from = end + 1
            if (rest.isEmpty()) to.send(row) else {
                rest.append(row)
                val whole = rest.toString()
                rest.clear()
                to.send(whole)
            }
        }
        if (from < text.length) rest.append(text.substring(from))
    }

    /** What is left is the last row, with no newline. */
    suspend fun end() {
        if (rest.isNotEmpty()) to.send(rest.toString())
        rest.clear()
    }
}

/** A row without its newline. */
private fun line(row: String): String = if (row.endsWith("\n")) row.substring(0, row.length - 1) else row

/**
 * A command's arguments as GNU's getopt reads them: `-abc` is three options, a [valued] one takes the rest of its word or
 * the next, an [optional] one only the rest, options and [operands] mix, `--` ends the options. `-5` is the option `#`
 * where [counted]. A [long] name stands for its letter. [error] is what is wrong, an option nobody knows above all.
 */
internal class Arguments(
    args: List<String>,
    flags: String,
    valued: String = "",
    optional: String = "",
    long: Map<String, Char> = emptyMap(),
    counted: Boolean = false,
) {
    val options = mutableListOf<Pair<Char, String>>()
    val operands = mutableListOf<String>()
    var error: String? = null

    init {
        var i = 0
        while (i < args.size && error == null) {
            val a = args[i++]
            if (a == "--") {
                while (i < args.size) operands += args[i++]
            } else if (a.length < 2 || a[0] != '-') operands += a
            else if (a.startsWith("--")) {
                val name = a.substring(2).substringBefore('=')
                val c = long[name]
                val value = if (a.contains('=')) a.substringAfter('=') else null
                if (c == null || value != null && c in flags) error = "unknown option $a"
                else if (value == null && c in valued) {
                    if (i < args.size) options += c to args[i++] else error = "option $a needs an argument"
                } else options += c to (value ?: "")
            } else if (counted && a.drop(1).all { it.isDigit() }) options += '#' to a.drop(1)
            else {
                var k = 1
                while (k < a.length && error == null) {
                    val c = a[k++]
                    if (c in flags) options += c to ""
                    else if (c in optional) {
                        options += c to a.substring(k)
                        k = a.length
                    } else if (c in valued) {
                        if (k < a.length) options += c to a.substring(k)
                        else if (i < args.size) options += c to args[i++]
                        else error = "option -$c needs an argument"
                        k = a.length
                    } else error = "unknown option -$c"
                }
            }
        }
    }

    fun has(c: Char): Boolean = options.any { it.first == c }

    fun value(c: Char): String? = options.lastOrNull { it.first == c }?.second

    /** Which of [among] was given last. */
    fun last(among: String): Char? = options.lastOrNull { it.first in among }?.first
}

/**
 * The tools of a pipe, as POSIX and GNU have them in the C locale, written here. Each reads rows as it needs them and
 * writes as it goes; one that has enough returns, and what feeds it is told. An option that is not one of theirs here is
 * refused: nothing runs as if it had not been given. A file is one of the [ShellSession] that the command runs in.
 */
internal class TextCommands(private val io: ShellPlan) {
    private var failed = false

    private suspend fun refuse(who: String, why: String, code: Int): Int {
        io.err("$who: $why\n")
        return code
    }

    private suspend fun session(): ShellSession = requireNotNull(currentCoroutineContext()[ShellSession])

    private fun names(operands: List<String>): List<String> = operands.ifEmpty { listOf("-") }

    /** The rows of the operand [name]; null, and told, when there is no such file. */
    private suspend fun open(who: String, name: String): ShellInput? {
        if (name == "-") return io.input
        val text = session().read(name)
        if (text == null) {
            failed = true
            io.err("$who: $name: no such file\n")
            return null
        }
        val rows = TextRows(text)
        return { rows.next() }
    }

    private suspend fun all(input: ShellInput): String {
        val text = StringBuilder()
        while (true) text.append(input() ?: break)
        return text.toString()
    }

    private fun code(otherwise: Int): Int = if (failed) otherwise else 0

    suspend fun cat(args: List<String>): Int {
        val a = Arguments(args, "nbsETAvetu")
        a.error?.let { return refuse("cat", it, 1) }
        val all = a.has('A')
        val number = a.has('n')
        val filled = a.has('b')
        val ends = all || a.has('E') || a.has('e')
        val tabs = all || a.has('T') || a.has('t')
        val visible = all || a.has('v') || a.has('e') || a.has('t')
        val squeeze = a.has('s')
        val plain = !number && !filled && !ends && !tabs && !visible && !squeeze
        var n = 0
        var begins = true // the text so far ends a line
        var empty = false // with an empty one
        for (name in names(a.operands)) {
            val input = open("cat", name) ?: continue
            while (true) {
                val row = input() ?: break
                if (plain) {
                    io.out(row)
                    continue
                }
                val nothing = begins && row == "\n"
                if (squeeze && nothing && empty) continue
                empty = nothing
                val out = StringBuilder()
                if (begins && if (filled) !nothing else number) out.append((++n).toString().padStart(6)).append('\t')
                for (c in line(row)) {
                    if (c == '\t') out.append(if (tabs) "^I" else "\t")
                    else if (visible && c.code < 32) out.append('^').append((c.code + 64).toChar())
                    else if (visible && c.code == 127) out.append("^?")
                    else out.append(c)
                }
                begins = row.endsWith("\n")
                if (begins) out.append(if (ends) "$\n" else "\n")
                io.out(out.toString())
            }
        }
        return code(1)
    }

    /** A count with its K or M, or null. */
    private fun count(text: String): Int? {
        if (text.isEmpty()) return null
        val unit = when (text[text.length - 1]) {
            'k', 'K' -> 1024
            'M' -> 1024 * 1024
            else -> 1
        }
        val n = (if (unit == 1) text else text.dropLast(1)).toIntOrNull() ?: return null
        return if (n < 0 || n > Int.MAX_VALUE / unit) null else n * unit
    }

    /** The first [n] rows, or characters where [bytes], and no more is read; with [but], all except the last [n]. */
    private suspend fun head(input: ShellInput, n: Int, bytes: Boolean, but: Boolean) {
        if (!but) {
            var left = n
            while (left > 0) {
                val row = input() ?: return
                io.out(if (bytes && row.length > left) row.substring(0, left) else row)
                left -= if (bytes) row.length else 1
            }
            return
        }
        if (bytes) {
            val text = all(input)
            if (text.length > n) io.out(text.substring(0, text.length - n))
            return
        }
        val held = mutableListOf<String>()
        while (true) {
            held += input() ?: return
            if (held.size > n) io.out(held.removeAt(0))
        }
    }

    /** The last [n], or with [on] what is from the [n]th on. */
    private suspend fun tail(input: ShellInput, n: Int, bytes: Boolean, on: Boolean) {
        if (on) {
            var skip = if (n > 0) n - 1 else 0
            while (true) {
                val row = input() ?: return
                val length = if (bytes) row.length else 1
                if (skip >= length) skip -= length
                else {
                    io.out(if (bytes) row.substring(skip) else row)
                    skip = 0
                }
            }
        }
        if (bytes) {
            val text = all(input)
            io.out(text.substring(maxOf(0, text.length - n)))
            return
        }
        val held = mutableListOf<String>()
        while (true) {
            held += input() ?: break
            if (held.size > n) held.removeAt(0)
        }
        for (row in held) io.out(row)
    }

    suspend fun ends(who: String, args: List<String>): Int {
        val a = Arguments(args, "qv", "nc", long = mapOf("lines" to 'n', "bytes" to 'c'), counted = true)
        a.error?.let { return refuse(who, it, 1) }
        var bytes = false
        var given = "10"
        for ((c, v) in a.options) if (c == 'n' || c == 'c' || c == '#') {
            bytes = c == 'c'
            given = v
        }
        // head's -n -5 is all but the last five, tail's -n +5 is from the fifth on
        val sign = if (given.isEmpty()) ' ' else given[0]
        val n = count(if (sign == '-' || sign == '+') given.drop(1) else given)
            ?: return refuse(who, "invalid number of ${if (bytes) "bytes" else "lines"}: '$given'", 1)
        val named = if (a.has('q')) false else a.has('v') || a.operands.size > 1
        var first = true
        for (name in names(a.operands)) {
            val input = open(who, name) ?: continue
            if (named) io.out((if (first) "" else "\n") + "==> ${if (name == "-") "standard input" else name} <==\n")
            first = false
            if (who == "head") head(input, n, bytes, sign == '-') else tail(input, n, bytes, sign == '+')
        }
        return code(1)
    }

    suspend fun wc(args: List<String>): Int {
        val a = Arguments(args, "lwmc", long = mapOf("lines" to 'l', "words" to 'w', "chars" to 'm', "bytes" to 'c'))
        a.error?.let { return refuse("wc", it, 1) }
        val which = if (a.options.isEmpty()) "lwc" else "lwmc".filter { a.has(it) }
        val rows = mutableListOf<Pair<String, IntArray>>()
        val total = IntArray(4)
        var piped = false
        for (name in names(a.operands)) {
            val input = open("wc", name) ?: continue
            if (name == "-" && !io.regular) piped = true
            val counts = IntArray(4)
            var inside = false
            while (true) {
                val row = input() ?: break
                for (c in row) {
                    if (c == '\n') counts[0]++
                    val blank = c == ' ' || c.code >= 9 && c.code <= 13
                    if (!blank && !inside) counts[1]++
                    inside = !blank
                }
                counts[2] += row.length
                counts[3] += row.encodeToByteArray().size
            }
            for (k in 0..3) total[k] += counts[k]
            rows += (if (a.operands.isEmpty()) "" else name) to counts
        }
        if (a.operands.size > 1) rows += "total" to total
        // the numbers are as wide as the files are long, seven where the length of one is not known beforehand
        val width = if (a.operands.size <= 1 && which.length == 1) 1 else maxOf(total[3].toString().length, if (piped) 7 else 1)
        for ((name, counts) in rows) {
            val out = StringBuilder()
            for (c in which) {
                if (out.isNotEmpty()) out.append(' ')
                out.append(counts["lwmc".indexOf(c)].toString().padStart(width))
            }
            io.out(out.append(if (name.isEmpty()) "" else " $name").append('\n').toString())
        }
        return code(1)
    }

    suspend fun grep(args: List<String>): Int {
        val a = Arguments(
            args, "EFGivnclLqsowxhHa", "eABCm", long = mapOf(
                "extended-regexp" to 'E', "fixed-strings" to 'F', "basic-regexp" to 'G', "ignore-case" to 'i', "invert-match" to 'v',
                "line-number" to 'n', "count" to 'c', "files-with-matches" to 'l', "files-without-match" to 'L', "quiet" to 'q',
                "no-messages" to 's', "only-matching" to 'o', "word-regexp" to 'w', "line-regexp" to 'x', "no-filename" to 'h',
                "with-filename" to 'H', "text" to 'a', "regexp" to 'e', "after-context" to 'A', "before-context" to 'B',
                "context" to 'C', "max-count" to 'm',
            ), counted = true,
        )
        a.error?.let { return refuse("grep", it, 2) }
        val given = a.options.filter { it.first == 'e' }.map { it.second }
        if (given.isEmpty() && a.operands.isEmpty()) return refuse("grep", "no pattern", 2)
        val operands = if (given.isEmpty()) a.operands.drop(1) else a.operands
        val patterns = mutableListOf<PosixRegex>()
        for (p in given.ifEmpty { listOf(a.operands[0]) }) for (line in p.split('\n')) {
            patterns += try {
                PosixRegex(line, a.last("EFG") ?: 'G', a.has('i'))
            } catch (e: IllegalArgumentException) {
                return refuse("grep", "bad pattern: $line: ${e.message}", 2)
            }
        }
        var before = 0
        var after = 0
        var most = Int.MAX_VALUE
        for ((c, v) in a.options) if (c in "ABC#m") {
            val n = v.toIntOrNull()
            if (n == null || n < 0) return refuse("grep", "$v: not a number", 2)
            if (c == 'm') most = n
            else {
                if (c != 'A') before = n
                if (c != 'B') after = n
            }
        }
        val invert = a.has('v')
        val numbered = a.has('n')
        val only = a.has('o')
        val quiet = a.has('q')
        val listed = a.last("lL")
        val counting = a.has('c')
        val word = a.has('w')
        val line = a.has('x')
        val named = (a.last("hH") ?: if (operands.size > 1) 'H' else 'h') == 'H'
        val context = !only && (before > 0 || after > 0)
        var any = false
        var separate = false
        for (file in names(operands)) {
            val input = (if (a.has('s') && file != "-" && session().read(file) == null) null.also { failed = true } else open("grep", file)) ?: continue
            val prefix = if (!named) "" else if (file == "-") "(standard input)" else file
            val held = mutableListOf<String>() // the lines before, for -B
            var k = 0
            var count = 0
            var printed = 0
            var trail = 0
            while (count < most || trail > 0) {
                val l = line(input() ?: break)
                k++
                val hit = count < most && (match(patterns, l, 0, word, line) != null) != invert
                if (!hit) {
                    if (trail > 0) {
                        io.out(marked(prefix, k, '-', numbered, l))
                        printed = k
                        trail--
                    } else if (before > 0) {
                        held += l
                        if (held.size > before) held.removeAt(0)
                    }
                    continue
                }
                count++
                any = true
                if (quiet) return 0
                if (listed != null) break
                if (counting) continue
                if (only) {
                    var at = 0
                    while (!invert && at <= l.length) {
                        val m = match(patterns, l, at, word, line) ?: break
                        if (m[1] > m[0]) io.out(marked(prefix, k, ':', numbered, l.substring(m[0], m[1])))
                        at = if (m[1] > m[0]) m[1] else m[1] + 1
                    }
                    continue
                }
                if (context && separate && (printed == 0 || k - held.size > printed + 1)) io.out("--\n")
                for ((n, h) in held.withIndex()) io.out(marked(prefix, k - held.size + n, '-', numbered, h))
                held.clear()
                io.out(marked(prefix, k, ':', numbered, l))
                printed = k
                trail = after
                separate = true
            }
            val name = if (file == "-") "(standard input)" else file
            if (listed != null) {
                if ((count > 0) == (listed == 'l')) io.out("$name\n")
            } else if (counting) io.out((if (named) "$name:" else "") + count + "\n")
        }
        return if (failed) 2 else if (any) 0 else 1
    }

    /** The leftmost match of any of [patterns] from [from] on, the longest of those. */
    private fun match(patterns: List<PosixRegex>, text: String, from: Int, word: Boolean, line: Boolean): IntArray? {
        var best: IntArray? = null
        for (p in patterns) {
            val m = p.find(text, from, word, line) ?: continue
            if (best == null || m[0] < best[0] || m[0] == best[0] && m[1] > best[1]) best = m
        }
        return best
    }

    private fun marked(file: String, k: Int, mark: Char, numbered: Boolean, text: String): String {
        val out = StringBuilder()
        if (file.isNotEmpty()) out.append(file).append(mark)
        if (numbered) out.append(k).append(mark)
        return out.append(text).append('\n').toString()
    }

    suspend fun uniq(args: List<String>): Int {
        val a = Arguments(args, "cdui", "fsw", long = mapOf("count" to 'c', "repeated" to 'd', "unique" to 'u', "ignore-case" to 'i'))
        a.error?.let { return refuse("uniq", it, 1) }
        if (a.operands.size > 1) return refuse("uniq", "an output file is not written here: ${a.operands[1]}", 1)
        val skips = IntArray(3)
        for ((k, c) in "fsw".withIndex()) {
            val v = a.value(c)
            skips[k] = if (v == null) (if (c == 'w') Int.MAX_VALUE else 0) else count(v) ?: return refuse("uniq", "$v: not a number", 1)
        }
        fun key(line: String): String {
            var at = 0
            for (k in 0 until skips[0]) {
                while (at < line.length && isBlank(line[at])) at++
                while (at < line.length && !isBlank(line[at])) at++
            }
            val rest = line.substring(at).drop(skips[1]).take(skips[2])
            return if (a.has('i')) lower(rest) else rest
        }
        val input = open("uniq", names(a.operands)[0]) ?: return 1
        var first: String? = null // of the run that is being counted
        var same = ""
        var n = 0
        while (true) {
            val row = input()
            val l = if (row == null) null else line(row)
            val k = if (l == null) "" else key(l)
            if (l != null && first != null && k == same) {
                n++
                continue
            }
            if (first != null && !(a.has('d') && n == 1) && !(a.has('u') && n > 1))
                io.out((if (a.has('c')) n.toString().padStart(7) + " " else "") + first + "\n")
            if (l == null) return 0
            first = l
            same = k
            n = 1
        }
    }

    suspend fun cut(args: List<String>): Int {
        val a = Arguments(
            args, "snX", "dfcb",
            long = mapOf("delimiter" to 'd', "fields" to 'f', "characters" to 'c', "bytes" to 'b', "only-delimited" to 's', "complement" to 'X'),
        )
        a.error?.let { return refuse("cut", it, 1) }
        val lists = a.options.filter { it.first in "fcb" }
        if (lists.isEmpty()) return refuse("cut", "needs -f or -c", 1)
        if (lists.size > 1) return refuse("cut", "only one list may be specified", 1)
        val (by, spec) = lists[0]
        val keep = mutableListOf<IntRange>()
        for (part in spec.split(',', ' ')) {
            val dash = part.indexOf('-')
            val from = if (dash == 0) 1 else (if (dash < 0) part else part.substring(0, dash)).toIntOrNull()
            val to = if (dash < 0) from else if (dash == part.length - 1) Int.MAX_VALUE else part.substring(dash + 1).toIntOrNull()
            if (from == null || to == null || from < 1 || to < from || part == "-") return refuse("cut", "invalid list: '$spec'", 1)
            keep += from..to
        }
        val delimiter = a.value('d')
        if (by != 'f' && (delimiter != null || a.has('s'))) return refuse("cut", "-d and -s are for fields", 1)
        if (delimiter != null && delimiter.length != 1) return refuse("cut", "the delimiter must be a single character", 1)
        val split = if (delimiter == null) '\t' else delimiter[0]
        fun kept(n: Int): Boolean = keep.any { n >= it.first && n <= it.last } != a.has('X')
        for (name in names(a.operands)) {
            val input = open("cut", name) ?: continue
            while (true) {
                val l = line(input() ?: break)
                if (by != 'f') io.out(l.filterIndexed { k, _ -> kept(k + 1) } + "\n")
                else if (l.contains(split)) io.out(l.split(split).filterIndexed { k, _ -> kept(k + 1) }.joinToString(split.toString()) + "\n")
                else if (!a.has('s')) io.out(l + "\n")
            }
        }
        return code(1)
    }

    /** A set of tr's: its characters in order, with escapes, ranges and classes. */
    private fun set(text: String): String {
        val chars = StringBuilder()
        val escaped = mutableListOf<Boolean>()
        var i = 0
        while (i < text.length) {
            val e = if (text[i] == '\\') escape(text, i, zero = false) else null
            chars.append(if (e == null) text[i] else e.first.toChar())
            escaped += e != null
            i = if (e == null) i + 1 else e.second
        }
        val s = chars.toString()
        val out = StringBuilder()
        i = 0
        while (i < s.length) {
            if (s[i] == '[' && !escaped[i] && i + 1 < s.length && s[i + 1] == ':') {
                val end = s.indexOf(":]", i + 2)
                if (end >= 0) {
                    val named = namedClass(s.substring(i + 2, end)) ?: throw IllegalArgumentException("invalid character class")
                    for (r in named) for (c in r.first..r.last) out.append(c.toChar())
                    i = end + 2
                    continue
                }
            }
            if (s[i] == '[' && !escaped[i] && i + 2 < s.length && (s[i + 2] == '*' || s[i + 1] == '=') && s.indexOf(']', i + 2) > 0)
                throw IllegalArgumentException("[c*n] and [=c=] are not sets here")
            if (i + 2 < s.length && s[i + 1] == '-' && !escaped[i + 1]) {
                if (s[i + 2] < s[i]) throw IllegalArgumentException("the range ${s[i]}-${s[i + 2]} runs backwards")
                for (c in s[i].code..s[i + 2].code) out.append(c.toChar())
                i += 3
            } else out.append(s[i++])
        }
        return out.toString()
    }

    suspend fun tr(args: List<String>): Int {
        val a = Arguments(args, "dscCt", long = mapOf("delete" to 'd', "squeeze-repeats" to 's', "complement" to 'c', "truncate-set1" to 't'))
        a.error?.let { return refuse("tr", it, 1) }
        val delete = a.has('d')
        val squeeze = a.has('s')
        val complement = a.has('c') || a.has('C')
        val most = if (delete && !squeeze) 1 else 2
        val least = if (delete == squeeze) 2 else 1
        if (a.operands.size < least) return refuse("tr", "needs ${if (least == 1) "a set" else "two sets"}", 1)
        if (a.operands.size > most) return refuse("tr", "extra operand '${a.operands[most]}'", 1)
        val from: String
        var to: String? = null
        try {
            from = set(a.operands[0])
            if (a.operands.size > 1) to = set(a.operands[1])
        } catch (e: IllegalArgumentException) {
            return refuse("tr", "${e.message}", 1)
        }
        val translates = !delete && to != null
        if (translates && to.isEmpty()) return refuse("tr", "the second set is empty", 1)
        // where each character stands in the first set, -1 when it does not; the last to name it holds it
        fun place(c: Char): Int {
            if (!complement) return from.lastIndexOf(c)
            if (from.indexOf(c) >= 0) return -1
            var n = c.code
            for (k in 0 until c.code) if (from.indexOf(k.toChar()) >= 0) n--
            return n
        }
        val repeated = if (to != null) to else from
        var last: Char? = null
        while (true) {
            val row = io.input() ?: return 0
            val out = StringBuilder()
            for (c in row) {
                val at = if (delete || translates) place(c) else -1
                if (delete && at >= 0) continue
                var x = c
                if (translates && at >= 0 && !(a.has('t') && at >= to!!.length)) x = to!![minOf(at, to.length - 1)]
                if (squeeze && x == last && (if (to == null && complement) repeated.indexOf(x) < 0 else repeated.indexOf(x) >= 0)) continue
                last = x
                out.append(x)
            }
            if (out.isNotEmpty()) io.out(out.toString())
        }
    }

    suspend fun tee(args: List<String>): Int {
        val a = Arguments(args, "ai", long = mapOf("append" to 'a'))
        a.error?.let { return refuse("tee", it, 1) }
        val session = session()
        val text = StringBuilder()
        val before = a.operands.map { if (a.has('a')) session.read(it) ?: "" else "" }
        try {
            while (true) {
                val row = io.input() ?: return 0
                text.append(row)
                io.out(row)
            }
        } finally { // what was read is in the files, though nobody wanted the rest
            for ((n, f) in a.operands.withIndex()) session.store(f, before[n] + text)
        }
    }

    suspend fun sed(args: List<String>): Int {
        val a = Arguments(
            args, "nErsu", "e", "i",
            mapOf("quiet" to 'n', "silent" to 'n', "expression" to 'e', "regexp-extended" to 'E', "in-place" to 'i', "separate" to 's'),
        )
        a.error?.let { return refuse("sed", it, 1) }
        val given = a.options.filter { it.first == 'e' }.map { it.second }
        if (given.isEmpty() && a.operands.isEmpty()) return refuse("sed", "no script", 1)
        val operands = if (given.isEmpty()) a.operands.drop(1) else a.operands
        val source = if (given.isEmpty()) a.operands[0] else given.joinToString("\n")
        val inPlace = a.has('i')
        if (inPlace && operands.isEmpty()) return refuse("sed", "no input files", 1)
        val quiet = a.has('n')
        val extended = a.has('E') || a.has('r')
        try {
            if (!inPlace && !a.has('s')) {
                // the files are one text
                val left = names(operands).toMutableList()
                var current: ShellInput? = null
                val input: ShellInput = {
                    var row: String? = null
                    while (row == null && (current != null || left.isNotEmpty())) {
                        val from = current ?: open("sed", left.removeAt(0))
                        row = if (from == null) null else from()
                        current = if (row == null) null else from
                    }
                    row
                }
                val code = SedScript(source, extended).run(input, quiet, io.out)
                return if (code != 0) code else code(2)
            }
            for (name in names(operands)) {
                val input = open("sed", name) ?: continue
                val script = SedScript(source, extended)
                if (!inPlace) script.run(input, quiet, io.out) else {
                    val out = StringBuilder()
                    script.run(input, quiet) { out.append(it) }
                    val suffix = a.value('i') ?: ""
                    if (suffix.isNotEmpty()) session().store(name + suffix, session().read(name) ?: "")
                    session().store(name, out.toString())
                }
            }
            return code(2)
        } catch (e: IllegalArgumentException) {
            return refuse("sed", "${e.message}", 1)
        }
    }

    // --- sort

    /** One -k: from a field's character to a field's character (0: to its end; field 0: to the line's), and how it compares. */
    private class SortKey(val from: Int, val fromChar: Int, val to: Int, val toChar: Int, val skipFrom: Boolean, val skipTo: Boolean, val how: String)

    private fun key(spec: String, global: String): SortKey? {
        val ends = spec.split(',')
        if (ends.size > 2) return null
        val at = IntArray(4)
        val letters = mutableListOf("", "")
        for ((k, e) in ends.withIndex()) {
            val digits = e.takeWhile { it.isDigit() || it == '.' }
            val numbers = digits.split('.')
            if (numbers.size > 2) return null
            at[2 * k] = numbers[0].toIntOrNull() ?: return null
            at[2 * k + 1] = if (numbers.size == 2) numbers[1].toIntOrNull() ?: return null else if (k == 0) 1 else 0
            letters[k] = e.substring(digits.length)
            if (at[2 * k] == 0 || k == 0 && at[1] == 0 || letters[k].any { it !in "nrfbh" }) return null
        }
        val own = letters[0] + letters[1]
        val how = if (own.isEmpty()) global else own
        return SortKey(at[0], at[1], at[2], at[3], if (own.isEmpty()) 'b' in global else 'b' in letters[0], if (own.isEmpty()) 'b' in global else 'b' in letters[1], how)
    }

    /** The place after [n] fields of [line]: a field is its blanks and what follows them, or what [tab] ends. */
    private fun fields(line: String, n: Int, tab: Char?, over: Boolean): Int {
        var at = 0
        for (k in 1..n) {
            if (at >= line.length) break
            if (tab == null) {
                while (at < line.length && isBlank(line[at])) at++
                while (at < line.length && !isBlank(line[at])) at++
            } else {
                while (at < line.length && line[at] != tab) at++
                if (at < line.length && (k < n || over)) at++
            }
        }
        return at
    }

    private fun part(line: String, k: SortKey, tab: Char?): String {
        var from = fields(line, k.from - 1, tab, true)
        if (k.skipFrom) while (from < line.length && isBlank(line[from])) from++
        from = minOf(line.length, from + k.fromChar - 1)
        var to = line.length
        if (k.to > 0) {
            to = if (k.toChar == 0) fields(line, k.to, tab, false) else fields(line, k.to - 1, tab, true)
            if (k.toChar > 0) {
                if (k.skipTo) while (to < line.length && isBlank(line[to])) to++
                to = minOf(line.length, to + k.toChar)
            }
        }
        return if (to <= from) "" else line.substring(from, to)
    }

    suspend fun sort(args: List<String>): Int {
        val a = Arguments(
            args, "nrufbhsc", "kto", long = mapOf(
                "numeric-sort" to 'n', "reverse" to 'r', "unique" to 'u', "ignore-case" to 'f', "ignore-leading-blanks" to 'b',
                "human-numeric-sort" to 'h', "stable" to 's', "check" to 'c', "key" to 'k', "field-separator" to 't', "output" to 'o',
            ),
        )
        a.error?.let { return refuse("sort", it, 2) }
        val global = "nrfbh".filter { a.has(it) }
        val tabs = a.value('t')
        if (tabs != null && tabs.length != 1) return refuse("sort", "the separator must be a single character: '$tabs'", 2)
        val tab = if (tabs == null) null else tabs[0]
        val keys = mutableListOf<SortKey>()
        for ((c, v) in a.options) if (c == 'k') keys += key(v, global) ?: return refuse("sort", "invalid key: '$v'", 2)
        if (keys.isEmpty() && global.any { it != 'r' }) keys += SortKey(1, 1, 0, 0, 'b' in global, false, global)
        if (keys.any { 'n' in it.how && 'h' in it.how }) return refuse("sort", "options -hn are incompatible", 2)
        val reverse = a.has('r')
        val unique = a.has('u')
        val whole = !unique && !a.has('s') || keys.isEmpty()
        fun compare(x: Pair<String, List<String>>, y: Pair<String, List<String>>): Int {
            for ((n, k) in keys.withIndex()) {
                val p = x.second[n]
                val q = y.second[n]
                val c = if ('n' in k.how) numbers(p, q) else if ('h' in k.how) sizes(p, q) else p.compareTo(q)
                if (c != 0) return if ('r' in k.how) -c else c
            }
            if (!whole) return 0
            val c = x.first.compareTo(y.first)
            return if (reverse) -c else c
        }
        val lines = mutableListOf<Pair<String, List<String>>>()
        for (name in names(a.operands)) {
            val input = open("sort", name) ?: return 2
            while (true) {
                val l = line(input() ?: break)
                val pair = l to keys.map { k -> part(l, k, tab).let { if ('f' in k.how) upper(it) else it } }
                if (a.has('c') && lines.isNotEmpty()) {
                    val c = compare(lines[lines.size - 1], pair)
                    if (c > 0 || unique && c == 0) return refuse("sort", "$name:${lines.size + 1}: disorder: $l", 1)
                }
                lines += pair
            }
        }
        if (a.has('c')) return 0
        val sorted = merged(lines) { x, y -> compare(x, y) }
        val to = a.value('o')
        val out = StringBuilder()
        for ((k, l) in sorted.withIndex()) if (!unique || k == 0 || compare(sorted[k - 1], l) != 0) {
            if (to == null) io.out(l.first + "\n") else out.append(l.first).append('\n')
        }
        if (to != null) session().store(to, out.toString())
        return 0
    }

    /** [all] in order, what is equal as it stood: runs of one line, two, four, merged. */
    private fun <T> merged(all: List<T>, compare: (T, T) -> Int): List<T> {
        var from = all
        var run = 1
        while (run < all.size) {
            val to = mutableListOf<T>()
            var start = 0
            while (start < all.size) {
                val middle = minOf(all.size, start + run)
                val end = minOf(all.size, middle + run)
                var i = start
                var j = middle
                while (i < middle || j < end) {
                    if (j >= end || i < middle && compare(from[i], from[j]) <= 0) to += from[i++] else to += from[j++]
                }
                start = end
            }
            from = to
            run *= 2
        }
        return from
    }

    /** Two texts by the numbers they begin with, however long; what is no number is 0. */
    private fun numbers(x: String, y: String): Int {
        val p = number(x)
        val q = number(y)
        if (p.first != q.first) return if (p.first) -1 else 1
        val c = magnitude(p.second, q.second)
        return if (p.first) -c else c
    }

    /** Whether a number is below 0, and its digits before and after the point, without the zeros that say nothing. */
    private fun number(s: String): Pair<Boolean, Pair<String, String>> {
        var i = 0
        while (i < s.length && isBlank(s[i])) i++
        val minus = i < s.length && s[i] == '-'
        if (minus) i++
        val whole = s.substring(i).takeWhile { it.isDigit() }
        i += whole.length
        val rest = if (i < s.length && s[i] == '.') s.substring(i + 1).takeWhile { it.isDigit() } else ""
        val a = whole.trimStart('0')
        val b = rest.trimEnd('0')
        return (minus && (a.isNotEmpty() || b.isNotEmpty())) to (a to b)
    }

    private fun magnitude(p: Pair<String, String>, q: Pair<String, String>): Int {
        if (p.first.length != q.first.length) return p.first.length - q.first.length
        val c = p.first.compareTo(q.first)
        return if (c != 0) c else p.second.compareTo(q.second)
    }

    private fun sizes(x: String, y: String): Int {
        fun unit(s: String): Int {
            val t = s.dropWhile { isBlank(it) || it == '-' || it == '.' || it.isDigit() }
            return if (t.isEmpty()) 0 else if (t[0] == 'k') 1 else "KMGTPEZY".indexOf(t[0]) + 1
        }
        fun order(s: String): Int {
            val n = number(s)
            return if (n.second.first.isEmpty() && n.second.second.isEmpty()) 0 else if (n.first) -1 - unit(s) else 1 + unit(s)
        }
        val c = order(x) - order(y)
        return if (c != 0) c else numbers(x, y)
    }
}

internal fun isBlank(c: Char): Boolean = c == ' ' || c == '\t'

private fun lower(s: String): String {
    val out = StringBuilder()
    for (c in s) out.append(c.lowercaseChar())
    return out.toString()
}

private fun upper(s: String): String {
    val out = StringBuilder()
    for (c in s) out.append(c.uppercaseChar())
    return out.toString()
}

/**
 * The character that the backslash at [i] and what follows it name, and where the text goes on; null when they name none.
 * An octal one is up to three digits, and behind a 0 three more where [zero].
 */
internal fun escape(s: String, i: Int, zero: Boolean): Pair<Int, Int>? {
    if (i + 1 >= s.length) return null
    val c = s[i + 1]
    val named = "abefnrtv\\".indexOf(c)
    if (named >= 0) return intArrayOf(7, 8, 27, 12, 10, 13, 9, 11, 92)[named] to i + 2
    var k = i + 1
    var n = 0
    if (c >= '0' && c <= '7') {
        val end = k + if (zero && c == '0') 4 else 3
        while (k < s.length && k < end && s[k] >= '0' && s[k] <= '7') n = n * 8 + (s[k++].code - 48)
        return (n and 255) to k
    }
    if (c != 'x') return null
    k++
    while (k < s.length && k < i + 4) {
        val d = "0123456789abcdef".indexOf(s[k].lowercaseChar())
        if (d < 0) break
        n = n * 16 + d
        k++
    }
    return if (k == i + 2) null else n to k
}

/** [s] with its escapes read as echo -e reads them; false when `\c` ended it. */
internal fun escaped(s: String, out: StringBuilder): Boolean {
    var i = 0
    while (i < s.length) {
        if (s[i] == '\\' && i + 1 < s.length && s[i + 1] == 'c') return false
        // an octal one begins with a 0 here
        val e = if (s[i] == '\\' && !(i + 1 < s.length && s[i + 1] >= '1' && s[i + 1] <= '7')) escape(s, i, zero = true) else null
        if (e == null) out.append(s[i++])
        else {
            out.append(e.first.toChar())
            i = e.second
        }
    }
    return true
}

internal fun echo(args: List<String>): ShellOutcome.Done {
    var newline = true
    var escapes = false
    var k = 0
    while (k < args.size && args[k].length > 1 && args[k][0] == '-' && args[k].drop(1).all { it in "neE" }) {
        for (c in args[k++]) when (c) {
            'n' -> newline = false
            'e' -> escapes = true
            'E' -> escapes = false
            else -> {}
        }
    }
    val text = args.drop(k).joinToString(" ")
    val out = StringBuilder()
    if (!escapes) out.append(text)
    else if (!escaped(text, out)) return ShellOutcome.Done(0, out.toString())
    if (newline) out.append('\n')
    return ShellOutcome.Done(0, out.toString())
}

/** An integer as the shell's builtins read it: decimal, 0x, 0 and octal, blanks about it; null when it is none. */
internal fun integer(text: String): Long? {
    val s = text.trim()
    val minus = s.startsWith("-")
    val digits = if (minus || s.startsWith("+")) s.drop(1) else s
    val base = if (digits.startsWith("0x") || digits.startsWith("0X")) 16 else if (digits.length > 1 && digits[0] == '0') 8 else 10
    val body = if (base == 16) digits.drop(2) else digits
    if (body.isEmpty()) return null
    var n = 0L
    for (c in body) {
        val d = "0123456789abcdef".indexOf(c.lowercaseChar())
        if (d < 0 || d >= base) return null
        if (n < (Long.MIN_VALUE + d) / base) return null
        n = n * base - d // below 0, where there is one more
    }
    return if (minus) n else if (n == Long.MIN_VALUE) null else -n
}

/** printf: `%[-+ 0#][width][.precision]` of `d i u o x X c s b` and `%%`; the format repeats while arguments remain. */
internal class Printf(private val format: String, private val args: List<String>) {
    private val out = StringBuilder()
    private val err = StringBuilder()
    private var next = 0

    private fun argument(): String? = if (next < args.size) args[next++] else null

    private fun wrong(why: String) {
        err.append("printf: $why\n")
    }

    private fun long(): Long {
        val a = argument() ?: return 0
        if (a.isEmpty()) return 0
        if (a[0] == '\'' || a[0] == '"') return if (a.length > 1) a[1].code.toLong() else 0
        val n = integer(a)
        if (n != null) return n
        wrong("$a: invalid number")
        var end = a.length // what it begins with counts
        while (end > 0) {
            val m = integer(a.substring(0, end))
            if (m != null) return m
            end--
        }
        return 0
    }

    /** The bits of [n] as an unsigned number. */
    private fun unsigned(n: Long, base: Int): String {
        if (n == 0L) return "0"
        val b = StringBuilder()
        var x = n
        while (x != 0L) {
            val q = if (base == 10) (x ushr 1) / 5 else x ushr (if (base == 16) 4 else 3)
            b.append("0123456789abcdef"[(x - q * base).toInt()])
            x = q
        }
        return b.toString().reversed()
    }

    fun run(): ShellOutcome.Done {
        do {
            val before = next
            if (!once()) break
        } while (next < args.size && next > before)
        return ShellOutcome.Done(if (err.isEmpty()) 0 else 1, out.toString(), err.toString())
    }

    /** The format once; false when it, or a `\c` in a `%b`, ended the output. */
    private fun once(): Boolean {
        var i = 0
        while (i < format.length) {
            val c = format[i]
            if (c == '\\') {
                val e = if (i + 1 < format.length && format[i + 1] == '"') 34 to i + 2 else escape(format, i, zero = false)
                out.append(e?.first?.toChar() ?: c)
                i = e?.second ?: (i + 1)
                continue
            }
            if (c != '%') {
                out.append(c)
                i++
                continue
            }
            if (i + 1 < format.length && format[i + 1] == '%') {
                out.append('%')
                i += 2
                continue
            }
            i++
            var flags = ""
            while (i < format.length && format[i] in "-+ 0#") flags += format[i++]
            var width = 0
            var precision = -1
            if (i < format.length && format[i] == '*') {
                width = long().toInt()
                if (width < 0) {
                    flags += "-"
                    width = -width
                }
                i++
            } else while (i < format.length && format[i].isDigit()) width = width * 10 + (format[i++].code - 48)
            if (i < format.length && format[i] == '.') {
                i++
                precision = 0
                if (i < format.length && format[i] == '*') {
                    precision = long().toInt()
                    i++
                } else while (i < format.length && format[i].isDigit()) precision = precision * 10 + (format[i++].code - 48)
            }
            while (i < format.length && format[i] in "hlqjzt" && !(format[i] == 'q' && (i + 1 == format.length || format[i + 1] !in "diuoxX"))) i++
            val kind = if (i < format.length) format[i++] else ' '
            if (kind !in "diuoxXcsb") {
                wrong("%$kind: not a format here")
                return false
            }
            var more = true
            val text: String
            if (kind == 's') text = (argument() ?: "").let { if (precision >= 0) it.take(precision) else it }
            else if (kind == 'c') text = (argument() ?: "").take(1)
            else if (kind == 'b') {
                val b = StringBuilder()
                more = escaped(argument() ?: "", b)
                text = if (precision >= 0) b.toString().take(precision) else b.toString()
            } else {
                val n = long()
                val signed = kind == 'd' || kind == 'i'
                var digits = if (signed) n.toString().removePrefix("-") else unsigned(n, if (kind == 'u') 10 else if (kind == 'o') 8 else 16)
                if (precision == 0 && n == 0L) digits = ""
                digits = digits.padStart(maxOf(precision, 0), '0')
                var sign = if (!signed) "" else if (n < 0) "-" else if ('+' in flags) "+" else if (' ' in flags) " " else ""
                if ('#' in flags && kind == 'o' && !digits.startsWith("0")) digits = "0$digits"
                if ('#' in flags && (kind == 'x' || kind == 'X') && n != 0L) sign = "0x"
                if ('0' in flags && '-' !in flags && precision < 0) digits = digits.padStart(maxOf(width - sign.length, 0), '0')
                text = if (kind == 'X') upper(sign + digits) else sign + digits
            }
            out.append(if ('-' in flags) text.padEnd(width) else text.padStart(width))
            if (!more) return false
        }
        return true
    }
}

/** test's expression: true, false, or an IllegalArgumentException for what is none. */
internal class TestExpression(private val a: List<String>, private val read: (String) -> String?, private val isDirectory: (String) -> Boolean) {
    private var i = 0

    private fun bad(why: String): Nothing = throw IllegalArgumentException(why)

    fun value(): Boolean {
        // with four arguments or fewer their number says what is an operator
        val short = few(a)
        if (short != null) return short
        val v = or()
        if (i < a.size) bad("too many arguments")
        return v
    }

    private fun few(a: List<String>): Boolean? = when (a.size) {
        0 -> false
        1 -> a[0].isNotEmpty()
        2 -> if (a[0] == "!") a[1].isEmpty() else if (a[0] in UNARY) unary(a[0], a[1]) else bad("${a[0]}: unary operator expected")
        3 -> if (a[1] in BINARY) binary(a[0], a[1], a[2])
            else if (a[1] == "-a") a[0].isNotEmpty() && a[2].isNotEmpty()
            else if (a[1] == "-o") a[0].isNotEmpty() || a[2].isNotEmpty()
            else if (a[0] == "!") !(few(a.drop(1)) ?: false)
            else if (a[0] == "(" && a[2] == ")") a[1].isNotEmpty()
            else bad("${a[1]}: binary operator expected")
        4 -> if (a[0] == "!") !(few(a.drop(1)) ?: false) else if (a[0] == "(" && a[3] == ")") few(a.subList(1, 3)) else null
        else -> null
    }

    private fun or(): Boolean {
        var v = and()
        while (i < a.size && a[i] == "-o") {
            i++
            val w = and()
            v = v || w
        }
        return v
    }

    private fun and(): Boolean {
        var v = primary()
        while (i < a.size && a[i] == "-a") {
            i++
            val w = primary()
            v = v && w
        }
        return v
    }

    private fun primary(): Boolean {
        if (i >= a.size) bad("argument expected")
        if (a[i] == "!") {
            i++
            return !primary()
        }
        if (i + 2 < a.size && a[i + 1] in BINARY) {
            i += 3
            return binary(a[i - 3], a[i - 2], a[i - 1])
        }
        if (a[i] == "(") {
            i++
            val v = or()
            if (i >= a.size || a[i] != ")") bad("`)' expected")
            i++
            return v
        }
        if (i + 1 < a.size && a[i] in UNARY) {
            i += 2
            return unary(a[i - 2], a[i - 1])
        }
        return a[i++].isNotEmpty()
    }

    private fun unary(op: String, x: String): Boolean = when (op) {
        "-z" -> x.isEmpty()
        "-n" -> x.isNotEmpty()
        "-d" -> isDirectory(x)
        "-f" -> read(x) != null
        "-s" -> isDirectory(x) || !read(x).isNullOrEmpty()
        else -> read(x) != null || isDirectory(x)
    }

    private fun binary(x: String, op: String, y: String): Boolean {
        when (op) {
            "=", "==" -> return x == y
            "!=" -> return x != y
            "<" -> return x < y
            ">" -> return x > y
            else -> {}
        }
        val p = decimal(x)
        val q = decimal(y)
        return when (op) {
            "-eq" -> p == q
            "-ne" -> p != q
            "-lt" -> p < q
            "-le" -> p <= q
            "-gt" -> p > q
            else -> p >= q
        }
    }

    private fun decimal(x: String): Long = x.trim().removePrefix("+").toLongOrNull() ?: bad("$x: integer expression expected")

    private companion object {
        val UNARY = listOf("-z", "-n", "-d", "-e", "-f", "-s", "-r", "-w", "-x")
        val BINARY = listOf("=", "==", "!=", "<", ">", "-eq", "-ne", "-lt", "-le", "-gt", "-ge")
    }
}
