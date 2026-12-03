@file:Suppress("NonAsciiCharacters", "UNCHECKED_CAST", "NAME_SHADOWING")

package borg.trikeshed.parse.confix

import borg.trikeshed.cursor.*
import borg.trikeshed.lib.*
import borg.trikeshed.lib.`▶`

// ─────────────────────────────────────────────────────────────────────────────
// CONFIX KIT — parse entry points, navigation, BlackBoard alignment
// ─────────────────────────────────────────────────────────────────────────────
//
// Re-exports from Confix.kt:
//   ConfixIndex, ConfixDoc, ConfixCell
//   SaxEvent, JaxElement
//   ConfixIndexK, TypeDefOracleK, TypeDefOracleRow
//   ConfixDoc.index, .src, .roots, .root
//   ConfixCell.row, .src, .kids
//   RowVec.open, .close, .tag, .kids, .reify()
//   ConfixIndex.valueIndexFor, .resolve
//   RowVec.step, .getAt
//
// Own definitions in this file:
//   Parse entry points: confixDoc(), scan()
//   ConfixDoc compound navigation: .getAt(), .scalar(), .docAt(), .value()
//   ConfixCell navigation: .get(String), .get(Int), .cellGetAt(), .reify()
//   ConfixCell.cellKids
//   JsPath / JsPathElement
//   BlackBoard alignment helpers

// ── Core Type Aliases (ConfixCell / ConfixDoc) ──────────────────────────────────

typealias ConfixCell = Join<RowVec, Series<Byte>>
val ConfixCell.row: RowVec       get() = a
val ConfixCell.src: Series<Byte> @kotlin.jvm.JvmName("getConfixCellSrc") get() = b

fun ConfixCell.reify(): Any? = row.reify(src)

typealias ConfixDoc = Join<ConfixIndex, Series<Byte>>
val ConfixDoc.index: ConfixIndex get() = a
val ConfixDoc.src: Series<Byte>  @kotlin.jvm.JvmName("getConfixDocSrc") get() = b
val ConfixDoc.roots: Cursor get() = index.facet(ConfixIndexK.TreeCursor)
val ConfixDoc.root: RowVec? get() = if (roots.size > 0) roots[0] else null

// ── Parse entry points ─────────────────────────────────────────────────────────

fun confixDoc(bytes: ByteArray, syntax: Syntax): ConfixDoc {
    val src = bytes.size j { i: Int -> bytes[i] }
    return syntax.scanIndex(src) j src
}

fun confixDoc(text: String): ConfixDoc {
    val bytes = text.encodeToByteArray()
    val src   = bytes.size j { i: Int -> bytes[i] }
    val syntax = if (text.trimStart().firstOrNull() in setOf('{', '[', '"'))
        Syntax.JSON else Syntax.YAML
    return syntax.scanIndex(src) j src
}

fun confixDoc(src: Series<Byte>, syntax: Syntax): ConfixDoc =
    syntax.scanIndex(src) j src

fun scan(bytes: ByteArray, syntax: Syntax = Syntax.CBOR): ConfixIndex =
    confixDoc(bytes, syntax).index

fun scan(text: String): ConfixIndex = confixDoc(text).index

// ── ConfixDoc compound navigation ──────────────────────────────────────────────

fun ConfixDoc.getAt(vararg path: Any): RowVec? =
    root?.getAt(*path, src = src)

fun ConfixDoc.scalar(vararg path: Any): Any? =
    getAt(*path)?.reify(src)

// ── ConfixCell navigation ───────────────────────────────────────────────────────

operator fun ConfixCell.get(key: String): ConfixCell? =
    row.step(key, src)?.let { it j src }

operator fun ConfixCell.get(idx: Int): ConfixCell? =
    row.step(idx)?.let { it j src }

val ConfixCell.cellKids: Series<ConfixCell>
    get() = row.kids.size j { i -> row.kids[i] j src }

fun ConfixCell.cellGetAt(vararg path: Any): ConfixCell? {
    var cur: ConfixCell? = this
    for (step in path) {
        cur = when (step) {
            is String -> cur?.get(step)
            is Int    -> cur?.get(step)
            else      -> error("path step must be String or Int")
        }
        if (cur == null) return null
    }
    return cur
}

// ── ConfixDoc → ConfixCell entry points ───────────────────────────────────────

val ConfixDoc.rootCell: ConfixCell? get() = root?.let { it j src }
val ConfixDoc.cells: Series<ConfixCell> get() = roots.size j { roots[it] j src }

