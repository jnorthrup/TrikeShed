// TrikeShed's own text helpers: the Char and CharSequence calls the shell makes, by the ASCII classes and plain scans.
package kotlin.text

// ── a Char's classes ────────────────────────────────────────────────────────────────────────────────────────────────
fun Char.isWhitespace(): Boolean = this == ' ' || this == '\t' || this == '\n' || this == '\r' || this.code == 0x0B || this.code == 0x0C
fun Char.isDigit(): Boolean = this >= '0' && this <= '9'
fun Char.isLetter(): Boolean = (this >= 'a' && this <= 'z') || (this >= 'A' && this <= 'Z')
fun Char.isLetterOrDigit(): Boolean = isLetter() || isDigit()
fun Char.isUpperCase(): Boolean = this >= 'A' && this <= 'Z'
fun Char.isLowerCase(): Boolean = this >= 'a' && this <= 'z'
fun Char.uppercaseChar(): Char = if (isLowerCase()) (code - 32).toChar() else this
fun Char.lowercaseChar(): Char = if (isUpperCase()) (code + 32).toChar() else this
fun Char.uppercase(): String = uppercaseChar().toString()
fun Char.lowercase(): String = lowercaseChar().toString()

fun CharSequence.isEmpty(): Boolean = length == 0
fun CharSequence.isNotEmpty(): Boolean = length != 0
fun CharSequence.isBlank(): Boolean { for (i in 0 until length) if (!this[i].isWhitespace()) return false; return true }
fun CharSequence.isNotBlank(): Boolean = !isBlank()
fun String?.isNullOrEmpty(): Boolean = this == null || this.length == 0
fun CharSequence?.isNullOrEmpty(): Boolean = this == null || this.length == 0
fun String?.isNullOrBlank(): Boolean = this == null || this.isBlank()
fun String?.orEmpty(): String = if (this == null) "" else this

fun CharSequence.getOrNull(index: Int): Char? = if (index >= 0 && index < length) this[index] else null
fun CharSequence.getOrElse(index: Int, defaultValue: (Int) -> Char): Char = if (index >= 0 && index < length) this[index] else defaultValue(index)
val CharSequence.lastIndex: Int get() = length - 1
fun CharSequence.first(): Char = if (length == 0) throw NoSuchElementException("empty") else this[0]
fun CharSequence.firstOrNull(): Char? = if (length == 0) null else this[0]
fun CharSequence.last(): Char = if (length == 0) throw NoSuchElementException("empty") else this[length - 1]
fun CharSequence.lastOrNull(): Char? = if (length == 0) null else this[length - 1]


// ── substrings and searches ───────────────────────────────────────────────────────────────────────────────────────
fun String.substring(startIndex: Int): String {
    if (startIndex < 0 || startIndex > length) throw IndexOutOfBoundsException("start $startIndex, length $length")
    return sliceOf(this, startIndex, length)
}
fun String.substring(startIndex: Int, endIndex: Int): String {
    if (startIndex < 0 || endIndex > length || startIndex > endIndex) throw IndexOutOfBoundsException("start $startIndex, end $endIndex, length $length")
    return sliceOf(this, startIndex, endIndex)
}
fun CharSequence.substring(startIndex: Int): String = sliceOf(this, startIndex, length)
fun CharSequence.substring(startIndex: Int, endIndex: Int): String = sliceOf(this, startIndex, endIndex)
fun sliceOf(s: CharSequence, from: Int, to: Int): String { val b = StringBuilder(); var i = from; while (i < to) { b.append(s[i]); i = i + 1 }; return b.toString() }
fun String.slice(indices: IntRange): String = substring(indices.first, indices.last + 1)

