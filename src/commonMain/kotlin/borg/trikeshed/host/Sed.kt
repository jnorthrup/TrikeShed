package borg.trikeshed.host

/**
 * sed's script, GNU's but for the commands that reach outside (`r w e` and their like) and `l`: those, and a flag that is
 * not known, are refused with an IllegalArgumentException before anything runs.
 */
internal class SedScript(private val s: String, private val extended: Boolean) {
    private var i = 0
    private val commands = mutableListOf<Command>()

    init {
        val open = mutableListOf<Int>()
        while (true) {
            while (i < s.length && (s[i].isWhitespace() || s[i] == ';')) i++
            if (i >= s.length) break
            if (s[i] == '#') {
                while (i < s.length && s[i] != '\n') i++
                continue
            }
            command(open)
        }
        if (open.isNotEmpty()) bad("unmatched `{'")
        for (c in commands) if (c.name in "btT" && c.text.isNotEmpty()) {
            c.target = commands.indexOfFirst { it.name == ':' && it.text == c.text }
            if (c.target < 0) bad("can't find label for jump to `${c.text}'")
        }
    }

    private fun bad(why: String): Nothing = throw IllegalArgumentException(why)

    private class Address(val kind: Char, val line: Int, val step: Int, val regex: PosixRegex?)

    private class Command(val name: Char, val from: Address?, val to: Address?, val negated: Boolean) {
        var text = ""
        var regex: PosixRegex? = null
        var nth = 1
        var global = false
        var print = false
        var target = -1
        var active = from != null && from.kind == '0'
        var last = -1
    }

    private fun blanks() {
        while (i < s.length && (s[i] == ' ' || s[i] == '\t')) i++
    }

    private fun number(): Int {
        val start = i
        while (i < s.length && s[i].isDigit()) i++
        return s.substring(start, i).toIntOrNull() ?: bad("not a number")
    }

    /** The text up to [delimiter], which behind a backslash is itself. */
    private fun until(delimiter: Char, what: String): String {
        val out = StringBuilder()
        while (i < s.length && s[i] != delimiter) {
            if (s[i] == '\\' && i + 1 < s.length) {
                if (s[i + 1] != delimiter) out.append('\\')
                i++
            }
            out.append(s[i++])
        }
        if (i >= s.length) bad("unterminated $what")
        i++
        return out.toString()
    }

    private fun regex(text: String, ignoreCase: Boolean): PosixRegex? =
        if (text.isEmpty()) null else PosixRegex(text, if (extended) 'E' else 'G', ignoreCase, escapes = true)

    private fun address(second: Boolean): Address? {
        if (i >= s.length) return null
        val c = s[i]
        if (c.isDigit()) {
            val n = number()
            if (i < s.length && s[i] == '~') {
                i++
                return Address('~', n, number(), null)
            }
            return Address(if (n == 0 && !second) '0' else 'n', n, 0, null)
        }
        if (c == '$') {
            i++
            return Address('$', 0, 0, null)
        }
        if (second && (c == '+' || c == '~')) {
            i++
            return Address(c, number(), 0, null)
        }
        if (c != '/' && c != '\\') return null
        i++
        if (c == '\\' && i >= s.length) bad("unterminated address regex")
        val text = until(if (c == '\\') s[i++] else '/', "address regex")
        val fold = i < s.length && s[i] == 'I'
        if (fold) i++
        return Address('/', 0, 0, regex(text, fold))
    }

    private fun command(open: MutableList<Int>) {
        val from = address(false)
        blanks()
        var to: Address? = null
        if (from != null && i < s.length && s[i] == ',') {
            i++
            blanks()
            to = address(true) ?: bad("unexpected `,'")
            blanks()
        }
        if (from != null && from.kind == '0' && (to == null || to.kind != '/')) bad("invalid usage of line address 0")
        val negated = i < s.length && s[i] == '!'
        while (i < s.length && (s[i] == '!' || s[i] == ' ')) i++
        if (i >= s.length) bad("missing command")
        val name = s[i++]
        val c = Command(name, from, to, negated)
        when (name) {
            '{' -> {
                open += commands.size
                commands += c
                return
            }
            '}' -> {
                if (from != null) bad("} doesn't want any addresses")
                if (open.isEmpty()) bad("unexpected `}'")
                commands[open.removeAt(open.size - 1)].target = commands.size
            }
            ':' -> {
                if (from != null) bad(": doesn't want any addresses")
                c.text = label()
                if (c.text.isEmpty()) bad("\":\" lacks a label")
            }
            'b', 't', 'T' -> c.text = label()
            'a', 'i', 'c' -> c.text = lines()
            's' -> substitution(c)
            'y' -> {
                if (i >= s.length) bad("unterminated `y' command")
                val delimiter = s[i++]
                val a = characters(until(delimiter, "`y' command"))
                val b = characters(until(delimiter, "`y' command"))
                if (a.length != b.length) bad("strings for `y' command are different lengths")
                c.text = a + b
            }
            'q', 'Q' -> {
                blanks()
                if (i < s.length && s[i].isDigit()) c.nth = number() else c.nth = 0
                if (to != null) bad("command only uses one address")
            }
            else -> if (name !in "pdDPnNhHgGxz=") bad("unknown command: `$name'")
        }
        commands += c
        if (name in "aic") return
        blanks()
        if (i < s.length && s[i] != ';' && s[i] != '\n' && s[i] != '}' && s[i] != '#') bad("extra characters after command")
    }

