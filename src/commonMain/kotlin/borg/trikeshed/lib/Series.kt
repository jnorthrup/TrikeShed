@file:Suppress("UNCHECKED_CAST", "ObjectPropertyName", "NonAsciiCharacters", "FunctionName")
@file:OptIn(ExperimentalUnsignedTypes::class)

package borg.trikeshed.lib

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.isam.meta.IOMemento
import kotlin.jvm.JvmInline
import kotlin.jvm.JvmName
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min


/** this is an alpha conversion however the type erasure forces inlining here for Arrays as a holdover from java
 *   */
inline infix fun <X, C> Array<X>.α(crossinline xform: (X) -> C): Series<C> = size j { i: Int -> xform(this[i]) }


/**
 * provides unbounded access to first and last rows beyond the existing bounds of 0 until size
 */
val <T> Series<T>.infinite: Series<T>
    get() = Int.MAX_VALUE j { x: Int ->
        when {
            x < 0 -> this[0]
            x >= size -> this[size - 1]
            else -> this[x]
        }
    }

/**
 * index by enum
 */
operator fun <S, E : Enum<E>> Join<Int, (Int) -> S>.get(e: E): S = get(e.ordinal)

/** Series toList
 * @return an AbstractList<T> of the Series<T>
 */
fun <T> Series<T>.toList(): AbstractList<T> = object : AbstractList<T>() {
    override val size: Int = a
    override fun get(index: Int): T = b(index)
}

fun Series<Byte>.toArray(): ByteArray = ByteArray(size, ::get)

fun Series<Char>.toArray(): CharArray = CharArray(size, ::get)

fun Series<Int>.toArray(): IntArray = IntArray(size, ::get)

fun Series<Boolean>.toArray(): BooleanArray = BooleanArray(size, ::get)

fun Series<Long>.toArray(): LongArray = LongArray(size, ::get)

fun Series<Float>.toArray(): FloatArray = FloatArray(size, ::get)

fun Series<Double>.toArray(): DoubleArray = DoubleArray(size, ::get)

fun Series<Short>.toArray(): ShortArray = ShortArray(size, ::get)

inline fun <reified T> Series<T>.toArray(): Array<T> = Array(size, ::get)

fun <T> Array<T>.toSeries(): Join<Int, (Int) -> T> = size j ::get


//clockwise circle arrow unicode character is ↻ (U+21BB)
//counterclockwise circle arrow  unicode character is  ↺ (U+21BA)

//which one above denotes right identity function?  the clockwise one, so the right identity function is the clockwise circle arrow
//which one above denotes left identity function?  the counterclockwise one, so the left identity function is the counterclockwise circle arrow

//left identity function is the counterclockwise circle arrow

//according to openai Codex:
// in kotlin, val a: ()->B  wraps a B.  in lambda calculus which is left identity ?  in kotlin, a: ()->B  is right identity.  left identity is: val a: ()->B = { b }  right identity is:  val a: ()->B = b

// leftIdentity / ↻ / rightIdentity defined in Join.kt (zTrike canonical)

inline infix fun <C> IntArray.α(crossinline m: (Int) -> C): Series<C> = this.size j { m(this[it]) }

inline infix fun <C> LongArray.α(crossinline m: (Long) -> C): Series<C> = this.size j { m(this[it]) }

inline infix fun <C> FloatArray.α(crossinline m: (Float) -> C): Series<C> = this.size j { m(this[it]) }

inline infix fun <C> DoubleArray.α(crossinline m: (Double) -> C): Series<C> = this.size j { m(this[it]) }

inline infix fun <C> ShortArray.α(crossinline m: (Short) -> C): Series<C> = this.size j { m(this[it]) }

inline infix fun <C> ByteArray.α(crossinline m: (Byte) -> C): Series<C> = this.size j { m(this[it]) }

inline infix fun <C> CharArray.α(crossinline m: (Char) -> C): Series<C> = this.size j { m(this[it]) }

inline infix fun <C> BooleanArray.α(crossinline m: (Boolean) -> C): Series<C> = this.size j { m(this[it]) }

