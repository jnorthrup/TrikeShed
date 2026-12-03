package borg.trikeshed.parse.kursive.sql

import borg.trikeshed.lib.CharSeries
import borg.trikeshed.lib.j
import borg.trikeshed.lib.toList
import kotlin.math.pow
import kotlin.math.sign

/** A scalar function: the argument counts it takes and its body over evaluated arguments. */
class Scalar(val arity: IntRange, val body: (Array<Any?>) -> Any?)

/**
 * The scalar functions the SQL surfaces answer, by lowercase name; [SqlRuntime.call] reaches them from
 * the closure and the bytecode compilers alike. pg's catalog functions answer what this catalog is:
 * one owner, one schema, one database. A name not here is pg's `42883 undefined_function`.
 */
object SqlFunctions {
    const val OWNER = "trikeshed"
    const val DATABASE = "trikeshed"
    const val SCHEMA = "public"
    const val VERSION = "PostgreSQL 14.0 (TrikeShed)"

    /** The type name `format_type(oid, typmod)` prints for the OIDs the wire reports. */
    val TYPE_NAMES: Map<Long, String> = mapOf(
        16L to "boolean", 17L to "bytea", 19L to "name", 20L to "bigint", 21L to "smallint", 23L to "integer", 25L to "text",
        26L to "oid", 700L to "real", 701L to "double precision", 705L to "unknown", 1009L to "text[]", 1021L to "real[]", 1043L to "character varying",
        1082L to "date", 1184L to "timestamp with time zone", 3802L to "jsonb",
    )

