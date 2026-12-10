package borg.trikeshed.htx

import borg.trikeshed.context.Drain
import borg.trikeshed.lib.ByteSeries
import borg.trikeshed.lib.toArray
import borg.trikeshed.lib.Join
import borg.trikeshed.lib.j
import borg.trikeshed.lib.toSeries
import borg.trikeshed.reactor.TlsApplicationProtocol
import borg.trikeshed.reactor.TlsCodecBackend
import borg.trikeshed.reactor.TlsConfig
import borg.trikeshed.userspace.nio.channels.spi.ChannelOperations
import borg.trikeshed.userspace.nio.channels.spi.ReactorOperations
import borg.trikeshed.userspace.nio.spi.NioSupervisor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

class HtxDispatch(
    val state: HtxExchangeState,
    val request: HtxRequest,
    val completion: CompletableDeferred<HtxExchangeResult>,
    val observer: HtxResponseObserver?,
    val context: CoroutineContext,
)

/**
 * The HTX reactor: exchanges admitted by a channel send and run side by side under one supervisor, each on an
 * [HtxWire] over the uring channel SPI, in HTTP/1.1, or in HTTP/2 when [tlsConfig] offers `h2` and the server's
 * TLS agrees to it; one HTTP/2 connection then carries every exchange to its origin. An `htx3` target goes as HTTP/3
 * framing on an SCTP association over UDP ([Http3Session]), one stream per exchange, which needs [reactorOperations]
 * and datagram-capable [channelOperations]. With [keepAlive] a connection whose response ended cleanly is kept for
 * the next exchange to its origin, at most [idlePerOrigin] of them idle; without it every exchange sends
 * `Connection: close` and owns its connection. A [HtxBodySink] in the caller's context takes the body as it
 * arrives. Drain stops admission, joins the exchanges, then closes the idle connections.
 */