/**
 * series get by iterable
 */
operator fun <T> Series<T>.get(index: Iterable<Int>): Series<T> = this[IntArray(index.count(), index::elementAt)]

/**
 * series get by Series<Int>
 */
operator fun <T> Series<T>.get(index: Series<Int>): Series<T> = this[IntArray(index.size) { index[it] }]

/**
 * series get by array
 */
operator fun <T> Series<T>.get(index: IntArray): Series<T> = index.size j { i: Int -> this[index[i]] }

/**
 * Return Series with elements excluded by indexes (killbag)
 */
operator fun <T> Series<T>.minus(killbag: Series<Int>): Series<T> {
    val n = size
    if (n == 0) return this
    val kSize = killbag.size
    if (kSize == 0) return this

    // Allocation-free linear scan over primitive integers
    val temp = IntArray(n)
    var count = 0
    for (i in 0 until n) {
        var excluded = false
        for (j in 0 until kSize) {
            if (killbag[j] == i) {
                excluded = true
                break
            }
        }
        if (!excluded) {
            temp[count++] = i
        }
    }

    val ints = if (count == n) temp else temp.copyOf(count)
    return this[ints]
}

// Series.get(IntRange) defined in Join.kt (zTrike canonical)

/** series get by int
 *
 * @param index the index to test and get
 * @return the element at the index or null if the index is out of bounds
 */
fun <T> Series<T>.getOrNull(i: Int): T? = if (i >= 0 && i < size) this[i] else null


 /** Infixed element access. Equivalent to `get(index)`.
 */
infix fun <T> Series<T>.at(index: Int): T = get(index)

/** Check if the Series contains [element]. */
operator fun <T> Series<T>.contains(element: T): Boolean {
    for (i in 0 until size) if (b(i) == element) return true
    return false
}

/**
 * fold for Series
 *
 */
fun <A, B> Series<A>.fold(z: B, f: (acc: B, A) -> B): B {
    var acc = z
    for (element in view) acc = f(acc, element)
    return acc
}

/** Fold a Series using a typed Reducer. */
fun <T, R> Series<T>.fold(r: Reducer<T, R>): R = fold(r.zero, r::combine)

/** Typed reducer interface: combines elements of type T into result type R. */
interface Reducer<in T, R> {
    val zero: R
    fun combine(acc: R, element: T): R
}

/** Untyped row reducer — kept for backward compatibility with Cursor.groupBy(IntArray, RowReducer). */
typealias RowReducer = (Any?, Any?) -> Any?


/**
 * runningfold function for Series (like fold but with the index)
 *
 * because the Series is lazy this is a bit more complicated than it would be for a list
 */
fun <A, B> Series<A>.runningfold(initial: B, f: (acc: B, A, Int) -> B): Series<B> = this.view.runningfold(initial, f)

/**
 * Binary Search for a sorted Series<Int>, with the convention of [IntArray.binarySearch] and every other binarySearch here:
 * the index of the value when it is in the Series, else -(insertion point) - 1, the insertion point being the index of the
 * first greater value (the size when none is; 0 for an empty Series).
 */
fun Series<Int>.binarySearch(t: Int): Int {
    var low = 0
    var high = size - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val cmp = this[mid].compareTo(t)
        when {
            cmp < 0 -> low = mid + 1
            cmp > 0 -> high = mid - 1
            else -> return mid // key found
        }
    }
    return -(low + 1)
}

/**splits a range into multiple parts for upstream reindexing utility
 * 0..11 / 3 produces [0..3, 4..7, 8..11].toSeries()
 *
 * in order to dereference these vectors, invert the applied order
 *  val r=(0 until 743 * 347 * 437) / 437 / 347 / 743
 *
 *  the order to access these is the r[..743][..347][..437]
 */
infix operator fun IntRange.div(denominator: Int): Series<IntRange> {
    val subSize = (last - first + 1) / denominator
    return denominator j { x: Int ->
        val lower = first + subSize * x
        // the last part takes the remainder, as Series.div does
        lower..(if (x == denominator - 1) last else lower + subSize - 1)
    }
}

