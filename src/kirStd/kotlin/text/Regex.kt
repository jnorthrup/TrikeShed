// TrikeShed's own regular expressions: a backtracking matcher over a parsed pattern, written here (no java.util.regex).
// The dialect is Java's Kotlin's Regex wraps for the constructs the shell meets: literals, ., ^ $, [..] classes with
// ranges and negation, \d \w \s and their negations, escapes, ( ) groups with $1 in a replacement, (?: ) groups, and
// the greedy quantifiers * + ? {n} {n,} {n,m}.  A malformed pattern is an IllegalArgumentException, as Kotlin's is.
package kotlin.text

class Regex(pattern: String) {
    val pattern: String = pattern
    private val root: Node = RxParser(pattern).parse()

    fun containsMatchIn(input: CharSequence): Boolean = findIn(input, 0) != null
    fun matches(input: CharSequence): Boolean { val m = matchAt(input, 0) ?: return false; return m.first == input.length }
    fun matchEntire(input: CharSequence): MatchGroup? { val m = matchAt(input, 0) ?: return null; return if (m.first == input.length) matchOf(input, m.second, m.first) else null }
    fun find(input: CharSequence): MatchGroup? { val m = findIn(input, 0) ?: return null; return matchOf(input, m.first, m.second) }
    fun find(input: CharSequence, startIndex: Int): MatchGroup? { val m = findIn(input, startIndex) ?: return null; return matchOf(input, m.first, m.second) }
    fun findAll(input: CharSequence): List<MatchGroup> {
        val out = KList<MatchGroup>()
        var from = 0
        while (from <= input.length) {
            val m = findIn(input, from) ?: break
            val start = m.first; val end = m.second
            out.add(matchOf(input, start, end))
            if (end == start) from = end + 1 else from = end
        }
        return out
    }
    /** Whether the pattern is found in [input] at [at], with its bounds; null otherwise. */
    private fun matchAt(input: CharSequence, at: Int): Join2? {
        val groups = IntArray(root.groups * 2 + 2) { -1 }
        var best: Int = -1
        val ok = matchNode(root, input, at, groups) { end, g ->
            best = end
            true
        }
        if (!ok || best < 0) return null
        return Join2(at, best)
    }
    private fun findIn(input: CharSequence, from: Int): Join2? {
        var i = if (from < 0) 0 else from
        while (i <= input.length) {
            val m = matchAt(input, i)
            if (m != null) return m
            i = i + 1
        }
        return null
    }
    private fun matchOf(input: CharSequence, start: Int, end: Int): MatchGroup {
        val groups = KList<MatchGroup?>(1)
        groups.add(MatchGroup(this, input, start, end, KList<IntRange>() ))
        return groups[0]!!
    }
    fun replace(input: CharSequence, replacement: String): String = replaceAll(input, replacement, true)
    fun replaceFirst(input: CharSequence, replacement: String): String = replaceAll(input, replacement, false)
    private fun replaceAll(input: CharSequence, replacement: String, all: Boolean): String {
        val b = StringBuilder()
        var from = 0
        while (from <= input.length) {
            val m = findIn(input, from) ?: break
            val start = m.first; val end = m.second
            var i = from
            while (i < start) { b.append(input[i]); i = i + 1 }
            val groups = IntArray(root.groups * 2 + 2) { -1 }
            matchNode(root, input, start, groups) { e, gg -> e == end }
            expand(replacement, input, start, end, groups, b)
            if (!all) { from = end; break }
            if (end == start) {
                if (end < input.length) { b.append(input[end]); from = end + 1 } else { from = end + 1; break }
            } else from = end
        }
        var i = from
        while (i < input.length) { b.append(input[i]); i = i + 1 }
        return b.toString()
    }
    private fun expand(replacement: String, input: CharSequence, start: Int, end: Int, groups: IntArray, b: StringBuilder) {
        var i = 0
        while (i < replacement.length) {
            val c = replacement[i]
            if (c == '\\' && i + 1 < replacement.length) { b.append(replacement[i + 1]); i = i + 2 }
            else if (c == '$' && i + 1 < replacement.length) {
                val n = replacement[i + 1]
                if (n == '$') { b.append('$'); i = i + 2 }
                else if (n >= '0' && n <= '9') {
                    val k = n.code - 48
                    if (k == 0) { var j = start; while (j < end) { b.append(input[j]); j = j + 1 } }
                    else if (k <= root.groups && groups[2 * k] >= 0) { var j = groups[2 * k]; while (j < groups[2 * k + 1]) { b.append(input[j]); j = j + 1 } }
                    i = i + 2
                } else { b.append(c); i = i + 1 }
            } else { b.append(c); i = i + 1 }
        }
    }
}

