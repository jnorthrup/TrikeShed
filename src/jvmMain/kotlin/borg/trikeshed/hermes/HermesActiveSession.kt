package borg.trikeshed.hermes

import borg.trikeshed.parse.reifyStrict


import java.io.File
import java.sql.DriverManager

/**
 * The Hermes session that is live right now, and the model instance it runs
 * on — read the way Hermes reads them, from `$HERMES_HOME/state.db`.
 *
 * Hermes keeps one row per conversation in `sessions` (`hermes_state.py`).
 * Two of its rules are mirrored here so this answers what `hermes sessions`
 * and `hermes resume` would:
 *
 *  - WHICH session — user-visible rows only: roots (`parent_session_id IS
 *    NULL`) and `/branch` children (a `_branched_from` marker in
 *    `model_config`); never a delegate subagent run (`_delegate_from` in
 *    `model_config`) nor a compression continuation (a parented row without
 *    the branch marker). Ranked by `COALESCE(last_activity_at, started_at)
 *    DESC` — Hermes' #82616 fix: ranking on `started_at` alone resurrected
 *    days-old zombie rows over the live conversation. An open row (`ended_at
 *    IS NULL`) outranks any ended one.
 *  - WHICH runtime — `SessionDB.session_gateway_runtime`: the `gateway_runtime`
 *    dict inside `model_config` (written by `/model` persist and the gateway's
 *    model sync), else the top-level `provider`/`base_url`/`api_mode` keys the
 *    TUI writes, else the `billing_provider` column stamped on the session's
 *    first accounted API call — unless it is a bare bucket (`auto`, `custom`).
 *
 * Credentials are deliberately NOT resolved here. Hermes does that in
 * `resolve_api_key_provider_credentials(provider)`: the provider's env vars
 * (`.env` preferred over the shell), then its credential pool. On this side
 * that is the KeyMux `llm.<provider>.key` lane — [keymux.HarnessSource] for
 * the env vars, [keymux.HermesCredentialSource] for the pool — which the
 * daemon asks with the [Runtime.provider] this object hands it.
 *
 * Read-only and defensive: an absent, locked, or schema-shifted db answers
 * empty rather than throwing into a daemon boot.
 */
object HermesActiveSession {

    /** Hermes' `_BARE_BILLING_PROVIDERS`: billing buckets that are not routable identities. */
    internal val BARE_BILLING_PROVIDERS = setOf("auto", "custom")

    /** The resolved route a session ran on; any field may be unknown. */
    data class Runtime(val provider: String?, val baseUrl: String?, val apiMode: String?) {
        /** BrainClient posts `/chat/completions`; a session on another wire protocol is not borrowable. */
        val speaksChatCompletions: Boolean get() = apiMode == null || apiMode == "chat_completions"
    }

    data class Session(
        val id: String,
        val source: String,
        val model: String?,
        val runtime: Runtime,
        val startedAt: Double,
        val endedAt: Double?,
        val lastActivityAt: Double?,
        val messageCount: Int,
        val apiCallCount: Int,
        val cwd: String?,
        /** The `state.db` this row was read from. */
        val ledger: String,
    ) {
        val isOpen: Boolean get() = endedAt == null

        /** Hermes' recency: `COALESCE(last_activity_at, started_at)`, epoch seconds. */
        val recencyEpochSeconds: Double get() = lastActivityAt ?: startedAt
    }

    fun stateDb(hermesHome: String = HermesModelUsage.hermesHome()): File = File(hermesHome, "state.db")

    /**
     * The live session: the most recent OPEN user-visible row, else the most
     * recent ended one (what `hermes resume` would reopen), else null.
     */
    fun current(db: File = stateDb()): Session? = recent(db, limit = 1).firstOrNull()

    /** User-visible sessions, open ones first, then by Hermes' recency. */
    fun recent(db: File = stateDb(), limit: Int = 8): List<Session> = runCatching {
        if (!db.isFile) return emptyList()
        val props = org.sqlite.SQLiteConfig().apply {
            setReadOnly(true)
            setBusyTimeout(2_000)
        }.toProperties()
        DriverManager.getConnection("jdbc:sqlite:${db.absolutePath}", props).use { conn ->
            // `billing_base_url` came after the first schema: a session store without it answers with the column unknown.
            val billingBase = conn.createStatement().use { st ->
                st.executeQuery("PRAGMA table_info(sessions)").use { rs ->
                    var found = false
                    while (rs.next()) if (rs.getString(2) == "billing_base_url") found = true
                    if (found) "billing_base_url" else "NULL"
                }
            }
            conn.prepareStatement(
                """
                SELECT id, source, model, model_config, parent_session_id,
                       billing_provider,
                       started_at, ended_at, last_activity_at,
                       message_count, api_call_count, cwd, $billingBase
                  FROM sessions
                 ORDER BY (ended_at IS NULL) DESC,
                          COALESCE(last_activity_at, started_at) DESC
                 LIMIT ?
                """.trimIndent(),
            ).use { ps ->
                // Delegates and continuations are filtered after the fetch (their
                // markers live inside model_config JSON), so over-fetch.
                ps.setInt(1, (limit * 8).coerceAtLeast(64))
                ps.executeQuery().use { rs ->
                    val out = ArrayList<Session>()
                    while (rs.next() && out.size < limit) {
                        val id = rs.getString(1) ?: continue
                        val modelConfig = parseModelConfig(rs.getString(4))
                        if (!listable(rs.getString(5), modelConfig)) continue
                        val (model, runtime) = resumeRoute(modelConfig, rs.getString(3), rs.getString(6), rs.getString(13))
                        out.add(
                            Session(
                                id = id,
                                source = rs.getString(2) ?: "",
                                model = model,
                                runtime = runtime,
                                startedAt = rs.getDouble(7),
                                endedAt = rs.getObject(8)?.let { rs.getDouble(8) },
                                lastActivityAt = rs.getObject(9)?.let { rs.getDouble(9) },
                                messageCount = rs.getInt(10),
                                apiCallCount = rs.getInt(11),
                                cwd = str(rs.getString(12)),
                                ledger = db.absolutePath,
                            ),
                        )
                    }
                    out
                }
            }
        }
    }.getOrElse { emptyList() }

