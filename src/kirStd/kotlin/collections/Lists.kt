// TrikeShed's own collections: the Kotlin the lowered shell may call, written here and sharing no line with Kotlin's library
// (the memory the kir lowerer gives an object is one allocation of malloc; there is no libc here).
package kotlin.collections

interface Iterable<out T> {
    operator fun iterator(): Iterator<T>
}

interface Iterator<out T> {
    operator fun hasNext(): Boolean
    operator fun next(): T
}

interface MutableIterator<T> : Iterator<T> {
    fun remove()
}

interface Collection<out E> : Iterable<E> {
    val size: Int
    fun contains(element: @UnsafeVariance E): Boolean
}

interface MutableCollection<E> : Collection<E>, MutableIterable<E> {
    fun add(element: E): Boolean
    fun remove(element: E): Boolean
    fun clear()
}

interface MutableIterable<T> : Iterable<T> {
    override fun iterator(): MutableIterator<T>
}

interface List<out E> : Collection<E> {
    operator fun get(index: Int): E
    fun indexOf(element: @UnsafeVariance E): Int
    fun subList(fromIndex: Int, toIndex: Int): List<E>
}

interface Set<out E> : Collection<E> {
    override fun contains(element: @UnsafeVariance E): Boolean
}

interface MutableSet<E> : Set<E>, MutableCollection<E> {
    override fun add(element: E): Boolean
    override fun remove(element: E): Boolean
    override fun iterator(): MutableIterator<E>
}

interface MutableList<E> : List<E>, MutableCollection<E> {
    override operator fun get(index: Int): E
    override operator fun iterator(): MutableIterator<E>
    operator fun set(index: Int, element: E): E
    fun add(index: Int, element: E): Unit
    fun removeAt(index: Int): E
}


class KIterator<E>(val xs: KList<E>) : MutableIterator<E> {
    var at: Int = 0
    override fun hasNext(): Boolean = at < xs.n
    override fun next(): E = if (at < xs.n) xs[at++] else throw IllegalStateException("no next")
    override fun remove() { xs.removeAt(at - 1); at = at - 1 }
}

class KListIterator<E>(val xs: KList<E>, var at: Int) : MutableListIterator<E> {
    override fun hasNext(): Boolean = at < xs.n
    override fun next(): E = xs[at++]
    override fun hasPrevious(): Boolean = at > 0
    override fun previous(): E = xs[--at]
    override fun nextIndex(): Int = at
    override fun previousIndex(): Int = at - 1
    override fun remove() { xs.removeAt(--at) }
    override fun set(e: E) { xs[at - 1] = e }
    override fun add(e: E) { xs.add(at, e); at = at + 1 }
}

