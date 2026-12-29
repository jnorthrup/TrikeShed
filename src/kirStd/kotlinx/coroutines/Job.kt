// Structured concurrency under kotlinx.coroutines' own names, written here: a Job and its children, a scope, launch, join,
// and the loop that runs what is ready.  There is one thread, so nothing here is locked, and what is resumed is run by the
// loop and never inside whoever resumed it: the stack does not grow with the length of a pipeline.
package kotlinx.coroutines

import kotlin.coroutines.*

typealias CancellationException = java.util.concurrent.CancellationException

/** What can go on, in the order it became so. */
internal object Dispatchable {
    private class Turn(val run: () -> Unit) { var next: Turn? = null }

    private var first: Turn? = null
    private var last: Turn? = null

    fun add(run: () -> Unit) {
        val turn = Turn(run)
        val l = last
        if (l == null) first = turn else l.next = turn
        last = turn
    }

    /** One of them run; false when there is none. */
    fun turn(): Boolean {
        val turn = first ?: return false
        first = turn.next
        if (first == null) last = null
        turn.run()
        return true
    }
}

interface Job : CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<Job>

    val isActive: Boolean
    val isCompleted: Boolean
    val isCancelled: Boolean
    fun cancel(cause: CancellationException?)
    suspend fun join()
}

interface CompletableJob : Job {
    fun complete(): Boolean
    fun completeExceptionally(exception: Throwable): Boolean
}

fun Job.cancel() { cancel(null) }

fun Job(parent: Job? = null): CompletableJob = JobNode(parent as JobNode?, false, false, true)

fun SupervisorJob(parent: Job? = null): CompletableJob = JobNode(parent as JobNode?, true, false, true)

/**
 * A job: over when its own work is and its children are. Its failure is its parent's, unless the parent [supervises] or the
 * job is a scope's, whose failure is thrown to who waits for the scope.
 */
internal class JobNode(
    private val parent: JobNode?,
    private val supervises: Boolean,
    private val hasBody: Boolean,
    private val propagates: Boolean,
) : AbstractCoroutineContextElement(Job), CompletableJob {
    /** Why it ends early. */
    var cause: Throwable? = null
        private set
    /** Where its body waits. */
    var suspended: CancellableContinuation<*>? = null
    private var worked: Boolean = false
    private var completed: Boolean = false
    private val children = mutableListOf<JobNode>()
    private val joiners = mutableListOf<CancellableContinuation<Unit>>()

    init {
        if (parent != null) {
            if (parent.completed || parent.cause != null) cause = CancellationException("Parent job is Cancelling")
            if (!parent.completed) parent.children.add(this)
            if (cause != null && !hasBody) finish(null)
        }
    }

    override val isActive: Boolean get() = !completed && cause == null
    override val isCompleted: Boolean get() = completed
    override val isCancelled: Boolean get() = cause != null

    override fun cancel(cause: CancellationException?) { stop(cause ?: CancellationException("Job was cancelled")) }

    override fun complete(): Boolean {
        if (worked) return false
        finish(null)
        return true
    }

    override fun completeExceptionally(exception: Throwable): Boolean {
        if (worked) return false
        stop(exception)
        return true
    }

    override suspend fun join() {
        if (!completed) suspendCancellableCoroutine<Unit> { joiners.add(it) }
        else currentCoroutineContext().ensureActive()
    }

    /** Its own work is over, with [failure] if that ended it. */
    fun finish(failure: Throwable?) {
        if (worked) return
        worked = true
        if (failure != null) stop(failure)
        settle()
    }

    private fun stop(failure: Throwable) {
        if (completed || cause != null) return
        cause = failure
        val told = if (failure is CancellationException) failure else CancellationException("Parent job is Cancelling")
        suspended?.cancel(told)
        for (child in children.toList()) child.stop(told)
        if (propagates && failure !is CancellationException) {
            if (parent == null || parent.supervises) println("Exception in coroutine: " + failure) else parent.stop(failure)
        }
        if (!hasBody) worked = true
        settle()
    }

    private fun settle() {
        if (completed || !worked || children.isNotEmpty()) return
        completed = true
        for (j in joiners) j.resumeWith(Result.success(Unit))
        if (parent != null) {
            parent.children.remove(this)
            parent.settle()
        }
    }
}

/** A suspension point that its Job's end ends too, with that as its failure. It goes on once. */
class CancellableContinuation<T> internal constructor(
    private val delegate: Continuation<T>,
    private val job: Job?,
) : Continuation<T> {
    private var settled: Boolean = false

    val isActive: Boolean get() = !settled
    override val context: CoroutineContext get() = delegate.context

    override fun resumeWith(result: Result<T>) {
        if (settled) return
        settled = true
        if (job != null) (job as JobNode).suspended = null
        Dispatchable.add { delegate.resumeWith(result) }
    }

    fun cancel(cause: Throwable) { resumeWith(Result.failure(cause)) }
}

suspend fun <T> suspendCancellableCoroutine(block: (CancellableContinuation<T>) -> Unit): T {
    val job = currentCoroutineContext()[Job]
    return suspendCoroutine { c ->
        val point = CancellableContinuation(c, job)
        val cause = if (job == null) null else (job as JobNode).cause
        if (cause != null) point.cancel(if (cause is CancellationException) cause else CancellationException("Parent job is Cancelling"))
        else {
            if (job != null) (job as JobNode).suspended = point
            block(point)
        }
    }
}

suspend fun currentCoroutineContext(): CoroutineContext = coroutineContext

fun CoroutineContext.ensureActive() {
    val job = this[Job]
    if (job == null || job.isActive || !job.isCancelled) return
    val cause = (job as JobNode).cause
    throw if (cause is CancellationException) cause else CancellationException("Parent job is Cancelling")
}

interface CoroutineScope {
    val coroutineContext: CoroutineContext
}

private class ContextScope(override val coroutineContext: CoroutineContext) : CoroutineScope

fun CoroutineScope(context: CoroutineContext): CoroutineScope = ContextScope(if (context[Job] != null) context else context + Job(null))

/** A body that runs as [job], which ends with it. */
private class Body<T>(override val coroutineContext: CoroutineContext, private val job: JobNode) : CoroutineScope, Continuation<T> {
    var value: Any? = null
        private set
    override val context: CoroutineContext get() = coroutineContext

    override fun resumeWith(result: Result<T>) {
        value = result.getOrNull()
        job.finish(result.exceptionOrNull())
    }
}

fun CoroutineScope.launch(context: CoroutineContext = EmptyCoroutineContext, block: suspend CoroutineScope.() -> Unit): Job {
    val all = coroutineContext + context
    val job = JobNode(all[Job] as JobNode?, false, true, true)
    val body = Body<Unit>(all + job, job)
    Dispatchable.add { if (job.cause != null) job.finish(null) else block.startCoroutine(body, body) }
    return job
}

@Suppress("UNCHECKED_CAST")
fun <T> runBlocking(block: suspend CoroutineScope.() -> T): T {
    val job = JobNode(null, false, true, false)
    val body = Body<T>(EmptyCoroutineContext + job, job)
    block.startCoroutine(body, body)
    while (!job.isCompleted) if (!Dispatchable.turn()) throw IllegalStateException("runBlocking: every coroutine waits for another")
    val cause = job.cause
    if (cause != null) throw cause
    return body.value as T
}