fun CharSequence.indexOf(char: Char, startIndex: Int, ignoreCase: Boolean): Int {
    var i = if (startIndex < 0) 0 else startIndex
    while (i < length) { if (sameChar(this[i], char, ignoreCase)) return i; i = i + 1 }
    return -1
}
fun CharSequence.indexOf(string: String, startIndex: Int, ignoreCase: Boolean): Int {
    val last = length - string.length
    var i = if (startIndex < 0) 0 else startIndex
    while (i <= last) { if (matchesAt(this, string, i, ignoreCase)) return i; i = i + 1 }
    return -1
}
fun CharSequence.lastIndexOf(char: Char, startIndex: Int, ignoreCase: Boolean): Int {
    var i = if (startIndex < 0) 0 else if (startIndex >= length) length - 1 else startIndex
    while (i >= 0) { if (sameChar(this[i], char, ignoreCase)) return i; i = i - 1 }
    return -1
}
fun CharSequence.lastIndexOf(string: String, startIndex: Int, ignoreCase: Boolean): Int {
    var i = if (startIndex >= length) length - string.length else startIndex
    while (i >= 0) { if (matchesAt(this, string, i, ignoreCase)) return i; i = i - 1 }
    return -1
}
fun sameChar(a: Char, b: Char, ignoreCase: Boolean): Boolean = if (!ignoreCase) a == b else a == b || a.lowercaseChar() == b.lowercaseChar() || a.uppercaseChar() == b.uppercaseChar()
fun matchesAt(s: CharSequence, part: String, at: Int, ignoreCase: Boolean): Boolean {
    if (at + part.length > s.length) return false
    for (i in 0 until part.length) if (!sameChar(s[at + i], part[i], ignoreCase)) return false
    return true
}
fun CharSequence.contains(other: CharSequence, ignoreCase: Boolean): Boolean = indexOf(other.toString(), 0, ignoreCase) >= 0
fun CharSequence.contains(char: Char, ignoreCase: Boolean): Boolean = indexOf(char, 0, ignoreCase) >= 0
fun CharSequence.startsWith(prefix: CharSequence, ignoreCase: Boolean = false, startIndex: Int = 0): Boolean = matchesAt(this, prefix.toString(), startIndex, ignoreCase)
fun String.startsWith(prefix: String, ignoreCase: Boolean = false, startIndex: Int = 0): Boolean = matchesAt(this, prefix, startIndex, ignoreCase)
fun String.endsWith(suffix: String, ignoreCase: Boolean): Boolean { val at = length - suffix.length; if (at < 0) return false; return matchesAt(this, suffix, at, ignoreCase) }
fun String.contains(other: String, ignoreCase: Boolean): Boolean = indexOf(other, 0, ignoreCase) >= 0

fun String.indexOf(string: String): Int = indexOf(string, 0, false)
fun String.indexOf(char: Char): Int = indexOf(char, 0, false)
fun String.indexOf(string: String, startIndex: Int): Int = indexOf(string, startIndex, false)
fun String.indexOf(char: Char, startIndex: Int): Int = indexOf(char, startIndex, false)
fun String.lastIndexOf(char: Char): Int = lastIndexOf(char, length - 1, false)
fun String.lastIndexOf(string: String): Int = lastIndexOf(string, length - string.length, false)
fun String.lastIndexOf(char: Char, startIndex: Int): Int = lastIndexOf(char, startIndex, false)

fun String.substringBefore(delimiter: Char, missingDelimiterValue: String = this): String { val i = indexOf(delimiter); return if (i < 0) missingDelimiterValue else substring(0, i) }
fun String.substringBefore(delimiter: String, missingDelimiterValue: String = this): String { val i = indexOf(delimiter); return if (i < 0) missingDelimiterValue else substring(0, i) }
fun String.substringAfter(delimiter: Char, missingDelimiterValue: String = this): String { val i = indexOf(delimiter); return if (i < 0) missingDelimiterValue else substring(i + 1) }
fun String.substringAfter(delimiter: String, missingDelimiterValue: String = this): String { val i = indexOf(delimiter); return if (i < 0) missingDelimiterValue else substring(i + delimiter.length) }
fun String.substringAfterLast(delimiter: Char, missingDelimiterValue: String = this): String { val i = lastIndexOf(delimiter); return if (i < 0) missingDelimiterValue else substring(i + 1) }
fun String.substringAfterLast(delimiter: String, missingDelimiterValue: String = this): String { val i = lastIndexOf(delimiter); return if (i < 0) missingDelimiterValue else substring(i + delimiter.length) }
fun String.substringBeforeLast(delimiter: Char, missingDelimiterValue: String = this): String { val i = lastIndexOf(delimiter); return if (i < 0) missingDelimiterValue else substring(0, i) }
fun String.substringBeforeLast(delimiter: String, missingDelimiterValue: String = this): String { val i = lastIndexOf(delimiter); return if (i < 0) missingDelimiterValue else substring(0, i) }