    val TABLE: Map<String, Scalar> = mapOf(
        "version" to Scalar(0..0) { VERSION },
        "current_schema" to Scalar(0..0) { SCHEMA },
        "current_schemas" to Scalar(0..1) { a -> if (a.isNotEmpty() && a[0] == true) "{pg_catalog,$SCHEMA}" else "{$SCHEMA}" },
        "current_database" to Scalar(0..0) { DATABASE },
        "current_catalog" to Scalar(0..0) { DATABASE },
        "current_user" to Scalar(0..0) { OWNER },
        "session_user" to Scalar(0..0) { OWNER },
        "current_role" to Scalar(0..0) { OWNER },
        "pg_get_userbyid" to Scalar(1..1) { a -> a[0]?.let { OWNER } },
        "pg_table_is_visible" to Scalar(1..1) { a -> a[0]?.let { true } },
        "pg_type_is_visible" to Scalar(1..1) { a -> a[0]?.let { true } },
        "pg_function_is_visible" to Scalar(1..1) { a -> a[0]?.let { true } },
        "pg_get_expr" to Scalar(2..3) { null },
        "obj_description" to Scalar(1..2) { null },
        "col_description" to Scalar(2..2) { null },
        "shobj_description" to Scalar(2..2) { null },
        "pg_encoding_to_char" to Scalar(1..1) { a -> a[0]?.let { "UTF8" } },
        "format_type" to Scalar(1..2) { a -> (a[0] as? Number)?.toLong()?.let { TYPE_NAMES[it] ?: "???" } },
        // the describers of objects this catalog has none of (indexes, constraints, triggers, rules, functions, policies) answer NULL
        "pg_get_function_result" to Scalar(1..1) { null },
        "pg_get_function_arguments" to Scalar(1..1) { null },
        "pg_get_function_identity_arguments" to Scalar(1..1) { null },
        "pg_get_indexdef" to Scalar(1..3) { null },
        "pg_get_constraintdef" to Scalar(1..2) { null },
        "pg_get_triggerdef" to Scalar(1..2) { null },
        "pg_get_viewdef" to Scalar(1..2) { null },
        "pg_get_ruledef" to Scalar(1..2) { null },
        "pg_get_partkeydef" to Scalar(1..1) { null },
        "pg_get_statisticsobjdef_columns" to Scalar(1..1) { null },
        "pg_relation_is_publishable" to Scalar(1..1) { a -> a[0]?.let { false } },
        // nothing here occupies pages: every size is 0 and prints as pg_size_pretty does
        "pg_table_size" to Scalar(1..1) { a -> a[0]?.let { 0L } },
        "pg_relation_size" to Scalar(1..2) { a -> a[0]?.let { 0L } },
        "pg_total_relation_size" to Scalar(1..1) { a -> a[0]?.let { 0L } },
        "pg_indexes_size" to Scalar(1..1) { a -> a[0]?.let { 0L } },
        "pg_size_pretty" to Scalar(1..1) { a -> (a[0] as? Number)?.toLong()?.let(::sizePretty) },
        "array_to_string" to Scalar(2..3) { a ->
            val delimiter = a[1]?.let(::text)
            a[0]?.let(::elementsOf)?.takeIf { delimiter != null }?.let { items ->
                val nullText = a.getOrNull(2)?.let(::text)
                buildString {
                    var first = true
                    for (x in items) {
                        val t = if (x == null) nullText else text(x)
                        if (t == null) continue
                        if (!first) append(delimiter)
                        append(t)
                        first = false
                    }
                }
            }
        },
        "coalesce" to Scalar(1..Int.MAX_VALUE) { a -> a.firstOrNull { it != null } },
        "nullif" to Scalar(2..2) { a -> a[0]?.let { x -> if (a[1]?.let { compareCells(x, it) == 0 } == true) null else x } },
        "lower" to Scalar(1..1) { a -> a[0]?.let { scalarText(it).lowercase() } },
        "upper" to Scalar(1..1) { a -> a[0]?.let { scalarText(it).uppercase() } },
        "length" to Scalar(1..1) { a -> a[0]?.let { text(it).length.toLong() } },
        "quote_ident" to Scalar(1..1) { a -> a[0]?.let(::text)?.let { s -> if (plainIdentifier(s)) s.toString() else quoted(s, '"') } },
        "quote_literal" to Scalar(1..1) { a -> a[0]?.let { quoted(text(it), '\'') } },
        "abs" to Scalar(1..1) { a ->
            when (val v = a[0]) {
                null -> null
                is Number -> if (integral(v)) kotlin.math.abs(v.toLong()) else kotlin.math.abs(v.toDouble())
                else -> error("function abs(${v::class.simpleName}) does not exist")
            }
        },
        // numbers: a whole number stays whole through floor, ceil and round; sign keeps its kind; mod takes the sign of its dividend
        "floor" to Scalar(1..1) { a -> fractional("floor", a[0]) { kotlin.math.floor(it) } },
        "ceil" to Scalar(1..1) { a -> fractional("ceil", a[0]) { kotlin.math.ceil(it) } },
        "round" to Scalar(1..1) { a -> fractional("round", a[0], ::roundHalfAway) },
        "sign" to Scalar(1..1) { a -> a[0]?.let { v -> number("sign", v).let { n -> if (integral(n)) n.toLong().sign.toLong() else kotlin.math.sign(n.toDouble()) } } },
        "sqrt" to Scalar(1..1) { a ->
            a[0]?.let { v ->
                val x = number("sqrt", v).toDouble()
                if (x < 0.0) error("cannot take square root of a negative number")
                kotlin.math.sqrt(x)
            }
        },
        "power" to Scalar(2..2) { a ->
            strict(a) {
                val x = number("power", a[0]!!).toDouble()
                val y = number("power", a[1]!!).toDouble()
                if (x == 0.0 && y < 0.0) error("zero raised to a negative power is undefined")
                x.pow(y).also { if (it.isNaN() && !x.isNaN() && !y.isNaN()) error("a negative number raised to a non-integer power yields a complex result") }
            }
        },
        "mod" to Scalar(2..2) { a ->
            strict(a) {
                val x = number("mod", a[0]!!)
                val y = number("mod", a[1]!!)
                if (integral(x) && integral(y)) {
                    if (y.toLong() == 0L) throw ArithmeticException("division by zero")
                    x.toLong() % y.toLong()
                } else {
                    if (y.toDouble() == 0.0) throw ArithmeticException("division by zero")
                    x.toDouble() % y.toDouble()
                }
            }
        },
        "random" to Scalar(0..0) { kotlin.random.Random.nextDouble() },
        // NULLs are skipped, not answered: concat joins what is there, greatest and least answer NULL only when everything is
        "concat" to Scalar(1..Int.MAX_VALUE) { a -> buildString { for (x in a) if (x != null) append(text(x)) } },
        "greatest" to Scalar(1..Int.MAX_VALUE) { a -> a.filterNotNull().reduceOrNull { x, y -> if (compareCells(x, y) >= 0) x else y } },
        "least" to Scalar(1..Int.MAX_VALUE) { a -> a.filterNotNull().reduceOrNull { x, y -> if (compareCells(x, y) <= 0) x else y } },
        // text: a character is a code point, and a position counts from 1
        "trim" to Scalar(1..2) { a -> strict(a) { trimmed(text(a[0]!!), a.getOrNull(1)?.let(::text) ?: " ", left = true, right = true) } },
        "ltrim" to Scalar(1..2) { a -> strict(a) { trimmed(text(a[0]!!), a.getOrNull(1)?.let(::text) ?: " ", left = true, right = false) } },
        "rtrim" to Scalar(1..2) { a -> strict(a) { trimmed(text(a[0]!!), a.getOrNull(1)?.let(::text) ?: " ", left = false, right = true) } },
        "replace" to Scalar(3..3) { a ->
            strict(a) {
                val search = text(a[1]!!)
                if (search.isEmpty()) text(a[0]!!).toString() else text(a[0]!!).toString().replace(search.toString(), text(a[2]!!).toString())
            }
        },
        "substr" to Scalar(2..3) { a ->
            strict(a) {
                val count = a.getOrNull(2)?.let { whole("substr", it) }
                if (count != null && count < 0) error("negative substring length not allowed")
                val start = whole("substr", a[1]!!)
                characters(text(a[0]!!)) { len -> start - 1 to (if (count == null) len else start - 1 + minOf(count, len)) }
            }
        },
        "left" to Scalar(2..2) { a ->
            strict(a) { val n = whole("left", a[1]!!); characters(text(a[0]!!)) { len -> 0L to (if (n >= 0) n else len + n) } }
        },
        "right" to Scalar(2..2) { a ->
            strict(a) { val n = whole("right", a[1]!!); characters(text(a[0]!!)) { len -> (if (n >= 0) len - n else -n) to len } }
        },
        "repeat" to Scalar(2..2) { a ->
            strict(a) {
                val s = text(a[0]!!)
                val n = whole("repeat", a[1]!!)
                if (n <= 0 || s.isEmpty()) "" else {
                    if (n > MAX_TEXT / s.length) error("requested length too large")
                    s.toString().repeat(n.toInt())
                }
            }
        },
        "reverse" to Scalar(1..1) { a -> strict(a) { reversed(text(a[0]!!)) } },
        "initcap" to Scalar(1..1) { a -> strict(a) { initcap(text(a[0]!!)) } },
        "split_part" to Scalar(3..3) { a -> strict(a) { splitPart(text(a[0]!!), text(a[1]!!), whole("split_part", a[2]!!)) } },
        "starts_with" to Scalar(2..2) { a -> strict(a) { text(a[0]!!).startsWith(text(a[1]!!)) } },
        // pg's position(substring in string): 1-based, in characters, 0 when absent
        "position" to Scalar(2..2) { a -> strict(a) { positionOf(text(a[0]!!), text(a[1]!!)) } },
    )