operator fun <T> Series<T>.div(d: Int): Series<Series<T>> { //split into d parts
    val subSize = size / d
    val remainder = size % d
    return d j { x: Int ->
        val offset = x * subSize
        val partSize = subSize + if (x == d - 1 && remainder > 0) remainder else 0
        partSize j { i: Int ->
            this[i + offset]
        }
    }
}


fun IntArray.binarySearch(i: Int): Int {
    var low = 0
    var high = size - 1

    while (low <= high) {
        val mid = (low + high) ushr 1
        val midVal = this[mid]
        val cmp = midVal.compareTo(i)
        when {
            cmp < 0 -> low = mid + 1
            cmp > 0 -> high = mid - 1
            else -> return mid // key found
        }
    }
    return -(low + 1)
}

/**
 * Series->Set */
fun <S> Join<Int, (Int) -> S>.toSet(opt: MutableSet<S>? = null): MutableSet<S> = (
    opt
        ?: LinkedHashSet(size)
    ).also { hs -> hs.addAll(this.view) }

// Series iterator for use in for loops
operator fun <A> Series<A>.iterator(): Iterator<A> = object : Iterator<A> {
   var current = 0
    override fun hasNext(): Boolean = current < size
    override fun next(): A {
        if (!hasNext()) throw NoSuchElementException()
        val result = this@iterator[current]
        current++
        return result
    }
}


// IterableSeries + view + ▶ defined here (canonical home in Series.kt)

@JvmInline
value class IterableSeries<A>(val s: Series<A>) : Iterable<A>, Series<A> by s {
    override fun iterator(): Iterator<A> = object : Iterator<A> {
        private var i = 0
        override fun hasNext(): Boolean = i < s.size
        override fun next(): A = s[i++]
    }
}

/** Wrap as Iterable. */
val <T> Series<T>.view: IterableSeries<T>
    get() = this as? IterableSeries ?: IterableSeries(this)

/** Big bright iterable accessor — `▶` is the canonical symbol for iteration. */
@Suppress("ObjectPropertyName")
val <T> Series<T>.`▶`: IterableSeries<T>
    get() = view

infix operator fun <T> IterableSeries<T>.contains(x: Char): Boolean = this.any { x == it }
infix operator fun <T> Series<T>.contains(it: Char): Boolean = this.`▶` contains it

/***
 * IntHeap is a heap of integers
 */
class IntHeap(series: Series<Int>) {
   var heap: IntArray = IntArray(series.size)
   var size = 0

    init {
        for (i in series) add(i)
    }

    fun add(i: Int) {
        if (size == heap.size) {
            val newHeap = IntArray(heap.size * 2)
            for (j in heap.indices)
                newHeap[j] = heap[j]
            heap = newHeap
        }
        heap[size] = i
        size++
        var j = size - 1
        while (j > 0) {
            val parent = (j - 1) ushr 1
            if (heap[parent] <= heap[j]) {
                break
            }
            val temp = heap[parent]
            heap[parent] = heap[j]
            heap[j] = temp
            j = parent
        }
    }

    fun remove(): Int {
        val result = heap[0]
        size--
        heap[0] = heap[size]
        var j = 0
        while (true) {
            val left = (j shl 1) + 1
            val right = left + 1
            if (left >= size) {
                break
            }
            val min = if (right >= size || heap[left] <= heap[right]) left else right
            if (heap[j] <= heap[min]) {
                break
            }
            val temp = heap[j]
            heap[j] = heap[min]
            heap[min] = temp
            j = min
        }
        return result
    }

    fun isEmpty(): Boolean = size == 0
}

fun <T> List<T>.toSeries(): Series<T> = size j ::get

/** Alias for List<T>.toSeries() — bridges from legacy List-based construction. */
fun <T> seriesOf(list: List<T>): Series<T> = list.toSeries()

/** Alias for List<Any?>.toSeries() — bridges from legacy nullable List construction. */
@Suppress("UNCHECKED_CAST")
fun seriesOfAny(list: List<Any?>): Series<Any?> = list.toSeries()

