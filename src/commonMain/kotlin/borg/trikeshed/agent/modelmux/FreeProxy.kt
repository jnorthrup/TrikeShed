@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package borg.trikeshed.agent.modelmux

import borg.trikeshed.agent.keymux.*
import borg.trikeshed.agent.modelmux.acp.AcpCodec
import borg.trikeshed.htx.*
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.modelmetadata.*
import borg.trikeshed.parse.*
import borg.trikeshed.parse.confix.*
import kotlinx.coroutines.*

import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/** A provider route admitted from operator-bound model metadata, never from the client payload. */
class FreeRoute(val provider: String, val model: String, val base: String, val facts: ModelFacts,
                val standby: Boolean = false, val catalogEpoch: Long? = null,
                val auth: LlmAuth = LlmAuth.REQUIRED) {
    val id = "$provider/$model"
}

/** One localhost model backed by a bounded sequence of zero-price ModelMux routes. */
class FreeProxy private constructor(
    keyMux: KeyMux,
    private val routes: List<FreeRoute>,
    private val attemptMs: Long,
    private val simulated: Boolean,
    providerSlots: Int,
    private val exclusions: Set<String> = emptySet(),
    private val preferences: List<String> = emptyList(),
    private val grouping: FreeProxyProfile.Grouping = FreeProxyProfile.Grouping.BY_PROVIDER,
) {
    init {
        require(routes.isNotEmpty() && routes.distinctBy { it.id }.size == routes.size)
        require(routes.filter { it.standby }.all { (it.facts.context ?: 0) >= MIN_CONTEXT })
        require(attemptMs in 1..30_000)
        require(providerSlots in 1..8)
    }

    private val mux = ModelMux(keyMux) {
        routes.forEach { route ->
            model(id = route.id, caps = _s["chat"], baseUrl = route.base, provider = route.provider,
                wireModel = route.model, contextWindow = route.facts.context ?: 0,
                providerOnly = !simulated && route.auth == LlmAuth.REQUIRED, auth = route.auth)
        }
    }
    val modelMux: ModelMux get() = mux
    private val profile = FreeProxyProfile(routes, providerSlots, grouping)
    private val host = OpenAiModelHost(mux)
    private val listing = run {
        val advertised = routes.filterNot { it.standby }.ifEmpty { routes }
        val limit = _m["context" j advertised.minOf { it.facts.context ?: Int.MAX_VALUE },
            "output" j advertised.minOf { it.facts.output ?: Int.MAX_VALUE }].filterValues { it < Int.MAX_VALUE }
        val facts = jsonOf(_m["\$schema" j "https://0xcopy.github.io/models-metadata/schemas/facts.v0.json",
            "layer" j "provider", "limit" j limit, "pricing" j _m["billing" j "free"]])
        _m["object" j "list", "data" j _l[listingItem(ID, if (simulated) "free-proxy-fake" else ID, facts)]]
    }

    private val fullOrder: Comparator<FreeRoute> = compareByDescending<FreeRoute> {
        preferences.associateWith { it }.containsKey(it.id)
    }.then(order)

    suspend fun handle(request: HtxRequest, transition: suspend (String, String) -> Unit = { _, _ -> }): HtxResponse? = when (request.target.requestPath.substringBefore('?').trimEnd('/')) {
        "/v1/models" -> if (request.method == HtxMethod.GET) host.json(200, listing)
            else host.error(405, "method_not_allowed", "Use GET")
        "/v1/free-proxy/status" -> if (request.method == HtxMethod.GET) status()
            else host.error(405, "method_not_allowed", "Use GET")
        "/v1/chat/completions" -> if (request.method == HtxMethod.POST) complete(request, transition)
            else host.error(405, "method_not_allowed", "Use POST")
        else -> null
    }

    private suspend fun status(): HtxResponse {
        val quota = mux.quotaStandings(Clock.System.now().toEpochMilliseconds()).map { q ->
            _m["provider" j q.provider, "window_start_ms" j q.windowStartMs, "window_ms" j q.windowMs,
                "tokens_spent" j q.spent, "exhausted" j q.exhausted, "dispatchable" j q.dispatchable,
                "observed_remaining_tokens" j q.observedRemaining, "reset_at_ms" j q.resetAtMs].filterValues { it != null }
        }
        fun row(route: FreeRoute) =
            _m["provider" j route.provider, "model" j route.model,
                "context_window_tokens" j route.facts.context, "output_limit_tokens" j route.facts.output,
                "catalog_epoch" j route.catalogEpoch, "standby" j route.standby,
                "auth" j (if (route.auth == LlmAuth.NONE) "anonymous" else "keymux")]
        val ordered = routes.sortedWith(compareBy<FreeRoute> { it.standby }.then(fullOrder))
        return host.json(200, profile.snapshot() + _m["mode" j (if (simulated) "fake" else "live"), "quota" j quota,
            "routes" j ordered.map(::row), "standby_routes" j ordered.filter { it.standby }.map(::row),
            "excluded_models" j exclusions.sorted()])
            .copy(headers = (host.jsonHeaders().view + ("Cache-Control" j "no-store")).toSeries())
    }

    private suspend fun complete(request: HtxRequest, transition: suspend (String, String) -> Unit): HtxResponse {
        val fields = try {
            reifyStrict(request.body.toArray().decodeToString(throwOnInvalidSequence = true)) as? Map<*, *>
        } catch (_: Exception) { null } ?: return host.error(400, "invalid_json", "Expected a JSON object")
        if (fields["model"] != ID) return host.error(404, "model_not_found", "Use $ID")
        val stream = fields["stream"] ?: false
        if (stream !is Boolean) return host.error(400, "invalid_request", "stream must be boolean")
        val messages = fields["messages"] as? List<*>
        if (messages.isNullOrEmpty() || messages.any { message ->
            message !is Map<*, *> || message["content"].let { content ->
                content != null && content !is String && (content !is List<*> || content.any {
                    it !is Map<*, *> || it["type"] != "text" || it["text"] !is String
                })
            }
        }) return host.error(400, "invalid_request", "Expected text chat messages")
        val requested = fields["max_completion_tokens"] ?: fields["max_tokens"]
        val output = if (requested == null) 512 else positiveInt(requested)
            ?: return host.error(400, "invalid_request", "max_tokens must be a positive integer")
        val wire = fields.filterKeys { it in CHAT_FIELDS } + _m["max_tokens" j output]
        val serialized = jsonOf(wire)
        val doc = confixDoc(serialized)
        try { AcpCodec.encodeCompletion(doc, ID) } catch (_: IllegalArgumentException) {
            return host.error(400, "invalid_request", "Invalid chat completion")
        }
        // An intentionally conservative byte budget, not an exact cross-provider token count.
        val inputBudget = serialized.encodeToByteArray().size.toLong()
        val tracked = FreeRequest(defaultSecureIdGenerator.generateHexId("free", 8), inputBudget, output)
        val fitting = routes.filter { (it.facts.output ?: Int.MAX_VALUE) >= output &&
            (it.facts.context ?: Int.MAX_VALUE) >= inputBudget + output && !exhausted(it.facts) }
            .sortedWith(fullOrder)
        if (fitting.isEmpty()) {
            profile.terminal(tracked, "no_fit", 429)
            return trace(host.error(429, "no_free_fit", "No available zero-price route fits the request"), tracked, _l.get())
        }
        val attempts = mutableListOf<FreeAttempt>()
        val remaining = fitting.filterNot { it.standby }.toMutableList()
        val spare = fitting.filter { it.standby }.toMutableList()
        val attemptedRoutes = mutableSetOf<String>() // track route IDs (provider/model), not just providers
        val attemptsPerProvider = mutableMapOf<String, Int>().withDefault { 0 }
        val primaryBudget = TimeSource.Monotonic.markNow() + (attemptMs * MAX_ATTEMPTS).milliseconds
        var standby = false
        var spareAttempts = 0
        var spareBudget: TimeSource.Monotonic.ValueTimeMark? = null
        var waitRemaining = 750L
        while (true) {
            if (remaining.isEmpty() || attempts.size >= MAX_ATTEMPTS || primaryBudget.hasPassedNow()) standby = true
            val candidates = if (standby) spare else remaining
            if (candidates.isEmpty() || spareAttempts >= MAX_SPARE_ATTEMPTS) break
            val budget = if (standby) spareBudget ?: (TimeSource.Monotonic.markNow() + (attemptMs * MAX_SPARE_ATTEMPTS).milliseconds).also { spareBudget = it }
                else primaryBudget
            if (budget.hasPassedNow()) break
            val admission = profile.reserve(tracked, candidates, attemptedRoutes, attempts.lastOrNull())
            val dispatch = admission.dispatch
            if (dispatch == null) {
                val version = admission.waitVersion
                if (version == null) {
                    if (!standby && spare.isNotEmpty()) { standby = true; continue }
                    break
                }
                val wait = TimeSource.Monotonic.markNow()
                val available = withTimeoutOrNull(minOf(waitRemaining, (-budget.elapsedNow()).inWholeMilliseconds)) {
                    profile.awaitRelease(version)
                    true
                } == true
                waitRemaining -= wait.elapsedNow().inWholeMilliseconds
                if (available) continue
                if (!standby && spare.isNotEmpty()) { standby = true; continue }
                profile.terminal(tracked, "saturated", 503)
                val busy = host.error(503, "proxy_saturated", "Eligible local provider slots are busy")
                return trace(busy.copy(headers = (busy.headers.view + ("Retry-After" j "1")).toSeries()), tracked, attempts)
            }
            val route = dispatch.route
            if (standby) {
                spareAttempts++
                // Opportunistically scavenge missing model facts for hot spare
                val scavenged = scavengeFacts(route)
                if (scavenged !== route) {
                    // Replace in spare list if it was updated (for potential retry)
                    val idx = spare.indexOfFirst { it.id == route.id }
                    if (idx >= 0) spare[idx] = scavenged
                }
            }
            attemptedRoutes += route.id
            attemptsPerProvider[route.provider] = (attemptsPerProvider[route.provider] ?: 0) + 1
            println("[PROVIDER LIMIT] provider=${route.provider} attempts=${attemptsPerProvider[route.provider]} max=$MAX_ATTEMPTS_PER_PROVIDER remaining=${remaining.size} spare=${spare.size}")
            // Filter out providers that have exceeded their attempt limit
            if (attemptsPerProvider[route.provider]!! >= MAX_ATTEMPTS_PER_PROVIDER) {
                println("[PROVIDER LIMIT] Removing provider ${route.provider} from remaining and spare")
                remaining.removeAll { it.provider == route.provider }
                spare.removeAll { it.provider == route.provider }
            }
            val timeout = minOf(attemptMs, (-budget.elapsedNow()).inWholeMilliseconds).coerceAtLeast(1)
            var status = 499
            val result = try {
                if (stream) {
                    val previous = attempts.lastOrNull()
                    val action = when {
                        previous != null -> "Switching after ${previous.route.provider} returned ${previous.status}"
                        route.standby -> "Using standby"
                        else -> "Selected"
                    }
                    val context = route.facts.context?.let { "$it-token context" } ?: "context unknown"
                    val note = if (simulated) {
                        val reason = when (route.provider) {
                            "fake-quota" -> "quota"
                            "fake-delay" -> "timeout"
                            "fake-ready" -> "ready"
                            else -> "switch"
                        }
                        "[free-proxy] $reason: ${route.provider}/${route.model}"
                    } else "[free-proxy] $action: ${route.provider}/${route.model} ($context)."
                    transition(tracked.id, if (note.length <= 40) note else note.substring(0, 40) + "\n")
                }
                val answer = withTimeoutOrNull(timeout) { mux.completion(route.id, doc, timeoutMs = timeout, expectedBaseUrl = route.base) }
                currentCoroutineContext().ensureActive()
                val failure = answer?.exceptionOrNull()
                status = when {
                    answer?.isSuccess == true -> if (usable(answer.getOrThrow())) 200 else 502
                    answer == null || failure is TimeoutCancellationException -> 504
                    failure is CancellationException -> throw failure
                    failure is ModelHttpFailure -> failure.status
                    else -> 502
                }
                answer
            } finally {
                attempts += withContext(NonCancellable) { profile.finish(tracked, dispatch, status) }
            }
            if (status == 200 && result != null)
                return reply(result.getOrThrow(), stream, fields["stream_options"], tracked, attempts, route.provider)
            // For NVIDIA, 400 often means model doesn't support chat completions; try next model
            val isNvidia = route.provider == "nvidia"
            if ((status == 400 || status == 422) && !isNvidia)
                return trace(host.error(status, "invalid_request", "Upstream rejected the request"), tracked, attempts)
            // These siblings resolve the same provider credential. Don't spend the request's
            // remaining attempts repeating that rejected authentication while another slot is busy.
            if (status == 401) candidates.removeAll { it.provider == route.provider }
        }
        val status = if (attempts.all { it.status == 429 }) 429 else if (attempts.last().status == 504) 504 else 502
        profile.terminal(tracked, "unavailable", status)
        return trace(host.error(status, "free_routes_unavailable", "No zero-price route completed the request"), tracked, attempts)
    }

    private fun reply(doc: ConfixDoc, stream: Boolean, options: Any?, tracked: FreeRequest, attempts: List<FreeAttempt>, provider: String): HtxResponse {
        val raw = reifyStrict(doc.src.toArray().decodeToString()) as Map<*, *>
        val envelope = raw + _m["model" j ID, "created" j (raw["created"] ?: 0)]
        if (!stream) return trace(host.json(200, envelope), tracked, attempts, provider)
        // Buffer until a route succeeds so no fallback can splice two assistant/tool turns.
        val base = envelope.filterKeys { it in _s["model", "system_fingerprint"] } +
            _m["id" j tracked.id, "created" j 0, "object" j "chat.completion.chunk"]
        val choices = (envelope["choices"] as List<*>).filterIsInstance<Map<*, *>>()
        val requestedUsage = (options as? Map<*, *>)?.get("include_usage") == true
        val sse = buildString {
            fun frame(choices: Any, usage: Any? = null) {
                val chunk = base + _m["choices" j choices]
                append("data: ").append(jsonOf(if (requestedUsage) chunk + _m["usage" j usage] else chunk)).append("\n\n")
            }
            frame(choices.mapIndexed { index, row ->
                val message = row["message"] as Map<*, *>
                val calls = (message["tool_calls"] as? List<*>)?.filterIsInstance<Map<*, *>>()
                val delta = if (calls == null) message else message + _m["tool_calls" j calls.mapIndexed { i, call -> call + _m["index" j i] }]
                _m["index" j (row["index"] ?: index), "delta" j delta, "finish_reason" j null]
            })
            frame(choices.mapIndexed { index, row ->
                _m["index" j (row["index"] ?: index), "delta" j _m.get<String, Any?>(), "finish_reason" j (row["finish_reason"] ?: "stop")]
            })
            if (requestedUsage && envelope["usage"] != null) frame(_l.get<Any?>(), envelope["usage"])
            append("data: [DONE]\n\n")
        }
        return trace(HtxResponse(200, ByteSeries(sse.encodeToByteArray()), htxHeaders("Content-Type" j "text/event-stream")), tracked, attempts, provider)
    }

    private fun trace(reply: HtxResponse, tracked: FreeRequest, attempts: List<FreeAttempt>, provider: String? = null): HtxResponse =
        reply.copy(headers = (reply.headers.view.toList() + buildList {
            add("X-Free-Proxy-Request-Id" j tracked.id)
            add("X-Free-Proxy-Statuses" j attempts.joinToString(",") { it.status.toString() })
            add("X-Free-Proxy-Attempt-Ms" j attempts.joinToString(",") { it.elapsedMs.toString() })
            if (provider != null) add("X-Free-Proxy-Provider" j provider)
            if (simulated) add("X-Free-Proxy-Mode" j "fake")
        }).toSeries())

    companion object {
        const val ID = "free-proxy"
        const val MIN_CONTEXT = 256_000
        const val KILO_FREE_BASE = "https://api.kilo.ai/api/gateway"
        private const val MAX_ATTEMPTS = 12
        private const val MAX_SPARE_ATTEMPTS = 4
        private const val MAX_ATTEMPTS_PER_PROVIDER = 3
        private val CHAT_FIELDS = _s["model", "messages", "tools", "tool_choice", "parallel_tool_calls", "temperature", "top_p", "stop", "response_format"]
        val catalogProviders = _s["openrouter", "nous", "opencode-zen", "kilocode", "nvidia"]
        private val NATIVE_RATE_FIELDS = _s["prompt", "completion", "input_cache_read", "input_cache_write",
            "internal_reasoning", "request", "image", "image_token", "audio", "web_search"]
        private val NATIVE_ZERO = Regex("""0+(?:\.0+)?""")
        private val order = compareByDescending<FreeRoute> { it.catalogEpoch ?: Long.MIN_VALUE }
            .thenBy { it.facts.output ?: Int.MAX_VALUE }

        private fun usable(reply: ConfixDoc): Boolean {
            val root = reifyStrict(reply.src.toArray().decodeToString()) as? Map<*, *> ?: return false
            return (root["choices"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().any { choice ->
                val message = choice["message"] as? Map<*, *> ?: return@any false
                !(message["content"] as? String).isNullOrBlank() ||
                    !(message["refusal"] as? String).isNullOrBlank() ||
                    !(message["tool_calls"] as? List<*>).isNullOrEmpty()
            }
        }

        fun listingItem(id: String, provider: String, facts: String): Map<String, Any> {
            val bytes = facts.encodeToByteArray()
            return _m["id" j id, "object" j "model", "created" j 0, "owned_by" j provider,
                "describedby" j _l[_m["mediaType" j "application/json", "size" j bytes.size,
                    "digest" j "sha256:${ContentId.of(bytes).hex}", "data" j Base64.encode(bytes)]]]
        }

        fun routes(provider: String, base: String, listing: String): List<FreeRoute> {
            val parsed = reifyStrict(listing) { token ->
                // Underflow must not turn a positive native charge into a zero.
                token.toDoubleOrNull()?.takeIf { it.isFinite() &&
                    (it != 0.0 || token.takeWhile { c -> c != 'e' && c != 'E' }.none { c -> c in '1'..'9' }) }
            }
            val rows = (parsed as? Map<*, *>)?.get("data") as? List<*>
                ?: throw IllegalArgumentException("Expected a /models listing with data")
            return rows.filterIsInstance<Map<*, *>>().mapNotNull { row ->
                val model = (row["id"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                // An invalid descriptor is not permission to downgrade to the vendor fields.
                val described = row.containsKey("describedby")
                val item = when (provider) {
                    "openrouter", "nous" -> {
                        if (!model.endsWith(":free")) return@mapNotNull null
                        if (described) row else nativeItem(provider, model, row) ?: return@mapNotNull null
                    }
                    "kilocode" -> {
                        if (row["isFree"] != true || !(model.endsWith(":free") || model == "kilo-auto/free")) return@mapNotNull null
                        val native = nativeItem(provider, model, row) ?: return@mapNotNull null
                        if (described) row else native
                    }
                    "opencode-zen" -> {
                        if (!(model.endsWith("-free") || model == "big-pickle")) return@mapNotNull null
                        val native = zenItem(provider, model, row) ?: return@mapNotNull null
                        if (described) row else native
                    }
                    "nvidia" -> {
                        // NVIDIA NIM models: pricing/context may be null; assume free if null, use defaults
                        val native = nvidiaItem(provider, model, row) ?: return@mapNotNull null
                        if (described) row else native
                    }
                    else -> row
                }
                val outcome = ModelMetadataCheck.read(jsonOf(_m["data" j _l[item]]), model)
                val facts = outcome.facts?.takeIf { it.zeroCost && outcome.warnings.isEmpty() && !zeroQuota(it) }
                    ?: return@mapNotNull null
                val release = (row["release_date"] as? String)?.let {
                    runCatching { Instant.parse("${it}T00:00:00Z").epochSeconds }.getOrNull()
                }
                val created = (row["created"] as? Number)?.toLong()?.takeIf { it > 0 && provider != "opencode-zen" }
                FreeRoute(provider, model, base, facts, catalogEpoch = release ?: created)
            }
        }

        private fun nativeItem(provider: String, model: String, row: Map<*, *>): Map<String, Any>? {
            val pricing = row["pricing"] as? Map<*, *> ?: return null
            if (!pricing.containsKey("prompt") || !pricing.containsKey("completion") ||
                pricing.any { (key, value) ->
                    if (provider == "kilocode" && key == "discount") value != 0.0
                    else key !in NATIVE_RATE_FIELDS || value !is String || !NATIVE_ZERO.matches(value)
                }) return null
            val top = row["top_provider"] as? Map<*, *>
            val context = _l[positiveInt(row["context_length"]), positiveInt(top?.get("context_length"))].filterNotNull().minOrNull()
            return nativeFacts(provider, model, context, positiveInt(top?.get("max_completion_tokens")))
        }

        private fun zenItem(provider: String, model: String, row: Map<*, *>): Map<String, Any>? {
            if (row["recommended_api"] != "chat-completions" ||
                (row["api"] as? Map<*, *>)?.get("chat-completions") !is Map<*, *>) return null
            val cost = row["cost"] as? Map<*, *> ?: return null
            val text = cost["text"] as? Map<*, *> ?: return null
            if (cost.keys != _s["text"] || text.keys != _s["input", "output"]) return null
            for (direction in text.values) {
                val rate = direction as? Map<*, *> ?: return null
                if (rate["price"] != 0.0 || rate.keys.any { it !in _s["price", "cache"] }) return null
                if (rate.containsKey("cache")) {
                    val cache = rate["cache"] as? Map<*, *> ?: return null
                    if (cache.any { (key, value) -> key !in _s["read", "write"] || value != 0.0 }) return null
                }
            }
            val limit = row["limit"] as? Map<*, *>
            return nativeFacts(provider, model, positiveInt(limit?.get("context")), positiveInt(limit?.get("output")))
        }

        private fun nativeFacts(provider: String, model: String, context: Int?, output: Int?): Map<String, Any> {
            val limit = _m["context" j context, "output" j output].filterValues { it != null }
            val facts = jsonOf(_m["layer" j "provider", "limit" j limit, "pricing" j _m["billing" j "free", "tokens" j _m["input" j 0, "output" j 0]]])
            return listingItem(model, provider, facts)
        }

        private fun nvidiaItem(provider: String, model: String, row: Map<*, *>): Map<String, Any>? {
            // NVIDIA NIM models: pricing/context may be null in /models response
            // Treat null pricing as free (NIM free tier), use default context if not provided
            val pricing = row["pricing"] as? Map<*, *>
            val top = row["top_provider"] as? Map<*, *>
            
            // Check if explicitly free (pricing with zero values) or null (assumed free for NIM)
            val isFree = if (pricing == null) true
                else pricing.any { (_, value) -> value is String && NATIVE_ZERO.matches(value) }
            
            if (!isFree) return null
            
            // Use context from row or top_provider, default to 256k if not specified (MIN_CONTEXT)
            val context = _l[positiveInt(row["context_length"]), positiveInt(top?.get("context_length"))].filterNotNull().minOrNull()
                ?: 262144 // Default 256k for NIM models without explicit context
            
            val output = positiveInt(top?.get("max_completion_tokens")) ?: 4096
            
            return nativeFacts(provider, model, context, output)
        }

        private fun positiveInt(value: Any?): Int? = (value as? Number)?.toDouble()?.let {
            if (it in 1.0..Int.MAX_VALUE.toDouble() && it % 1 == 0.0) it.toInt() else null
        }

        private fun zeroQuota(facts: ModelFacts): Boolean =
            _l["requests_per_minute", "requests_per_day", "tokens_per_minute", "input_tokens_per_minute",
                "output_tokens_per_minute", "tokens_per_day", "concurrent"]
                .any { (facts.rateLimits?.get(it) as? Number)?.toDouble() == 0.0 } ||
            ((facts.rateLimits?.get("concurrency") as? Map<*, *>)?.get("requests") as? Number)?.toDouble() == 0.0

        private fun exhausted(facts: ModelFacts): Boolean {
            val limits = facts.rateLimits ?: return false
            return (limits["windows"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().any { window ->
                val used = (window["used_percent"] as? Number)?.toDouble() ?: 0.0
                val reset = (window["resets_at"] as? String)?.let { runCatching { Instant.parse(it) }.getOrNull() }
                (window["exhausted"] == true || used >= 100) && (reset == null || reset > Clock.System.now())
            }
        }

        fun live(keyMux: KeyMux, routes: List<FreeRoute>, attemptMs: Long = 20_000, providerSlots: Int = 1,
                 exclusions: Set<String> = emptySet(), preferences: List<String> = emptyList(),
                 grouping: FreeProxyProfile.Grouping = FreeProxyProfile.Grouping.BY_PROVIDER): FreeProxy =
            FreeProxy(keyMux, routes, attemptMs, simulated = false, providerSlots = providerSlots, exclusions = exclusions, preferences = preferences, grouping = grouping)

        /** Fetch missing model facts from provider's /models endpoint for a standby route. */
        private suspend fun scavengeFacts(route: FreeRoute): FreeRoute {
            if (route.facts.context != null && route.facts.output != null) return route // already complete
            val htx = currentCoroutineContext()[HtxKey] ?: return route
            val request = parseHtxRequest("${route.base.trimEnd('/')}/models").copy(
                timeoutMs = 10_000, maxResponseBytes = 4 * 1024 * 1024).withTransportDefaults()
            return try {
                val response = htx.request(request)
                if (response.status != 200) return route
                val listing = response.body.toArray().decodeToString(throwOnInvalidSequence = true)
                val rows = (reifyStrict(listing) as Map<*, *>)["data"] as? List<*> ?: return route
                val item = rows.filterIsInstance<Map<*, *>>().firstOrNull { it["id"] == route.model }
                    ?: return route
                val outcome = ModelMetadataCheck.read(jsonOf(_m["data" j _l[item]]), route.model)
                val facts = outcome.facts?.takeIf { it.zeroCost && outcome.warnings.isEmpty() && !zeroQuota(it) }
                    ?: return route
                FreeRoute(route.provider, route.model, route.base, facts, route.standby, route.catalogEpoch, route.auth)
            } catch (_: Exception) { route }
        }

        fun catalog(provider: String, base: String, listing: String, standby: Boolean, exclusions: Set<String> = emptySet()): List<FreeRoute> =
            routes(provider, base, listing).filter { (it.facts.context ?: 0) >= MIN_CONTEXT && it.model !in exclusions }
                .map { FreeRoute(it.provider, it.model, it.base, it.facts, standby, it.catalogEpoch,
                    if (provider == "kilocode" && base == KILO_FREE_BASE) LlmAuth.NONE else LlmAuth.REQUIRED) }

        fun fake(keyMux: KeyMux, attemptMs: Long = 250, providerSlots: Int = 1,
                 grouping: FreeProxyProfile.Grouping = FreeProxyProfile.Grouping.BY_PROVIDER): FreeProxy {
            val facts = """{"layer":"provider","limit":{"context":65536,"output":16384},"pricing":{"billing":"free"}}"""
            val name = "free-proxy-${kotlin.random.Random.nextLong()}"
            val routes = _l["fake-quota", "fake-delay", "fake-ready"].flatMapIndexed { i, provider ->
                val reason = when (i) {
                    0 -> "quota"
                    1 -> "timeout"
                    else -> "ready"
                }
                val script = ModelScript("$name-$i", emptySeriesOf(), "fake: recovered", exchange = {
                    when (i) {
                        0 -> throw ModelHttpFailure(429, "Simulated quota exhaustion")
                        // The one that times out never answers: after a delay it would, and on a stalled machine before its timeout came.
                        1 -> awaitCancellation()
                    }
                })
                routes(provider, ModelScript.register(script), jsonOf(_m["data" j _l[listingItem("chat", provider, facts)]]))
            }
            return FreeProxy(keyMux, routes, attemptMs, simulated = true, providerSlots = providerSlots, grouping = grouping)
        }
    }
}