    /** pg's cap on a text value, 1 GiB less one. */
    private const val MAX_TEXT = 1_073_741_823L

    /** A function of NULL is NULL: [body] runs when no argument is. */
    private inline fun strict(a: Array<Any?>, body: () -> Any?): Any? {
        for (x in a) if (x == null) return null
        return body()
    }

    private fun number(name: String, cell: Any): Number = cell as? Number ?: error("function $name(${cell::class.simpleName}) does not exist")

    /** A count or a position: pg's integer arguments take no fraction. */
    private fun whole(name: String, cell: Any): Long = number(name, cell).also { if (!integral(it)) error("function $name(${it::class.simpleName}) does not exist") }.toLong()

    /** A whole number answers itself; any other goes through [op] as a Double. */
    private inline fun fractional(name: String, cell: Any?, op: (Double) -> Double): Any? {
        if (cell == null) return null
        val n = number(name, cell)
        return if (integral(n)) n.toLong() else op(n.toDouble())
    }

    /** A tie goes away from zero, as SQLite and pg's numeric do (pg's float8 round takes a tie to the even neighbour); the fraction is read before 0.5 is added, which 0.49999999999999994 would carry over. */
    private fun roundHalfAway(x: Double): Double {
        if (x.isNaN() || x.isInfinite()) return x
        val whole = kotlin.math.truncate(x)
        return if (kotlin.math.abs(x - whole) >= 0.5) whole + kotlin.math.sign(x) else whole
    }

