// Kotlin's language-level helpers as TrikeShed writes them: Pair and Triple, the unsigned conversions of an Any?, and the
// scoping calls (let, with, run, also, apply) whose lambda the lowering runs where it stands.
package kotlin

public data class Pair<out A, out B>(public val first: A, public val second: B)

public infix fun <A, B> A.to(that: B): Pair<A, B> = Pair(this, that)

public data class Triple<out A, out B, out C>(public val first: A, public val second: B, public val third: C)

@Suppress("UNCHECKED_CAST")
inline fun <T, R> T.let(block: (T) -> R): R = block(this)

inline fun <T> T.also(block: (T) -> Unit): T { block(this); return this }

inline fun <T> T.apply(block: T.() -> Unit): T { block(); return this }

inline fun <T, R> T.run(block: T.() -> R): R = block()

inline fun <R> run(block: () -> R): R = block()

inline fun <T> with(receiver: T, block: T.() -> Unit): T { receiver.block(); return receiver }

inline fun <T, R> with(receiver: T, block: (T) -> R): R = block(receiver)

inline fun <T> T.takeIf(predicate: (T) -> Boolean): T? = if (predicate(this)) this else null

inline fun <T> T.takeUnless(predicate: (T) -> Boolean): T? = if (!predicate(this)) this else null

inline fun repeat(times: Int, action: (Int) -> Unit) { var i = 0; while (i < times) { action(i); i = i + 1 } }

@Suppress("UNCHECKED_CAST")
fun Any?.toString(): String = if (this == null) "null" else (this as Any).toString()

fun <T> require(value: Boolean, lazyMessage: () -> Any) { if (!value) throw IllegalArgumentException(lazyMessage().toString()) }
fun require(value: Boolean) { if (!value) throw IllegalArgumentException("Failed requirement.") }
fun <T : Any> requireNotNull(value: T?, lazyMessage: () -> Any): T = if (value == null) throw IllegalArgumentException(lazyMessage().toString()) else value
fun <T : Any> requireNotNull(value: T?): T = if (value == null) throw IllegalArgumentException("Required value was null.") else value
fun check(value: Boolean, lazyMessage: () -> Any) { if (!value) throw IllegalStateException(lazyMessage().toString()) }
fun check(value: Boolean) { if (!value) throw IllegalStateException("Check failed.") }
fun <T : Any> checkNotNull(value: T?, lazyMessage: () -> Any): T = if (value == null) throw IllegalStateException(lazyMessage().toString()) else value
fun <T : Any> checkNotNull(value: T?): T = if (value == null) throw IllegalStateException("Required value was null.") else value
fun error(message: Any): Nothing = throw IllegalStateException(message.toString())
fun TODO(reason: String = "An operation is not implemented."): Nothing = throw IllegalStateException(reason)

// the comparator the sorts take: an object with a compare method, not a Java functional interface
interface Comparator<T> {
    fun compare(a: T, b: T): Int
}