// ── trimming, prefixes, padding ───────────────────────────────────────────────────────────────────────────────────
fun CharSequence.trim(): String { var s = 0; var e = length; while (s < e && this[s].isWhitespace()) s = s + 1; while (e > s && this[e - 1].isWhitespace()) e = e - 1; return sliceOf(this, s, e) }
fun CharSequence.trimStart(): String { var s = 0; while (s < length && this[s].isWhitespace()) s = s + 1; return sliceOf(this, s, length) }
fun CharSequence.trimEnd(): String { var e = length; while (e > 0 && this[e - 1].isWhitespace()) e = e - 1; return sliceOf(this, 0, e) }
fun String.trimStart(): String { var s = 0; while (s < length && this[s].isWhitespace()) s = s + 1; return sliceOf(this, s, length) }
fun String.trimEnd(): String { var e = length; while (e > 0 && this[e - 1].isWhitespace()) e = e - 1; return sliceOf(this, 0, e) }
fun String.trim(vararg chars: Char): String = trim { c -> for (x in chars) if (x == c) return@trim true; false }
fun String.trimStart(vararg chars: Char): String = trimStart { c -> for (x in chars) if (x == c) return@trimStart true; false }
fun String.trimEnd(vararg chars: Char): String = trimEnd { c -> for (x in chars) if (x == c) return@trimEnd true; false }
fun String.trim(predicate: (Char) -> Boolean): String { var s = 0; var e = length; while (s < e && predicate(this[s])) s = s + 1; while (e > s && predicate(this[e - 1])) e = e - 1; return substring(s, e) }
fun String.trimStart(predicate: (Char) -> Boolean): String { var s = 0; while (s < length && predicate(this[s])) s = s + 1; return substring(s) }
fun String.trimEnd(predicate: (Char) -> Boolean): String { var e = length; while (e > 0 && predicate(this[e - 1])) e = e - 1; return substring(0, e) }
fun String.removePrefix(prefix: CharSequence): String = if (matchesAt(this, prefix.toString(), 0, false)) substring(prefix.length) else this
fun String.removeSuffix(suffix: CharSequence): String = if (endsWith(suffix.toString(), false)) substring(0, length - suffix.length) else this
fun String.ifEmpty(defaultValue: () -> String): String = if (length == 0) defaultValue() else this

fun String.padStart(length: Int, padChar: Char = ' '): String { if (this.length >= length) return this; val b = StringBuilder(); var i = this.length; while (i < length) { b.append(padChar); i = i + 1 }; b.append(this); return b.toString() }
fun String.padEnd(length: Int, padChar: Char = ' '): String { if (this.length >= length) return this; val b = StringBuilder(); b.append(this); var i = this.length; while (i < length) { b.append(padChar); i = i + 1 }; return b.toString() }
fun CharSequence.repeat(n: Int): String { if (n < 0) throw IllegalArgumentException("n $n"); val b = StringBuilder(); var i = 0; while (i < n) { b.append(this); i = i + 1 }; return b.toString() }
fun Char.repeat(n: Int): String { val b = StringBuilder(); var i = 0; while (i < n) { b.append(this); i = i + 1 }; return b.toString() }

