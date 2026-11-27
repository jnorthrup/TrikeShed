package borg.trikeshed.userspace.nio.channels

import borg.trikeshed.userspace.nio.channels.spi.ChannelOperations
import borg.trikeshed.userspace.nio.channels.spi.ReactorOperations
import borg.trikeshed.userspace.nio.channels.spi.ReactorSignal
import borg.trikeshed.userspace.reactor.Interest
import borg.trikeshed.userspace.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/**
 * ChannelRunner — reactor-based channel event loop.
 *
 * Socket lifecycle and readiness use the channel and reactor SQE/CQE adapters.
 * A bounded signal channel joins the polling and dispatch stages under the
 * caller's job. [drain] settles the stages and closes owned descriptors and ring.
 */
class ChannelRunner(
    private val channelOps: ChannelOperations,
    private val reactorOps: ReactorOperations,
    /** Descriptors that may wait for read readiness at once, and for write readiness: the reactor's reach. */
    val capacity: Int = 63,
    /** Ports for dials that name a source address. */
    val sourcePorts: SourcePorts? = null,
) {
    /** Map of fd → pending read deferred. */
    private val readers = mutableMapOf<Int, CompletableDeferred<Int>>()

    /** Map of fd → queue of pending write deferreds.
     *  Supports sustained single-coroutine writes (depth 1) and
     *  multi-coroutine contention (FIFO queue). */
    private val writers = mutableMapOf<Int, MutableList<CompletableDeferred<Unit>>>()

    /** The ring this runner creates sockets on; one handle, one CQE per SQE. */
    private val socketRing = channelOps.openChannel(16)
    private val descriptors = mutableSetOf<Int>()
    /** Completes at [stop]; sockets, reads and writes refuse after it. */
    private val admission: CompletableJob = Job()
    private var supervisor: CompletableJob? = null
    private var polling: Job? = null
    private var dispatching: Job? = null
    private var dispatchFailure: Throwable? = null
    private val control = Channel<Unit>(1)
    /** Claimed by the one [drain] that releases the runner; every other caller takes its outcome. */
    private val drainClaim: CompletableJob = Job()
    private val completion = CompletableDeferred<Result<Unit>>()

    /** Open a TCP listener socket and register for accept events.
     *  Used by servers. The returned fd is a ServerSocketChannel-equivalent. */
    fun tcpListen(host: String, port: Int): Int {
        val address = channelOps.resolve(host)?.let { ByteBuffer(sockaddrIpv4(it, port)) } ?: return -2
        return tcpSocket { fd ->
            val bound = settle(socketRing.prepBind(fd, address))
            if (bound < 0) bound else settle(socketRing.prepListen(fd)).also {
                if (it == 0) reactorOps.register(fd, setOf(Interest.ACCEPT))
            }
        }
    }

    /** Open a TCP client socket and register for connect events.
     *  Used by clients dialing out. With [source] (4 octets) the socket binds there first, on the next port of
     *  [sourcePorts] (configured from the environment when the runner names none), not on an ephemeral port. */
    fun tcpDial(host: String, port: Int, source: ByteArray? = null): Int {
        val address = channelOps.resolve(host)?.let { ByteBuffer(sockaddrIpv4(it, port)) } ?: return -2
        val local = source?.let { ByteBuffer(sockaddrIpv4(it, (sourcePorts ?: configuredPorts).next(it))) }
        return tcpSocket { fd ->
            val bound = if (local == null) 0 else settle(socketRing.prepBind(fd, local))
            if (bound < 0) bound else settle(socketRing.prepConnect(fd, address))
        }
    }

    private val configuredPorts by lazy { SourcePorts.configured() }

    /** socket(2) as an SQE: prep, submit, wait for the fd CQE. */
    private fun tcpSocket(configure: (Int) -> Int): Int {
        check(admission.isActive) { "Channel runner is draining or closed" }
        val fd = settle(socketRing.prepSocket(SocketDomain.AF_INET.posix, SocketType.SOCK_STREAM.mask, SocketProtocol.IPPROTO_TCP.posix))
        if (fd < 0) return fd
        descriptors.add(fd)
        try {
            val result = configure(fd)
            if (result == 0) return fd
            close(fd)
            return result
        } catch (failure: Throwable) {
            try { close(fd) } catch (closeFailure: Throwable) { failure.addSuppressed(closeFailure) }
            throw failure
        }
    }

    private fun settle(prepared: Int): Int {
        if (prepared < 0) return prepared
        check(socketRing.submit() == 1) { "Socket SQE was not submitted" }
        return socketRing.wait(1).single().res
    }

    fun close(fd: Int) {
        reactorOps.deregister(fd)
        check(settle(socketRing.prepClose(fd)) == 0) { "Socket CLOSE failed for fd=$fd" }
        descriptors.remove(fd)
    }

    /** Deprecated: ambiguous between listen and dial. Use tcpListen() or tcpDial(). */
    fun tcpConnect(host: String, port: Int): Int = tcpDial(host, port)

    /** Suspend until data is available on [fd].
     *  Deferred is emplaced BEFORE the OP_READ register call so a
     *  same-tick poll cannot fire on an empty slot. */
    suspend fun readAsync(fd: Int, timeoutMs: Long = 60_000L): Int? {
        check(admission.isActive) { "Channel runner is draining or closed" }
        check(fd !in readers) { "A read is already pending for fd=$fd" }
        check(readers.size < capacity) { "Read readiness capacity exceeded" }
        val deferred = CompletableDeferred<Int>()
        readers[fd] = deferred
        return try {
            register(fd)
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            if (readers[fd] === deferred) readers.remove(fd)
            register(fd)
        }
    }

    /** Suspend until [fd] is writable.
     *  Enqueues a deferred; reactor completes head on each OP_WRITE.
     *  Level-triggered Selector re-fires OP_WRITE while socket writable. */
    suspend fun writeAsync(fd: Int, timeoutMs: Long = 60_000L): Unit? {
        check(admission.isActive) { "Channel runner is draining or closed" }
        val deferred = CompletableDeferred<Unit>()
        check(fd in writers || writers.size < capacity) { "Write readiness capacity exceeded" }
        val queue = writers.getOrPut(fd) { mutableListOf() }
        check(queue.size < 16) { "Write readiness queue is full for fd=$fd" }
        queue.add(deferred)
        return try {
            register(fd)
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            queue.remove(deferred)
            if (queue.isEmpty()) writers.remove(fd)
            register(fd)
        }
    }

    private fun register(fd: Int) {
        val interests = mutableSetOf<Interest>()
        if (fd in readers) interests.add(Interest.READ)
        if (writers[fd]?.isNotEmpty() == true) interests.add(Interest.WRITE)
        if (interests.isEmpty() || !admission.isActive) reactorOps.deregister(fd)
        else reactorOps.register(fd, interests)
    }

    /**
     * Launch the reactor event loop in [scope].
     * Polls [ReactorOperations] and dispatches readiness signals
     * to suspended coroutines via CompletableDeferred completion.
     */
    fun run(
        scope: CoroutineScope,
        pollTimeout: Duration = Duration.INFINITE,
        onSignal: suspend (ReactorSignal) -> Unit = {},
    ): Job {
        check(supervisor == null && admission.isActive) { "Channel runner is already running or closed" }
        val owner = SupervisorJob(requireNotNull(scope.coroutineContext[Job]) { "Channel runner requires an owning Job" })
        supervisor = owner
        val signals = Channel<ReactorSignal>(16)
        val ownedScope = CoroutineScope(scope.coroutineContext + owner + channelOps + reactorOps)
        dispatching = ownedScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                for (signal in signals) {
                    try {
                        onSignal(signal)
                    } catch (failure: Throwable) {
                        if (dispatchFailure == null) dispatchFailure = failure
                        stop()
                    }
                    if (Interest.READ in signal.ready) {
                        readers.remove(signal.fd)?.complete(1)
                    }
                    if (Interest.WRITE in signal.ready) {
                        val queue = writers[signal.fd]
                        if (queue != null && queue.isNotEmpty()) {
                            queue.removeAt(0).complete(Unit)
                        }
                    }
                }
            }
        }
        return ownedScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                while (isActive && admission.isActive) {
                    var ready: List<ReactorSignal>? = null
                    coroutineScope {
                        val reactor = requireNotNull(currentCoroutineContext()[ReactorOperations])
                        val observation = async(start = CoroutineStart.UNDISPATCHED) {
                            reactor.poll(pollTimeout).also { ready = it }
                        }
                        try {
                            select {
                                control.onReceive { }
                                observation.onAwait { }
                            }
                        } finally {
                            withContext(NonCancellable) {
                                observation.cancelAndJoin()
                                // Returned readiness belongs to this runner even when stop wins the selection.
                                ready?.let { for (signal in it) signals.send(signal) }
                            }
                        }
                    }
                    if (ready?.isEmpty() == true) yield()
                }
            } finally {
                signals.close()
            }
        }.also { polling = it }
    }

    fun stop() {
        admission.complete()
        control.trySend(Unit)
    }

    suspend fun drain(): Unit = withContext(NonCancellable) {
        if (drainClaim.complete()) completion.complete(runCatching { release() })
        completion.await().getOrThrow()
    }

    /** Settles the stages, then closes every owned descriptor and the ring; the first failure is thrown once all of them were tried. */
    private suspend fun release() {
        stop()
        polling?.join()
        dispatching?.join()
        val drained = IllegalStateException("Channel runner is drained")
        for ((fd, reader) in readers) {
            reactorOps.deregister(fd)
            reader.completeExceptionally(drained)
        }
        for ((fd, queue) in writers) {
            reactorOps.deregister(fd)
            for (writer in queue) writer.completeExceptionally(drained)
        }
        readers.clear()
        writers.clear()
        var failure: Throwable? = dispatchFailure
        for (fd in descriptors.toTypedArray()) {
            try { close(fd) } catch (caught: Throwable) {
                if (failure == null) failure = caught else if (failure !== caught) failure.addSuppressed(caught)
            }
        }
        try { socketRing.close() } catch (caught: Throwable) {
            if (failure == null) failure = caught else if (failure !== caught) failure.addSuppressed(caught)
        }
        supervisor?.complete()
        supervisor?.join()
        control.close()
        failure?.let { throw it }
    }
}
