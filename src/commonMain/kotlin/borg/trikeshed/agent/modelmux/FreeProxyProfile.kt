package borg.trikeshed.agent.modelmux

import borg.trikeshed.lib.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

data class FreeRequest(val id: String, val inputBytes: Long, val outputTokens: Int)
data class FreeAttempt(val route: FreeRoute, val status: Int, val elapsedMs: Long)
data class FreeDispatch(val route: FreeRoute, val started: TimeSource.Monotonic.ValueTimeMark, val overlap: Int)
data class FreeAdmission(val dispatch: FreeDispatch? = null, val waitVersion: Long? = null)

/** A process-local dispatch frame. A successful sample is evidence of load, not of a quota ceiling. */
class FreeProxyProfile(routes: List<FreeRoute>, slots: Int, grouping: Grouping = Grouping.BY_PROVIDER) {
    enum class Grouping { BY_PROVIDER, BY_MODEL, BY_ROUTE }

    private class Frame(val slots: Int) {
        var inFlight = 0
        var peak = 0
        var peakOnSuccess = 0
        var started = 0L
        var elapsedTotal = 0L
        var elapsedMax = 0L
        val outcomes = mutableMapOf<Int, Long>()
        val seconds = LongArray(60) { -1 }
        val starts = LongArray(60)
        val rateLimits = LongArray(60)

        fun sample(second: Long, dispatch: Boolean) {
            val i = (second % seconds.size).toInt()
            if (seconds[i] != second) {
                seconds[i] = second
                starts[i] = 0
                rateLimits[i] = 0
            }
            if (dispatch) starts[i]++ else rateLimits[i]++
        }

        fun recent(second: Long, samples: LongArray): Long = seconds.indices.sumOf { i ->
            if (seconds[i] >= 0 && second - seconds[i] < seconds.size) samples[i] else 0L
        }
    }

    private val origin = TimeSource.Monotonic.markNow()
    private val gate = Mutex()
    private val version = MutableStateFlow(0L)
    private val keyFor: (FreeRoute) -> String = when (grouping) {
        Grouping.BY_PROVIDER -> { route: FreeRoute -> route.provider }
        Grouping.BY_MODEL -> { route: FreeRoute -> route.model }
        Grouping.BY_ROUTE -> { route: FreeRoute -> route.id }
    }
    private val frames = routes.groupBy(keyFor).mapValues { (_, rows) ->
        Frame(rows.mapNotNull { concurrency(it) }.minOrNull()?.coerceAtMost(slots) ?: slots)
    }
    private val events = ArrayDeque<Map<String, Any?>>()
    private val cooldown = mutableMapOf<String, TimeSource.Monotonic.ValueTimeMark>()
    private var saturated = 0L

    suspend fun reserve(request: FreeRequest, candidates: List<FreeRoute>, used: Set<String>, previous: FreeAttempt?): FreeAdmission = gate.withLock {
        val available = candidates.filter { cooldown[it.id]?.hasPassedNow() != false }
        val usable = available.filter { val frame = frames.getValue(keyFor(it)); frame.inFlight < frame.slots }
        // used tracks route IDs (provider/model); only filter by provider on 401 (handled in caller)
        val route = usable.firstOrNull { it.id !in used } ?: usable.firstOrNull()
        if (route == null) return@withLock if (available.isEmpty()) FreeAdmission() else FreeAdmission(waitVersion = version.value)
        val frame = frames.getValue(keyFor(route))
        frame.inFlight++
        frame.peak = maxOf(frame.peak, frame.inFlight)
        frame.started++
        frame.sample(origin.elapsedNow().inWholeSeconds, dispatch = true)
        event(request, if (previous == null) "selected" else "switched", route, previous, overlap = frame.inFlight)
        FreeAdmission(FreeDispatch(route, TimeSource.Monotonic.markNow(), frame.inFlight))
    }

    suspend fun awaitRelease(since: Long) { version.first { it != since } }

    suspend fun finish(request: FreeRequest, dispatch: FreeDispatch, status: Int): FreeAttempt = gate.withLock {
        val route = dispatch.route
        val elapsedMs = dispatch.started.elapsedNow().inWholeMilliseconds
        val frame = frames.getValue(keyFor(route))
        frame.inFlight--
        frame.outcomes[status] = (frame.outcomes[status] ?: 0L) + 1
        if (status == 429) frame.sample(origin.elapsedNow().inWholeSeconds, dispatch = false)
        frame.elapsedTotal += elapsedMs
        frame.elapsedMax = maxOf(frame.elapsedMax, elapsedMs)
        if (status == 200) frame.peakOnSuccess = maxOf(frame.peakOnSuccess, dispatch.overlap)
        if (status !in _s[200, 400, 422, 499])
            cooldown[route.id] = TimeSource.Monotonic.markNow() + (if (status == 429) 30_000 else 2_000).milliseconds
        event(request, if (status == 200) "completed" else "failed", route, status = status, elapsedMs = elapsedMs)
        version.value++
        FreeAttempt(route, status, elapsedMs)
    }

    suspend fun terminal(request: FreeRequest, phase: String, status: Int) = gate.withLock {
        if (phase == "saturated") saturated++
        event(request, phase, status = status)
    }

    suspend fun snapshot(): Map<String, Any?> = gate.withLock {
        val second = origin.elapsedNow().inWholeSeconds
        _m["events" j events.toList(), "saturated_requests" j saturated, "providers" j frames.mapValues { (_, f) ->
            _m["slot_limit" j f.slots, "in_flight" j f.inFlight, "peak_in_flight" j f.peak,
                "peak_in_flight_on_successful_dispatch" j f.peakOnSuccess, "attempts_started" j f.started,
                "attempts_last_60s" j f.recent(second, f.starts), "rate_limits_last_60s" j f.recent(second, f.rateLimits),
                "outcomes" j f.outcomes.mapKeys { it.key.toString() }, "attempt_ms_total" j f.elapsedTotal,
                "attempt_ms_max" j f.elapsedMax]
        }]
    }

    private fun event(request: FreeRequest, phase: String, route: FreeRoute? = null, previous: FreeAttempt? = null,
                      status: Int? = null, elapsedMs: Long? = null, overlap: Int? = null) {
        val fields = _m["request_id" j request.id, "phase" j phase, "at_ms" j Clock.System.now().toEpochMilliseconds(),
            "provider" j route?.provider, "model" j route?.model, "hot_spare" j route?.standby,
            "context_window_tokens" j route?.facts?.context,
            "output_limit_tokens" j route?.facts?.output, "input_bytes" j request.inputBytes,
            "requested_output_tokens" j request.outputTokens, "previous_provider" j previous?.route?.provider,
            "previous_model" j previous?.route?.model, "previous_status" j previous?.status,
            "status" j status, "elapsed_ms" j elapsedMs, "provider_in_flight" j overlap].filterValues { it != null }
        if (events.size == 128) events.removeFirst()
        events.addLast(fields)
    }

    companion object {
        fun concurrency(route: FreeRoute): Int? {
            val rate = route.facts.rateLimits ?: return null
            return _l[rate["concurrent"], (rate["concurrency"] as? Map<*, *>)?.get("requests")]
                .mapNotNull { (it as? Number)?.toDouble()?.takeIf { n -> n in 0.0..Int.MAX_VALUE.toDouble() && n % 1 == 0.0 }?.toInt() }
                .minOrNull()
        }
    }
}