    /**
     * Hermes' listing predicate (`list_sessions_rich`, `include_children=False`):
     * roots and `/branch` children are user-visible; delegate subagent runs
     * (`_delegate_from`) and compression continuations (parented, unmarked) are not.
     */
    internal fun listable(parentSessionId: String?, modelConfig: Map<*, *>?): Boolean {
        if (modelConfig?.get("_delegate_from") != null) return false
        if (parentSessionId == null) return true
        return modelConfig?.get("_branched_from") != null
    }

    /**
     * `persistence.gateway.routing.resume_route`: the `(model, route)` a resumed session runs, both taken from one record so they
     * pair. The `model` column is the billing record (the first accounted call rewrites it to whatever served it, a turn-scoped
     * fallback included, and `model_config` keeps the pick), so the model is a nested route's own `model` (every route writer
     * stamps it) or the column, else a confirmed `browser_model_lock` naming the column, else the pick in `model_config.model` or
     * the column; and the billing provider and base url, which served the column's model, take part only when the chosen model is
     * the column's.
     */
    internal fun resumeRoute(modelConfig: Map<*, *>?, column: String?, billingProvider: String?, billingBaseUrl: String?): Pair<String?, Runtime> {
        val col = (column ?: "").trim()
        val picked = ((modelConfig?.get("model") as? String) ?: "").trim()
        val nested = modelConfig?.get("gateway_runtime") as? Map<*, *>
        val lock = modelConfig?.get("browser_model_lock") as? Map<*, *>
        val chosen = when {
            nested != null && truthy(nested["provider"]) -> (((nested["model"] as? String) ?: "").trim()).ifEmpty { col }.ifEmpty { picked }
            lock != null && truthy(lock["confirmed"]) && ((lock["model"] as? String) ?: "").trim() == col -> col.ifEmpty { picked }
            else -> picked.ifEmpty { col }
        }
        val same = chosen == col
        return chosen.ifEmpty { null } to runtime(modelConfig, if (same) billingProvider else null, if (same) billingBaseUrl else null)
    }

    /**
     * `persistence.gateway.routing.gateway_runtime`: a nested `gateway_runtime` that names a provider wins whole; else the
     * top-level `provider`, `base_url` and `api_mode`, with the billing provider (stripped) filling a missing provider unless it is
     * a bare bucket (`auto`, `custom`), and a bare `custom` bucket with no provider and a stored billing base url reading as
     * provider `custom` at that url; else a nested object without a provider, member by member. A member that is not a string, or
     * is blank, reads as unknown (the donor keeps an empty string of a nested route and does not strip: this reader does neither).
     */
    internal fun runtime(modelConfig: Map<*, *>?, billingProvider: String?, billingBaseUrl: String? = null): Runtime {
        val nested = modelConfig?.get("gateway_runtime") as? Map<*, *>
        if (nested != null && truthy(nested["provider"])) return route(nested)
        val top = LinkedHashMap<String, Any?>()
        for (key in ROUTE_KEYS) modelConfig?.get(key)?.takeIf { truthy(it) }?.let { top[key] = it }
        val billing = (billingProvider ?: "").trim()
        if (billing.isNotEmpty() && billing.lowercase() !in BARE_BILLING_PROVIDERS) {
            top.putIfAbsent("provider", billing)
        } else if (billing.lowercase() == "custom" && !truthy(top["provider"])) {
            val base = (billingBaseUrl ?: "").trim()
            if (base.isNotEmpty()) {
                top.putIfAbsent("base_url", base)
                top["provider"] = "custom"
            }
        }
        if (top.isNotEmpty()) return route(top)
        return if (nested == null) Runtime(null, null, null) else route(nested)
    }

    private val ROUTE_KEYS = listOf("provider", "base_url", "api_mode")

    private fun route(members: Map<*, *>): Runtime = Runtime(str(members["provider"]), str(members["base_url"]), str(members["api_mode"]))

    /** Python truthiness of a JSON value. */
    private fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is String -> v.isNotEmpty()
        is Boolean -> v
        is Number -> v.toDouble() != 0.0
        is Collection<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        else -> true
    }

    internal fun parseModelConfig(json: String?): Map<*, *>? {
        if (json.isNullOrBlank()) return null
        return runCatching { reifyStrict(json) as? Map<*, *> }.getOrNull()
    }

    private fun str(v: Any?): String? = (v as? String)?.trim()?.takeIf { it.isNotEmpty() }
}
