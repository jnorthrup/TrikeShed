package borg.trikeshed.htx

import borg.trikeshed.lib.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout

/** Headers a fetch() host sets itself and refuses from a caller. */
val fetchForbiddenHeaders: Set<String> = setOf("host", "connection", "content-length", "transfer-encoding", "keep-alive", "accept-encoding", "user-agent")

/** The absolute URL of [request]'s target, as a fetch() host takes it; a host's fetch() has no htx3 transport. */
fun HtxRequest.fetchUrl(): String {
    check(target.transportProtocol != HtxTransportProtocol.HTX3) { "fetch() cannot carry an htx3 target" }
    return (if (target.transportProtocol == HtxTransportProtocol.HTTPS) "https" else "http") + "://" + target.host + ":" + target.port + target.requestPath
}

/** [request]'s headers for fetch(): its own minus [fetchForbiddenHeaders], plus its Range. */
fun HtxRequest.fetchHeaders(): List<Pair<String, String>> =
    headers.toList().filter { it.a.lowercase() !in fetchForbiddenHeaders }.map { it.a to it.b } +
        (range?.let { listOf("Range" to "bytes=${it.startInclusive}-${it.endInclusive}") } ?: emptyList())

/**
 * An [HtxRouteService] whose wire is the host's fetch(): JS and wasmJs give [fetch]; framing, timeouts and the
 * exchange frames are the same as [HtxReactorElement]'s.
 */
class HtxFetchRouteService(val fetch: suspend (HtxRequest) -> HtxResponse) : HtxRouteService {
    override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult = try {
        val response = withTimeout(request.timeoutMs) { fetch(request) }
        HtxExchangeResult(
            state.copy(lifecycle = HtxExchangeLifecycle.RESPONDED, request = request, response = response),
            htxFrames(
                HtxFrame(state.exchangeOrdinal, HtxFlowStage.REQUEST, request = request),
                HtxFrame(state.exchangeOrdinal, HtxFlowStage.RESPONSE, request = request, response = response),
            ),
        )
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        val failure = t.message ?: "fetch failed"
        HtxExchangeResult(
            state.copy(lifecycle = HtxExchangeLifecycle.FAILED, request = request, failure = failure, cause = t),
            htxFrames(
                HtxFrame(state.exchangeOrdinal, HtxFlowStage.REQUEST, request = request),
                HtxFrame(state.exchangeOrdinal, HtxFlowStage.FAILURE, request = request, failure = failure),
            ),
        )
    }
}