// ── splits and lines ───────────────────────────────────────────────────────────────────────────────────────────────
fun String.split(vararg delimiters: Char, ignoreCase: Boolean, limit: Int): List<String> = splitChars(this, delimiters, limit)
fun String.split(vararg delimiters: Char): List<String> = splitChars(this, delimiters, 0)
fun String.split(vararg delimiters: String, ignoreCase: Boolean, limit: Int): List<String> = splitStrings(this, delimiters, ignoreCase, limit)
fun String.split(vararg delimiters: String): List<String> = splitStrings(this, delimiters, false, 0)
fun String.split(delimiter: Char, ignoreCase: Boolean, limit: Int): List<String> = splitChars(this, charArrayOf(delimiter), limit)
fun String.split(delimiter: Char): List<String> = splitChars(this, charArrayOf(delimiter), 0)
fun String.split(delimiter: String, ignoreCase: Boolean, limit: Int): List<String> = splitStrings(this, arrayOf(delimiter), ignoreCase, limit)
fun String.split(delimiter: String): List<String> = splitStrings(this, arrayOf(delimiter), false, 0)
fun String.split(delimiters: List<String>, ignoreCase: Boolean, limit: Int): List<String> { val arr = Array<String>(delimiters.size) { "" }; var i = 0; for (d in delimiters) { arr[i] = d; i = i + 1 }; return splitStrings(this, arr, ignoreCase, limit) }
fun charArrayOf(vararg xs: Char): CharArray = xs
fun arrayOf(vararg xs: String): Array<String> { val a = Array<String>(xs.size) { "" }; for (i in 0 until xs.size) a[i] = xs[i]; return a }

fun splitChars(s: String, delimiters: CharArray, limit: Int): List<String> {
    val out = KList<String>()
    var start = 0
    var i = 0
    var pieces = 0
    while (i < s.length) {
        if (limit > 0 && pieces + 1 >= limit) break
        var hit = false
        for (d in delimiters) if (s[i] == d) { hit = true; break }
        if (hit) { out.add(s.substring(start, i)); start = i + 1; pieces = pieces + 1 }
        i = i + 1
    }
    out.add(s.substring(start))
    return out
}
fun splitStrings(s: String, delimiters: Array<out String>, ignoreCase: Boolean, limit: Int): List<String> {
    val out = KList<String>()
    var start = 0
    var i = 0
    var pieces = 0
    while (i < s.length) {
        if (limit > 0 && pieces + 1 >= limit) break
        var hit = -1
        for (d in delimiters) { if (matchesAt(s, d, i, ignoreCase)) { hit = d.length; break } }
        if (hit >= 0) { out.add(s.substring(start, i)); i = i + hit; start = i; pieces = pieces + 1 } else i = i + 1
    }
    out.add(s.substring(start))
    return out
}
fun CharSequence.lines(): List<String> = splitChars(this.toString(), charArrayOf('\n'), 0)

// ── numbers in text ───────────────────────────────────────────────────────────────────────────────────────────────
fun String.toIntOrNull(): Int? = parseIntOrNull(this, 10)
fun String.toIntOrNull(radix: Int): Int? = parseIntOrNull(this, radix)
fun parseIntOrNull(s: String, radix: Int): Int? {
    if (s.length == 0) return null
    var i = 0
    var neg = false
    if (s[0] == '-') { neg = true; i = 1 } else if (s[0] == '+') i = 1
    if (i == s.length) return null
    var value = 0
    while (i < s.length) {
        val d = digitValue(s[i])
        if (d < 0 || d >= radix) return null
        if (value > 214748364 || (value == 214748364 && d > 7)) return null
        value = value * radix + d
        i = i + 1
    }
    return if (neg) -value else value
}
fun String.toInt(): Int = toIntOrNull() ?: throw NumberFormatException("for input string: \"$this\"")
fun String.toInt(radix: Int): Int = toIntOrNull(radix) ?: throw NumberFormatException("for input string: \"$this\" radix $radix")
fun String.toLongOrNull(): Long? = parseLongOrNull(this, 10)
fun String.toLongOrNull(radix: Int): Long? = parseLongOrNull(this, radix)
fun parseLongOrNull(s: String, radix: Int): Long? {
    if (s.length == 0) return null
    var i = 0
    var neg = false
    if (s[0] == '-') { neg = true; i = 1 } else if (s[0] == '+') i = 1
    if (i == s.length) return null
    var value = 0L
    while (i < s.length) {
        val d = digitValue(s[i])
        if (d < 0 || d >= radix) return null
        value = value * radix + d
        i = i + 1
    }
    return if (neg) -value else value
}
fun String.toLong(): Long = toLongOrNull() ?: throw NumberFormatException("for input string: \"$this\"")
fun digitValue(c: Char): Int = if (c >= '0' && c <= '9') c.code - 48 else if (c >= 'a' && c <= 'z') c.code - 87 else if (c >= 'A' && c <= 'Z') c.code - 55 else -1
fun Char.digitToInt(): Int = digitValue(this).let { if (it < 0) throw IllegalArgumentException("$this is not a digit") else it }
fun Char.digitToIntOrNull(): Int? = digitValue(this).let { if (it < 0) null else it }

