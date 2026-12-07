package borg.trikeshed.agent.keymux

import borg.trikeshed.parse.reifyMap
import borg.trikeshed.userspace.nio.channels.spi.ProcessOperations
import kotlinx.coroutines.currentCoroutineContext
import kotlin.io.encoding.Base64

/**
 * The OAuth logins that Hermes borrows (agent/anthropic_credentials.py, agent/anthropic_adapter.py,
 * agent/codex_headers.py, hermes_cli/auth_nous.py), as far as they reach a request: what a token is, when it dies, and
 * which identity it must ride with. Refresh tokens are single-use and Hermes, Claude Code and the Codex CLI each rotate
 * them under their own lock, so nothing here refreshes or writes a login that one of them owns.
 */
object OAuth {
    /** An OAuth access token is a JWT: its payload says when it dies and, for Codex, which workspace it speaks for. */
    fun claims(token: String): Map<String, Any?>? {
        val parts = token.split('.')
        if (parts.size < 2) return null
        return runCatching {
            reifyMap(Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(parts[1]).decodeToString())
        }.getOrNull()
    }

    /** The JWT's `exp` in epoch milliseconds; null for a token that is not a JWT or carries none. */
    fun expiresAtMs(token: String): Long? = (claims(token)?.get("exp") as? Number)?.toLong()?.times(1000)

    /** `NOUS_INFERENCE_INVOKE_SCOPE` (hermes_cli/auth_constants.py): the scope a Nous token needs to be sent to the inference API. */
    const val NOUS_INVOKE_SCOPE = "inference:invoke"

    /** `NOUS_INVOKE_JWT_MIN_TTL_SECONDS`: a Nous token that dies within two minutes counts as dead already. */
    const val NOUS_INVOKE_MIN_TTL_MS = 120_000L

    /**
     * `_nous_invoke_jwt_is_usable` (hermes_cli/auth_nous.py): may [token] be sent to Nous' inference API now? It must be a JWT (two
     * dots, a JSON object payload) whose scope, in the row's own [rowScope], its `scope` claim or its `scp` claim, holds
     * [NOUS_INVOKE_SCOPE], and whose deadline is more than [NOUS_INVOKE_MIN_TTL_MS] away. The deadline is `exp`, except that a token
     * with `iat` whose arrival ([obtainedAt], the local clock) is recorded dies at the arrival plus its own lifetime, so that a clock
     * running ahead of the issuer's does not refuse a fresh sign-in; a token with no `exp` has the row's [expiresAt], and none
     * of the two is a token that may not be sent.
     */
    fun nousInvokeUsable(token: String, rowScope: Any?, expiresAt: Any?, obtainedAt: Any?, nowMs: Long): Boolean {
        if (token.count { it == '.' } != 2) return false
        val claims = claims(token)?.takeIf { it.isNotEmpty() } ?: return false
        val scopes = HashSet<String>()
        scopeValues(rowScope, scopes)
        scopeValues(claims["scope"], scopes)
        scopeValues(claims["scp"], scopes)
        if (NOUS_INVOKE_SCOPE !in scopes) return false
        val horizon = nowMs / 1000.0 + NOUS_INVOKE_MIN_TTL_MS / 1000.0
        val exp = (claims["exp"] as? Number)?.toDouble()
        if (exp != null) {
            val iat = (claims["iat"] as? Number)?.toDouble()
            val received = isoSeconds(obtainedAt)
            val deadline = if (iat != null && received != null && exp > iat) received + (exp - iat) else exp
            return deadline > horizon
        }
        val expires = isoSeconds(expiresAt)
        return expires != null && expires > horizon
    }

    /** `_scope_values`: a scope string splits on blanks and commas, a list holds scope strings; anything else is none. */
    private fun scopeValues(raw: Any?, into: MutableSet<String>) {
        when (raw) {
            is String -> raw.map { if (it == ',' || it.isWhitespace()) ' ' else it }.joinToString("").split(' ').filterTo(into) { it.isNotEmpty() }
            is List<*> -> raw.forEach { if (it is String) scopeValues(it, into) }
        }
    }

    /** `_parse_iso_timestamp`: an ISO-8601 string (`Z`, an offset, or none, which reads as UTC) in epoch seconds; null for anything else. */
    private fun isoSeconds(value: Any?): Double? {
        val text = (value as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val instant = runCatching { kotlin.time.Instant.parse(text) }.getOrNull()
            ?: runCatching { kotlin.time.Instant.parse(text + "Z") }.getOrNull()
            ?: return null
        return instant.epochSeconds + instant.nanosecondsOfSecond / 1e9
    }

    /**
     * `_is_oauth_token`: the Console key families (`sk-ant-api`, `-usr`, `-svc`, `-admin`) pay per token and authenticate as
     * x-api-key; any other `sk-ant-`, a JWT (`eyJ`) or `cc-` is a Claude Code bearer.
     */
    fun isClaudeBearer(key: String): Boolean =
        listOf("sk-ant-api", "sk-ant-usr", "sk-ant-svc", "sk-ant-admin").none { key.startsWith(it) } &&
            listOf("sk-ant-", "eyJ", "cc-").any { key.startsWith(it) }

    /** Anthropic refuses a Claude Code bearer whose user-agent version trails the release, so the installed CLI's is used. */
    const val CLAUDE_CODE_VERSION_FALLBACK = "2.1.74"

    var claudeCodeVersion: String = CLAUDE_CODE_VERSION_FALLBACK
        private set
    private var detected = false

    /** `claude --version` ("2.1.74 (Claude Code)"), once per process; the fallback stands where no process can be run. */
    suspend fun detectClaudeCode() {
        if (detected) return
        detected = true
        val ops = currentCoroutineContext()[ProcessOperations.Key] ?: return
        val out = runCatching { ops.exec("claude", listOf("--version")) }.getOrNull() ?: return
        val version = out.stdout.decodeToString().trim().substringBefore(' ')
        if (out.exitCode == 0 && version.firstOrNull()?.isDigit() == true) claudeCodeVersion = version
    }
}