class KList<E>(n: Int = 4) : MutableList<E> {
    var cells: Array<Any?> = Array<Any?>(if (n < 4) 4 else n) { null }
    var n: Int = 0
    override val size: Int get() = n
    override operator fun get(index: Int): E {
        if (index < 0 || index >= n) throw IndexOutOfBoundsException("index $index, size $n")
        return cells[index] as E
    }
    override operator fun set(index: Int, element: E): E {
        if (index < 0 || index >= n) throw IndexOutOfBoundsException("index $index, size $n")
        val was = cells[index] as E
        cells[index] = element
        return was
    }
    override fun add(element: E): Boolean {
        if (n == cells.size) {
            val bigger = Array<Any?>(cells.size * 2) { null }
            for (i in 0 until n) bigger[i] = cells[i]
            cells = bigger
        }
        cells[n++] = element
        return true
    }
    override fun add(index: Int, element: E) {
        if (index < 0 || index > n) throw IndexOutOfBoundsException("index $index, size $n")
        add(element)
        var i = n - 1
        while (i > index) { cells[i] = cells[i - 1]; i = i - 1 }
        cells[index] = element
    }
    override fun removeAt(index: Int): E {
        if (index < 0 || index >= n) throw IndexOutOfBoundsException("index $index, size $n")
        val was = cells[index] as E
        var i = index
        while (i + 1 < n) { cells[i] = cells[i + 1]; i = i + 1 }
        cells[n - 1] = null
        n = n - 1
        return was
    }
    override fun contains(element: E): Boolean = indexOf(element) >= 0
    override fun isEmpty(): Boolean = n == 0
    override fun containsAll(elements: Collection<*>): Boolean { for (e in elements) if (!hasCell(e)) return false; return true }
    fun hasCell(e: Any?): Boolean { for (i in 0 until n) if (cells[i] == e) return true; return false }
    override fun addAll(elements: Collection<E>): Boolean {
        val pending = KList<E>(if (elements.size < 4) 4 else elements.size)
        for (e in elements) pending.add(e)
        var changed = false
        for (e in pending) if (add(e)) changed = true
        return changed
    }
    override fun addAll(index: Int, elements: Collection<E>): Boolean {
        val pending = KList<E>(if (elements.size < 4) 4 else elements.size)
        for (e in elements) pending.add(e)
        var changed = false
        var at = index
        for (e in pending) { add(at, e); at = at + 1; changed = true }
        return changed
    }
    override fun removeAll(elements: Collection<*>): Boolean { var changed = false; var i = n - 1; while (i >= 0) { if (inCollection(elements, cells[i])) { removeAt(i); changed = true }; i = i - 1 }; return changed }
    override fun retainAll(elements: Collection<*>): Boolean { var changed = false; var i = n - 1; while (i >= 0) { if (!inCollection(elements, cells[i])) { removeAt(i); changed = true }; i = i - 1 }; return changed }
    override fun lastIndexOf(element: Any?): Int { var i = n - 1; while (i >= 0) { if (cells[i] == element) return i; i = i - 1 }; return -1 }
    override fun listIterator(): MutableListIterator<E> = KListIterator(this, 0)
    override fun listIterator(index: Int): MutableListIterator<E> = KListIterator(this, index)
    override fun subList(fromIndex: Int, toIndex: Int): MutableList<E> { val l = KList<E>(toIndex - fromIndex); var i = fromIndex; while (i < toIndex) { l.add(this[i]); i = i + 1 }; return l }
    override fun remove(element: E): Boolean { val i = indexOf(element); if (i < 0) return false; removeAt(i); return true }
    override fun clear() {
        for (i in 0 until n) cells[i] = null
        n = 0
    }
    override fun indexOf(element: E): Int {
        for (i in 0 until n) if (cells[i] == element) return i
        return -1
    }
    override fun iterator(): MutableIterator<E> = KIterator(this)
    override fun toString(): String {
        val b = StringBuilder("[")
        for (i in 0 until n) { if (i > 0) b.append(", "); b.append(cells[i].toString()) }
        return b.append("]").toString()
    }
    override fun hashCode(): Int {
        var h = 1
        for (i in 0 until n) h = 31 * h + cellHash(cells[i])
        return h
    }
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is List<*>) return false
        if (other.size != n) return false
        for (i in 0 until n) if (cells[i] != other[i]) return false
        return true
    }
}

fun <T> mutableListOf(): MutableList<T> = KList()
fun <T> mutableListOf(vararg elements: T): MutableList<T> {
    val l = KList<T>(elements.size)
    for (i in 0 until elements.size) l.add(elements[i])
    return l
}
fun <T> listOf(): List<T> = KList()
fun <T> listOf(element: T): List<T> { val l = KList<T>(1); l.add(element); return l }
fun <T> listOf(vararg elements: T): List<T> { val l = KList<T>(elements.size); for (i in 0 until elements.size) l.add(elements[i]); return l }
fun <T> emptyList(): List<T> = KList()