    private fun label(): String {
        blanks()
        val start = i
        while (i < s.length && s[i] != '\n' && s[i] != ';' && s[i] != ' ') i++
        return s.substring(start, i)
    }

    /** What a, i and c write: the rest of the line, and the next while the line ends in a backslash. */
    private fun lines(): String {
        blanks()
        if (i < s.length && s[i] == '\\') {
            i++
            blanks()
            if (i < s.length && s[i] == '\n') i++
        }
        if (i >= s.length) bad("expected \\ after `a', `c' or `i'")
        val out = StringBuilder()
        while (i < s.length && s[i] != '\n') {
            if (s[i] == '\\' && i + 1 < s.length) i++
            out.append(s[i++])
        }
        return out.append('\n').toString()
    }

    private fun characters(text: String): String {
        val out = StringBuilder()
        var k = 0
        while (k < text.length) {
            var c = text[k++]
            if (c == '\\' && k < text.length) {
                val e = text[k++]
                c = if (e == 'n') '\n' else if (e == 't') '\t' else if (e == '\\') '\\' else bad("unknown escape in `y' command")
            }
            out.append(c)
        }
        return out.toString()
    }

    private fun substitution(c: Command) {
        if (i >= s.length || s[i] == '\n' || s[i] == '\\') bad("unterminated `s' command")
        val delimiter = s[i++]
        val pattern = until(delimiter, "`s' command")
        c.text = until(delimiter, "`s' command")
        var fold = false
        var counted = false
        while (i < s.length && s[i] != ';' && s[i] != '\n' && s[i] != '}' && s[i] != '#' && s[i] != ' ') {
            val f = s[i]
            if (f.isDigit()) {
                c.nth = number()
                if (counted || c.nth == 0) bad("number option to `s' command may not be zero or given twice")
                counted = true
                continue
            }
            when (f) {
                'g' -> c.global = true
                'p' -> c.print = true
                'i', 'I' -> fold = true
                else -> bad("unknown option to `s'")
            }
            i++
        }
        c.regex = regex(pattern, fold)
        var k = 0
        while (k + 1 < c.text.length) {
            if (c.text[k] == '\\') {
                k++
                val n = c.text[k].code - 48
                val groups = c.regex?.groups ?: 9
                if (n in 1..9 && n > groups) bad("invalid reference \\$n on `s' command's RHS")
            }
            k++
        }
    }

    /** The script run over the rows of [input], read as they are needed; the code that `q` gave. */
    suspend fun run(input: ShellInput, quiet: Boolean, emit: ShellOutput): Int = Run(input, quiet, emit).run()

