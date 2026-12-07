@file:Suppress("UNCHECKED_CAST", "FunctionName")

package borg.trikeshed.litebike

import borg.trikeshed.parse.reify
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.parse.jsonOf

import borg.trikeshed.cursor.blackboardContext
import borg.trikeshed.forge.persistence.CausalWal
import borg.trikeshed.graph.CausalGraphNode
import borg.trikeshed.graph.CausalGraphNodeIndex
import borg.trikeshed.graph.causalGraphNode
import borg.trikeshed.kanban.ForgeKanbanIngest
import borg.trikeshed.context.nuid.Capability
import borg.trikeshed.context.nuid.Nonce
import borg.trikeshed.context.nuid.Nuid
import borg.trikeshed.context.nuid.NuidFanoutElement
import borg.trikeshed.context.nuid.Subnet
import borg.trikeshed.context.nuid.TraitSpace
import borg.trikeshed.context.nuid.Workgroup
import borg.trikeshed.context.nuid.nuid
import borg.trikeshed.lib.j
import borg.trikeshed.litebike.taxonomy.Protocol
import borg.trikeshed.forge.server.ForgeRoutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousSocketChannel
import java.nio.channels.CompletionHandler
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.nio.file.Files as NioFiles
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess

/**
 * JvmKanbanServer — the daemon that owns one [LitebikeListenerElement] and
 * registers workers for the protocols we serve.
 *
 * There is exactly ONE bind (in [JvmLitebikeBindAdapter]); everything
 * downstream is CCEK. Workers consume channel slots from the listener
 * and run their side of the request.
 *
 * The HTTP layer is *not* a `com.sun.net.httpserver` or a ktor app; it
 * is the HTTP branch of [LitebikeListenerElement.fanoutChannels]. Its job:
 * parse the request line + headers, derive a NUID, dispatch it through
 * [NuidFanoutElement], route to `/api/health`, `/api/cap`, `/api/board`,
 * `/api/metrics`, `/api/jules/surface`, etc., and write back the JSON.
 *
 * The litebike taxonomy file (`borg.trikeshed.litebike.taxonomy.Taxonomy.kt`)
 * is the wire-stable identifier table — same numeric IDs as the Rust
 * side — and is the input that the ProtocolDetector uses to choose the
 * per-request channel.
 */
/** A fallthrough route: answers a request this server does not own, or returns null to decline. Streaming routes receive `respond`. */
typealias ExtraRoute = borg.trikeshed.litebike.WireExtraRoute

/**
 * A binary-safe route: receives the raw request bytes (head + body) and may answer with bytes.
 * Tried before the static assets and the Forge shell so a store-hosted app can own `/`.
 * Streaming entries (see `streamingPaths`) receive `respond` and write their own headers.
 */
typealias RawRoute = borg.trikeshed.litebike.WireRawRoute

private fun requestLine(payload: ByteArray): String {
    val end = payload.indexOfFirst { it == '\r'.code.toByte() || it == '\n'.code.toByte() }
    return String(payload, 0, if (end < 0) payload.size else end, StandardCharsets.UTF_8)
}