fun inCollection(elements: Collection<*>, x: Any?): Boolean { for (e in elements) if (e == x) return true; return false }
fun <T> Collection<T>.isEmpty(): Boolean = size == 0
fun <T> Collection<T>.isNotEmpty(): Boolean = size != 0
fun <T> Collection<T>.containsAll(elements: Collection<T>): Boolean {
    for (e in elements) if (!contains(e)) return false
    return true
}
val <T> List<T>.lastIndex: Int get() = size - 1
fun <T> List<T>.getOrNull(index: Int): T? = if (index >= 0 && index < size) this[index] else null

fun <T> List<T>.last(): T = if (size == 0) throw IllegalStateException("empty list") else this[size - 1]
fun <T> List<T>.first(): T = if (size == 0) throw IllegalStateException("empty list") else this[0]
fun <T> List<T>.firstOrNull(): T? = if (size == 0) null else this[0]
fun <T> List<T>.lastOrNull(): T? = if (size == 0) null else this[size - 1]
fun <T> List<T>.firstOrNull(predicate: (T) -> Boolean): T? { for (x in this) if (predicate(x)) return x; return null }
fun <T> Iterable<T>.firstOrNull(predicate: (T) -> Boolean): T? { for (x in this) if (predicate(x)) return x; return null }
fun <T> List<T>.lastOrNull(predicate: (T) -> Boolean): T? { var i = size - 1; while (i >= 0) { if (predicate(this[i])) return this[i]; i = i - 1 }; return null }
fun <T> List<T>.singleOrNull(): T? = if (size == 1) this[0] else null
fun <T> List<T>.single(): T = if (size == 1) this[0] else throw IllegalStateException("single: $size")
fun <T> Iterable<T>.singleOrNull(): T? { var seen: T? = null; var one = false; for (x in this) { if (one) return null; seen = x; one = true }; return if (one) seen else null }
operator fun <T> MutableList<T>.plusAssign(element: T) { add(element) }
operator fun <T> MutableCollection<in T>.plusAssign(element: T) { add(element) }
operator fun <T> MutableCollection<in T>.plusAssign(elements: Iterable<T>) { for (e in elements) add(e) }
operator fun <T> MutableCollection<in T>.plusAssign(elements: Array<out T>) { for (e in elements) add(e) }
fun <T> Collection<T>.toMutableList(): MutableList<T> { val l = KList<T>(size); for (x in this) l.add(x); return l }
fun <T> Iterable<T>.toList(): List<T> = toMutableList()
fun <T> MutableCollection<T>.toList(): List<T> = toMutableList()
fun <T> Iterable<T>.toMutableList(): MutableList<T> { val l = KList<T>(); for (x in this) l.add(x); return l }
fun <T> Iterable<T>.toCollection(destination: MutableCollection<T>): MutableCollection<T> { for (x in this) destination.add(x); return destination }
fun <T> List<T>.reversed(): List<T> { val l = KList<T>(size); var i = size - 1; while (i >= 0) { l.add(this[i]); i = i - 1 }; return l }
fun <T> Iterable<T>.reversed(): List<T> { val l = toMutableList(); return (l as MutableList<T>).reversed() }
fun <T> Iterable<T>.filter(predicate: (T) -> Boolean): List<T> { val l = KList<T>(); for (x in this) if (predicate(x)) l.add(x); return l }
fun <T> Iterable<T>.filterNot(predicate: (T) -> Boolean): List<T> { val l = KList<T>(); for (x in this) if (!predicate(x)) l.add(x); return l }
fun <T> Iterable<T>.filterIndexed(predicate: (Int, T) -> Boolean): List<T> { val l = KList<T>(); var i = 0; for (x in this) { if (predicate(i, x)) l.add(x); i = i + 1 }; return l }
fun <T, C> Iterable<T>.map(transform: (T) -> C): List<C> { val l = KList<C>(); for (x in this) l.add(transform(x)); return l }
fun <T, R> Array<out T>.map(transform: (T) -> R): List<R> { val l = KList<R>(); for (x in this) l.add(transform(x)); return l }
fun <T, R> Iterable<T>.mapIndexed(transform: (Int, T) -> R): List<R> { val l = KList<R>(); var i = 0; for (x in this) { l.add(transform(i, x)); i = i + 1 }; return l }
fun <T, R : Any> Iterable<T>.mapNotNull(transform: (T) -> R?): List<R> { val l = KList<R>(); for (x in this) { val r = transform(x); if (r != null) l.add(r) }; return l }
fun <T, R> Iterable<T>.flatMap(transform: (T) -> Iterable<R>): List<R> { val l = KList<R>(); for (x in this) for (r in transform(x)) l.add(r); return l }
fun <T, R : Comparable<R>> Iterable<T>.sortedBy(selector: (T) -> R?): List<T> { val l = toMutableList(); l.sortWith(BySelector<T>(selector)); return l }
fun <T, R : Comparable<R>> MutableList<T>.sortBy(selector: (T) -> R?): Unit { sortWith(BySelector<T>(selector)) }
fun <T> MutableList<T>.sortWith(comparator: Comparator<T>): Unit {
    val a = this
    var i = 1
    while (i < a.size) {
        val v = a[i]
        var j = i - 1
        while (j >= 0 && comparator.compare(a[j], v) > 0) { a[j + 1] = a[j]; j = j - 1 }
        a[j + 1] = v
        i = i + 1
    }
}
fun <T> Iterable<T>.sortedWith(comparator: Comparator<T>): List<T> { val l = toMutableList(); l.sortWith(comparator); return l }
fun <T> Iterable<T>.sorted(): List<T> = sortedWith(NaturalOrder as Comparator<T>)
fun <T> Iterable<T>.sortedDescending(): List<T> = sortedWith(ReverseOrder as Comparator<T>)
fun <T> Iterable<T>.all(predicate: (T) -> Boolean): Boolean { for (x in this) if (!predicate(x)) return false; return true }
fun <T> Iterable<T>.any(predicate: (T) -> Boolean): Boolean { for (x in this) if (predicate(x)) return true; return false }
fun <T> Iterable<T>.any(): Boolean = iterator().hasNext()
fun <T> Iterable<T>.none(predicate: (T) -> Boolean): Boolean = !any(predicate)
fun <T> Iterable<T>.count(): Int { var n = 0; for (x in this) n = n + 1; return n }
fun <T> Iterable<T>.count(predicate: (T) -> Boolean): Int { var n = 0; for (x in this) if (predicate(x)) n = n + 1; return n }
fun <T, R> Iterable<T>.fold(initial: R, operation: (R, T) -> R): R { var acc = initial; for (x in this) acc = operation(acc, x); return acc }
fun <T, R> Array<out T>.fold(initial: R, operation: (R, T) -> R): R { var acc = initial; for (x in this) acc = operation(acc, x); return acc }
fun <T> Iterable<T>.reduce(operation: (T, T) -> T): T { val it = iterator(); if (!it.hasNext()) throw IllegalStateException("empty"); var acc = it.next(); while (it.hasNext()) acc = operation(acc, it.next()); return acc }
fun <T> Iterable<T>.forEach(action: (T) -> Unit) { for (x in this) action(x) }
fun <T> Iterable<T>.forEachIndexed(action: (Int, T) -> Unit) { var i = 0; for (x in this) { action(i, x); i = i + 1 } }
fun <T> Iterable<T>.take(n: Int): List<T> { val l = KList<T>(); var i = 0; for (x in this) { if (i >= n) break; l.add(x); i = i + 1 }; return l }
fun <T> Iterable<T>.drop(n: Int): List<T> { val l = KList<T>(); var i = 0; for (x in this) { if (i >= n) l.add(x); i = i + 1 }; return l }
fun <T> Iterable<T>.takeWhile(predicate: (T) -> Boolean): List<T> { val l = KList<T>(); for (x in this) { if (!predicate(x)) break; l.add(x) }; return l }
fun <T> Iterable<T>.dropWhile(predicate: (T) -> Boolean): List<T> { val l = KList<T>(); var dropping = true; for (x in this) { if (dropping && predicate(x)) {} else { dropping = false; l.add(x) } }; return l }
fun <T> List<T>.dropLast(n: Int): List<T> { val l = KList<T>(); var i = 0; val to = size - n; while (i < to) { l.add(this[i]); i = i + 1 }; return l }
fun <T> List<T>.takeLast(n: Int): List<T> { val l = KList<T>(); var i = size - n; if (i < 0) i = 0; while (i < size) { l.add(this[i]); i = i + 1 }; return l }
fun <T> Iterable<T>.distinct(): List<T> { val l = KList<T>(); for (x in this) if (indexOfL(l, x) < 0) l.add(x); return l }
fun <T, K> Iterable<T>.distinctBy(selector: (T) -> K): List<T> { val keys = KList<K>(); val l = KList<T>(); for (x in this) { val k = selector(x); if (indexOfL(keys, k) < 0) { keys.add(k); l.add(x) } }; return l }
fun <T> indexOfL(l: List<T>, x: T): Int { var i = 0; for (v in l) { if (v == x) return i; i = i + 1 }; return -1 }
fun <T> Iterable<T>.plus(element: T): List<T> { val l = toMutableList(); l.add(element); return l }
fun <T> Iterable<T>.plus(elements: Iterable<T>): List<T> { val l = toMutableList(); for (x in elements) l.add(x); return l }
fun <T> Iterable<T>.withIndex(): List<IndexedValue<T>> { val l = KList<IndexedValue<T>>(); var i = 0; for (x in this) { l.add(IndexedValue(i, x)); i = i + 1 }; return l }
data class IndexedValue<T>(val index: Int, val value: T)
fun <T> Iterable<T>.joinToString(separator: CharSequence = ", ", prefix: CharSequence = "", postfix: CharSequence = "", limit: Int = -1, truncated: CharSequence = "...", transform: ((T) -> CharSequence)? = null): String {
    val b = StringBuilder()
    b.append(prefix)
    var n = 0
    for (x in this) {
        if (limit >= 0 && n >= limit) { b.append(truncated); break }
        if (n > 0) b.append(separator)
        b.append(if (transform == null) x.toString() else transform(x).toString())
        n = n + 1
    }
    return b.append(postfix).toString()
}
fun <T> Iterable<T>.joinToString(separator: CharSequence = ", "): String = joinToString(separator, "", "", -1, "...", null)
fun <T> Iterable<T>.joinTo(buffer: StringBuilder, separator: CharSequence = ", ", prefix: CharSequence = "", postfix: CharSequence = "", limit: Int = -1, truncated: CharSequence = "...", transform: ((T) -> CharSequence)? = null): StringBuilder { return buffer.append(joinToString(separator, prefix, postfix, limit, truncated, transform)) }
fun <T> Iterable<T>.indexOfFirst(predicate: (T) -> Boolean): Int { var i = 0; for (x in this) { if (predicate(x)) return i; i = i + 1 }; return -1 }

