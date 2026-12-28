// the compiler's own throws for an exhaustive when the Kotlin front end did not fold: the call names it emits
package kotlin.internal

fun throwNoWhenBranchMatchedException(message: Any): Nothing = throw IllegalStateException("when branch not matched: $message")
