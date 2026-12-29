package borg.trikeshed.host

/**
 * A shell's pattern: `*` any text, `?` a character, `[a-z]` and `[!a-z]` one of a set; behind a backslash a character is
 * itself.
 */
internal object ShellPattern {
    private const val SPECIAL = "*?[]\\"

    /** [text] as a pattern of itself. */
    fun literal(text: String): String {
        val out = StringBuilder()
        for (c in text) {
            if (c in SPECIAL) out.append('\\')
            out.append(c)
        }
        return out.toString()
    }

    /** The text that [pattern] is where nothing matches it. */
    fun text(pattern: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < pattern.length) {
            if (pattern[i] == '\\' && i + 1 < pattern.length) i++
            out.append(pattern[i++])
        }
        return out.toString()
    }

    fun isPattern(pattern: String): Boolean {
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '*' || c == '?' || c == '[' && set(pattern, i) != null) return true
            i += if (c == '\\') 2 else 1
        }
        return false
    }

    fun matches(pattern: String, text: String): Boolean {
        var p = 0
        var t = 0
        var star = -1
        var from = 0
        while (true) {
            if (p < pattern.length && pattern[p] == '*') {
                star = ++p
                from = t
                continue
            }
            if (p >= pattern.length && t >= text.length) return true
            val next = if (p < pattern.length && t < text.length) one(pattern, p, text[t]) else -1
            if (next >= 0) {
                p = next
                t++
            } else {
                // the last * takes one more
                if (star < 0 || from >= text.length) return false
                p = star
                t = ++from
            }
        }
    }

    /** Where the pattern goes on when the character at [p] is [c], or -1. */
    private fun one(pattern: String, p: Int, c: Char): Int {
        when (pattern[p]) {
            '?' -> return p + 1
            '\\' -> if (p + 1 < pattern.length) return if (pattern[p + 1] == c) p + 2 else -1
            '[' -> {
                val s = set(pattern, p)
                if (s != null) return if (s.first.has(c)) s.second else -1
            }
            else -> {}
        }
        return if (pattern[p] == c) p + 1 else -1
    }

    /** The set that opens at [p], and where it has closed; null when it does not. */
    private fun set(pattern: String, p: Int): Pair<CharSet, Int>? {
        var i = p + 1
        val negated = i < pattern.length && (pattern[i] == '!' || pattern[i] == '^')
        if (negated) i++
        val ranges = mutableListOf<IntRange>()
        var first = true
        while (i < pattern.length) {
            if (pattern[i] == ']' && !first) return CharSet(ranges, negated) to i + 1
            first = false
            if (pattern.startsWith("[:", i)) {
                val end = pattern.indexOf(":]", i + 2)
                val named = if (end < 0) null else namedClass(pattern.substring(i + 2, end))
                if (named != null) {
                    ranges += named
                    i = end + 2
                    continue
                }
            }
            if (pattern[i] == '\\' && i + 1 < pattern.length) i++
            val low = pattern[i++]
            if (i + 1 < pattern.length && pattern[i] == '-' && pattern[i + 1] != ']') {
                i++
                if (pattern[i] == '\\' && i + 1 < pattern.length) i++
                ranges += low.code..pattern[i++].code
            } else ranges += low.code..low.code
        }
        return null
    }

    /**
     * The words that the braces of [parts] make: `{a,b}` each of its texts, `{1..3}` and `{a..c}` each of the sequence.
     * A brace that is neither stays.
     */
    fun braces(parts: List<ShellPart>): List<List<ShellPart>> {
        if (parts.none { it is ShellPart.Literal && it.pattern && it.text.contains('{') }) return listOf(parts)
        // a character that is not quoted is a part of its own
        val all = mutableListOf<ShellPart>()
        for (p in parts) {
            if (p is ShellPart.Literal && p.pattern) for (c in p.text) all += ShellPart.Literal(c.toString(), true)
            else all += p
        }
        return expand(all)
    }

    private fun bare(p: ShellPart, c: String): Boolean = p is ShellPart.Literal && p.pattern && p.text == c

    private fun expand(parts: List<ShellPart>): List<List<ShellPart>> {
        for (open in 0 until parts.size) {
            if (!bare(parts[open], "{")) continue
            var depth = 0
            var close = -1
            val commas = mutableListOf<Int>()
            for (k in open until parts.size) {
                if (bare(parts[k], "{")) depth++
                else if (bare(parts[k], "}")) {
                    depth--
                    if (depth == 0) {
                        close = k
                        break
                    }
                } else if (depth == 1 && bare(parts[k], ",")) commas += k
            }
            if (close < 0) continue
            val inside = mutableListOf<List<ShellPart>>()
            if (commas.isEmpty()) {
                val sequence = sequence(parts.subList(open + 1, close)) ?: continue
                for (s in sequence) inside += listOf(ShellPart.Literal(s))
            } else {
                var from = open + 1
                commas += close
                for (k in commas) {
                    inside += expand(parts.subList(from, k))
                    from = k + 1
                }
            }
            val before = parts.subList(0, open)
            val after = expand(parts.subList(close + 1, parts.size))
            val out = mutableListOf<List<ShellPart>>()
            for (x in inside) for (y in after) {
                val word = mutableListOf<ShellPart>()
                word += before
                word += x
                word += y
                out += word
            }
            return out
        }
        return listOf(parts)
    }

    private fun sequence(parts: List<ShellPart>): List<String>? {
        val text = StringBuilder()
        for (p in parts) if (p is ShellPart.Literal) text.append(p.text) else return null
        val ends = text.toString().split("..")
        if (ends.size != 2 && ends.size != 3) return null
        val by = if (ends.size == 3) ends[2].toIntOrNull() ?: return null else 1
        val step = if (by == 0) 1 else if (by < 0) -by else by
        val numbers = ends[0].toIntOrNull() != null && ends[1].toIntOrNull() != null
        val letters = ends[0].length == 1 && ends[1].length == 1 && ends[0][0].isLetter() && ends[1][0].isLetter()
        if (!numbers && !letters) return null
        val from = if (numbers) ends[0].toInt() else ends[0][0].code
        val to = if (numbers) ends[1].toInt() else ends[1][0].code
        val wide = numbers && (padded(ends[0]) || padded(ends[1]))
        val width = maxOf(ends[0].length, ends[1].length)
        val out = mutableListOf<String>()
        var n = from.toLong()
        while (if (from <= to) n <= to else n >= to) {
            out += if (letters) n.toInt().toChar().toString()
            else if (!wide) n.toString()
            else if (n < 0) "-" + (-n).toString().padStart(width - 1, '0')
            else n.toString().padStart(width, '0')
            n += if (from <= to) step else -step
        }
        return out
    }

    private fun padded(number: String): Boolean {
        val digits = number.removePrefix("-")
        return digits.length > 1 && digits[0] == '0'
    }
}
