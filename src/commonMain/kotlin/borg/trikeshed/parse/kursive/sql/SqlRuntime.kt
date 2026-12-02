package borg.trikeshed.parse.kursive.sql

import borg.trikeshed.cas.Analyzer
import borg.trikeshed.cursor.RowVec
import borg.trikeshed.cursor.values
import borg.trikeshed.lib.Series
import borg.trikeshed.lib.get
import borg.trikeshed.parse.confix.JsPathElement
import kotlin.jvm.JvmStatic

/**
 * The scalar semantics of every SQL operator, one static method each. The closure compiler
 * ([compile]) and any generated-bytecode compiler call these and nothing else, so a statement
 * means the same thing however it was compiled. All methods are null-in null-out except where
 * SQL says otherwise: `AND` / `OR` / `NOT` are three-valued (null is unknown), `IS` never answers
 * null, and the caller short-circuits `AND` on [isFalse] and `OR` on [isTrue].
 *
 * Statics, not closures: a generated class links to them directly and the JIT inlines them.
 */
object SqlRuntime {
    /** Cell [ordinal] of [row], a RowVec. */
    @JvmStatic fun cell(row: Any?, ordinal: Int): Any? = (row as RowVec).values[ordinal]

    /** Only a true Boolean admits a row; null (unknown) and false both reject. */
    @JvmStatic fun isTrue(value: Any?): Boolean = value == true

    /** The left operand that decides `AND` alone. */
    @JvmStatic fun isFalse(value: Any?): Boolean = truth(value) == false

    /** A predicate value as SQL truth: null is unknown, a non-Boolean is false. */
    private fun truth(value: Any?): Boolean? = if (value == null) null else value == true

    @JvmStatic fun and(a: Any?, b: Any?): Any? {
        val x = truth(a)
        val y = truth(b)
        return if (x == false || y == false) false else if (x == null || y == null) null else true
    }

    @JvmStatic fun or(a: Any?, b: Any?): Any? {
        val x = truth(a)
        val y = truth(b)
        return if (x == true || y == true) true else if (x == null || y == null) null else false
    }

    @JvmStatic fun not(a: Any?): Any? = truth(a)?.not()

    /** `IS NULL`. */
    @JvmStatic fun isNull(value: Any?): Any? = value == null

    /** `IS TRUE` / `IS FALSE`. */
    @JvmStatic fun isBoolean(value: Any?, expected: Boolean): Any? = truth(value) == expected

    /** `IN (items)`: a match is true; otherwise a null item (or a null [value]) leaves it unknown. */
    @JvmStatic fun inList(value: Any?, items: Array<Any?>): Any? {
        if (value == null) return null
        var unknown = false
        for (item in items) if (item == null) unknown = true else if (compareCells(value, item) == 0) return true
        return if (unknown) null else false
    }

    /**
     * `value op ANY (array)` / `value op ALL (array)`, three-valued as pg: ANY is true on one hit, else unknown
     * when an element is NULL, else false; ALL is false on one miss, else unknown, else true. A scalar right side
     * is a one-element array.
     */
    @JvmStatic fun quantified(value: Any?, op: String, array: Any?, all: Boolean): Any? {
        if (value == null || array == null) return null
        val items = SqlFunctions.elementsOf(array) ?: listOf(array)
        var unknown = false
        for (item in items) {
            if (item == null) { unknown = true; continue }
            val hit = compares(op, compareCells(value, item))
            if (hit && !all) return true
            if (!hit && all) return false
        }
        return if (unknown) null else all
    }

    /** Whether a comparison [op] holds for the ordering [c] of its operands. */
    fun compares(op: String, c: Int): Boolean = when (op) {
        "=" -> c == 0
        "<>", "!=" -> c != 0
        "<" -> c < 0
        "<=" -> c <= 0
        ">" -> c > 0
        ">=" -> c >= 0
        else -> error("operator $op cannot be quantified with ANY or ALL")
    }