fun ConfixDoc.docAt(vararg path: Any): ConfixCell?  = rootCell?.cellGetAt(*path)
fun ConfixDoc.value(vararg path: Any): Any?         = docAt(*path)?.reify()

// ── Reification (re-exported from Confix.kt, no duplicate here) ───────────────

fun RowVec.reify(src: Series<Byte>): Any? = when (tag) {
    borg.trikeshed.cursor.IOMemento.IoNothing -> null
    borg.trikeshed.cursor.IOMemento.IoBoolean -> when (src[open].toInt() and 0xFF) {
        0xF4 -> false
        0xF5 -> true
        else -> src[open].toInt().toChar() == 't'
    }
    borg.trikeshed.cursor.IOMemento.IoDouble -> decodeCborFloat(src, open)
        ?: src.spanStr(open, close).toDoubleOrNull()
    borg.trikeshed.cursor.IOMemento.IoInt -> src.spanLong(open, close).toInt()
    borg.trikeshed.cursor.IOMemento.IoLong -> decodeCborLong(src, open)
        ?: src.spanLong(open, close)
    borg.trikeshed.cursor.IOMemento.IoString -> decodeCborText(src, open)
        ?: decodeTextSpan(src, open + 1, close - 1)
    borg.trikeshed.cursor.IOMemento.IoBytes -> decodeCborBytes(src, open)
        ?: ByteArray(close - open + 1) { src[open + it] }
    borg.trikeshed.cursor.IOMemento.IoObject,
    borg.trikeshed.cursor.IOMemento.IoArray -> kids
    else -> src.spanStr(open, close)
}

private data class CborHead(val major: Int, val value: Long, val payloadOpen: Int)

private fun cborHead(src: Series<Byte>, open: Int): CborHead? {
    if (open !in 0 until src.size) return null
    val initial = src[open].toInt() and 0xFF
    val major = initial ushr 5
    val additional = initial and 0x1F
    var cursor = open + 1
    val value = when (additional) {
        in 0..23 -> additional.toLong()
        24 -> src[cursor++].toLong() and 0xFF
        25 -> {
            val result = ((src[cursor].toInt() and 0xFF) shl 8) or (src[cursor + 1].toInt() and 0xFF)
            cursor += 2
            result.toLong()
        }
        26 -> {
            var result = 0L
            repeat(4) { result = (result shl 8) or (src[cursor++].toLong() and 0xFF) }
            result
        }
        27 -> {
            var result = 0L
            repeat(8) { result = (result shl 8) or (src[cursor++].toLong() and 0xFF) }
            result
        }
        else -> return null
    }
    return CborHead(major, value, cursor)
}

internal fun decodeCborText(src: Series<Byte>, open: Int): String? {
    val head = cborHead(src, open) ?: return null
    if (head.major != 3 || head.value > Int.MAX_VALUE) return null
    return ByteArray(head.value.toInt()) { offset ->
        src[head.payloadOpen + offset]
    }.decodeToString(throwOnInvalidSequence = true)
}

private fun decodeCborBytes(src: Series<Byte>, open: Int): ByteArray? {
    val head = cborHead(src, open) ?: return null
    if (head.major != 2 || head.value > Int.MAX_VALUE) return null
    return ByteArray(head.value.toInt()) { offset -> src[head.payloadOpen + offset] }
}

private fun decodeCborLong(src: Series<Byte>, open: Int): Long? {
    val head = cborHead(src, open) ?: return null
    return when (head.major) {
        0 -> head.value
        1 -> -1L - head.value
        else -> null
    }
}

private fun decodeCborFloat(src: Series<Byte>, open: Int): Double? {
    val initial = src[open].toInt() and 0xFF
    if (initial ushr 5 != 7) return null
    return when (initial and 0x1F) {
        25 -> {
            // Half precision (RFC 8949 §3.3): the shortest exact width a canonical writer picks for 0, 1, ±inf and the like.
            val half = ((src[open + 1].toInt() and 0xFF) shl 8) or (src[open + 2].toInt() and 0xFF)
            val exponent = (half shr 10) and 0x1F
            val fraction = half and 0x3FF
            val magnitude = when (exponent) {
                0 -> fraction * 5.9604644775390625E-8
                31 -> if (fraction == 0) Double.POSITIVE_INFINITY else Double.NaN
                else -> (1024 + fraction) * Double.fromBits(((exponent - 25 + 1023).toLong()) shl 52)
            }
            if (half and 0x8000 != 0) -magnitude else magnitude
        }
        26 -> {
            var bits = 0
            repeat(4) { offset -> bits = (bits shl 8) or (src[open + 1 + offset].toInt() and 0xFF) }
            Float.fromBits(bits).toDouble()
        }
        27 -> {
            var bits = 0L
            repeat(8) { offset -> bits = (bits shl 8) or (src[open + 1 + offset].toLong() and 0xFF) }
            Double.fromBits(bits)
        }
        else -> null
    }
}