fun ByteArray.toSeries(): Series<Byte> = ByteArraySeries(this)

/**
 * A ByteArray as a Series, a live view as `size j ::get` is: readers that know this class take [bytes] after one type
 * test instead of a boxed oracle call per byte.
 */
class ByteArraySeries(val bytes: ByteArray) : Joined<Int, (Int) -> Byte>(bytes.size, bytes::get)
fun ShortArray.toSeries(): Series<Short> = size j ::get
fun IntArray.toSeries(): Series<Int> = size j ::get
fun LongArray.toSeries(): Series<Long> = size j ::get
fun FloatArray.toSeries(): Series<Float> = size j ::get
fun DoubleArray.toSeries(): Series<Double> = size j ::get
fun CharArray.toSeries(): Series<Char> = size j ::get
fun BooleanArray.toSeries(): Series<Boolean> = size j ::get
fun UIntArray.toSeries(): Series<UInt> = size j ::get
fun String.toSeries(): Series<Char> = length j ::get

fun ClosedRange<Int>.toSeries(): Series<Int> = (endInclusive - start + 1) j { i: Int -> i + start }
fun <T> Sequence<T>.toSeries(): Series<T> = toList().toSeries()
fun <T> Series<T>.toSequence(): Sequence<T> = Sequence { iterator() }

// Bolt: inline map extensions to avoid allocating intermediate lists for Series operations.
inline fun <T, R> Series<T>.map(transform: (T) -> R): List<R> {
    val result = ArrayList<R>(size)
    for (i in 0 until size) result.add(transform(this[i]))
    return result
}
inline fun <T, R> Series<T>.mapIndexed(transform: (Int, T) -> R): List<R> {
    val result = ArrayList<R>(size)
    for (i in 0 until size) result.add(transform(i, this[i]))
    return result
}

/** Materialize any Collection into a Series by copying into a List first. */
fun <T> Collection<T>.toSeries(): Series<T> = toList().let { list -> list.size j list::get }

/** Materialize a Set into a Series. Order preserved for LinkedHashSet; arbitrary for HashSet. */
fun <T> Set<T>.toSeries(): Series<T> = toList().let { list -> list.size j list::get }

fun <T> Series<T>.last(): T {
    require(size > 0) { "last() on empty Series" }
    return this[size.dec()]
}

fun <B> Series<B>.isNotEmpty(): Boolean = size > 0
fun <B> Series<B>.first(): B = this[0] //naming is _a little bit_ confusing with the pair overloads so it stays a function

fun <B> Series<B>.drop(front: Int): Series<B> = get(min(front, size) until size)
fun <B> Series<B>.dropLast(back: Int): Series<B> = get(0 until max(0, size - back))
fun <B> Series<B>.take(exclusiveEnd: Int): Series<B> = get(0 until min(exclusiveEnd, size))

//series foreachIndexed
// Bolt: inline to prevent lambda object allocations
inline fun <T> Series<T>.forEachIndexed(action: (index: Int, T) -> Unit): Unit { var index = 0; for (item in this.view) action(index++, item) }

//series foreach
// Bolt: inline to prevent lambda object allocations
inline fun <T> Series<T>.forEach(action: (T) -> Unit): Unit { for (item in this.view) action(item) }

fun <T> Series<T>.isEmpty(): Boolean = a == 0

fun <T> Series<T>.reversed(): Series<T> {
    val szCapture = size.dec()
    return size j { it: Int -> this.b((szCapture - it)) }
}

object EmptySeries : Series<Nothing> by 0 j { _ -> throw NoSuchElementException("empty Series Access Violation") }

inline fun<reified T>  emptySeries(): Series< T> = EmptySeries as Series<T>

/**
 * Parse an optionally signed decimal Long, as [String.toLong] does: at least one digit, nothing but digits, and a value
 * that fits (Long.MIN_VALUE included); a [NumberFormatException] otherwise.
 */