    /** The UTF-16 offset of each code point of [s], then its length. */
    private fun starts(s: CharSequence): IntArray {
        val out = IntArray(s.length + 1)
        var n = 0
        var i = 0
        while (i < s.length) {
            out[n++] = i
            i += if (s[i].isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) 2 else 1
        }
        out[n] = s.length
        return out.copyOf(n + 1)
    }

    /** The characters of [s] from [range]'s first position, inclusive, to its second, exclusive, both clamped to the text; [range] is asked for the character count. */
    private inline fun characters(s: CharSequence, range: (Long) -> Pair<Long, Long>): String {
        val at = starts(s)
        val len = (at.size - 1).toLong()
        val (from, to) = range(len)
        val lo = from.coerceIn(0L, len).toInt()
        val hi = to.coerceIn(0L, len).toInt()
        return if (lo >= hi) "" else s.substring(at[lo], at[hi])
    }

    private fun reversed(s: CharSequence): String {
        val at = starts(s)
        return buildString(s.length) { for (i in at.size - 2 downTo 0) appendRange(s, at[i], at[i + 1]) }
    }

    /** The first letter of each word upper case and the rest lower case; a word is a run of letters and digits. */
    private fun initcap(s: CharSequence): String = buildString(s.length) {
        var inWord = false
        for (i in 0 until s.length) {
            val c = s[i]
            val alnum = c.isLetterOrDigit()
            append(if (!alnum) c else if (inWord) c.lowercaseChar() else c.uppercaseChar())
            inWord = alnum
        }
    }

    /** The position of [needle] in [haystack], 1-based and counted in characters (code points), 0 when absent; pg's position(). */
    private fun positionOf(needle: CharSequence, haystack: CharSequence): Long {
        if (needle.isEmpty()) return 1L
        val at = starts(haystack)
        for (c in 0 until at.size - 1) {
            val i = at[c]
            if (i + needle.length > haystack.length) break
            var k = 0
            while (k < needle.length && haystack[i + k] == needle[k]) k++
            if (k == needle.length) return c + 1L
        }
        return 0L
    }

    /** The [n]th field of [s] split at [delimiter], from 1, or from the end when [n] is negative; an empty delimiter leaves one field. */
    private fun splitPart(s: CharSequence, delimiter: CharSequence, n: Long): String {
        if (n == 0L) error("field position must not be zero")
        val fields = if (delimiter.isEmpty()) listOf(s.toString()) else s.toString().split(delimiter.toString())
        val at = if (n > 0) n - 1 else fields.size + n
        return if (at >= 0 && at < fields.size) fields[at.toInt()] else ""
    }

    /** [s] without the characters of [chars] at its start, its end, or both. */
    private fun trimmed(s: CharSequence, chars: CharSequence, left: Boolean, right: Boolean): String {
        var from = 0
        var to = s.length
        if (left) while (from < to && chars.indexOf(s[from]) >= 0) from++
        if (right) while (to > from && chars.indexOf(s[to - 1]) >= 0) to--
        return s.substring(from, to)
    }