// ── transforms and folds ─────────────────────────────────────────────────────────────────────────────────────────
fun String.reversed(): String { val b = StringBuilder(); var i = length - 1; while (i >= 0) { b.append(this[i]); i = i - 1 }; return b.toString() }
fun CharSequence.take(n: Int): CharSequence { val m = if (n < 0) 0 else if (n > length) length else n; return sliceOf(this, 0, m) }
fun CharSequence.drop(n: Int): CharSequence { val m = if (n < 0) 0 else if (n > length) length else n; return sliceOf(this, m, length) }
fun String.take(n: Int): String = sliceOf(this, 0, if (n < 0) 0 else if (n > length) length else n)
fun String.drop(n: Int): String = sliceOf(this, if (n < 0) 0 else if (n > length) length else n, length)
fun String.dropLast(n: Int): String = sliceOf(this, 0, if (n < 0) length else if (n > length) 0 else length - n)
fun String.takeLast(n: Int): String = sliceOf(this, if (n < 0) length else if (n > length) 0 else length - n, length)
fun String.takeWhile(predicate: (Char) -> Boolean): String { var i = 0; while (i < length && predicate(this[i])) i = i + 1; return sliceOf(this, 0, i) }
fun CharSequence.takeWhile(predicate: (Char) -> Boolean): CharSequence = this.toString().takeWhile(predicate)
fun String.dropWhile(predicate: (Char) -> Boolean): String { var i = 0; while (i < length && predicate(this[i])) i = i + 1; return sliceOf(this, i, length) }
fun String.filter(predicate: (Char) -> Boolean): String { val b = StringBuilder(); for (i in 0 until length) if (predicate(this[i])) b.append(this[i]); return b.toString() }
fun String.filterNot(predicate: (Char) -> Boolean): String { val b = StringBuilder(); for (i in 0 until length) if (!predicate(this[i])) b.append(this[i]); return b.toString() }
fun String.filterIndexed(predicate: (Int, Char) -> Boolean): String { val b = StringBuilder(); for (i in 0 until length) if (predicate(i, this[i])) b.append(this[i]); return b.toString() }
fun CharSequence.forEach(action: (Char) -> Unit) { for (i in 0 until length) action(this[i]) }
fun CharSequence.forEachIndexed(action: (Int, Char) -> Unit) { for (i in 0 until length) action(i, this[i]) }
fun <R> CharSequence.map(transform: (Char) -> R): List<R> { val l = KList<R>(); for (i in 0 until length) l.add(transform(this[i])); return l }
fun CharSequence.all(predicate: (Char) -> Boolean): Boolean { for (i in 0 until length) if (!predicate(this[i])) return false; return true }
fun CharSequence.any(predicate: (Char) -> Boolean): Boolean { for (i in 0 until length) if (predicate(this[i])) return true; return false }
fun CharSequence.none(predicate: (Char) -> Boolean): Boolean = !any(predicate)
fun CharSequence.firstOrNull(predicate: (Char) -> Boolean): Char? { for (i in 0 until length) if (predicate(this[i])) return this[i]; return null }
fun <R> CharSequence.fold(initial: R, operation: (R, Char) -> R): R { var acc = initial; for (i in 0 until length) acc = operation(acc, this[i]); return acc }
fun CharSequence.joinToString(separator: CharSequence): String { val b = StringBuilder(); for (i in 0 until length) { if (i > 0) b.append(separator); b.append(this[i]) }; return b.toString() }
fun String.isInt(): Boolean = toIntOrNull() != null