class Join2(val first: Int, val second: Int)

class MatchGroup(val match: Regex, val input: CharSequence, val start: Int, val end: Int, val groups: List<IntRange>) {
    val range: IntRange get() = start..(end - 1)
    val value: String get() = sliceOf(input, start, end)
    fun groupValues(): List<String> = KList<String>().also { l -> l.add(value) }
}

private sealed class Node { var groups: Int = 1; fun count(n: Int): Node { groups = n; return this } }
private class Lit(val c: Char) : Node()
private class AnyChar : Node()
private class Anch(val begin: Boolean) : Node()
private class ClassNode(val ranges: List<IntRange>, val negated: Boolean) : Node()
private class SeqN(val parts: List<Node>) : Node()
private class AltN(val branches: List<Node>) : Node()
private class Star(val inner: Node, val min: Int, val max: Int) : Node()
private class GroupN(val inner: Node, val number: Int) : Node()

private fun applyGroups(node: Node, total: Int) { node.groups = total }

private fun matchNode(node: Node, s: CharSequence, pos: Int, g: IntArray, out: (Int, IntArray) -> Boolean): Boolean {
    when (node) {
        is Lit -> {
            if (pos < s.length && s[pos] == node.c) return out(pos + 1, g)
            return false
        }
        is AnyChar -> { if (pos < s.length && s[pos] != '\n') return out(pos + 1, g); return false }
        is Anch -> { if (node.begin) { if (pos == 0) return out(pos, g) } else { if (pos == s.length || s[pos] == '\n') return out(pos, g) }; return false }
        is ClassNode -> {
            if (pos >= s.length) return false
            val c = s[pos].code
            var inside = false
            for (r in node.ranges) if (c >= r.first && c <= r.last) { inside = true; break }
            if (node.negated) inside = !inside
            if (inside) return out(pos + 1, g)
            return false
        }
        is SeqN -> return seqMatch(node.parts, 0, s, pos, g, out)
        is AltN -> {
            for (b in node.branches) if (matchNode(b, s, pos, g, out)) return true
            return false
        }
        is Star -> return starMatch(node, 0, s, pos, g, out)
        is GroupN -> {
            val k = node.number
            val old0 = g[2 * k]; val old1 = g[2 * k + 1]
            g[2 * k] = pos
            val ok = matchNode(node.inner, s, pos, g) { end, gg ->
                gg[2 * k + 1] = end
                if (out(end, gg)) true else { gg[2 * k] = old0; gg[2 * k + 1] = old1; false }
            }
            if (!ok) { g[2 * k] = old0; g[2 * k + 1] = old1 }
            return ok
        }
    }
    return false
}
private fun seqMatch(parts: List<Node>, i: Int, s: CharSequence, pos: Int, g: IntArray, out: (Int, IntArray) -> Boolean): Boolean {
    if (i >= parts.size) return out(pos, g)
    return matchNode(parts[i], s, pos, g) { p2, gg -> seqMatch(parts, i + 1, s, p2, gg, out) }
}
private fun starMatch(node: Star, done: Int, s: CharSequence, pos: Int, g: IntArray, out: (Int, IntArray) -> Boolean): Boolean {
    // greedy: one more first, then stop; an iteration that consumed nothing stops the loop
    fun again(p: Int, gg: IntArray, count: Int): Boolean {
        if (node.max >= 0 && count >= node.max) return if (count >= node.min) out(p, gg) else false
        val tried = matchNode(node.inner, s, p, gg) { p2, g2 -> if (p2 == p && count >= node.min) out(p2, g2) else again(p2, g2, count + 1) }
        if (tried) return true
        return if (count >= node.min) out(p, gg) else false
    }
    return again(pos, g, 0)
}

