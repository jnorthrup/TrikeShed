// kotlinx.coroutines.channels' Channel, written here: a bounded buffer, the senders that wait for room in it and the
// receivers that wait for an element, each in the order it came.
package kotlinx.coroutines.channels

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

class ClosedSendChannelException(message: String?) : IllegalStateException(message)

class ClosedReceiveChannelException(message: String?) : NoSuchElementException(message)

/** What a receive that does not throw gives: an element, or that there will be none, and why. */
class ChannelResult<out T> internal constructor(private val value: T?, val isClosed: Boolean, private val cause: Throwable?) {
    val isSuccess: Boolean get() = !isClosed
    fun getOrNull(): T? = value
    fun exceptionOrNull(): Throwable? = cause

    @Suppress("UNCHECKED_CAST")
    fun getOrThrow(): T = if (isClosed) throw cause ?: ClosedReceiveChannelException("Channel was closed") else value as T
}

interface ChannelIterator<out E> {
    suspend operator fun hasNext(): Boolean
    operator fun next(): E
}

interface SendChannel<in E> {
    val isClosedForSend: Boolean
    suspend fun send(element: E)
    fun close(cause: Throwable?): Boolean
}

interface ReceiveChannel<out E> {
    suspend fun receive(): E
    suspend fun receiveCatching(): ChannelResult<E>
    fun cancel(cause: CancellationException?)
    operator fun iterator(): ChannelIterator<E>
}

interface Channel<E> : SendChannel<E>, ReceiveChannel<E> {
    companion object {
        const val RENDEZVOUS: Int = 0
        const val UNLIMITED: Int = Int.MAX_VALUE
    }
}

fun SendChannel<*>.close(): Boolean = close(null)

fun ReceiveChannel<*>.cancel() { cancel(null) }

fun <E> Channel(capacity: Int = Channel.RENDEZVOUS): Channel<E> = BufferedChannel(capacity)

private class BufferedChannel<E>(private val capacity: Int) : Channel<E> {
    private class Sender<E>(val element: E, val point: CancellableContinuation<Unit>)

    private val buffer = mutableListOf<E>()
    private val senders = mutableListOf<Sender<E>>()
    private val receivers = mutableListOf<CancellableContinuation<ChannelResult<E>>>()
    private var closed: Boolean = false
    private var cause: Throwable? = null

    override val isClosedForSend: Boolean get() = closed

    /** The first that still waits: one whose Job has ended does not. */
    private fun receiver(): CancellableContinuation<ChannelResult<E>>? {
        while (receivers.isNotEmpty()) {
            val r = receivers.removeAt(0)
            if (r.isActive) return r
        }
        return null
    }

    private fun sender(): Sender<E>? {
        while (senders.isNotEmpty()) {
            val s = senders.removeAt(0)
            if (s.point.isActive) return s
        }
        return null
    }

    override suspend fun send(element: E) {
        if (closed) throw cause ?: ClosedSendChannelException("Channel was closed")
        val r = receiver()
        if (r != null) r.resumeWith(Result.success(ChannelResult(element, false, null)))
        else if (buffer.size < capacity) buffer.add(element)
        else suspendCancellableCoroutine<Unit> { senders.add(Sender(element, it)) }
    }

    override suspend fun receiveCatching(): ChannelResult<E> {
        if (buffer.isNotEmpty()) {
            val element = buffer.removeAt(0)
            val s = sender()
            if (s != null) {
                buffer.add(s.element)
                s.point.resumeWith(Result.success(Unit))
            }
            return ChannelResult(element, false, null)
        }
        val s = sender()
        if (s != null) {
            s.point.resumeWith(Result.success(Unit))
            return ChannelResult(s.element, false, null)
        }
        if (closed) return ChannelResult(null, true, cause)
        return suspendCancellableCoroutine { receivers.add(it) }
    }

    override suspend fun receive(): E = receiveCatching().getOrThrow()

    /** No more comes in; what is in still goes out, that of the senders that wait too. */
    override fun close(cause: Throwable?): Boolean {
        if (closed) return false
        closed = true
        this.cause = cause
        while (true) {
            val r = receiver() ?: break
            r.resumeWith(Result.success(ChannelResult(null, true, cause)))
        }
        return true
    }

    /** Nobody reads any more: what is in is let go, and who sends is told. */
    override fun cancel(cause: CancellationException?) {
        val why = cause ?: CancellationException("Channel was cancelled")
        if (!close(why)) this.cause = this.cause ?: why
        buffer.clear()
        while (true) {
            val s = sender() ?: break
            s.point.cancel(why)
        }
    }

    override fun iterator(): ChannelIterator<E> = Elements(this)

    private class Elements<E>(private val channel: BufferedChannel<E>) : ChannelIterator<E> {
        private var ahead: ChannelResult<E>? = null

        override suspend operator fun hasNext(): Boolean {
            val a = ahead ?: channel.receiveCatching()
            ahead = a
            if (!a.isClosed) return true
            val cause = a.exceptionOrNull()
            if (cause != null) throw cause
            return false
        }

        override operator fun next(): E {
            val a = ahead ?: throw IllegalStateException("`hasNext()` has not been invoked")
            ahead = null
            return a.getOrThrow()
        }
    }
}