fun Series<Char>.parseLong(): Long {
    var x = 0
    var negative = false
    if (size > 0) when (this[0]) {
        '-' -> { negative = true; x++ }
        '+' -> x++
    }
    if (x == size) throw NumberFormatException("No digits to parse as a Long")
    // accumulate toward the sign, so that Long.MIN_VALUE has no positive twin to overflow
    val limit = if (negative) Long.MIN_VALUE else -Long.MAX_VALUE
    var r = 0L
    while (x < size) {
        val digit = this[x] - '0'
        if (digit < 0 || digit > 9) throw NumberFormatException("Invalid character '${this[x]}' in a Long")
        if (r < limit / 10) throw NumberFormatException("Long out of range")
        r *= 10
        if (r < limit + digit) throw NumberFormatException("Long out of range")
        r -= digit
        x++
    }
    return if (negative) r else -r
}


fun Series<Char>.parseIsoDateTime(): kotlinx.datetime.LocalDateTime {
    val year = this[0..3].parseLong().toInt()
    val month = this[5..6].parseLong().toInt()
    val day = this[8..9].parseLong().toInt()
    val hour = this[11..12].parseLong().toInt()
    val minute = this[14..15].parseLong().toInt()
    val second = this[17..18].parseLong().toInt()
    val nanosecond = this[20..26].parseLong().toInt()
    return kotlinx.datetime.LocalDateTime(year, month, day, hour, minute, second, nanosecond)
}

fun Series<Char>.encodeToByteArray(): ByteArray {
    // Encode a valid UTF-16 pair as one UTF-8 scalar. Preserve the existing
    // three-byte treatment of an isolated surrogate for callers of this low-level API.
    val count = size
    val r = ByteArray(count * 3)
    var x = 0
    var out = 0
    var pending: Int? = null
    while (x < count || pending != null) {
        var c = pending?.also { pending = null } ?: this[x++].code
        if (c in 0xD800..0xDBFF && x < count) {
            val next = this[x++].code
            if (next in 0xDC00..0xDFFF) {
                c = 0x10000 + ((c - 0xD800) shl 10) + (next - 0xDC00)
                r[out++] = (0xF0 or (c shr 18)).toByte()
                r[out++] = (0x80 or ((c shr 12) and 0x3F)).toByte()
                r[out++] = (0x80 or ((c shr 6) and 0x3F)).toByte()
                r[out++] = (0x80 or (c and 0x3F)).toByte()
                continue
            }
            pending = next
        }
        when {
            c < 0x80 -> r[out++] = c.toByte()
            c < 0x800 -> {
                r[out++] = (0xC0 or (c shr 6)).toByte()
                r[out++] = (0x80 or (c and 0x3F)).toByte()
            }
            else -> {
                r[out++] = (0xE0 or (c shr 12)).toByte()
                r[out++] = (0x80 or ((c shr 6) and 0x3F)).toByte()
                r[out++] = (0x80 or (c and 0x3F)).toByte()
            }
        }
    }
    return r.copyOf(out)
}

//opposite method to build a charSeries from byte[]
fun ByteArray.decodeToChars(): Series<Char> = toSeries().decodeUtf8(/*CharArray(size)*/)


fun Series<Char>.parseIsoDate(): kotlinx.datetime.LocalDate {
    val year = this[0..3].parseLong().toInt()
    val month = this[5..6].parseLong().toInt()
    val day = this[8..9].parseLong().toInt()
    return kotlinx.datetime.LocalDate(year, month, day)
}

fun Series<Char>.asString(upto: Int = Int.MAX_VALUE): String {
    if (size == 0) return ""
    val effectiveSize = minOf(size, upto)
    return try {
        this.take(effectiveSize).encodeToByteArray().decodeToString()
    } catch (e: Exception) {
        ""
    }
}

/** The powers of ten a Double holds exactly (10^0 to 10^22): a table, not `pow`, whose last bit a platform's libm decides. */
val EXACT_POWERS_OF_TEN = doubleArrayOf(
    1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11,
    1e12, 1e13, 1e14, 1e15, 1e16, 1e17, 1e18, 1e19, 1e20, 1e21, 1e22,
)