object NaturalOrder : Comparator<Any?> {
    override fun compare(a: Any?, b: Any?): Int = compareAny(a, b)
}
object ReverseOrder : Comparator<Any?> {
    override fun compare(a: Any?, b: Any?): Int = compareAny(b, a)
}
// the order of the values a sort meets: Strings by char, the boxes by their number, a false before a true
fun compareAny(a: Any?, b: Any?): Int {
    if (a === b) return 0
    if (a == null) return -1
    if (b == null) return 1
    if (a is String) return if (b is String) compareStrings(a, b) else 1
    if (a is Int) return if (b is Int) cmpInt(a, b) else 1
    if (a is Long) return if (b is Long) cmpLong(a, b) else 1
    if (a is Char) return if (b is Char) cmpInt(a.code, b.code) else 1
    if (a is Boolean) return if (b is Boolean) (if (a == b) 0 else if (a) 1 else -1) else 1
    if (a is Short) return if (b is Short) cmpInt(a.toInt(), b.toInt()) else 1
    if (a is Byte) return if (b is Byte) cmpInt(a.toInt(), b.toInt()) else 1
    if (a is Double) return if (b is Double) cmpDouble(a, b) else 1
    if (a is Float) return if (b is Float) cmpFloat(a, b) else 1
    return 0
}
fun cmpInt(a: Int, b: Int): Int = if (a < b) -1 else if (a > b) 1 else 0
fun cmpLong(a: Long, b: Long): Int = if (a < b) -1 else if (a > b) 1 else 0
// Kotlin's order of a Double and a Float is total, -0.0 below 0.0 and NaN above all: the order of their bits, a negative
// one's turned over
fun cmpDouble(a: Double, b: Double): Int { val x = a.toRawBits(); val y = b.toRawBits(); return cmpLong(x xor ((x shr 63) ushr 1), y xor ((y shr 63) ushr 1)) }
fun cmpFloat(a: Float, b: Float): Int { val x = a.toRawBits(); val y = b.toRawBits(); return cmpInt(x xor ((x shr 31) ushr 1), y xor ((y shr 31) ushr 1)) }
fun compareStrings(a: String, b: String): Int {
    val n = if (a.length < b.length) a.length else b.length
    for (i in 0 until n) { if (a[i] < b[i]) return -1; if (a[i] > b[i]) return 1 }
    return cmpInt(a.length, b.length)
}
// a box's hash as the JVM's default ones: an Int its value, a Long its two halves, a true 1231
fun cellHash(v: Any?): Int {
    if (v == null) return 0
    if (v is Int) return v
    if (v is Boolean) return if (v) 1231 else 1237
    if (v is Char) return v.code
    if (v is Long) return (v xor (v ushr 32)).toInt()
    if (v is Byte) return v.toInt()
    if (v is Short) return v.toInt()
    if (v is String) return v.hashCode()
    return 0
}
fun <T> Comparator<T>.reversed(): Comparator<T> = ReversedComparator(this)
class ReversedComparator<T>(val base: Comparator<T>) : Comparator<T> {
    override fun compare(a: T, b: T): Int = base.compare(b, a)
}
fun <T> compareBy(selector: (T) -> Any?): Comparator<T> = BySelector(selector)
class BySelector<T>(val selector: (T) -> Any?) : Comparator<T> {
    override fun compare(a: T, b: T): Int = compareAny(selector(a), selector(b))
}

