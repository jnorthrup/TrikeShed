@file:Suppress("unused")

package borg.trikeshed.lib

import borg.trikeshed.collections.SeriesBuffer

/**
 * Centralized Series<Char> helpers backed by CharSeries.
 * Moved out of Yaml.kt to avoid duplicate inline implementations and reduce GC churn.
 */

fun Series<Char>.slice(start: Int, endExclusive: Int = Int.MAX_VALUE): Series<Char> {
    val end = endExclusive.coerceAtMost(size)
    return if (end <= start) "".toSeries() else this[start until end]
}

fun Series<Char>.isEmpty(): Boolean = size == 0

fun Series<Char>.trim(): Series<Char> = CharSeries(this).trim.slice

fun Series<Char>.trimStart(): Series<Char> = CharSeries(this).apply {
    while (hasRemaining && this[pos].isWhitespace()) pos++
}.slice

fun Series<Char>.trimEnd(): Series<Char> = CharSeries(this).rtrim.slice

fun Series<Char>.drop(count: Int): Series<Char> = slice(count.coerceAtMost(size), size)

fun Series<Char>.startsWith(prefix: CharSequence): Boolean =
    size >= prefix.length && prefix.indices.all { index -> this[index] == prefix[index] }

fun Series<Char>.endsWith(suffix: CharSequence): Boolean =
    size >= suffix.length && suffix.indices.all { index -> this[size - suffix.length + index] == suffix[index] }

fun Series<Char>.leadingWhitespace(): Int {
    for (index in 0 until size) if (!this[index].isWhitespace()) return index
    return size
}

fun Series<Char>.matches(literal: CharSequence): Boolean =
    size == literal.length && literal.indices.all { index -> this[index] == literal[index] }

/** A char text: the Series<Char> the text formats read. */
typealias Chars = Series<Char>

/** A line of a text: [from, to) without its newline. */
typealias LineSpan = Twin<Int>

/** The lines of the text, in order, as spans of it, drained from a SeriesBuffer. */
fun Chars.lines(): Series<LineSpan> {
    val out = SeriesBuffer<LineSpan>()
    var at = 0
    while (at < size) {
        var end = at
        while (end < size && this[end] != '\n') end++
        out.append(at j end)
        at = end + 1
    }
    return out.drain()
}

fun Series<Char>.isQuoted(quote: Char): Boolean =
    size >= 2 && this[0] == quote && this[size - 1] == quote

fun Series<Char>.toIntOrNull(): Int? {
    if (size == 0) return null
    var idx = 0
    var sign = 1
    if (this[0] == '+' || this[0] == '-') {
        if (this[0] == '-') sign = -1
        idx++
        if (idx >= size) return null
    }
    var res = 0L
    while (idx < size) {
        val c = this[idx]
        if (c < '0' || c > '9') return null
        res = res * 10 + (c - '0')
        if (res > Int.MAX_VALUE.toLong() + if (sign < 0) 1L else 0L) return null
        idx++
    }
    return (res * sign).toInt()
}

/** [parseLong] that answers null where it throws: an optional sign and digits, a value that fits, Long.MIN_VALUE included. */
fun Series<Char>.toLongOrNull(): Long? {
    var idx = 0
    var negative = false
    if (size > 0) when (this[0]) {
        '-' -> { negative = true; idx++ }
        '+' -> idx++
    }
    if (idx == size) return null
    // accumulate toward the sign, so that Long.MIN_VALUE has no positive twin to overflow
    val limit = if (negative) Long.MIN_VALUE else -Long.MAX_VALUE
    var res = 0L
    while (idx < size) {
        val digit = this[idx] - '0'
        if (digit < 0 || digit > 9) return null
        if (res < limit / 10) return null
        res *= 10
        if (res < limit + digit) return null
        res -= digit
        idx++
    }
    return if (negative) res else -res
}

/**
 * [parseDouble] that answers null where it throws, and keeps the sign of a negative zero as [String.toDoubleOrNull] does: an optional
 * sign, digits with at most one point and at least one digit, and an optional exponent with its own optional sign and at least one
 * digit. The text is checked here and read by [parseDouble], which rounds correctly.
 */
fun Series<Char>.toDoubleOrNull(): Double? {
    val n = size
    var idx = 0
    if (idx < n && (this[idx] == '+' || this[idx] == '-')) idx++
    var digits = 0
    while (idx < n && this[idx] in '0'..'9') { idx++; digits++ }
    if (idx < n && this[idx] == '.') {
        idx++
        while (idx < n && this[idx] in '0'..'9') { idx++; digits++ }
    }
    if (digits == 0) return null
    if (idx < n && (this[idx] == 'e' || this[idx] == 'E')) {
        idx++
        if (idx < n && (this[idx] == '+' || this[idx] == '-')) idx++
        val exponentStart = idx
        while (idx < n && this[idx] in '0'..'9') idx++
        if (idx == exponentStart) return null
    }
    if (idx != n) return null
    val value = parseDouble()
    return if (value == 0.0 && this[0] == '-') -0.0 else value
}