/** parse a double or throw an exception
 *
 * The text is an optional sign, digits with at most one point, and an optional exponent with its own optional sign and at
 * least one digit; at least one digit comes before any exponent. A mantissa below 2^53 with a decimal scale within 10^22
 * is one exactly rounded multiplication or division of two exact doubles; any other text is handed, once checked, to
 * [String.toDouble], which rounds correctly. "-0" is 0.0, as it always was here.
 *
 * @return Double
 */
fun Series<Char>.parseDouble(): Double {
    var x = 0
    var isNegative = false
    var mantissa = 0.0
    var exact = true
    var digits = 0
    var hasDecimal = false
    var exponentSign = 1
    var exponentValue = 0
    var exponentDigits = 0
    var digitsAfterDecimal = 0

    if (size > 0) when (this[0]) {
        '-' -> { isNegative = true; x++ }
        '+' -> x++
    }

    var afterE = false
    while (x < size) {
        when (val c = this[x]) {
            'E', 'e' -> {
                require(!afterE) { "Invalid second exponent" }
                require(digits > 0) { "No digits before the exponent" }
                afterE = true
                x++
                if (x < size) when (this[x]) {
                    '-' -> { exponentSign = -1; x++ }
                    '+' -> x++
                }
                while (x < size && this[x] in '0'..'9') {
                    // far past any Double's range: stop counting, the value stays far past it
                    if (exponentValue < 1_000_000) exponentValue = exponentValue * 10 + (this[x] - '0')
                    exponentDigits++
                    x++
                }
                require(exponentDigits > 0) { "No digits in the exponent" }
            }

            '.' -> {
                require(!hasDecimal) { "Invalid second decimal point" }
                require(!afterE) { "Invalid decimal point behind exponent" }
                hasDecimal = true
                x++
            }

            in '0'..'9' -> {
                digits++
                if (exact) {
                    val next = mantissa * 10 + (c - '0')
                    if (next < 9007199254740992.0) mantissa = next else exact = false
                }
                if (hasDecimal) digitsAfterDecimal++
                x++
            }

            else -> throw NumberFormatException("Invalid character at '$c'")
        }
    }
    require(digits > 0) { "No digits to parse as a Double" }
    val scale = exponentSign * exponentValue - digitsAfterDecimal
    val magnitude = when {
        exact && scale in -22..22 -> if (scale < 0) mantissa / EXACT_POWERS_OF_TEN[-scale] else mantissa * EXACT_POWERS_OF_TEN[scale]
        else -> abs(asString().toDouble())
    }
    return if (isNegative && magnitude != 0.0) -magnitude else magnitude
}

/** parse a double or return null if not a valid double.
 *
 * @return Double?
 */
fun Series<Char>.parseDoubleOrNull(): Double? = try {
    parseDouble()
} catch (e: Throwable) {
    null
}


//  --- ported from Columnar ---
/**
 * Returns a list of pairs built from the elements of `this` array and the [other] array with the same index.
 * The returned list has length of the shortest collection.
 *
 * @sample samples.collections.Iterables.Operations.zipIterable
 */
infix fun <T, R> List<T>.zip(other: Series<R>): List<Join<T, R>> =
    zip(other.view) { a: T, b: R -> a j b }

@JvmName("vvzip2")
@Suppress("UNCHECKED_CAST")
infix fun <T, O, R : Series2<T, O>> Series<T>.zip(o: Series<O>): R =
    ReifiedSplitSeries2(this, o) as R


fun <T : Comparable<T>> Series<T>.startsWith(other: Series<T>): Boolean = shortestLength(other) == other.size

fun <T> Series<T>.zipWithNext(): Series<Twin<T>> = size.dec() j { x: Int -> this[x] j this[x + 1] }

/**
 * zipWithNext with an [AutoTwinContext] that accumulates strategy data.
 *
 * The context probes the first element's runtime type and locks in a
 * monomorphic packer, eliminating per-element [is] checks for the
 * remainder of the Series.  Use when the Series is known to be
 * homogeneous and denser than the generic [autoTwin] fallback.
 */