fun <T> MutableCollection<in T>.addAll(elements: Iterable<T>): Boolean {
    val pending = KList<T>()
    for (ele in elements) pending.add(ele)
    var changed = false
    for (ele in pending) if (add(ele)) changed = true
    return changed
}

fun <T> Collection<T>.plus(elements: Iterable<T>): List<T> { val l = toMutableList(); for (x in elements) l.add(x); return l }
fun <T> Collection<T>.plus(element: T): List<T> { val l = toMutableList(); l.add(element); return l }

/** The characters of a text, one after the other: what a `for` over it asks. */
class CharIterator(val text: CharSequence) : Iterator<Char> {
    var at: Int = 0
    override operator fun hasNext(): Boolean = at < text.length
    override operator fun next(): Char { if (at >= text.length) throw NoSuchElementException("no next"); val c = text[at]; at = at + 1; return c }
}

fun <T> List<T>.indexOfFirst(predicate: (T) -> Boolean): Int { for (i in 0 until size) if (predicate(this[i])) return i; return -1 }
@Suppress("BOUNDS_NOT_ALLOWED_IF_BOUNDED_BY_TYPE_PARAMETER")
inline fun <C, R> C.ifEmpty(defaultValue: () -> R): R where C : Collection<*>, C : R = if (isEmpty()) defaultValue() else this