class JvmKanbanServer(
    /** Extension seam: tried after the built-in routes and static assets, first non-null wins (BlackboardWire, VmWire, …). */
    private val extraRoutes: List<ExtraRoute> = emptyList(),
    /**
     * Paths an extra/raw route streams on (SSE, `_changes?feed=`): headers + body go straight to
     * `respond`, no Content-Length. An entry without '?' matches the path exactly; an entry with
     * '?' matches the path exactly and requires the query to contain the part after '?'.
     */
    private val streamingPaths: Set<String> = emptySet(),
    /** Binary-safe routes (CouchWire). Tried after `/api/…` built-ins, before static assets and the shell. */
    private val rawRoutes: List<RawRoute> = emptyList(),
    /** Capacity of the listener's fanout event channel; this does not bound request bytes. */
    private val maxRequestBatch: Int = 64,
    /** Root for server-owned state files (.causal.wal). The daemon passes forgeHome; never the worktree. */
    private val stateDir: File = File("."),
    /**
     * Dynamic module claims (exact `/api/…` paths), consulted FIRST in routeHttp — a claimed path
     * SHADOWS the PORTABLE tier and the built-ins (that precedence is the point: an attached
     * KanbanModule takes /api/board away from the fossil parser). Null = no module system.
     */
    private val moduleRoutes: borg.trikeshed.module.ModuleRouteRegistry? = null,
    /**
     * The address [run] binds ([ListenAddress]): the machine's own loopback unless the operator named another. A server bound to
     * any other address has been opened to other machines by its operator, and answers for the peers that reach it.
     */
    private val bind: String = ListenAddress.of(),
    /** Origins besides the loopback names that may change state: comma-separated, `TRIKESHED_ALLOWED_ORIGINS` (see [httpOriginAllowed]). */
    private val allowedOrigins: String? = System.getenv("TRIKESHED_ALLOWED_ORIGINS"),
) {
    /** SSE event stream path — retired with the flywheel; answers 410 Gone. SURFACE_TTL_MS bounds /api/jules/surface cache life. */
    private companion object {
        private const val SSE_PATH = "/api/jules/events"
        private const val SURFACE_TTL_MS = 10_000L

        /** Routes that start a process or a terminal in the daemon: a peer off this machine is not served them unless the bind was opened. */
        private val PROCESS_STARTING = setOf("/api/graal/capsule/spawn")

        /**
         * GET routes that write something (rows S73, S76, S77): they are asked as a POST is, because a page of another site can make the operator's
         * browser send a GET without being able to read the answer. A page names its `Origin` on a GET in CORS mode, and the Origin rule refuses that;
         * a no-cors `fetch`, an `<img>` and a navigation name none, and [httpSiteAllowed] refuses those when the browser says `Sec-Fetch-Site:
         * cross-site` or `same-site`. A browser that sends no `Sec-Fetch-Site`, and a client that is not a browser, are not refused.
         * `GET /api/beliefs/render` rewrites `memories/MEMORY.md`; `GET /api/graal/strength?a=&b=` puts every line of the two blobs it grades into the
         * primary CAS.
         */
        private val WRITING_GETS = setOf("/api/beliefs/render", "/api/graal/strength")
    }

    /** Detached scope for best-effort surface fetches: a timed-out fetch is abandoned, not awaited. */
    private val surfaceScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.Default,
    )

    /**
     * Last computed /api/jules/surface body with its birth time. The GUI polls
     * continuously and each recompute can cost up to 8s of the single HTTP
     * worker's time; a short-lived cache keeps polls O(1) so requests never
     * queue behind each other. Sessions in the cached body are refreshed by
     * the flywheel cycle (30s cadence), so a 10s TTL never serves data staler
     * than the cycle itself.
     */
    @Volatile private var surfaceCache: Pair<Long, String>? = null

    // Daemon state NEVER lands in the CWD/worktree: the causal WAL roots at stateDir
    // (the forge home when the daemon constructs us; CWD only as a bare-server fallback).
    private val causalWal = CausalWal(File(stateDir, ".causal.wal"))
    private val graphIndex = CausalGraphNodeIndex()

    /** The wire HTTP response is the common contract; the server is JVM. */
    typealias HttpResponse = borg.trikeshed.litebike.WireHttpResponse

    /** Marker carrier passed between workers when a request must cross the listener boundary (e.g. submit → board projection). */
    data class HttpWorkItem(
        val requestBytes: ByteArray,
        val method: String,
        val path: String,
        val headers: Map<String, String>,
    )

    fun main(args: Array<String>) {
        var port = 8888
        var donor: String? = null
        val i = args.iterator()
        while (i.hasNext()) {
            when (val a = i.next()) {
                "--port"  -> if (i.hasNext()) port = i.next().toIntOrNull() ?: 8888
                "--donor" -> if (i.hasNext()) donor = i.next()
                "-h", "--help" -> {
                    System.err.println("Usage: JvmKanbanServer [--port N] [--donor path]")
                    exitProcess(2)
                }
            }
        }
        runBlocking { JvmKanbanServer().run(port, donor) }
    }

    suspend fun run(port: Int, donorPath: String?) {
        replayCausalWal()
        val serverJob = SupervisorJob()
        val scope = CoroutineScope(serverJob + Dispatchers.Default)
        val listener = LitebikeListenerElement(parentJob = serverJob, maxBatch = maxRequestBatch).also { it.open() }
        val fanout = NuidFanoutElement(parentJob = serverJob).also { it.open() }

        val processWorkgroup = Workgroup(
            name = "kanban-process-local",
            scope = Subnet.local,
            traits = traitSpaceOf(Capability.ProcessAll),
        )
        val casWorkgroup = Workgroup(
            name = "kanban-cas-local",
            scope = Subnet.local,
            traits = traitSpaceOf(Capability.CasAll),
        )
        val wireprotoWorkgroup = Workgroup(
            name = "kanban-wireproto-lan",
            scope = Subnet.lanLocalhost,
            traits = traitSpaceOf(Capability.WireprotoAll),
        )
        fanout.register(processWorkgroup)
        fanout.register(casWorkgroup)
        fanout.register(wireprotoWorkgroup)
        listOf(processWorkgroup, casWorkgroup, wireprotoWorkgroup).forEach { workgroup ->
            val slot = requireNotNull(fanout.slotOf(workgroup.name))
            scope.launch {
                try {
                    while (true) {
                        // Admission notifications only; the protocol worker owns
                        // request handling below. The offer inbox belongs to the
                        // dispatcher — consuming it here steals its pending claim.
                        slot.consumeAccepted()
                    }
                } catch (_: ClosedReceiveChannelException) {
                    // Fanout closed during structured shutdown.
                }
            }
        }

        // Register ALL protocols from the taxonomy before activate() —
        // activate() calls verifyRegistry() which requires every Protocol
        // entry to have a registered slot.
        Protocol.entries.forEach { listener.register(it) }
        listener.activate()

        // R05 — register the connection registry. The bind adapter
        // calls registry.register(channel) on every accepted socket and
        // receives a connectionId; it then stamps the same id onto a
        // sequence→connection side map so the HTTP worker (which only
        // sees ChannelMessage.sequenceId) can write back through the
        // originating socket.
        val connections = ConnectionRegistry()

        // Join multicast groups so Bonjour/UPnP datagrams flow into the listener.
        // This is the only UDP bind in the daemon.
        // R04 — keep the handles (Job + MembershipKey) so the read loops can
        // be cancelled on shutdown. The previous version dropped them on the
        // floor and leaked CoroutineScopes.
        val multicastHandles = try {
            JvmMulticastAdapter.joinAll(listener)
        } catch (t: Throwable) {
            System.err.println("multicast join failed: ${t.message}")
            emptyList()
        }
        System.err.println("multicast joined: ${multicastHandles.size} groups")

        // R04 — shutdown hook cancels read loops + drops multicast memberships
        // so the daemon doesn't leak DatagramChannels past JVM exit.
        Runtime.getRuntime().addShutdownHook(Thread {
            runCatching { JvmMulticastAdapter.close() }
            runCatching { connections.closeAll() }
            serverJob.cancel()
        })

        if (donorPath != null && NioFiles.exists(Paths.get(donorPath))) {
            // Replay donor on startup; mirrors prior daemon behavior.
            try {
                val donor = Paths.get(donorPath)
                val ingestPath = if (borg.trikeshed.kanban.ingestRoute(donor.fileName.toString()) != borg.trikeshed.kanban.IngestRoute.Text) {
                    // Non-markdown donor (PDF/DOCX/image) — extract text via Tika
                    // (tika4all tweaked config: Tesseract OCR + ffmpeg preprocessing).
                    val md = borg.trikeshed.kanban.JvmTikaIngestAdapter.extractToMarkdown(donor)
                    val tmp = NioFiles.createTempFile("tika-donor", ".md")
                    NioFiles.writeString(tmp, md)
                    tmp.toString()
                } else {
                    donorPath
                }
                ForgeKanbanIngest.persistMarkdown("jim", ingestPath)
                System.err.println("donor replayed: $donorPath")
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                System.err.println("donor replay failed: ${t.message}")
            }
        }

        // The HTTP worker consumes the httpSlot. Each accepted byte
        // stream is a request; we route on the request path.
        val httpScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        // The HTTP handler logic is handled by the Protocol.Http slot.
        val httpSlot = listener.register(Protocol.Http)
        httpScope.launch {
            while (true) {
                // A closed slot is the listener shutting down (the finally below): end the worker
                // quietly. Before this, the close resumed us with ClosedReceiveChannelException on a
                // scope with no handler, and it surfaced as an uncaught exception in whatever ran next
                // in the same JVM (CouchWireSocketTest → RequestFactoryProxyTest, 2026-09-05).
                val msg = try { httpSlot.consume() } catch (_: kotlinx.coroutines.channels.ClosedReceiveChannelException) { break }
                val payload = msg.payload

                val wireNuid = nuid(Capability.Wireproto("http"), Nonce.RandomBytes(), Subnet.lanLocalhost)
                val completion = msg.completion
                if (completion != null) {
                    // Admission-only fanout slots may retain their payload. The bounded
                    // Documents lane publishes its header, never its request body.
                    httpScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        val boundary = indexOfHeaderBoundary(payload, payload.size)
                        val head = if (boundary < 0) ByteArray(0) else payload.copyOf(boundary + 4)
                        fanout.dispatch(wireNuid, head)
                        answer(msg, routeHttp(payload, msg.peer), isHead(payload))
                    }.invokeOnCompletion { completion.complete(Unit) }
                    continue
                }
                fanout.dispatch(wireNuid, payload)

                // SSE — intercept before routeHttp to stream events without
                // Content-Length (SSE has no end, client closes on disconnect).
                val text by lazy { String(payload, StandardCharsets.UTF_8) }
                val reqLine = requestLine(payload)
                val reqParts = reqLine.split(' ')
                val reqPath = reqParts.getOrNull(1) ?: "/"
                val isSse = reqPath == SSE_PATH &&
                    (reqParts.getOrNull(0) == "GET") &&
                    (text.lineSequence().any { it.startsWith("Accept:") && it.contains("text/event-stream") } ||
                        text.contains("Accept: */*"))

                val isExtraStream = reqParts.getOrNull(0) == "GET" && isStreamingRequest(reqPath)
                if (isExtraStream) {
                    hostRefusal(payload)?.let { refused -> answer(msg, refused); continue }
                    // Extension streams (/blackboard/facts, /api/vm/events, _changes?feed=): the route writes its own headers and events.
                    var wrote = false
                    val respond: suspend (ByteArray) -> Unit = { bytes ->
                        val first = !wrote
                        wrote = true
                        // The route writes its own head, and a route does not know which page may read it: the first bytes get the decision of httpCrossOriginLines (S51).
                        msg.respond?.invoke(if (first) httpCrossOriginHead(bytes, payload, allowedOrigins) else bytes)
                    }
                    scope.launch {
                        var failure: Throwable? = null
                        var result: HttpResponse? = null
                        try {
                            var handled = false
                            moduleRoutes?.match(reqPath)?.let { c ->
                                if (c.streaming) { result = c.route("GET", reqPath, text, respond); handled = true }
                            }
                            if (!handled) for (route in rawRoutes) { result = route("GET", reqPath, payload, respond) ?: continue; handled = true; break }
                            if (!handled) for (route in extraRoutes) { result = route("GET", reqPath, text, respond) ?: continue; break }
                        } catch (_: kotlinx.coroutines.CancellationException) {
                        } catch (_: ConnectionClosed) {
                            // the client left: the normal end of a stream
                        } catch (t: Throwable) {
                            failure = t
                            System.err.println("extra stream error: ${t.message}")
                        }
                        // A stream ends with its route: its connection is closed, or answered when the route never spoke.
                        if (wrote) runCatching { msg.respond?.invoke(ByteArray(0)) }
                        else answer(msg, result ?: if (failure == null) HttpResponse(404, jsonOf(linkedMapOf("error" to "not_found", "path" to reqPath)))
                            else HttpResponse(500, """{"error":"internal_error"}"""))
                    }
                    continue
                }

                if (isSse) {
                    // The flywheel event stream is gone; tell clients to stop reconnecting.
                    val err = "HTTP/1.1 410 Gone\r\nContent-Length: 0\r\n\r\n"
                    msg.respond?.invoke(err.toByteArray(StandardCharsets.UTF_8))
                    // Consume but do NOT call routeHttp for SSE
                    continue
                }

                // Each connection is handled in its own coroutine: the slot must
                // re-arm immediately so an idle keep-alive connection (browsers
                // hold them open) cannot serialize — and so freeze — every other
                // client behind it. The single-consumer slot stays the only
                // reader; handling is forked per message.
                httpScope.launch {
                    answer(msg, routeHttp(payload, msg.peer), isHead(payload))
                }
            }
        }

        // NOTE: no fanoutChannels consumer here. fanoutChannels() competes with
        // the httpSlot worker for the same per-protocol Channel — a Channel hands
        // each message to exactly ONE receiver, so a second consumer silently
        // stole every other HTTP request (GUI freeze: polls randomly unanswered).
        // Inbound-traffic observability is the LitebikeFanoutEvent stream.

        System.err.println("trikeshed-kanban: listening on ${ListenAddress.socket(bind, port)}  donor=${donorPath ?: "<none>"}")
        if (remoteReach) System.err.println("trikeshed-kanban: bound to $bind, not the loopback: other machines reach this board, which runs programs and starts terminals (${ListenAddress.ENV} unset keeps it on this machine)")
        System.err.println("Endpoints (CCEK): GET / (Forge PWA) /api/health /api/cap /api/board /api/metrics /api/jules/surface /api/jules/events POST /api/submit /api/donor /api/invoke")
        // Prewarm the shell memo off the request path: the first / must not eat the 45s seed parse.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            runCatching { borg.trikeshed.forge.server.ForgeRoutes.prewarmShell() }
            System.err.println("[KANBAN] forge shell prewarmed")
        }

        // Bind happens here — only place outside the worker scope that
        // opens a socket. The adapter resumes this coroutine on close.
        try {
            JvmLitebikeBindAdapter.bindAndServe(listener, port = port, host = bind, connections = connections)
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                runCatching { listener.close() }
                runCatching { fanout.close() }
                httpScope.cancel()
                // Once the worker is canceled, queued requests have no consumer.
                // Hard cancellation invokes each undelivered request's completion.
                httpSlot.cancel()
            }
        }
    }

    // ── routes (single worker, hand-rolled) ──────────────────────────────

    private fun guruResponse(t: Throwable, payload: ByteArray): HttpResponse {
        val report = borg.trikeshed.daemon.GuruMeditation.describe(t)
        System.err.println("[GURU] " + report.code + " on " + requestLine(payload) + "\n" + borg.trikeshed.daemon.GuruMeditation.text(report))
        val head = String(payload, 0, minOf(payload.size, 2048), StandardCharsets.ISO_8859_1).lowercase()
        val wantsHtml = head.lineSequence().any { it.startsWith("accept:") && "text/html" in it }
        return if (wantsHtml) HttpResponse(500, borg.trikeshed.daemon.GuruMeditation.html(report), "text/html; charset=utf-8",
            headers = mapOf("X-Guru-Meditation" to report.code))
        else HttpResponse(500, borg.trikeshed.daemon.GuruMeditation.json(report), "application/json; charset=utf-8",
            headers = mapOf("X-Guru-Meditation" to report.code))
    }

    internal suspend fun answer(msg: LitebikeListenerElement.ChannelMessage, resp: HttpResponse, headOnly: Boolean = false) {
        val payload = resp.payloadBytes
        val head = buildString {
            append("HTTP/1.1 ${resp.status} ${statusReason(resp.status)}\r\n")
            // A 304 says only that the copy the client holds is current, and a 204 that there is nothing to send: neither names a length or a
            // type of its own (RFC 9110 sections 8.6 and 15.4.5).
            if (resp.status != 304 && resp.status != 204) {
                append("Content-Length: ${payload.size}\r\n")
                append("Content-Type: ${resp.contentType}\r\n")
            }
            append("Cache-Control: no-cache\r\n")
            // ConnectionRegistry.write closes the socket after this reply; announce it (RFC 9112 §9.6), or an
            // HTTP/1.1 client pools the closed connection and its next request meets a reset.
            if (resp.headers.keys.none { it.equals("Connection", ignoreCase = true) }) append("Connection: close\r\n")
            for ((k, v) in resp.headers) if (!k.equals("Access-Control-Allow-Origin", ignoreCase = true)) append("$k: ${v.replace("\r", "").replace("\n", "")}\r\n")
            // Which page may read this reply is decided here, for every route (S51): see httpCrossOriginLines.
            append(httpCrossOriginLines(httpRequestOrigin(msg.payload), allowedOrigins))
            append("\r\n")
        }.toByteArray(StandardCharsets.UTF_8)
        // The answer to a HEAD is the head of the answer to a GET, and no body (RFC 9110 section 9.3.2).
        runCatching { msg.respond?.invoke(if (headOnly) head else head + payload) }
    }

    private fun isHead(payload: ByteArray): Boolean =
        payload.size > 5 && payload[0] == 'H'.code.toByte() && payload[1] == 'E'.code.toByte() && payload[2] == 'A'.code.toByte() &&
            payload[3] == 'D'.code.toByte() && payload[4] == ' '.code.toByte()

    private fun isStreamingRequest(reqPath: String): Boolean {
        val p = reqPath.substringBefore('?')
        val q = reqPath.substringAfter('?', "")
        return (moduleRoutes?.isStreaming(p) == true) || streamingPaths.any { entry ->
            if ('?' in entry) p == entry.substringBefore('?') && q.contains(entry.substringAfter('?')) else p == entry
        }
    }

    /** The bind was opened to other machines by the operator ([ListenAddress]); its peers are then the operator's to answer for. */
    private val remoteReach = !ListenAddress.isLoopback(bind)

    /**
     * A daemon that listens on the loopback only answers a request whose `Host` is the machine itself or an address (see [httpHostAllowed]): a
     * DNS-rebinding page reads the board as if it were its own, with no `Origin` to refuse (S67). Every route is asked, streams included.
     */
    private fun hostRefusal(payload: ByteArray): HttpResponse? =
        if (remoteReach || httpHostAllowed(payload, allowedOrigins)) null else HttpResponse(403, """{"error":"host_not_allowed"}""")

    /**
     * Why a request is refused before any route sees it, or null. First its `Host` ([hostRefusal], S67). Then a request that can change
     * state, a GET of a route that writes ([WRITING_GETS], S73) and a CORS preflight are asked for their `Origin` (see [httpOriginAllowed]):
     * one from a page of another site is refused whatever the route, because a cross-origin `text/plain` POST needs no preflight. A GET of a
     * route that writes is asked once more: a page's no-cors `fetch`, `<img>` and navigation name no `Origin`, and are refused when the browser
     * says they come from another site ([httpSiteAllowed], S77; a browser that sends no `Sec-Fetch-Site` is not caught). Which page may read a
     * reply is not decided here but where the reply is written ([httpCrossOriginLines], S51): an origin that passes the same rule
     * is named in `Access-Control-Allow-Origin`, any other is named in none and its page cannot read the answer. A route that starts a
     * terminal is not served to a peer off this machine unless the operator opened the bind: with the loopback bind no such peer arrives,
     * so this holds when a listener was bound wider. The other reads are not asked for their `Origin`, so a panel of another local port
     * still reads the board.
     */
    private fun refusal(payload: ByteArray, method: String, path: String, peer: String?): HttpResponse? {
        hostRefusal(payload)?.let { return it }
        val writingGet = method == "GET" && path.substringBefore('?') in WRITING_GETS
        if ((method != "GET" && method != "HEAD" && method != "OPTIONS") || writingGet || (method == "OPTIONS" && httpIsPreflight(payload))) {
            val end = indexOfHeaderBoundary(payload, payload.size)
            if (!httpOriginAllowed(payload.decodeToString(0, if (end < 0) payload.size else end), allowedOrigins))
                return HttpResponse(403, """{"error":"origin_not_allowed"}""")
        }
        if (writingGet && !httpSiteAllowed(payload)) return HttpResponse(403, """{"error":"cross_site_not_allowed"}""")
        if (peer != null && !remoteReach && path.substringBefore('?') in PROCESS_STARTING && !ListenAddress.isLoopback(peer))
            return HttpResponse(403, """{"error":"loopback_only"}""")
        return null
    }

    /**
     * The answer to one request. A route that throws is answered 500 and says nothing of why (the stack trace goes to stderr, where the
     * dispatcher's uncaught-exception handler printed it): the exception ended the handler's coroutine with no reply written, and the client
     * waited on a connection marked busy, which the idle sweep leaves alone and which holds an I/O permit until the client gives up.
     * A class file that crashed (bad hotswap generation, removed class, failed initializer) is answered with the guru and the responsible class loader.
     */
    internal suspend fun routeHttp(payload: ByteArray, peer: String? = null): HttpResponse = try {
        route(payload, peer)
    } catch (c: kotlinx.coroutines.CancellationException) {
        throw c
    } catch (t: Throwable) {
        if (borg.trikeshed.daemon.GuruMeditation.isClassFileCrash(t)) guruResponse(t, payload)
        else {
            System.err.println("[ROUTE] ${requestLine(payload)} failed: $t")
            t.printStackTrace()
            HttpResponse(500, """{"error":"internal_error"}""")
        }
    }

    private suspend fun route(payload: ByteArray, peer: String?): HttpResponse {
        val text by lazy { String(payload, StandardCharsets.UTF_8) }
        val firstLine = requestLine(payload)
        val parts = firstLine.split(' ')
        val method = parts.getOrNull(0) ?: "GET"
        val path = parts.getOrNull(1) ?: "/"
        refusal(payload, method, path, peer)?.let { return it }
        // A browser's preflight is answered here for every route (S58): whether the page may send what it asks about is the Origin rule that
        // `refusal` has just applied, and which routes take which method is the route's to answer when the request itself comes.
        if (method == "OPTIONS" && httpIsPreflight(payload)) return HttpResponse(204, "", headers = httpPreflightHeaders(payload))
        // KG source identities must name the original body bytes, never UTF-8 replacement text.
        if (method == "POST" && path.substringBefore('?') == "/api/beliefs/kg") {
            val boundary = indexOfHeaderBoundary(payload, payload.size)
            val lfBoundary = (0 until payload.lastIndex).firstOrNull {
                payload[it] == '\n'.code.toByte() && payload[it + 1] == '\n'.code.toByte()
            }
            val bodyStart = if (boundary >= 0 && (lfBoundary == null || boundary < lfBoundary)) boundary + 4
                else lfBoundary?.plus(2) ?: 0
            try {
                payload.decodeToString(bodyStart, payload.size, throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                return HttpResponse(400, """{"error":"invalid_kg_utf8"}""")
            }
        }
        // ── dynamic module claims: exact-path, consulted before everything else ──
        // A2A discovery reads the agent card at the origin's well-known path; the card itself is a module claim.
        val claimed = if (path.substringBefore('?') == borg.trikeshed.export.AgentExport.CARD_PATH) borg.trikeshed.export.AgentExport.CARD_ROUTE else path
        moduleRoutes?.match(claimed)?.let { claim ->
            claim.route(method, claimed, text, null)?.let { return it }
        }
        // ── commonMain PORTABLE tier (ForgeRoutes) — no VM required ──
        ForgeRoutes.match(method, path)?.let { meta ->
            if (meta.tier == ForgeRoutes.Tier.PORTABLE) {
                val fr: borg.trikeshed.forge.server.HttpForwarderResponse? = when (meta.path) {
                    "/api/health" -> ForgeRoutes.healthJson()
                    "/api/cap" -> ForgeRoutes.capJson()
                    "/api/board" -> ForgeRoutes.boardJson()
                    "/api/metrics" -> ForgeRoutes.metricsResponse(text.contains("format=json", ignoreCase = true))
                    "/api/invoke" -> if (method == "POST") ForgeRoutes.invokeJson(text) else null
                    // "/" deliberately absent: the PWA shell is the gh-pages public
                    // offering — the app port's root falls through to the board page.
                    else -> null
                }
                if (fr != null) return HttpResponse(fr.status, fr.body.decodeToString(), fr.headers["Content-Type"] ?: "application/json; charset=utf-8", fr.body)
            }
        }
        // Store-hosted app first: a raw route (CouchWire) that owns `/` or an asset wins over the
        // classpath shell, exactly as a CouchApp vhost would. `/api/…` built-ins stay authoritative,
        // EXCEPT the whole `/api/graal/…` namespace and `/api/v0/…` (IPFS block aliases), which
        // GraalWire's binary-safe raw routes own outright — widened once, generally, rather than
        // adding one more literal prefix here every time a new POST endpoint lands under /api/graal/.
        // `/api/cas/…` joins the binary-safe raw namespace for the same reason `/api/graal/…`
        // did: its bodies are blobs (≥1 MiB), which the text-decoded extraRoute surface mangles.
        // `/api/wiki/…` joins for a third reason: its GET returns a curated artifact's bytes
        // VERBATIM with the cid in a header, and the text-decoded surface can neither preserve
        // arbitrary bytes nor set a header. A raw route not listed here is silently unreachable —
        // the built-in table below answers 404 first — so every new prefix needs a socket test.
        if (!path.startsWith("/api/") || path.startsWith("/api/v0/") || path.startsWith("/api/graal/") ||
            path.startsWith(borg.trikeshed.forge.server.CasReflinkWire.PREFIX) ||
            path.startsWith(borg.trikeshed.forge.server.WikiReadWire.PREFIX)
        ) {
            rawRoutes.firstNotNullOfOrNull { it(method, path, payload, null) }?.let { return it }
        }
        return when (path.substringBefore('?')) {
            "/api/health" -> HttpResponse(200, """{"ok":true,"server":"kanban","now":${System.currentTimeMillis()}}""")
            "/api/cap"    -> HttpResponse(200, """{"protocols":["Http","Json","Socks5","Tls","Bonjour","Upnp"],"capabilities":["Process@local","Cas@local","Wireproto@lan.localhost"]}""")
            // NOTE: /api/board is answered by a module claim or the ForgeRoutes PORTABLE tier
            // (degraded-200 fallback) before this `when` — the fossil boardJson branch is gone.
            "/api/metrics" -> {
                // Flywheel metrics retired 2026-08-24; endpoint kept so scrapers get a clean answer.
                val acceptJson = text.contains("format=json", ignoreCase = true)
                if (acceptJson) {
                    HttpResponse(200, """{"retired":"flywheel metrics removed 2026-08-24"}""")
                } else {
                    HttpResponse(200, "# flywheel metrics retired 2026-08-24\n", "text/plain; version=0.0.4; charset=utf-8")
                }
            }
            "/api/jules/surface" -> {
                // Historical Jules projection only — the flywheel driver that freshened
                // live sessions is deleted; the adapter's persisted board still projects.
                val now = System.currentTimeMillis()
                val cached = surfaceCache
                val body: String
                if (cached != null && now - cached.first < SURFACE_TTL_MS) {
                    body = cached.second
                } else {
                    val surface = runCatching {
                        borg.trikeshed.forge.blackboard.SessionBlackboardAdapter.evictExpired()
                        val (_, surf, _) = borg.trikeshed.forge.blackboard.SessionBlackboardAdapter.projectFullSurface(
                            sessions = emptyList(),
                            activitiesBySession = emptyMap(),
                        )
                        jsonOf(surf)
                    }.getOrElse { ex ->
                        jsonOf(linkedMapOf("error" to "surface_projection_failed", "reason" to ex.message?.take(200)))
                    }
                    body = """{"surface":$surface}"""
                    surfaceCache = now to body
                }
                HttpResponse(200, body)
            }
            "/api/submit" -> if (method == "POST") submit(text) else HttpResponse(405, """{"error":"method_not_allowed"}""")
            "/api/donor"  -> if (method == "POST") submit(text) else HttpResponse(405, """{"error":"method_not_allowed"}""")
            "/api/invoke" -> if (method == "POST") invoke(text) else HttpResponse(405, """{"error":"method_not_allowed"}""")
            "/forge" -> {
                val shell = ForgeRoutes.shellHtml()
                HttpResponse(shell.status, shell.body.decodeToString(), shell.headers["Content-Type"] ?: "text/html; charset=utf-8", shell.body)
            }
            // Root remains the operator board; the editable Forge shell is available at /forge.
            "/", "/index.html" -> staticAsset("/kanban.html", text)
                ?: HttpResponse(404, """{"error":"asset_missing","resource":"web/kanban.html"}""")
            else -> staticAsset(path, text)
                ?: extraRoutes.firstNotNullOfOrNull { it(method, path, text, null) }
                ?: HttpResponse(404, jsonOf(linkedMapOf("error" to "not_found", "path" to path)))
        }
    }

    // ── Forge PWA: the shell and its static assets ───────────────────────

    /** Static PWA assets straight from `src/commonMain/resources/web/` on the classpath. Paths are fixed — no traversal. */
    private val staticAssets: Map<String, Pair<String, String>> = mapOf(
        "/headhunter" to ("web/headhunter.html" to "text/html; charset=utf-8"),
        "/headhunter.html" to ("web/headhunter.html" to "text/html; charset=utf-8"),
        "/headhunter.css" to ("web/headhunter.css" to "text/css; charset=utf-8"),
        "/keymux" to ("web/mux.html" to "text/html; charset=utf-8"),
        "/modelmux" to ("web/mux.html" to "text/html; charset=utf-8"),
        "/mux/sessions" to ("web/mux.html" to "text/html; charset=utf-8"),
        "/mux/stats" to ("web/mux.html" to "text/html; charset=utf-8"),
        "/mux.html" to ("web/mux.html" to "text/html; charset=utf-8"),
        "/mux.css" to ("web/mux.css" to "text/css; charset=utf-8"),
        "/styles.css" to ("web/styles.css" to "text/css; charset=utf-8"),
        "/panels.html" to ("web/panels.html" to "text/html; charset=utf-8"),
        // the concentric construction canvas rides the page plane, not a module
        // claim — ModuleRouteRegistry is exact /api/* by discipline
        "/panels" to ("web/panels.html" to "text/html; charset=utf-8"),
        // the curator scope: live LCNC activity grown as a tree, drained from /api/lcnc/trail
        "/curator" to ("web/curator.html" to "text/html; charset=utf-8"),
        "/curator.html" to ("web/curator.html" to "text/html; charset=utf-8"),
        // the ingest stages against challenges: each board one setting, drawn by commonMain's StageBoard
        "/pachinko" to ("web/stages.html" to "text/html; charset=utf-8"),
        "/stages" to ("web/stages.html" to "text/html; charset=utf-8"),
        "/stages.html" to ("web/stages.html" to "text/html; charset=utf-8"),
        // the transfers panel: what every transport reports, on the SUMO ground
        "/transfers" to ("web/transfers.html" to "text/html; charset=utf-8"),
        "/transfers.html" to ("web/transfers.html" to "text/html; charset=utf-8"),
        "/wiki.css" to ("web/wiki.css" to "text/css; charset=utf-8"),
        // the blackboard harness draws board territories and LCNC typed cables
        "/harness.html" to ("web/harness.html" to "text/html; charset=utf-8"),
        "/harness" to ("web/harness.html" to "text/html; charset=utf-8"),
        // the document surface: the first page drawn by commonMain through the Kotlin/JS bundle
        // (Forge genesis, Cut D); the bundle is staged by ./gradlew stageKotlinJs
        "/documents.html" to ("web/documents.html" to "text/html; charset=utf-8"),
        "/documents" to ("web/documents.html" to "text/html; charset=utf-8"),
        "/patch-camera.css" to ("web/patch-camera.css" to "text/css; charset=utf-8"),
        "/allocation-inspector.css" to ("web/allocation-inspector.css" to "text/css; charset=utf-8"),
        "/patch.css" to ("web/patch.css" to "text/css; charset=utf-8"),
        "/archive.css" to ("web/archive.css" to "text/css; charset=utf-8"),
        "/harness.css" to ("web/harness.css" to "text/css; charset=utf-8"),
        // the operator-facing board page — /api/board rendered for humans
        "/kanban.html" to ("web/kanban.html" to "text/html; charset=utf-8"),
        "/kanban" to ("web/kanban.html" to "text/html; charset=utf-8"),
        "/manifest.webmanifest" to ("web/manifest.webmanifest" to "application/manifest+json; charset=utf-8"),
        "/icons/forge-icon.svg" to ("web/icons/forge-icon.svg" to "image/svg+xml"),
        "/icons/forge-icon-maskable.svg" to ("web/icons/forge-icon-maskable.svg" to "image/svg+xml"),
    )

    /** The classpath resources served as pages, styles and scripts: read, hashed and compressed once per version of the file (see [StaticAssets]). */
    private val assets = StaticAssets()

    private fun compressible(contentType: String): Boolean {
        val type = contentType.substringBefore(';').trim().lowercase()
        return type.startsWith("text/") || type.endsWith("javascript") || type.endsWith("json") || type.endsWith("xml") || type == "application/wasm"
    }

    private fun staticAsset(path: String, request: String): HttpResponse? {
        // Method dispatch lets new presentation assets land without recreating the reactor hub.
        val assetPath = path.substringBefore('?')
        val resource: String
        val contentType: String
        val bundle = assetPath.startsWith("/kotlin/")
        if (bundle) {
            if (!assetPath.all { it.isLetterOrDigit() || it in "/._-" }) return null
            if (assetPath.removePrefix("/").split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
            contentType = when (assetPath.substringAfterLast('.')) {
                "js", "mjs" -> "application/javascript; charset=utf-8"
                "map" -> "application/json; charset=utf-8"
                "css" -> "text/css; charset=utf-8"
                "txt" -> "text/plain; charset=utf-8"
                "wasm" -> "application/wasm"
                else -> return null
            }
            resource = "web$assetPath"
        } else {
            val (name, type) = when (assetPath) {
                "/application-nav.css" -> "web/application-nav.css" to "text/css; charset=utf-8"
                "/spacegraph-shadow.css" -> "web/spacegraph-shadow.css" to "text/css; charset=utf-8"
                else -> staticAssets[assetPath]
            } ?: return null
            resource = name
            contentType = type
        }
        val asset = assets.get(resource, compressible(contentType))
            ?: return HttpResponse(404, if (bundle) """{"error":"asset_missing"}""" else """{"error":"asset_missing","resource":"$resource"}""")
        // The copy the client holds is current when its entity tag is the one of the form this request would be sent; the form is the gzip
        // one when the client takes it, and the tags of the two forms differ.
        val gzip = asset.gzip != null && StaticAssets.acceptsGzip(request)
        val tag = (if (gzip) asset.gzipEtag else asset.etag)!!
        val headers = linkedMapOf("ETag" to tag)
        if (asset.gzip != null) headers["Vary"] = "Accept-Encoding"
        if (StaticAssets.matches(request, tag)) return HttpResponse(304, "", contentType, headers = headers)
        if (gzip) headers["Content-Encoding"] = "gzip"
        return HttpResponse(200, if (bundle || gzip) "" else asset.text, contentType, bytes = if (gzip) asset.gzip else asset.bytes, headers = headers)
    }

    /** Monotonic ingress sequence for accepted command batches — the watermark the browser echoes back. */
    private val invokeSequence = AtomicLong(0)

    /**
     * Reactor ingress for the browser command queue (and the service worker's offline replay):
     * `{ userId, commands:[{type, kind, jobId, idempotencyKey, …}] }`. Each batch is accepted under one
     * sequence number; the accepted count and sequence are the receipt. Commands are currently
     * acknowledged, not yet lowered to JobCommand (see docs/forge-ui-gap-analysis.md item 7).
     */
    private fun invoke(body: String): HttpResponse {
        val payload = body.substringAfter("\r\n\r\n", "").ifEmpty { body.substringAfter("\n\n", "") }
        if (payload.isBlank()) return HttpResponse(400, """{"error":"empty_body"}""")
        val parsed = runCatching { reify(payload) }.getOrNull()
            ?: return HttpResponse(400, """{"error":"bad_json"}""")
        val commands: List<*> = when (parsed) {
            is Map<*, *> -> (parsed["commands"] as? List<*>) ?: listOf(parsed)
            is List<*> -> parsed
            else -> emptyList<Any?>()
        }
        val seq = invokeSequence.incrementAndGet()
        val keys = commands.mapNotNull { (it as? Map<*, *>)?.get("idempotencyKey") as? String }
        return HttpResponse(
            202,
            jsonOf(
                linkedMapOf(
                    "ok" to true,
                    "accepted" to commands.size,
                    "sequence" to seq,
                    "idempotencyKeys" to keys,
                )
            ),
        )
    }

    // (fossil boardJson deleted: /api/board is a module claim, with ForgeRoutes.boardJson as the degraded fallback)

    private suspend fun submit(body: String): HttpResponse {
        val payload = body.substringAfter("\r\n\r\n", "").ifEmpty {
            // Some clients use \n separators; tolerate that.
            body.substringAfter("\n\n", "")
        }
        if (payload.isBlank()) return HttpResponse(400, """{"error":"empty_body"}""")
        // What persistMarkdown would refuse is the client's mistake: say so before anything is written.
        if (!ForgeKanbanIngest.isPlan(payload)) return HttpResponse(400, jsonOf(linkedMapOf(
            "error" to "not_a_kanban_plan", "shape" to ForgeKanbanIngest.planShape(payload).take(200), "want" to "…6…W…[7…]")))
        return runCatching {
            // Ingest scratch rides the forge home (stateDir), never a hardcoded /tmp path.
            val ingestDir = File(stateDir, ".ingest").apply { mkdirs() }
            val tmp = File(ingestDir, "last-submit.md").absolutePath
            writeStringJvm(tmp, payload)
            val reduction = ForgeKanbanIngest.persistMarkdown("jim", tmp)
            reduction.causalNodes.forEach { node ->
                causalWal.append(node.causalKey, jsonOf(node.toWalMap()).encodeToByteArray())
                graphIndex.addOrGet(node)
            }
            HttpResponse(
                201,
                jsonOf(
                    linkedMapOf(
                        "ok" to true,
                        "correlations" to reduction.correlations.size,
                        "firstCausalKey" to (reduction.correlations.firstOrNull()?.causalKey ?: ""),
                    )
                ),
            )
        }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            HttpResponse(500, jsonOf(linkedMapOf("error" to "submit_failed", "reason" to it.message)))
        }
    }

    /**
     * Reason phrase for the status line. The former `else -> "OK"` put the word OK on the wire
     * beside every code not listed here — a curation lane caught `HTTP/1.1 403 OK`. Clients key
     * on the code, so nothing broke, but a log or a human reading the status line was told the
     * opposite of what happened. The fallback is now the code's CLASS, so an unlisted status is
     * merely unnamed rather than misdescribed.
     */
    private fun statusReason(code: Int): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        202 -> "Accepted"
        204 -> "No Content"
        304 -> "Not Modified"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        409 -> "Conflict"
        410 -> "Gone"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> when (code / 100) {
            1 -> "Informational"
            2 -> "Success"
            3 -> "Redirection"
            4 -> "Client Error"
            5 -> "Server Error"
            else -> "Unknown"
        }
    }

    private fun replayCausalWal() {
        causalWal.replay().forEach { (_, bytes) ->
            runCatching {
                val map = reifyMap(bytes)
                graphIndex.addOrGet(map.toCausalNode())
            }.onFailure { error ->
                System.err.println("causal WAL replay skipped corrupt record: ${error.message}")
            }
        }
        System.err.println("Replayed ${graphIndex.size} nodes into CausalGraphNodeIndex")
    }
}

