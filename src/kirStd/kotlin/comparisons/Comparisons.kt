// The comparators the sorts take, in the package Kotlin declares them in: compareBy, naturalOrder, reverseOrder.
package kotlin.comparisons

import kotlin.collections.BySelector
import kotlin.collections.NaturalOrder
import kotlin.collections.ReverseOrder

fun <T> compareBy(selector: (T) -> Comparable<*>?): Comparator<T> = BySelector<T>(selector)

fun <T> compareBy(vararg selectors: (T) -> Comparable<*>?): Comparator<T> =
    BySelector<T> { x ->
        for (s in selectors) { val v = s(x); if (v != null) return@BySelector v }
        null
    }

fun <T> compareByDescending(selector: (T) -> Comparable<*>?): Comparator<T> = Reverse(compareBy(selector))

class Reverse<T>(val base: Comparator<T>) : Comparator<T> {
    override fun compare(a: T, b: T): Int = base.compare(b, a)
}

@Suppress("UNCHECKED_CAST")
fun <T : Comparable<T>> naturalOrder(): Comparator<T> = NaturalOrder as Comparator<T>

@Suppress("UNCHECKED_CAST")
fun <T : Comparable<T>> reverseOrder(): Comparator<T> = ReverseOrder as Comparator<T>