    private inner class Run(private val input: ShellInput, val quiet: Boolean, private val emit: ShellOutput) {
        var ahead: String? = null
        val out = StringBuilder()
        val after = StringBuilder()
        var line = 0
        var space = ""
        var hold = ""
        var ended = true
        var owed = false
        var substituted = false
        var regex: PosixRegex? = null

        /** The next line; one more is read, for `$` is a line's address too. */
        suspend fun advance(): String {
            val row = ahead ?: ""
            ahead = input()
            line++
            ended = row.endsWith("\n") || ahead != null
            return if (row.endsWith("\n")) row.substring(0, row.length - 1) else row
        }

        /** The space as a line; the text's last line has a newline only if it came with one, or if more is written. */
        fun put(s: String) {
            write(s)
            if (ended) out.append('\n') else owed = true
        }

        fun write(s: String) {
            if (owed) out.append('\n')
            owed = false
            out.append(s)
        }

        fun found(r: PosixRegex?, from: Int): IntArray? {
            regex = r ?: regex ?: bad("no previous regular expression")
            return regex?.find(space, from)
        }

        fun at(a: Address): Boolean = when (a.kind) {
            'n' -> line == a.line
            '$' -> ahead == null
            '/' -> found(a.regex, 0) != null
            '~' -> if (a.step <= 0) line == a.line else line >= a.line && (line - a.line) % a.step == 0
            else -> false
        }

        fun selected(c: Command): Boolean {
            val from = c.from ?: return true
            val to = c.to ?: return at(from)
            if (c.active) {
                val ends = when (to.kind) {
                    'n' -> line >= to.line
                    '+', '~' -> line >= c.last
                    else -> at(to)
                }
                if (ends) c.active = false
                return to.kind != 'n' || line <= to.line || at(from)
            }
            if (!at(from)) return false
            c.last = when (to.kind) {
                '+' -> line + to.line
                '~' -> if (to.line <= 0) line else (line + to.line - 1) / to.line * to.line
                'n' -> to.line
                else -> Int.MAX_VALUE
            }
            c.active = c.last > line && !(to.kind == '$' && ahead == null)
            return true
        }

        suspend fun finish() {
            if (!quiet) put(space)
            flush()
        }

        suspend fun flush() {
            if (after.isNotEmpty()) write(after.toString())
            after.clear()
            if (out.isNotEmpty()) emit(out.toString())
            out.clear()
        }

        suspend fun run(): Int {
            ahead = input()
            var again = false
            while (again || ahead != null) {
                if (!again) space = advance()
                again = false
                substituted = false
                var pc = 0
                var kept = true
                while (pc < commands.size) {
                    val c = commands[pc++]
                    if (selected(c) == c.negated) {
                        if (c.name == '{') pc = c.target
                        continue
                    }
                    when (c.name) {
                        'p' -> put(space)
                        'P' -> put(space.substringBefore('\n'))
                        '=' -> write("$line\n")
                        'h' -> hold = space
                        'H' -> hold = hold + "\n" + space
                        'g' -> space = hold
                        'G' -> space = space + "\n" + hold
                        'x' -> {
                            val was = hold
                            hold = space
                            space = was
                        }
                        'z' -> space = ""
                        'a' -> after.append(c.text)
                        'i' -> write(c.text)
                        'c' -> {
                            if (c.to == null || c.negated || !c.active) write(c.text)
                            kept = false
                        }
                        'd' -> kept = false
                        'D' -> {
                            val end = space.indexOf('\n')
                            kept = false
                            if (end >= 0) {
                                space = space.substring(end + 1)
                                again = true
                            }
                        }
                        'n' -> {
                            if (ahead == null) {
                                finish()
                                return 0
                            }
                            finish()
                            space = advance()
                        }
                        'N' -> {
                            if (ahead == null) {
                                finish()
                                return 0
                            }
                            flush()
                            space = space + "\n" + advance()
                        }
                        'q' -> {
                            finish()
                            return c.nth
                        }
                        'Q' -> {
                            flush()
                            return c.nth
                        }
                        's' -> substitute(c)
                        'y' -> {
                            val half = c.text.length / 2
                            val b = StringBuilder()
                            for (x in space) {
                                val k = c.text.indexOf(x)
                                b.append(if (k in 0 until half) c.text[k + half] else x)
                            }
                            space = b.toString()
                        }
                        'b' -> pc = if (c.target < 0) commands.size else c.target
                        't' -> if (substituted) {
                            substituted = false
                            pc = if (c.target < 0) commands.size else c.target
                        }
                        'T' -> if (substituted) substituted = false else pc = if (c.target < 0) commands.size else c.target
                        else -> {}
                    }
                    if (!kept) break
                }
                if (kept) finish() else flush()
            }
            return 0
        }

        fun substitute(c: Command) {
            val b = StringBuilder()
            var from = 0
            var copied = 0
            var last = -1
            var n = 0
            var done = false
            while (from <= space.length) {
                val m = found(c.regex, from) ?: break
                val empty = m[0] == m[1]
                b.append(space.substring(copied, m[0]))
                copied = m[1]
                if (!(empty && m[0] == last)) { // nothing is not found again where a match has just ended
                    n++
                    if (n >= c.nth) {
                        replacement(c.text, m, b)
                        done = true
                        if (!c.global) break
                    } else b.append(space.substring(m[0], m[1]))
                }
                last = m[1]
                from = m[1]
                if (empty) {
                    if (from < space.length) b.append(space[from])
                    from++
                    copied = from
                }
            }
            if (!done) return
            if (copied < space.length) b.append(space.substring(copied))
            space = b.toString()
            substituted = true
            if (c.print) put(space)
        }

        fun replacement(r: String, m: IntArray, b: StringBuilder) {
            var case = 'E'
            var next = 'E'
            fun add(text: String) {
                for (x in text) {
                    val how = if (next != 'E') next else case
                    next = 'E'
                    b.append(if (how == 'U' || how == 'u') x.uppercaseChar() else if (how == 'L' || how == 'l') x.lowercaseChar() else x)
                }
            }
            var k = 0
            while (k < r.length) {
                val c = r[k++]
                if (c == '&') add(space.substring(m[0], m[1]))
                else if (c != '\\' || k >= r.length) add(c.toString())
                else {
                    val e = r[k++]
                    val g = e.code - 48
                    if (g in 0..9) {
                        if (2 * g < m.size && m[2 * g] >= 0) add(space.substring(m[2 * g], m[2 * g + 1]))
                    } else when (e) {
                        'n' -> add("\n")
                        't' -> add("\t")
                        'U', 'L', 'E' -> {
                            case = e
                            next = 'E'
                        }
                        'u', 'l' -> next = e
                        else -> add(e.toString())
                    }
                }
            }
        }
    }
}