private class RxParser(val p: String) {
    var i = 0
    var groups = 1
    fun parse(): Node {
        val n = alt()
        if (i < p.length) throw IllegalArgumentException("unmatched ) at $i")
        locate(n)
        return n
    }
    private fun locate(n: Node) { n.groups = groups; when (n) { is SeqN -> for (x in n.parts) locate(x); is AltN -> for (x in n.branches) locate(x); is Star -> locate(n.inner); is GroupN -> locate(n.inner); else -> {} } }
    fun alt(): Node {
        val branches = KList<Node>()
        branches.add(concat())
        while (i < p.length && p[i] == '|') { i = i + 1; branches.add(concat()) }
        if (branches.size == 1) return branches[0]
        return AltN(branches)
    }
    fun concat(): Node {
        val parts = KList<Node>()
        while (i < p.length && p[i] != '|' && p[i] != ')') parts.add(quantified())
        if (parts.size == 1) return parts[0]
        return SeqN(parts)
    }
    fun quantified(): Node {
        var n = atom()
        while (i < p.length) {
            val c = p[i]
            if (c == '*') { i = i + 1; n = Star(n, 0, -1) }
            else if (c == '+') { i = i + 1; n = Star(n, 1, -1) }
            else if (c == '?') { i = i + 1; n = Star(n, 0, 1) }
            else if (c == '{') {
                val save = i
                i = i + 1
                val lo = number()
                if (lo < 0) { i = save; break }
                var hi = lo
                if (i < p.length && p[i] == ',') { i = i + 1; hi = number(); if (hi < 0) hi = -1 }
                if (i >= p.length || p[i] != '}') throw IllegalArgumentException("bad {} at $save")
                i = i + 1
                n = Star(n, lo, hi)
            }
            else break
        }
        return n
    }
    fun number(): Int { var n = 0; var any = false; while (i < p.length && p[i] >= '0' && p[i] <= '9') { n = n * 10 + (p[i].code - 48); i = i + 1; any = true }; return if (any) n else -1 }
    fun atom(): Node {
        if (i >= p.length) throw IllegalArgumentException("pattern ends early")
        val c = p[i]
        i = i + 1
        return when (c) {
            '.' -> AnyChar()
            '^' -> Anch(true)
            '$' -> Anch(false)
            '(' -> {
                var capture = true
                if (i + 1 < p.length && p[i] == '?' && p[i + 1] == ':') { i = i + 2; capture = false }
                val k = if (capture) groups++ else -1
                val inner = alt()
                if (i >= p.length || p[i] != ')') throw IllegalArgumentException("unclosed ( at $i")
                i = i + 1
                if (capture) GroupN(inner, k) else inner
            }
            '[' -> charClass()
            '\\' -> escape()
            '*', '+', '?' -> throw IllegalArgumentException("nothing to repeat")
            else -> Lit(c)
        }
    }
    fun escape(): Node {
        if (i >= p.length) throw IllegalArgumentException("a trailing backslash")
        val c = p[i]; i = i + 1
        return when (c) {
            'd' -> ClassNode(KList<IntRange>().also { it.add(48..57) }, false)
            'w' -> { val l = KList<IntRange>(); l.add(48..57); l.add(65..90); l.add(97..122); l.add(95..95); ClassNode(l, false) }
            's' -> { val l = KList<IntRange>(); l.add(9..10); l.add(12..13); l.add(32..32); ClassNode(l, false) }
            'D' -> ClassNode(KList<IntRange>().also { it.add(48..57) }, true)
            'W' -> { val l = KList<IntRange>(); l.add(48..57); l.add(65..90); l.add(97..122); l.add(95..95); ClassNode(l, true) }
            'S' -> { val l = KList<IntRange>(); l.add(9..10); l.add(12..13); l.add(32..32); ClassNode(l, true) }
            'n' -> Lit('\n')
            't' -> Lit('\t')
            'r' -> Lit('\r')
            else -> Lit(c)
        }
    }
    fun charClass(): Node {
        var negated = false
        if (i < p.length && p[i] == '^') { negated = true; i = i + 1 }
        val ranges = KList<IntRange>()
        var first = true
        while (i < p.length && (p[i] != ']' || first)) {
            first = false
            val c = if (p[i] == '\\' && i + 1 < p.length) { val e = escapeClassChar(); e } else { val x = p[i]; i = i + 1; x.code }
            if (i + 1 < p.length && p[i] == '-' && p[i + 1] != ']') {
                i = i + 1
                val hi = if (p[i] == '\\' && i + 1 < p.length) escapeClassChar() else { val x = p[i]; i = i + 1; x.code }
                ranges.add(c..hi)
            } else ranges.add(c..c)
        }
        if (i >= p.length || p[i] != ']') throw IllegalArgumentException("unclosed [ at $i")
        i = i + 1
        return ClassNode(ranges, negated)
    }
    fun escapeClassChar(): Int { i = i + 1; if (i >= p.length) throw IllegalArgumentException("trailing backslash"); val c = p[i]; i = i + 1; return when (c) { 'n' -> 10; 't' -> 9; 'r' -> 13; else -> c.code } }
}
