package borg.trikeshed.agent.modelmux

import borg.trikeshed.agent.keymux.*
import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.modelmetadata.*
import borg.trikeshed.parse.*
import borg.trikeshed.userspace.reactor.MuxReactorElement
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.*

class FreeProxyTest {
    @Test fun quotaStandoffUsesTheStandbyProvidersOwnCredential(): Unit = runBlocking {
        val keys = KeyMux {
            bind("llm.first.key", TestKeySource(value = "first-fixture"))
            bind("llm.second.key", TestKeySource(value = "second-fixture"))
        }
        val primary = FreeRoute("first", "main", "https://first.invalid/v1", ModelFacts(null, "provider", 300000, 512))
        val spare = FreeRoute("second", "spare", "https://second.invalid/v1", ModelFacts(null, "provider", 256000, 256), standby = true)
        val proxy = FreeProxy.live(keys, _l[spare, primary])
        val calls = mutableListOf<String>()
        val htx = openHtxElement(routeService = object : HtxRouteService {
            override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
                val host = request.target.host
                calls += host
                assertEquals("Bearer ${host.substringBefore('.')}-fixture", request.headerValue("Authorization"))
                val body = """{"id":"spare-fixture","choices":[{"message":{"role":"assistant","content":"local spare"},"finish_reason":"stop"}]}"""
                return HtxExchangeResult(state.copy(lifecycle = HtxExchangeLifecycle.RESPONDED, request = request,
                    response = HtxResponse(if (host == "first.invalid") 429 else 200, ByteSeries(body.encodeToByteArray()))))
            }
        })
        val reactor = MuxReactorElement()
        try {
            val body = ByteSeries("""{"model":"free-proxy","messages":[{"role":"user","content":"probe"}],"max_tokens":20}""".encodeToByteArray())
            val reply = withContext(htx + reactor) {
                proxy.handle(parseHtxRequest("http://localhost/v1/chat/completions", method = HtxMethod.POST, body = body))!!
            }
            assertEquals(200, reply.status)
            assertEquals("429,200", reply.headers.headerValue("X-Free-Proxy-Statuses"))
            assertEquals(_l["first.invalid", "second.invalid"], calls)
        } finally {
            reactor.close()
            htx.close()
        }
    }

    @Test fun providerPoolsRejectUndersizedAndUnknownContext() {
        val listing = """{"data":[
          {"id":"vendor/short:free","pricing":{"prompt":"0","completion":"0"},"context_length":255999},
          {"id":"vendor/at-floor:free","pricing":{"prompt":"0","completion":"0"},"context_length":256000},
          {"id":"vendor/unknown:free","pricing":{"prompt":"0","completion":"0"}}
        ]}"""
        for (standby in _l[false, true]) {
            val routes = FreeProxy.catalog("openrouter", "https://openrouter.ai/api/v1", listing, standby)
            assertEquals("vendor/at-floor:free", routes.single().model)
            assertEquals(standby, routes.single().standby)
        }
    }

    @Test fun rosterRanksDatedModelsAndExcludesTheExactBlacklistedModel(): Unit = runBlocking {
        val listing = """{"data":[
          {"id":"vendor/old:free","pricing":{"prompt":"0","completion":"0"},"context_length":256000,"created":100},
          {"id":"vendor/blocked:free","pricing":{"prompt":"0","completion":"0"},"context_length":256000,"created":1000},
          {"id":"vendor/unknown:free","pricing":{"prompt":"0","completion":"0"},"context_length":256000},
          {"id":"vendor/new:free","pricing":{"prompt":"0","completion":"0"},"context_length":256000,"created":200}
        ]}"""
        val exclusions = _s["vendor/blocked:free"]
        val catalog = FreeProxy.catalog("openrouter", "https://openrouter.ai/api/v1", listing, standby = false, exclusions = exclusions)
        val proxy = FreeProxy.live(KeyMux { }, catalog, exclusions = exclusions)
        val response = assertNotNull(proxy.handle(parseHtxRequest("http://localhost/v1/free-proxy/status")))
        val status = reifyStrict(response.body.toArray().decodeToString()) as Map<*, *>
        val rows = (status["routes"] as List<*>).filterIsInstance<Map<*, *>>()
        assertEquals(_l["vendor/new:free", "vendor/old:free", "vendor/unknown:free"], rows.map { it["model"] })
        assertEquals(exclusions.toList(), status["excluded_models"])
        val preferred = FreeProxy.live(KeyMux { }, catalog, preferences = _l["openrouter/vendor/old:free"])
        val ranked = assertNotNull(preferred.handle(parseHtxRequest("http://localhost/v1/free-proxy/status")))
        val rankedRows = ((reifyStrict(ranked.body.toArray().decodeToString()) as Map<*, *>)["routes"] as List<*>).filterIsInstance<Map<*, *>>()
        assertEquals(_l["vendor/old:free", "vendor/new:free", "vendor/unknown:free"], rankedRows.map { it["model"] })
    }

    @Test fun authenticationFailureDoesNotSpendAttemptsOnSiblingModels(): Unit = runBlocking {
        val keys = KeyMux { bind("llm.first.key", TestKeySource(value = "first-fixture")) }
        val facts = ModelFacts(null, "provider", 8192, 512)
        val routes = _l["a", "b"].map { FreeRoute("first", it, "https://first.invalid/v1", facts) }
        val proxy = FreeProxy.live(keys, routes)
        var calls = 0
        val htx = openHtxElement(routeService = object : HtxRouteService {
            override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
                calls++
                return HtxExchangeResult(state.copy(lifecycle = HtxExchangeLifecycle.RESPONDED,
                    request = request, response = HtxResponse(401)))
            }
        })
        val reactor = MuxReactorElement()
        try {
            val body = ByteSeries("""{"model":"free-proxy","messages":[{"role":"user","content":"probe"}],"max_tokens":20}""".encodeToByteArray())
            val reply = withContext(htx + reactor) {
                proxy.handle(parseHtxRequest("http://localhost/v1/chat/completions", method = HtxMethod.POST, body = body))!!
            }
            assertEquals(1, calls)
            assertEquals("401", reply.headers.headerValue("X-Free-Proxy-Statuses"))
        } finally {
            reactor.close()
            htx.close()
        }
    }

    @Test fun providerSlotsShareCapacityAndExposeObservedLoadRatherThanInventingQuota(): Unit = runBlocking {
        fun route(provider: String, limit: Int?): FreeRoute {
            val facts = ModelFacts("chat", "provider", 8192, 512,
                rateLimits = limit?.let { _m["concurrency" j _m["requests" j it]] })
            return FreeRoute(provider, "chat", "https://$provider.invalid/v1", facts)
        }
        val routes = _l[route("a", 1), route("b", null)]
        val profile = FreeProxyProfile(routes, slots = 2)
        suspend fun reserve(id: String) = profile.reserve(FreeRequest(id, 64, 20), routes, _s.get(), null)
        val a = assertNotNull(reserve("1").dispatch)
        val b = assertNotNull(reserve("2").dispatch)
        val c = assertNotNull(reserve("3").dispatch)
        assertEquals(_l["a", "b", "b"], _l[a, b, c].map { it.route.provider })
        val waiting = assertNotNull(reserve("4").waitVersion)
        profile.finish(FreeRequest("2", 64, 20), b, 429)
        profile.awaitRelease(waiting)
        assertNull(reserve("4").dispatch, "the reported 429 leaves b cooling down")
        profile.finish(FreeRequest("3", 64, 20), c, 200)
        profile.finish(FreeRequest("1", 64, 20), a, 200)
        val counters = profile.snapshot()["providers"] as Map<*, *>
        val observed = counters["b"] as Map<*, *>
        assertEquals(2, observed["peak_in_flight"])
        assertEquals(2, observed["peak_in_flight_on_successful_dispatch"])
        assertEquals(0, observed["in_flight"])
        assertEquals(2L, observed["attempts_last_60s"])
        assertEquals(1L, observed["rate_limits_last_60s"])
        assertEquals(_m["429" j 1L, "200" j 1L], observed["outcomes"])
    }

    @Test fun recoveryPrefersAnIndependentProviderAndKeepsCredentialsRouteScoped(): Unit = runBlocking {
        val keys = KeyMux {
            bind("llm.first.key", TestKeySource(value = "first-fixture"))
            bind("llm.second.key", TestKeySource(value = "second-fixture"))
        }
        fun route(provider: String, model: String, cap: Int): FreeRoute {
            val facts = """{"layer":"provider","limit":{"context":8192,"output":$cap},"pricing":{"billing":"free"}}"""
            val listing = jsonOf(_m["data" j _l[FreeProxy.listingItem(model, provider, facts)]])
            return FreeProxy.routes(provider, "https://$provider.invalid/v1", listing).single()
        }
        val proxy = FreeProxy.live(keys, _l[route("first", "a", 256), route("first", "b", 512), route("second", "c", 1024)])
        suspend fun status(): List<*> {
            val response = assertNotNull(proxy.handle(parseHtxRequest("http://localhost/v1/free-proxy/status")))
            val doc = reifyStrict(response.body.toArray().decodeToString()) as Map<*, *>
            assertEquals("live", doc["mode"])
            return doc["events"] as List<*>
        }
        assertTrue(status().isEmpty())
        val calls = mutableListOf<String>()
        val transport = object : HtxRouteService {
            override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
                val provider = request.target.host.substringBefore('.')
                assertEquals("Bearer $provider-fixture", request.headerValue("Authorization"))
                assertEquals("/v1/chat/completions", request.target.requestPath)
                val envelope = reifyStrict(request.body.toArray().decodeToString()) as Map<*, *>
                // Read the status while this upstream request has not received a response yet.
                val event = status().last() as Map<*, *>
                assertEquals(if (calls.isEmpty()) "selected" else "switched", event["phase"])
                assertEquals(provider, event["provider"])
                assertEquals(envelope["model"], event["model"])
                assertEquals(8192, (event["context_window_tokens"] as Number).toInt())
                assertEquals(20, (event["requested_output_tokens"] as Number).toInt())
                assertEquals(if (calls.isEmpty()) null else 502, (event["previous_status"] as? Number)?.toInt())
                calls += "$provider/${envelope["model"]}"
                val content = if (calls.size == 1) "" else "recovered"
                val reply = """{"id":"fixture","choices":[{"index":0,"message":{"role":"assistant","content":"$content"},"finish_reason":"stop"}]}"""
                return HtxExchangeResult(state.copy(lifecycle = HtxExchangeLifecycle.RESPONDED, request = request,
                    response = HtxResponse(200, ByteSeries(reply.encodeToByteArray()))))
            }
        }
        val htx = openHtxElement(routeService = transport)
        val reactor = MuxReactorElement()
        try {
            val body = ByteSeries("""{"model":"free-proxy","messages":[{"role":"user","content":"probe"}],"max_tokens":20}""".encodeToByteArray())
            val reply = withContext(htx + reactor) {
                proxy.handle(parseHtxRequest("http://localhost/v1/chat/completions", method = HtxMethod.POST, body = body))!!
            }
            assertEquals(200, reply.status)
            assertEquals("502,200", reply.headers.headerValue("X-Free-Proxy-Statuses"))
            // On non-auth failure (502), try other models from same provider first; second call succeeds
            assertEquals(_l["first/a", "first/b"], calls)
            val requestId = assertNotNull(reply.headers.headerValue("X-Free-Proxy-Request-Id"))
            val events = status().filterIsInstance<Map<*, *>>()
            assertTrue(events.all { it["request_id"] == requestId })
            assertEquals(_l["selected", "failed", "switched", "completed"], events.map { it["phase"] })
        } finally {
            reactor.close()
            htx.close()
        }
    }

    @Test fun adaptsNativePublicPricesWithoutDowngradingDamagedFacts() {
        val listing = """{"data":[
          {"id":"vendor/free:free","pricing":{"prompt":"0","completion":"0","input_cache_read":"0"},"context_length":4096,"top_provider":{"max_completion_tokens":512}},
          {"id":"vendor/no-suffix","pricing":{"prompt":"0","completion":"0"}},
          {"id":"vendor/fee:free","pricing":{"prompt":"0","completion":"0","request":"0.01"}},
          {"id":"vendor/unknown-dimension:free","pricing":{"prompt":"0","completion":"0","something":"0"}},
          {"id":"vendor/no-output-price:free","pricing":{"prompt":"0"}},
          {"id":"vendor/almost-free:free","pricing":{"prompt":"0","completion":"1e-1000"}},
          {"id":"vendor/invalid-facts:free","pricing":{"prompt":"0","completion":"0"},"describedby":[]}
        ]}"""
        val routes = FreeProxy.routes("openrouter", "https://openrouter.ai/api/v1", listing)
        assertEquals(_l["vendor/free:free"], routes.map { it.model })
        assertEquals(4096, routes.single().facts.context)
        assertEquals(512, routes.single().facts.output)
    }

    @Test fun admitsOnlyZeroPriceChatFromZen() {
        val chat = """{"id":"big-pickle","recommended_api":"chat-completions","api":{"chat-completions":{}},"cost":{"text":{"input":{"price":0,"cache":{"read":0}},"output":{"price":0}}},"limit":{"context":8192,"output":512}}"""
        val decision = chat.replace("big-pickle", "jev-1.13-free").replace("chat-completions", "systemone")
        val paid = chat.replace("big-pickle", "paid-free").replace("\"read\":0", "\"read\":1e-1000")
        val damaged = chat.dropLast(1).replace("big-pickle", "damaged-free") + """, "describedby":[]}"""
        val routes = FreeProxy.routes("opencode-zen", "https://opencode.ai/zen/v1", """{"data":[$chat,$decision,$paid,$damaged]}""")
        assertEquals(_l["big-pickle"], routes.map { it.model })
        assertEquals(8192, routes.single().facts.context)
        assertEquals(512, routes.single().facts.output)
    }

    @Test fun kiloAdmitsExplicitFreeIdsWithVerifiedPricing() {
        val direct = """{"id":"vendor/model:free","isFree":true,"pricing":{"prompt":"0","completion":"0","discount":0}}"""
        val auto = direct.replace("vendor/model:free", "kilo-auto/free")
        val ambiguous = direct.replace("vendor/model:free", "kilo-auto/efficient")
        val paid = direct.replace("vendor/model:free", "vendor/paid:free").replace("\"completion\":\"0\"", "\"completion\":\"1\"")
        val routes = FreeProxy.routes("kilocode", "https://ai-gateway.kilo.ai/api/v1", """{"data":[$direct,$auto,$ambiguous,$paid]}""")
        assertEquals(_l["vendor/model:free", "kilo-auto/free"], routes.map { it.model })
    }

    @Test fun verifiedFreeCatalogExcludesPaidUnknownTamperedAndExhaustedRoutes() {
        val base = """{"layer":"route","limit":{"output":256},"pricing":{"billing":"free"}}"""
        val listing = jsonOf(_m["data" j _l[
            FreeProxy.listingItem("ok", "one", base),
            FreeProxy.listingItem("paid", "one", base.replace("free", "subscription")),
            _m["id" j "unknown"],
            FreeProxy.listingItem("bad", "one", base).let { it + _m["describedby" j _l[_m["mediaType" j "application/json", "data" j "e30=", "size" j 2, "digest" j "sha256:wrong"]]] },
            FreeProxy.listingItem("spent", "one", base.dropLast(1) + """, "rate_limits":{"requests_per_day":0}}""")
        ]])
        assertEquals(_l["ok"], FreeProxy.routes("one", "https://one.invalid/v1", listing).map { it.model })
    }

    @Test fun fakeProvidersRecoverFromQuotaAndTimeoutAndExposeWireMetadata(): Unit = runBlocking(Airgap()) {
        val proxy = FreeProxy.fake(KeyMux { }, attemptMs = 100)
        val listing = proxy.handle(parseHtxRequest("http://localhost/v1/models"))!!
        val facts = ModelMetadataCheck.read(listing.body.toArray().decodeToString(), FreeProxy.ID).facts
        assertNotNull(facts)
        val body = ByteSeries("""{"model":"free-proxy","messages":[{"role":"user","content":"probe"}],"max_tokens":20,"stream":true}""".encodeToByteArray())
        val notes = mutableListOf<String>()
        val reply = proxy.handle(parseHtxRequest("http://localhost/v1/chat/completions", method = HtxMethod.POST, body = body)) { _, note ->
            notes += note
        }!!
        assertEquals(200, reply.status)
        assertEquals("text/event-stream", reply.headers.headerValue("Content-Type"))
        assertEquals("429,504,200", reply.headers.headerValue("X-Free-Proxy-Statuses"))
        val timings = assertNotNull(reply.headers.headerValue("X-Free-Proxy-Attempt-Ms")).split(',').map(String::toLong)
        assertEquals(3, timings.size)
        assertTrue(timings[1] >= 90)
        val text = reply.body.toArray().decodeToString()
        assertContains(text, "fake: recovered")
        // Fake mode uses short reason-based notes (max 40 chars)
        assertTrue(notes.size == 3 && "quota" in notes[0] && "timeout" in notes[1])
        assertFalse("[free-proxy]" in text)
        assertContains(text, "\"model\":\"free-proxy\"")
        assertTrue(text.endsWith("data: [DONE]\n\n"))
    }
}
