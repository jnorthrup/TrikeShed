package kotlin.internal.ir


fun throwNoWhenBranchMatchedException(message: Any): Nothing = throw IllegalStateException("when branch not matched: $message")

fun noWhenBranchMatchedException(): Nothing = throw IllegalStateException("when branch matched none of its branches")
