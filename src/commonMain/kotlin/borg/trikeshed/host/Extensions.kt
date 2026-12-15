package borg.trikeshed.host

/**
 * One call through an extension point: what an extension may read and change, and nothing else.
 * [result] set (even to null) means a before extension answered, so the original is skipped.
 * [exception] is the original's failure, held until the last after extension has seen it.
 * [extras] lives for this call only, for extensions to hand things to each other.
 */
class Call<A, R>(val func: (A) -> R, var arg: A) {
    var result: R? = null
        set(value) {
            field = value
            answered = true
        }

    var answered: Boolean = false
        private set

    var exception: Throwable? = null

    val extras: MutableMap<String, Any?> = mutableMapOf()

    /** One run of the chain starts here: a wrap that calls proceed again runs everything anew. */
    internal fun restart() {
        answered = false
        exception = null
    }
}

/**
 * An extension point: one function that others extend at load time, by name.
 *
 * - [before] extensions run first, in order; one may set [Call.result] to answer for the original,
 *   and every before still runs.
 * - The original runs unless a before answered; its failure is kept in [Call.exception].
 * - [after] extensions run next, in order, and see the result or the exception. An after that
 *   clears the exception must set a result.
 * - [wrap] extensions surround all of it: the lowest order is outermost, and a wrap may skip
 *   `proceed()` or call it again.
 * - An exception thrown by an extension is not caught: the extensions behind it do not run.
 *
 * [order] sorts extensions on one side only; equal orders keep registration order.
 */
class Extensible<A, R>(val name: String, private val func: (A) -> R) {
    private val befores = mutableListOf<Pair<Int, (Call<A, R>) -> Unit>>()
    private val afters = mutableListOf<Pair<Int, (Call<A, R>) -> Unit>>()
    private val wraps = mutableListOf<Pair<Int, (Call<A, R>, () -> R) -> R>>()

    fun before(order: Int = 0, extension: (Call<A, R>) -> Unit) {
        befores += order to extension
        befores.sortBy { it.first }
    }

    fun after(order: Int = 0, extension: (Call<A, R>) -> Unit) {
        afters += order to extension
        afters.sortBy { it.first }
    }

    fun wrap(order: Int = 0, extension: (Call<A, R>, () -> R) -> R) {
        wraps += order to extension
        wraps.sortBy { it.first }
    }

    fun call(arg: A): R {
        val call = Call(func, arg)
        val proceed: () -> R = {
            call.restart()
            for ((_, extension) in befores) extension(call)
            if (!call.answered) {
                try {
                    call.result = func(call.arg)
                } catch (t: Throwable) {
                    call.exception = t
                }
            }
            for ((_, extension) in afters) extension(call)
            call.exception?.let { throw it }
            @Suppress("UNCHECKED_CAST")
            call.result as R
        }
        var run: () -> R = proceed
        for ((_, extension) in wraps.reversed()) {
            val inner = run
            run = { extension(call) { inner() } }
        }
        return run()
    }
}
