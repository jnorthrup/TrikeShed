package borg.trikeshed.host

/**
 * A POSIX regular expression, basic (`G`), extended (`E`) or a fixed string (`F`), with GNU's `\| \+ \?` in a basic one
 * and `\w \W \s \S \b \B \< \>` in both. What is found is the leftmost match, and of those that begin there the longest.
 * With [escapes], as sed has them, `\n` and `\t` are the characters they name. A text that is none is an
 * IllegalArgumentException.
 *
 * The expression is a program, searched depth first: a state (an instruction at a position) is tried once, so a search
 * costs at most the program's length times the text's. Only a back-reference, whose state is what its group holds, is
 * tried again.
 */
internal class PosixRegex(
    private val text: String,
    private val kind: Char,
    private val ignoreCase: Boolean = false,
    private val escapes: Boolean = false,
) {
    var groups: Int = 0
        private set
    private var at = 0
    private var refers = false
    private val code = mutableListOf<Int>()
    private val left = mutableListOf<Int>()
    private val right = mutableListOf<Int>()
    private val sets = mutableListOf<CharSet>()
    private var loops = 0

    init {
        val whole = if (kind == 'F') Rx.Seq(text.map { one(it) }) else alternatives(0)
        if (at < text.length && kind != 'F') bad("Unmatched ) or \\)")
        emit(whole)
        add(MATCH, 0, 0)
    }

    private fun bad(why: String): Nothing = throw IllegalArgumentException(why)

    private fun one(c: Char): Rx = Rx.Chars(CharSet(listOf(c.code..c.code), false))

    private fun named(name: String, negated: Boolean): Rx = Rx.Chars(CharSet(requireNotNull(namedClass(name)), negated))

    /** Whether an operator stands here: bare in an extended expression, behind a backslash in a basic one. */
    private fun operator(c: Char): Boolean =
        if (kind == 'E') at < text.length && text[at] == c
        else at + 1 < text.length && text[at] == '\\' && text[at + 1] == c

    private val width: Int get() = if (kind == 'E') 1 else 2

    private fun alternatives(depth: Int): Rx {
        val all = mutableListOf(sequence(depth))
        while (operator('|')) {
            at += width
            all += sequence(depth)
        }
        return if (all.size == 1) all[0] else Rx.Alt(all)
    }

    private fun sequence(depth: Int): Rx {
        val all = mutableListOf<Rx>()
        val start = at
        var first = true // nothing yet that a * could repeat
        while (at < text.length && !operator('|') && !(operator(')') && (depth > 0 || kind == 'E'))) {
            val c = text[at]
            var atom: Rx
            if (operator('(')) {
                at += width
                groups++
                val number = groups
                val inner = alternatives(depth + 1)
                if (!operator(')')) bad("Unmatched ( or \\(")
                at += width
                atom = Rx.Group(inner, number)
            } else if (operator(')')) bad("Unmatched ) or \\)")
            else if (c == '^' && (kind == 'E' || at == start)) {
                at++
                all += Rx.Assert(BEGIN)
                continue
            } else if (c == '$' && (kind == 'E' || at + 1 == text.length || ahead('|') || ahead(')'))) {
                at++
                atom = Rx.Assert(END)
            } else if (c == '*' && first) {
                if (kind == 'E') bad("Nothing before *")
                at++
                atom = one('*')
            } else if (kind == 'E' && (c == '+' || c == '?') && first) bad("Nothing before $c")
            else atom = atom()
            first = false
            while (true) {
                val before = at
                val times = repetition() ?: break
                if (times.size == 0) {
                    at = before
                    break
                }
                atom = Rx.Repeat(atom, times[0], times[1])
            }
            all += atom
        }
        return if (all.size == 1) all[0] else Rx.Seq(all)
    }

    private fun ahead(c: Char): Boolean {
        at++
        val is1 = operator(c)
        at--
        return is1
    }

    /** The least and most of the repetition here (-1: no most), empty when a brace is only a brace, null when there is none. */
    private fun repetition(): IntArray? {
        if (at < text.length && text[at] == '*') {
            at++
            return intArrayOf(0, -1)
        }
        if (operator('+')) {
            at += width
            return intArrayOf(1, -1)
        }
        if (operator('?')) {
            at += width
            return intArrayOf(0, 1)
        }
        if (!operator('{')) return null
        at += width
        var least = number()
        var most = least
        if (at < text.length && text[at] == ',') {
            at++
            most = number()
            if (least < 0) least = 0
        }
        if (least < 0 || !operator('}')) {
            if (kind == 'E') return IntArray(0)
            bad("Invalid content of \\{\\}")
        }
        at += width
        if (most in 0 until least || least > 1000 || most > 1000) bad("Invalid content of \\{\\}")
        return intArrayOf(least, most)
    }

    private fun number(): Int {
        var n = -1
        while (at < text.length && text[at].isDigit() && n < 100_000) {
            n = (if (n < 0) 0 else n) * 10 + (text[at].code - 48)
            at++
        }
        return n
    }

    private fun atom(): Rx {
        val c = text[at++]
        if (c == '.') return Rx.Chars(CharSet(emptyList(), true))
        if (c == '[') return bracket()
        if (c != '\\') return one(c)
        if (at >= text.length) bad("Trailing backslash")
        val e = text[at++]
        return when (e) {
            'w' -> named("word", false)
            'W' -> named("word", true)
            's' -> named("space", false)
            'S' -> named("space", true)
            'b' -> Rx.Assert(EDGE)
            'B' -> Rx.Assert(INSIDE)
            '<' -> Rx.Assert(WORD_BEGIN)
            '>' -> Rx.Assert(WORD_END)
            '`' -> Rx.Assert(BEGIN)
            '\'' -> Rx.Assert(END)
            else -> if (e >= '1' && e <= '9') {
                val n = e.code - 48
                if (n > groups) bad("Invalid back reference")
                refers = true
                Rx.Back(n)
            } else one(if (escapes && e == 'n') '\n' else if (escapes && e == 't') '\t' else e)
        }
    }

    private fun bracket(): Rx {
        val ranges = mutableListOf<IntRange>()
        val negated = at < text.length && text[at] == '^'
        if (negated) at++
        var first = true
        while (true) {
            if (at >= text.length) bad("Unmatched [, [^, [:, [., or [=")
            if (text[at] == ']' && !first) break
            first = false
            if (text.startsWith("[:", at)) {
                val end = text.indexOf(":]", at + 2)
                if (end < 0) bad("Unmatched [, [^, [:, [., or [=")
                ranges += namedClass(text.substring(at + 2, end)) ?: bad("Invalid character class name")
                at = end + 2
                continue
            }
            val low = element()
            if (at + 1 < text.length && text[at] == '-' && text[at + 1] != ']') {
                at++
                val high = element()
                if (high < low) bad("Invalid range end")
                ranges += low.code..high.code
            } else ranges += low.code..low.code
        }
        at++
        return Rx.Chars(CharSet(ranges, negated))
    }

    private fun element(): Char {
        if (at + 4 < text.length && text[at] == '[' && (text[at + 1] == '.' || text[at + 1] == '=') &&
            text[at + 3] == text[at + 1] && text[at + 4] == ']'
        ) {
            at += 5
            return text[at - 3]
        }
        if (escapes && text[at] == '\\' && at + 1 < text.length && (text[at + 1] == 'n' || text[at + 1] == 't')) {
            at += 2
            return if (text[at - 1] == 'n') '\n' else '\t'
        }
        return text[at++]
    }

    private fun add(op: Int, a: Int, b: Int): Int {
        if (code.size > 20_000) bad("Regular expression too big")
        code += op
        left += a
        right += b
        return code.size - 1
    }

    private fun emit(n: Rx) {
        when (n) {
            is Rx.Chars -> {
                sets += n.set
                add(CHAR, sets.size - 1, 0)
            }
            is Rx.Assert -> add(ASSERT, n.what, 0)
            is Rx.Back -> add(BACK, n.number, 0)
            is Rx.Seq -> for (x in n.parts) emit(x)
            is Rx.Group -> {
                add(SAVE, 2 * n.number, 0)
                emit(n.inner)
                add(SAVE, 2 * n.number + 1, 0)
            }
            is Rx.Alt -> {
                val ends = mutableListOf<Int>()
                for ((k, x) in n.branches.withIndex()) {
                    if (k == n.branches.size - 1) emit(x) else {
                        val split = add(SPLIT, code.size + 1, 0)
                        emit(x)
                        ends += add(JUMP, 0, 0)
                        right[split] = code.size
                    }
                }
                for (e in ends) left[e] = code.size
            }
            is Rx.Repeat -> {
                for (k in 0 until n.least) emit(n.inner)
                if (n.most < 0) {
                    val split = add(SPLIT, code.size + 1, 0)
                    val loop = loops++
                    add(ENTER, loop, 0)
                    emit(n.inner)
                    add(LEAVE, loop, 0)
                    add(JUMP, split, 0)
                    right[split] = code.size
                } else {
                    val splits = mutableListOf<Int>()
                    for (k in n.least until n.most) {
                        splits += add(SPLIT, code.size + 1, 0)
                        emit(n.inner)
                    }
                    for (s in splits) right[s] = code.size
                }
            }
        }
    }

    /**
     * The first match at or after [from]: where it and each group begin and end, -1 for a group that took no part. With
     * [word] no letter, digit or underscore stands beside it; with [line] it is all of [s].
     */
    fun find(s: String, from: Int = 0, word: Boolean = false, line: Boolean = false): IntArray? {
        val search = Search(s, word, line)
        for (start in from..(if (line) from else s.length)) {
            if (word && !line && start > 0 && isWord(s[start - 1])) continue
            val m = search.run(start)
            if (m != null) return m
        }
        return null
    }

    private inner class Search(val s: String, val word: Boolean, val line: Boolean) {
        val seen = BooleanArray(if (refers) 0 else code.size * (s.length + 1))
        val registers = IntArray(2 * groups + 2 + loops)
        var stack = IntArray(64)
        var top = 0

        fun push(what: Int, value: Int) {
            if (top + 2 > stack.size) {
                val more = IntArray(stack.size * 2)
                for (k in 0 until top) more[k] = stack[k]
                stack = more
            }
            stack[top] = what
            stack[top + 1] = value
            top += 2
        }

        /** A register written, and on the stack what it held, for the state that is tried after this one. */
        fun set(register: Int, value: Int) {
            push(-1 - register, registers[register])
            registers[register] = value
        }

        fun ends(pos: Int): Boolean = if (line) pos == s.length else !word || pos == s.length || !isWord(s[pos])

        fun run(start: Int): IntArray? {
            var best: IntArray? = null
            for (k in 0 until registers.size) registers[k] = -1
            top = 0
            push(0, start)
            while (top > 0) {
                top -= 2
                var pc = stack[top]
                var pos = stack[top + 1]
                if (pc < 0) {
                    registers[-1 - pc] = pos
                    continue
                }
                while (true) {
                    if (!refers) {
                        val state = pc * (s.length + 1) + pos
                        if (seen[state]) break
                        seen[state] = true
                    }
                    val a = left[pc]
                    when (code[pc]) {
                        CHAR -> {
                            if (pos >= s.length || !sets[a].has(s[pos], ignoreCase)) break
                            pos++
                            pc++
                        }
                        SPLIT -> {
                            push(right[pc], pos)
                            pc = a
                        }
                        JUMP -> pc = a
                        SAVE -> {
                            set(a, pos)
                            pc++
                        }
                        ENTER -> {
                            if (refers) set(2 * groups + 2 + a, pos)
                            pc++
                        }
                        LEAVE -> {
                            if (refers && registers[2 * groups + 2 + a] == pos) break
                            pc++
                        }
                        ASSERT -> {
                            if (!holds(a, pos)) break
                            pc++
                        }
                        BACK -> {
                            val from = registers[2 * a]
                            val to = registers[2 * a + 1]
                            if (from < 0 || to < 0 || !same(from, to, pos)) break
                            pos += to - from
                            pc++
                        }
                        else -> {
                            if (ends(pos) && (best == null || pos > best[1])) {
                                best = IntArray(2 * groups + 2)
                                for (k in 2 until best.size) best[k] = registers[k]
                                best[0] = start
                                best[1] = pos
                                if (pos == s.length) return best
                            }
                            break
                        }
                    }
                }
            }
            return best
        }

        fun same(from: Int, to: Int, pos: Int): Boolean {
            if (pos + to - from > s.length) return false
            for (k in 0 until to - from) {
                val x = s[from + k]
                val y = s[pos + k]
                if (x != y && !(ignoreCase && x.lowercaseChar() == y.lowercaseChar())) return false
            }
            return true
        }

        fun holds(what: Int, pos: Int): Boolean {
            if (what == BEGIN) return pos == 0
            if (what == END) return pos == s.length
            val before = pos > 0 && isWord(s[pos - 1])
            val after = pos < s.length && isWord(s[pos])
            return when (what) {
                EDGE -> before != after
                INSIDE -> before == after
                WORD_BEGIN -> !before && after
                else -> before && !after
            }
        }
    }

    private sealed class Rx {
        class Chars(val set: CharSet) : Rx()
        class Assert(val what: Int) : Rx()
        class Back(val number: Int) : Rx()
        class Seq(val parts: List<Rx>) : Rx()
        class Alt(val branches: List<Rx>) : Rx()
        class Group(val inner: Rx, val number: Int) : Rx()
        class Repeat(val inner: Rx, val least: Int, val most: Int) : Rx()
    }
}