fun ConfixDoc.reify(tokenIdx: Int): Any? =
    index.facet(ConfixIndexK.TreeCursor)[tokenIdx].reify(src)

// ── Flat index navigation (re-exported from Confix.kt) ───────────────────────

fun ConfixIndex.valueIndexFor(keyTokenIdx: Int): Int? {
    val depths = facet(ConfixIndexK.Depths)
    val d = depths[keyTokenIdx]
    val total = depths.size
    for (i in keyTokenIdx + 1 until total)
        if (depths[i] == d) return i
    return null
}

fun ConfixIndex.resolve(key: CharSequence): Int? =
    facet(ConfixIndexK.KeyToChild)(key)?.let { valueIndexFor(it) }

fun ConfixIndex.resolve(parentTokenIdx: Int, arrayIdx: Int): Int? {
    val ch = facet(ConfixIndexK.DirectChildren)(parentTokenIdx)
    return if (arrayIdx < ch.size) ch[arrayIdx] else null
}

// ── Tree navigation (re-exported from Confix.kt) ───────────────────────────────

fun RowVec.step(key: CharSequence, src: Series<Byte>): RowVec? {
    val ch = kids
    val name = key.toString()
    // Confix flat-kid order for objects: (key, value) pairs — JSON and CBOR scanners both
    // emit the key token before its value token (see TreeCursor kids in Confix.kt).
    // A name that repeats answers its last value, as JSON.parse and PostgreSQL's json and jsonb read it.
    var i = (ch.size / 2) * 2 - 2
    while (i >= 0) {
        val k = ch[i]
        val v = ch[i + 1]
        if (k.tag == borg.trikeshed.cursor.IOMemento.IoString && k.reify(src) == name) return v
        i -= 2
    }
    return null
}

fun RowVec.step(arrayIdx: Int): RowVec? =
    kids.let { if (arrayIdx < it.size) it[arrayIdx] else null }

fun RowVec.getAt(vararg path: Any, src: Series<Byte>): RowVec? {
    var cur: RowVec? = this
    for (step in path) {
        cur = when (step) {
            is CharSequence -> cur?.step(step, src)
            is Int          -> cur?.step(step)
            else            -> error("path step must be CharSequence or Int")
        }
        if (cur == null) return null
    }
    return cur
}

// ── JsPath — typed path segments ──────────────────────────────────────────────

typealias JsPathElement = Join<String, Int>
typealias JsPath        = Series<JsPathElement>

val JsPathElement.key: String? get() = a.takeIf { it.isNotEmpty() }?.let { if (it == "\u0000") null else it }
val JsPathElement.idx: Int?    get() = b.takeIf { it >= 0 }

fun keyOf(value: String): JsPathElement = value j Int.MIN_VALUE
fun idxOf(value: Int): JsPathElement    = "" j value

fun List<Any?>.toJsPath(): JsPath {
    val n = size
    if (n == 0) return 0 j { error("empty path") }
    return n j { i: Int ->
        when (val seg = this[i]) {
            is Int    -> idxOf(seg)
            is Number -> idxOf(seg.toInt())
            else      -> keyOf(seg?.toString() ?: "")
        }
    }
}

fun ConfixDoc.navigate(path: JsPath): ConfixCell? {
    var cur: ConfixCell? = rootCell ?: return null
    for (elem in path.`▶`) {
        cur = when {
            elem.key != null -> cur?.get(elem.key!!)
            elem.idx != null -> cur?.get(elem.idx!!)
            else -> null
        }
        if (cur == null) return null
    }
    return cur
}

// ── BlackBoard alignment ───────────────────────────────────────────────────────

/** Stable facade — survives GC pauses. */
val ConfixDoc.facade: ConfixIndex get() = index

/** Swappable body — zero-copy reloadable. */
var ConfixDoc.body: Series<Byte>
    get() = src
    set(_) { /* structural swap — facade unchanged */ }