private fun CausalGraphNode.toWalMap(): Map<String, Any?> = linkedMapOf(
    "nodeId" to nodeId,
    "opId" to opId,
    "opVersion" to opVersion,
    "parentNodeIds" to parentNodeIds,
    "inputFingerprint" to inputFingerprint,
    "blackboardId" to blackboard.id,
    "causalClock" to causalClock,
    "topoOrdinal" to topoOrdinal,
    "outputHash" to outputHash,
)

private fun Map<String, Any?>.toCausalNode(): CausalGraphNode = causalGraphNode(
    nodeId = requireNotNull(this["nodeId"] as? String),
    opId = requireNotNull(this["opId"] as? String),
    opVersion = requireNotNull(this["opVersion"] as? String),
    parentNodeIds = (this["parentNodeIds"] as? List<*>)?.map(Any?::toString).orEmpty(),
    inputFingerprint = requireNotNull(this["inputFingerprint"] as? String),
    blackboard = blackboardContext(id = requireNotNull(this["blackboardId"] as? String)),
    causalClock = (this["causalClock"] as? Number)?.toLong() ?: error("missing causalClock"),
    topoOrdinal = (this["topoOrdinal"] as? Number)?.toInt() ?: error("missing topoOrdinal"),
    outputHash = this["outputHash"] as? String,
)

private fun traitSpaceOf(vararg capabilities: Capability): TraitSpace = TraitSpace {
    capabilities.size j { index -> capabilities[index] }
}

private fun writeStringJvm(path: String, text: String) {
    val p = Paths.get(path)
    if (p.parent != null) NioFiles.createDirectories(p.parent)
    NioFiles.writeString(
        p, text,
        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE,
    )
}