private const val MATCH = 0
private const val CHAR = 1
private const val SPLIT = 2
private const val JUMP = 3
private const val SAVE = 4
private const val ASSERT = 5
private const val BACK = 6
private const val ENTER = 7
private const val LEAVE = 8

private const val BEGIN = 0
private const val END = 1
private const val EDGE = 2
private const val INSIDE = 3
private const val WORD_BEGIN = 4
private const val WORD_END = 5

/** The characters of [ranges], or with [negated] all others. */
internal class CharSet(val ranges: List<IntRange>, val negated: Boolean) {
    private fun listed(c: Int): Boolean {
        for (r in ranges) if (c >= r.first && c <= r.last) return true
        return false
    }

    fun has(c: Char, ignoreCase: Boolean = false): Boolean =
        (listed(c.code) || ignoreCase && (listed(c.lowercaseChar().code) || listed(c.uppercaseChar().code))) != negated
}

internal fun isWord(c: Char): Boolean = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_'

/** POSIX's character classes in the C locale, and `word`, which is `\w`; null for another name. */
internal fun namedClass(name: String): List<IntRange>? = when (name) {
    "alpha" -> listOf(65..90, 97..122)
    "digit" -> listOf(48..57)
    "alnum" -> listOf(48..57, 65..90, 97..122)
    "word" -> listOf(48..57, 65..90, 95..95, 97..122)
    "upper" -> listOf(65..90)
    "lower" -> listOf(97..122)
    "space" -> listOf(9..13, 32..32)
    "blank" -> listOf(9..9, 32..32)
    "punct" -> listOf(33..47, 58..64, 91..96, 123..126)
    "print" -> listOf(32..126)
    "graph" -> listOf(33..126)
    "cntrl" -> listOf(0..31, 127..127)
    "xdigit" -> listOf(48..57, 65..70, 97..102)
    else -> null
}
