package kotlin.internal

fun throwNoWhenBranchMatchedException(message: Any): Nothing = throw IllegalStateException("when branch not matched: $message")