fun String.replace(oldValue: String, newValue: String, ignoreCase: Boolean): String {
    if (oldValue.length == 0) return this
    val b = StringBuilder()
    var i = 0
    while (i < length) {
        if (matchesAt(this, oldValue, i, ignoreCase)) { b.append(newValue); i = i + oldValue.length } else { b.append(this[i]); i = i + 1 }
    }
    return b.toString()
}
fun String.replace(oldChar: Char, newChar: Char, ignoreCase: Boolean): String { val b = StringBuilder(); for (i in 0 until length) { val c = this[i]; b.append(if (sameChar(c, oldChar, ignoreCase)) newChar else c) }; return b.toString() }
fun String.replace(oldValue: String, newValue: String): String = replace(oldValue, newValue, false)
fun String.replace(oldChar: Char, newChar: Char): String = replace(oldChar, newChar, false)
fun String.replace(regex: Regex, replacement: String): String = regex.replace(this, replacement)
fun CharSequence.replaceFirst(regex: Regex, replacement: String): String = regex.replaceFirst(this.toString(), replacement)
fun String.replaceFirst(oldValue: String, newValue: String): String { val i = indexOf(oldValue); return if (i < 0) this else sliceOf(this, 0, i) + newValue + sliceOf(this, i + oldValue.length, length) }

fun java.lang.StringBuilder.clear() { setLength(0) }
fun StringBuilder.deleteCharAt(index: Int): StringBuilder { deleteCharAt(index); return this }

fun ByteArray.decodeToString(startIndex: Int = 0, endIndex: Int = size, throwOnInvalidSequence: Boolean = false): String = decodeUtf8(this, startIndex, endIndex)
fun decodeUtf8(bytes: ByteArray, from: Int, to: Int): String {
    val b = StringBuilder()
    var i = from
    while (i < to) {
        val c = bytes[i].toInt() and 0xFF
        if (c < 0x80) { b.append(c.toChar()); i = i + 1 }
        else if (c < 0xE0 && i + 1 < to) { b.append((((c and 0x1F) shl 6) or (bytes[i + 1].toInt() and 0x3F)).toChar()); i = i + 2 }
        else if (c < 0xF0 && i + 2 < to) { b.append((((c and 0x0F) shl 12) or ((bytes[i + 1].toInt() and 0x3F) shl 6) or (bytes[i + 2].toInt() and 0x3F)).toChar()); i = i + 3 }
        else if (i + 3 < to) { val cp = ((c and 7) shl 18) or ((bytes[i + 1].toInt() and 0x3F) shl 12) or ((bytes[i + 2].toInt() and 0x3F) shl 6) or (bytes[i + 3].toInt() and 0x3F); val u = cp - 0x10000; b.append((0xD800 or (u shr 10)).toChar()); b.append((0xDC00 or (u and 0x3FF)).toChar()); i = i + 4 }
        else { b.append(c.toChar()); i = i + 1 }
    }
    return b.toString()
}
fun String.encodeToByteArray(): ByteArray { var n = 0; for (i in 0 until length) { val c = this[i].code; n = n + if (c < 0x80) 1 else if (c < 0x800) 2 else 3 }; val out = ByteArray(n); var j = 0; for (i in 0 until length) { val c = this[i].code; if (c < 0x80) { out[j++] = c.toByte() } else if (c < 0x800) { out[j++] = (0xC0 or (c shr 6)).toByte(); out[j++] = (0x80 or (c and 0x3F)).toByte() } else { out[j++] = (0xE0 or (c shr 12)).toByte(); out[j++] = (0x80 or ((c shr 6) and 0x3F)).toByte(); out[j++] = (0x80 or (c and 0x3F)).toByte() } }; return out }

// the stdlib's StringBuilder extensions the shell's editor calls
fun StringBuilder.deleteAt(index: Int): StringBuilder = deleteCharAt(index)

// ── a text in a for ─────────────────────────────────────────────────────────────────────────────────────────────────
operator fun CharSequence.iterator(): CharIterator = CharIterator(this)

fun CharSequence.withIndex(): Iterable<IndexedValue<Char>> { val l = KList<IndexedValue<Char>>(length); for (i in 0 until length) l.add(IndexedValue(i, this[i])); return l }