    @JvmStatic fun eq(a: Any?, b: Any?): Any? = if (a == null || b == null) null else compareCells(a, b) == 0
    @JvmStatic fun ne(a: Any?, b: Any?): Any? = if (a == null || b == null) null else compareCells(a, b) != 0
    @JvmStatic fun lt(a: Any?, b: Any?): Any? = if (a == null || b == null) null else compareCells(a, b) < 0
    @JvmStatic fun le(a: Any?, b: Any?): Any? = if (a == null || b == null) null else compareCells(a, b) <= 0
    @JvmStatic fun gt(a: Any?, b: Any?): Any? = if (a == null || b == null) null else compareCells(a, b) > 0
    @JvmStatic fun ge(a: Any?, b: Any?): Any? = if (a == null || b == null) null else compareCells(a, b) >= 0

    /** A cell as characters: a String or CharSeries window is matched in place, anything else by its [scalarText]. */
    private fun chars(value: Any?): CharSequence = value as? CharSequence ?: scalarText(value)

    /** Run-time patterns compiled once per (pattern, flags); a literal pattern never gets here, see [likeCompiled]. */
    private val regexes = HashMap<String, Regex>()
    private fun cached(key: String, build: () -> Regex): Regex =
        regexes[key] ?: build().also { if (regexes.size >= 256) regexes.clear(); regexes[key] = it }

    /** `LIKE` with a pattern known at run time. */
    @JvmStatic fun like(subject: Any?, pattern: Any?): Any? =
        if (subject == null || pattern == null) null
        else cached("l" + pattern) { likeRegex(pattern.toString()) }.matches(chars(subject))

    /** `LIKE` against a pattern compiled once from a literal; [regex] is a [Regex]. */
    @JvmStatic fun likeCompiled(subject: Any?, regex: Any?): Any? =
        if (subject == null) null else (regex as Regex).matches(chars(subject))

    /** `ILIKE` (pg): `LIKE` ignoring case, with a pattern known at run time. */
    @JvmStatic fun ilike(subject: Any?, pattern: Any?): Any? =
        if (subject == null || pattern == null) null else cached("i" + pattern) { likeRegex(pattern.toString(), ignoreCase = true) }.matches(chars(subject))

    /** pg `~` / `~*` (`!~` / `!~*` negate): the pattern is found somewhere in the subject, a POSIX regex search. */
    @JvmStatic fun regexMatch(subject: Any?, pattern: Any?, ignoreCase: Boolean, negated: Boolean): Any? =
        if (subject == null || pattern == null) null else regexCompiled(subject, cached((if (ignoreCase) "r*" else "r") + chars(pattern)) { regexOf(chars(pattern).toString(), ignoreCase) }, negated)

    /** `~` against a pattern compiled once from a literal; [regex] is a [Regex]. */
    @JvmStatic fun regexCompiled(subject: Any?, regex: Any?, negated: Boolean): Any? =
        if (subject == null) null else (regex as Regex).containsMatchIn(chars(subject)) != negated

    /** `CASE` over its parsed arguments: `operand, when1, then1, …, else`, read lazily; see [SqlParser.parseCase]. */
    @JvmStatic fun case(operand: Any?, searched: Boolean, arms: Array<() -> Any?>): Any? {
        var i = 0
        while (i + 1 < arms.size) {
            val test = arms[i]()
            if (if (searched) isTrue(test) else test != null && operand != null && compareCells(operand, test) == 0) return arms[i + 1]()
            i += 2
        }
        return arms[arms.size - 1]()
    }

    /** A scalar function by [name] over its evaluated [args]; the table is [SqlFunctions]. */
    @JvmStatic fun call(name: String, args: Array<Any?>): Any? = SqlFunctions.call(name, args)

    private val analyzer = Analyzer()

    /** Evoke `document @@ 'query text'`: the document holds a query term (a local match, not a corpus score). */
    @JvmStatic fun matches(document: Any?, query: Any?): Any? {
        if (document == null || query == null) return null
        val terms = analyzer.tokens(chars(query)).toHashSet()
        return analyzer.tokens(chars(document)).any { it in terms }
    }

    @JvmStatic fun concat(a: Any?, b: Any?): Any? = if (a == null || b == null) null else a.toString() + b.toString()