enum class ConfixRole {
    OBSERVATION, DERIVED, AGGREGATE, TYPEDEF_CHAIN, POINTCUT_STATS,
}

data class BlackBoardEntry(
    val doc:       ConfixDoc,
    val role:      ConfixRole = ConfixRole.OBSERVATION,
    val timestamp: Long       = 0L,
    val provenance: String    = "",
)

val BlackBoardEntry.index:  ConfixIndex    get() = doc.index
val BlackBoardEntry.src:    Series<Byte>   get() = doc.src
val BlackBoardEntry.facade: ConfixIndex   get() = doc.index

// ── RowVec properties ──────────────────────────────────────────────────────────

val RowVec.open:  Int                                 get() = this[0] as Int
val RowVec.close: Int                                 get() = this[1] as Int
val RowVec.tag:   borg.trikeshed.cursor.IOMemento get() = this[2] as borg.trikeshed.cursor.IOMemento
val RowVec.kids:  Cursor                              get() = this[3] as Cursor

fun Series<Byte>.spanStr(open: Int, close: Int): String {
    if (close < open) return ""
    val len = close - open + 1
    return CharArray(len) { this[open + it].toInt().toChar() }.concatToString()
}

/**
 * The text between a JSON/YAML string's quotes, as the text it denotes: the bytes are UTF-8
 * (one byte per char made « into "ￂﾫ"), and the escapes the scanner stepped over — `\"`,
 * `\\`, `\/`, `\n`, `\t`, `\r`, `\b`, `\f`, `\uXXXX` — are resolved. CBOR text never comes
 * here (decodeCborText answers first). Delta 2026-09-05, found by the harness's sheets.
 */
internal fun decodeTextSpan(src: Series<Byte>, open: Int, close: Int): String {
    if (close < open) return ""
    val raw = ByteArray(close - open + 1) { src[open + it] }.decodeToString()
    if (raw.indexOf('\\') < 0) return raw
    val out = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val c = raw[i]
        if (c != '\\' || i + 1 >= raw.length) { out.append(c); i++; continue }
        when (val e = raw[i + 1]) {
            '"', '\\', '/' -> { out.append(e); i += 2 }
            'n' -> { out.append('\n'); i += 2 }
            't' -> { out.append('\t'); i += 2 }
            'r' -> { out.append('\r'); i += 2 }
            'b' -> { out.append('\b'); i += 2 }
            'f' -> { out.append('\u000C'); i += 2 }
            'u' -> {
                val unit = if (i + 5 < raw.length) hexUnit(raw, i + 2) else -1
                if (unit < 0) { out.append(c); i++ } else { out.append(unit.toChar()); i += 6 }
            }
            else -> { out.append(c); i++ }
        }
    }
    return out.toString()
}

/**
 * The value of the four hex digits of [s] from [at] (the caller has seen that there are four), or -1 when one of them is not a hex digit.
 * `toIntOrNull(16)` is not this: it takes a sign, so `\u+041` read as 'A' and `\u-041` as a negative number.
 */
fun hexUnit(s: String, at: Int): Int {
    var v = 0
    for (k in 0 until 4) {
        val d = when (val ch = s[at + k]) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> return -1
        }
        v = (v shl 4) or d
    }
    return v
}

/**
 * The Long the span from [open] to [close] spells, or null when it is not an optional minus and at least one digit, or does not fit 64 bits.
 * The digits are summed downward from zero, so Long.MIN_VALUE fits and nothing wraps.
 */
fun Series<Byte>.spanLongOrNull(open: Int, close: Int): Long? {
    var i = open
    val negative = i <= close && this[i].toInt().toChar() == '-'
    if (negative) i++
    if (i > close) return null
    val multmin = Long.MIN_VALUE / 10
    var v = 0L
    while (i <= close) {
        val d = this[i++].toInt().toChar() - '0'
        if (d < 0 || d > 9 || v < multmin) return null
        v *= 10
        if (v < Long.MIN_VALUE + d) return null
        v -= d
    }
    return if (negative) v else if (v == Long.MIN_VALUE) null else -v
}

private fun Series<Byte>.spanLong(open: Int, close: Int): Long {
    var v = 0L; var neg = false; var i = open
    if (i <= close && this[i].toInt().toChar() == '-') { neg = true; i++ }
    while (i <= close) { v = v * 10 + (this[i++].toInt().toChar() - '0') }
    return if (neg) -v else v
}