fun <T> Series<T>.zipWithNext(ctx: AutoTwinContext<T>): Series<Twin<T>> =
    size.dec() j { x: Int -> ctx.pack(this[x], this[x + 1]) }


fun <T> Series<T>.compareTo(other: Series<T>, comparator: Comparator<T>): Int {
    val shortestLength = min(this.size, other.size)
    var i = 0
    while (i < shortestLength) {
        val c = comparator.compare(this[i]!!, other[i]!!)
        if (c != 0) return c
        i++
    }
    return this.size.compareTo(other.size)
}

fun <T : Comparable<T>> Series<T>.compareTo(other: Series<T>): Int {
    val shortestLength = min(this.size, other.size)
    var i = shortestLength(other)
    while (i < shortestLength) {
        val c = this[i].compareTo(other[i])
        if (c != 0) return c
        i++
    }
    return this.size.compareTo(other.size)
}
fun <T : Comparable<T>> Series<T>.shortestLength(other: Series<T>): Int {
    val shortestLength = min(this.size, other.size)
    var i = 0
    while (i < shortestLength && this[i] == other[i]) i++
    return i
}

//comparable series - CSeries + cpb defined in Join.kt (zTrike canonical)

fun <T : Comparable<T>> Series<T>.commonPrefixWith(other: Series<T>): Series<T> =
    if (size == 0) this else this[0 until shortestLength(other)]

fun <T> Series<T>.firstOrNull(): T? = if (size == 0) null else this[0]


fun Series<Char>.parseLongOrNull(): Long? {
    // Use TypeEvidence to decide whether this Series looks like an integer-like value.
    val evidence = TypeEvidence.sample(this)
    val deduced = TypeEvidence.deduce(evidence)
    return when (deduced) {
        IOMemento.IoByte,
        IOMemento.IoUByte,
        IOMemento.IoShort,
        IOMemento.IoUShort,
        IOMemento.IoInt,
        IOMemento.IoUInt,
        IOMemento.IoLong,
        IOMemento.IoULong -> try {
            this.parseLong()
        } catch (e: Throwable) {
            null
        }
        else -> null
    }
}

fun <T> Series<T>.filter(pred: (T) -> Boolean): Series<T> {
    // Lazy-first (PRELOAD port gap): the match scan runs once, on first access of
    // size or element, not at call time — filter chains compose without paying
    // for branches never read. The memoized IntArray is the K `where` vector.
    val matches: Lazy<IntArray> = lazy {
        var count = 0
        var indices = IntArray(minOf(this.size, 16).coerceAtLeast(1))
        for (i in 0 until this.size) {
            if (pred(this[i])) {
                if (count == indices.size) {
                    indices = indices.copyOf(indices.size * 2)
                }
                indices[count++] = i
            }
        }
        if (count == indices.size) indices else indices.copyOf(count)
    }
    return object : Join<Int, (Int) -> T> {
        override val a: Int get() = matches.value.size
        override val b: (Int) -> T get() = { i: Int -> this@filter[matches.value[i]] }
    }
}

/** Lazy unique (K's `?` / Arrow's unique): the first index of each value, scanned once and memoized, so it stays a Series. */
fun <T> Series<T>.unique(): Series<T> {
    val firsts: Lazy<IntArray> = lazy {
        val seen = LinkedHashSet<T>()
        var count = 0
        var indices = IntArray(minOf(this.size, 16).coerceAtLeast(1))
        for (i in 0 until this.size) {
            if (seen.add(this[i])) {
                if (count == indices.size) indices = indices.copyOf(indices.size * 2)
                indices[count++] = i
            }
        }
        if (count == indices.size) indices else indices.copyOf(count)
    }
    return object : Join<Int, (Int) -> T> {
        override val a: Int get() = firsts.value.size
        override val b: (Int) -> T get() = { i: Int -> this@unique[firsts.value[i]] }
    }
}

/** Fill and sort one buffer, then transfer it to the result. */
fun <T> Series<T>.sortedWith(comparator: Comparator<in T>): Series<T> {
    val result = SeriesBuffer<T>(size)
    for (value in this) result.add(value)
    result.sortWith(comparator)
    return result.drain()
}