    /** Integral operands stay Long (`/` truncates, as pg); any fraction makes the result Double; null propagates. A Long result that does not fit is an error, as pg's bigint: it never wraps. */
    @JvmStatic fun add(a: Any?, b: Any?): Any? {
        if (a !is Number || b !is Number) return null
        if (!integral(a) || !integral(b)) return a.toDouble() + b.toDouble()
        val x = a.toLong()
        val y = b.toLong()
        val r = x + y
        if (((x xor r) and (y xor r)) < 0) throw ArithmeticException("bigint out of range")
        return r
    }

    @JvmStatic fun sub(a: Any?, b: Any?): Any? {
        if (a !is Number || b !is Number) return null
        if (!integral(a) || !integral(b)) return a.toDouble() - b.toDouble()
        val x = a.toLong()
        val y = b.toLong()
        val r = x - y
        if (((x xor y) and (x xor r)) < 0) throw ArithmeticException("bigint out of range")
        return r
    }

    @JvmStatic fun mul(a: Any?, b: Any?): Any? {
        if (a !is Number || b !is Number) return null
        if (!integral(a) || !integral(b)) return a.toDouble() * b.toDouble()
        val x = a.toLong()
        val y = b.toLong()
        val r = x * y
        if (x != 0L && (r / x != y || (x == -1L && y == Long.MIN_VALUE))) throw ArithmeticException("bigint out of range")
        return r
    }

    /** pg raises on a zero divisor, integral or fractional, once both operands are known: a null operand answers null before it can. */
    @JvmStatic fun div(a: Any?, b: Any?): Any? {
        if (a !is Number || b !is Number) return null
        if (!integral(a) || !integral(b)) return a.toDouble() / nonZero(b.toDouble())
        val x = a.toLong()
        val y = b.toLong()
        if (y == 0L) throw ArithmeticException("division by zero")
        if (x == Long.MIN_VALUE && y == -1L) throw ArithmeticException("bigint out of range")
        return x / y
    }

    @JvmStatic fun mod(a: Any?, b: Any?): Any? {
        if (a !is Number || b !is Number) return null
        if (!integral(a) || !integral(b)) return a.toDouble() % nonZero(b.toDouble())
        val y = b.toLong()
        if (y == 0L) throw ArithmeticException("division by zero")
        return a.toLong() % y
    }

    private fun nonZero(divisor: Double): Double {
        if (divisor == 0.0) throw ArithmeticException("division by zero")
        return divisor
    }

    /** pgvector `<=>`: 1 − cosine similarity (a zero vector is similarity 0). Dimensions must agree. */
    @JvmStatic fun cosineDistance(a: Any?, b: Any?): Any? = distance(a, b) { x, y, out -> borg.trikeshed.lib.floatp.cosine(x, 1, x.size, y, out); 1.0 - out[0] }

    /** pgvector `<->`: Euclidean distance. */
    @JvmStatic fun l2Distance(a: Any?, b: Any?): Any? =
        distance(a, b) { x, y, out -> borg.trikeshed.lib.floatp.l2Squared(x, 1, x.size, y, out); kotlin.math.sqrt(out[0].toDouble()) }

    /** pgvector `<#>`: the negative inner product, so ascending order is most similar first. */
    @JvmStatic fun negInnerProduct(a: Any?, b: Any?): Any? = distance(a, b) { x, y, out -> borg.trikeshed.lib.floatp.dot(x, 1, x.size, y, out); -out[0].toDouble() }

    private inline fun distance(a: Any?, b: Any?, kernel: (FloatArray, FloatArray, FloatArray) -> Double): Any? {
        val x = vectorOf(a) ?: return null
        val y = vectorOf(b) ?: return null
        require(x.size == y.size) { "different vector dimensions ${x.size} and ${y.size}" }
        return kernel(x, y, FloatArray(1))
    }

    /** `value::type` for the types the SQL surfaces share; null casts to null. */
    @JvmStatic fun cast(value: Any?, type: String): Any? = castTo(value, type)

    /** pg `->` / `->>`, DuckDB `->`, Snowflake `:`; [path] is a `JsPath` (`Series<JsPathElement>`). */
    @Suppress("UNCHECKED_CAST")
    @JvmStatic fun path(value: Any?, path: Any?, text: Boolean): Any? = navigate(value, path as Series<JsPathElement>, text)
}