class HtxReactorElement(
    val channelOperations: ChannelOperations,
    val tlsBackend: TlsCodecBackend? = null,
    val tlsConfig: TlsConfig = TlsConfig(
        alpnProtocols = arrayOf(TlsApplicationProtocol.HTTP_1_1).toSeries(),
    ),
    parentJob: kotlinx.coroutines.Job? = null,
    val ownedSupervisor: NioSupervisor? = null,
    val keepAlive: Boolean = false,
    val idlePerOrigin: Int = 16,
    val reactorOperations: ReactorOperations? = null,
) : HtxRouteService, Drain {
    override val key get() = HtxRouteService.Key
    val supervisor: CompletableJob = SupervisorJob(parentJob)

    val requests = Channel<HtxDispatch>(16, onUndeliveredElement = { dispatch ->
        dispatch.completion.completeExceptionally(CancellationException("HTX exchange was not dispatched"))
    })
    var worker: Job? = null

    suspend fun open() {
        if (worker == null && !requests.isClosedForSend) {
            worker = CoroutineScope(currentCoroutineContext() + supervisor + this + channelOperations).launch {
                // Each exchange owns its connection, ring and TLS engine, so exchanges run side by side:
                // a slow upstream never holds the requests queued behind it past their callers' deadlines.
                for (dispatch in requests) launch {
                    try {
                        val result = exchangeRequest(dispatch.state, dispatch.request, dispatch.context[HtxBodySink])
                        if (dispatch.observer != null && result.a.response != null) {
                            withContext(dispatch.context.minusKey(Job) + NonCancellable) {
                                dispatch.observer.accept(result.a.response!!)
                            }
                        }
                        dispatch.completion.complete(result)
                    } catch (failure: Throwable) {
                        dispatch.completion.completeExceptionally(failure)
                    }
                }.invokeOnCompletion { failure ->
                    // Cancellation can prevent the child body (including its catch) from starting.
                    if (failure != null) dispatch.completion.completeExceptionally(failure)
                }
            }.also { job ->
                job.invokeOnCompletion { failure ->
                    // Every admitted exchange needs a terminal reply, even if the owner stops
                    // before this worker first runs or while requests remain in its channel.
                    if (failure != null) requests.cancel(CancellationException("HTX reactor stopped", failure))
                }
            }
        }
    }

    override suspend fun exchange(
        state: HtxExchangeState,
        request: HtxRequest,
    ): HtxExchangeResult {
        check(worker != null && !requests.isClosedForSend) { "HTX reactor is not accepting exchanges" }
        val completion = CompletableDeferred<HtxExchangeResult>()
        val context = currentCoroutineContext()
        val dispatch = HtxDispatch(state, request, completion, context[HtxResponseObserver], context)
        try {
            requests.send(dispatch)
        } catch (cancelled: CancellationException) {
            // A canceled suspended send may already have delivered the exchange.
            // The undelivered callback settles the other case.
            withContext(NonCancellable) {
                try { completion.await() } catch (failure: Throwable) {
                    if (failure !== cancelled) cancelled.addSuppressed(failure)
                }
            }
            throw cancelled
        }
        val result = withContext(NonCancellable) { completion.await() }
        currentCoroutineContext().ensureActive()
        return result
    }

    suspend fun exchangeRequest(
        state: HtxExchangeState,
        request: HtxRequest,
        sink: HtxBodySink? = null,
    ): HtxExchangeResult =
        try {
            val transportRequest = request.withTransportDefaults()
            val response = kotlinx.coroutines.withTimeout(transportRequest.timeoutMs) {
                exchangeWire(transportRequest, sink)
            }
            HtxExchangeResult(
                state.copy(
                    lifecycle = HtxExchangeLifecycle.RESPONDED,
                    request = transportRequest,
                    response = response,
                ),
                htxFrames(
                    HtxFrame(
                        exchangeOrdinal = state.exchangeOrdinal,
                        stage = HtxFlowStage.REQUEST,
                        request = transportRequest,
                    ),
                    HtxFrame(
                        exchangeOrdinal = state.exchangeOrdinal,
                        stage = HtxFlowStage.RESPONSE,
                        request = transportRequest,
                        response = response,
                    ),
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val failure = t.message ?: "HTX reactor exchange failed"
            HtxExchangeResult(
                state.copy(
                    lifecycle = HtxExchangeLifecycle.FAILED,
                    request = request,
                    failure = failure,
                    cause = t,
                ),
                htxFrames(
                    HtxFrame(
                        exchangeOrdinal = state.exchangeOrdinal,
                        stage = HtxFlowStage.REQUEST,
                        request = request,
                    ),
                    HtxFrame(
                        exchangeOrdinal = state.exchangeOrdinal,
                        stage = HtxFlowStage.FAILURE,
                        request = request,
                        failure = failure,
                    ),
                ),
            )
        }

    override suspend fun drain(): Unit = withContext(NonCancellable) {
        requests.close()
        worker?.join()
        idle.withLock { idleWires.values.flatten().also { idleWires.clear() } }.forEach { it.close() }
        idle.withLock { sessions.values.flatten().also { sessions.clear() } }.forEach { it.drain() }
        idle.withLock { h3Sessions.values.flatten().also { h3Sessions.clear() } }.forEach { it.drain() }
        supervisor.complete()
        supervisor.join()
        ownedSupervisor?.drain()
    }

    suspend fun close() = drain()

    /** Connections kept after their exchange, by origin, newest last; touched under [idle]. */
    val idleWires = HashMap<String, ArrayDeque<HtxWire>>()
    val idle = Mutex()

    /** HTTP/2 connections by origin, shared by the exchanges to it; touched under [idle]. */
    val sessions = HashMap<String, ArrayList<Http2Session>>()

    /** HTTP/3 sessions by origin, shared by the exchanges to it; touched under [idle]. */
    val h3Sessions = HashMap<String, ArrayList<Http3Session>>()

    /**
     * One exchange on the protocol its connection speaks: a stream on an HTTP/2 connection already open to the
     * origin, else [exchangeHttp1], which hands a new connection whose TLS agreed on `h2` to [exchangeHttp2].
     */
    suspend fun exchangeWire(request: HtxRequest, sink: HtxBodySink?): HtxResponse {
        val idleMs = request.idleTimeoutMs ?: request.timeoutMs
        if (request.target.transportProtocol == HtxTransportProtocol.HTX3) return exchangeHttp3(request, sink, idleMs)
        val (live, closed) = idle.withLock {
            val open = sessions[request.origin] ?: return@withLock null j emptyList()
            val (usable, done) = open.partition { it.usable }
            open.retainAll(usable)
            usable.firstOrNull() j done
        }
        closed.forEach { CoroutineScope(supervisor).launch { it.drain() } }
        return live?.exchange(request, sink, idleMs) ?: exchangeHttp1(request, sink)
    }

    /** [wire] as an HTTP/2 connection carrying [request]; kept for the origin's next exchanges when [keepAlive]. */
    suspend fun exchangeHttp2(wire: HtxWire, request: HtxRequest, sink: HtxBodySink?, idleMs: Long): HtxResponse {
        val session = Http2Session.open(wire, idleMs, supervisor)
        if (keepAlive && !requests.isClosedForSend) idle.withLock { sessions.getOrPut(request.origin) { ArrayList() } += session }
        try {
            return session.exchange(request, sink, idleMs)
        } finally {
            if (!keepAlive) session.drain()
        }
    }

    /**
     * [request] on an HTTP/3 session to its origin: one already open there, else a new one, kept for the origin's next
     * exchanges when [keepAlive].
     */
    suspend fun exchangeHttp3(request: HtxRequest, sink: HtxBodySink?, idleMs: Long): HtxResponse {
        val (live, closed) = idle.withLock {
            val open = h3Sessions[request.origin] ?: return@withLock null j emptyList()
            val (usable, done) = open.partition { it.usable }
            open.retainAll(usable)
            usable.firstOrNull() j done
        }
        closed.forEach { CoroutineScope(supervisor).launch { it.drain() } }
        if (live != null) return live.exchange(request, sink, idleMs)
        val reactor = checkNotNull(reactorOperations) { "HTX reactor has no ReactorOperations for htx3" }
        val session = Http3Session.open(channelOperations, reactor, request.target.host, request.target.port, idleMs, supervisor)
        if (keepAlive && !requests.isClosedForSend) idle.withLock { h3Sessions.getOrPut(request.origin) { ArrayList() } += session }
        try {
            return session.exchange(request, sink, idleMs)
        } finally {
            if (!keepAlive) session.drain()
        }
    }

    /** An idle connection to [request]'s origin, else a new one; the Boolean says it was reused. */
    suspend fun checkout(request: HtxRequest, timeoutMs: Long): Join<HtxWire, Boolean> {
        if (keepAlive) idle.withLock { idleWires[request.origin]?.removeLastOrNull() }?.let { return it j true }
        return openHtxWire(
            channelOperations, request.target.host, request.target.port,
            request.target.transportProtocol == HtxTransportProtocol.HTTPS, timeoutMs, tlsBackend, tlsConfig, supervisor,
        ) j false
    }

    /** Keeps [wire] for the next exchange to its origin, closing the oldest past [idlePerOrigin]. */
    suspend fun checkin(request: HtxRequest, wire: HtxWire) {
        val evicted = idle.withLock {
            if (requests.isClosedForSend) return@withLock wire
            val queue = idleWires.getOrPut(request.origin) { ArrayDeque() }
            queue.addLast(wire)
            if (queue.size > idlePerOrigin) queue.removeFirst() else null
        }
        evicted?.close()
    }

    /**
     * One HTTP/1.1 exchange: the request on a connection from [checkout], the head read, and the body streamed
     * to the caller's [HtxBodySink] when it takes it, else gathered up to [HtxRequest.maxResponseBytes]. A
     * reused connection the server already closed fails before any response byte arrives; such an exchange
     * runs once more on a new connection, unless its method is POST or PATCH.
     */
    suspend fun exchangeHttp1(request: HtxRequest, sink: HtxBodySink?): HtxResponse {
        val idleMs = request.idleTimeoutMs ?: request.timeoutMs
        while (true) {
            val (wire, reused) = checkout(request, idleMs)
            if (!reused && wire.applicationProtocol == TlsApplicationProtocol.H2)
                return try { exchangeHttp2(wire, request, sink, idleMs) } catch (failure: Throwable) { wire.close(); throw failure }
            val reader = Http1Reader(wire, idleMs)
            try {
                val head = request.renderWireRequest(close = !keepAlive).encodeToByteArray()
                wire.write(if (request.body.rem > 0) head + request.body.toArray() else head, idleMs)
                val response = reader.head() ?: throw HtxStaleWire()
                val streamed = sink != null && sink.open(response)
                val gathered = if (streamed) null else HtxBodyBuffer(request.maxResponseBytes)
                reader.body(response, request.method, if (streamed) sink!!.accept else gathered!!.chunk)
                if (keepAlive && reader.reusable) checkin(request, wire) else wire.close()
                return HtxResponse(response.status, gathered?.series() ?: emptyHtxBody(), response.headers)
            } catch (failure: Throwable) {
                wire.close()
                val retry = reused && reader.taken == 0L && failure !is CancellationException &&
                    request.method != HtxMethod.POST && request.method != HtxMethod.PATCH
                if (!retry) throw if (failure is HtxStaleWire) IllegalStateException(
                    "${request.target.host}:${request.target.port} closed the connection before a response") else failure
            }
        }
    }
}

/** A connection that ended before its response began. */
class HtxStaleWire : Exception("connection closed before a response")

/** scheme://host:port of the request's connection: exchanges with one origin share its connections. */
val HtxRequest.origin: String
    get() = "${target.transportProtocol.name.lowercase()}://${target.host}:${target.port}"

suspend fun openHtxReactorElement(
    channelOperations: ChannelOperations,
    tlsBackend: TlsCodecBackend? = null,
    tlsConfig: TlsConfig = TlsConfig(
        alpnProtocols = arrayOf(TlsApplicationProtocol.HTTP_1_1).toSeries(),
    ),
    parentJob: kotlinx.coroutines.Job? = null,
    keepAlive: Boolean = false,
): HtxReactorElement =
    HtxReactorElement(
        channelOperations = channelOperations,
        tlsBackend = tlsBackend,
        tlsConfig = tlsConfig,
        parentJob = parentJob ?: currentCoroutineContext()[Job],
        keepAlive = keepAlive,
    ).also { it.open() }

suspend fun openHtxReactorElement(
    nioSupervisor: NioSupervisor? = null,
    tlsConfig: TlsConfig = TlsConfig(
        alpnProtocols = arrayOf(TlsApplicationProtocol.HTTP_1_1).toSeries(),
    ),
    parentJob: kotlinx.coroutines.Job? = null,
    keepAlive: Boolean = false,
): HtxReactorElement {
    val contextSupervisor = currentCoroutineContext()[NioSupervisor.Key]
    val activeSupervisor = nioSupervisor ?: contextSupervisor ?: NioSupervisor()
    val ownsSupervisor = nioSupervisor == null && contextSupervisor == null

    if (!activeSupervisor.opened.isCompleted && activeSupervisor.admission.isActive) {
        activeSupervisor.open()
    }

    val channelOperations = activeSupervisor.service<ChannelOperations>()
        ?: error("HtxReactorElement requires ChannelOperations in NioSupervisor.")

    return HtxReactorElement(
        channelOperations = channelOperations,
        tlsBackend = activeSupervisor.service<TlsCodecBackend>(),
        tlsConfig = tlsConfig,
        parentJob = parentJob ?: currentCoroutineContext()[Job],
        ownedSupervisor = activeSupervisor.takeIf { ownsSupervisor },
        keepAlive = keepAlive,
        reactorOperations = activeSupervisor.service<ReactorOperations>(),
    ).also { it.open() }
}