    /** A cell as text without a copy when it already is text. */
    private fun text(cell: Any): CharSequence = cell as? CharSequence ?: scalarText(cell)

    /** [s] between [q] quotes, each inner [q] doubled, in one pass. */
    private fun quoted(s: CharSequence, q: Char): String = buildString(s.length + 2) {
        append(q)
        for (i in 0 until s.length) { val c = s[i]; if (c == q) append(q); append(c) }
        append(q)
    }

    private val SIZE_UNITS = arrayOf("kB", "MB", "GB", "TB")

    /** pg's `pg_size_pretty(bigint)`: bytes below 10 KiB, then kB, MB, GB, TB, PB, each step rounded half up as dbsize.c does. */
    fun sizePretty(bytes: Long): String {
        val limit = 10L * 1024
        if (kotlin.math.abs(bytes) < limit) return "$bytes bytes"
        var size = bytes shr 9
        for (unit in SIZE_UNITS) {
            if (kotlin.math.abs(size) < limit * 2 - 1) return "${halfRounded(size)} $unit"
            size = size shr 10
        }
        return "${halfRounded(size)} PB"
    }

    fun halfRounded(x: Long): Long = (x + if (x < 0) 0 else 1) / 2

    /** The elements of an array cell: a primitive array, an Iterable or Array, or pg's `{a,b}` text; null for a scalar. */
    fun elementsOf(value: Any): List<Any?>? = when (value) {
        is FloatArray -> (value.size j { i: Int -> value[i] as Any? }).toList()
        is DoubleArray -> (value.size j { i: Int -> value[i] as Any? }).toList()
        is IntArray -> (value.size j { i: Int -> value[i] as Any? }).toList()
        is LongArray -> (value.size j { i: Int -> value[i] as Any? }).toList()
        is BooleanArray -> (value.size j { i: Int -> value[i] as Any? }).toList()
        is Array<*> -> (value.size j { i: Int -> value[i] }).toList()
        is List<*> -> value
        is Iterable<*> -> value.toList()
        is CharSequence -> if (value.length >= 2 && value[0] == '{' && value[value.length - 1] == '}') braceElements(CharSeries(value)) else null
        else -> null
    }

    /** The comma-separated elements of pg's `{a,b}` text (a String each: a cell is a map key and a type probe, and a window has no hashCode): quotes narrowed off, bare NULL as null. */
    private fun braceElements(text: CharSeries): List<Any?> {
        val out = ArrayList<Any?>()
        val end = text.length - 1
        if (end == 1) return out
        var from = 1
        for (at in 1..end) {
            if (at != end && text[at] != ',') continue
            var lo = from
            var hi = at
            while (lo < hi && text[lo] == '"') lo++
            while (hi > lo && text[hi - 1] == '"') hi--
            val null_ = hi - lo == 4 && text[lo] == 'N' && text[lo + 1] == 'U' && text[lo + 2] == 'L' && text[lo + 3] == 'L'
            out.add(if (null_ && lo == from && hi == at) null else CharSeries(text[lo j hi]).asString())
            from = at + 1
        }
        return out
    }

    /** An identifier pg prints bare: a lowercase word. */
    fun plainIdentifier(s: CharSequence): Boolean =
        s.isNotEmpty() && (s[0] == '_' || s[0].isLetter() && s[0].isLowerCase()) && (0 until s.length).all { s[it].let { c -> c == '_' || c.isDigit() || c.isLetter() && c.isLowerCase() } }

    /** Rejects an unknown name or arity at compile time, so the error names the statement, not a row. */
    fun require(name: String, arity: Int) {
        val scalar = TABLE[name] ?: error("function $name(...) does not exist")
        if (arity !in scalar.arity) error("function $name(...) does not exist with $arity arguments")
    }

    fun call(name: String, args: Array<Any?>): Any? = (TABLE[name] ?: error("function $name(...) does not exist")).body(args)
}
