package borg.trikeshed.agent.keymux

import borg.trikeshed.parse.jsonOf
import borg.trikeshed.userspace.nio.file.spi.InMemoryFileOperations
import kotlinx.coroutines.test.runTest
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The key Hermes sends for a `nous` pool row, as Hermes picks it. The answers are measured, not derived: each row below was
 * run through `PooledCredential.from_dict("nous", row).runtime_api_key` (hermes-agent `a428f5344f`, `agent/credential_pool.py`
 * over `hermes_cli/auth_nous.py`'s `_nous_invoke_jwt_is_usable`) and the answer written here is what it returned.
 *
 * The rule, from that code: of `(agent_key, agent_key_expires_at, agent_key_obtained_at)` then
 * `(access_token, expires_at, obtained_at)` the first token that is a JWT with the `inference:invoke` scope (in the row's
 * `scope`, or the token's `scope` or `scp` claim) and a deadline more than two minutes away is the key. The deadline is the
 * token's `exp`, or, when the token carries `iat` and the row says when it arrived, `obtained_at` plus the token's own lifetime
 * (a clock that runs ahead must not refuse a fresh sign-in); a token with no `exp` has the row's `expires_at`.
 * A row with none of the two is no key.
 */
class HermesNousKeyTest {
    private class Case(
        val access: String?, val agent: String?, val scope: String?, val expiresAt: String?, val agentExpiresAt: String?,
        val obtained: Boolean, val answers: String?,
    ) {
        override fun toString() = listOfNotNull(
            access?.let { "access_token=$it" }, agent?.let { "agent_key=$it" }, scope?.let { "scope=$it" },
            expiresAt?.let { "expires_at=$it" }, agentExpiresAt?.let { "agent_key_expires_at=$it" },
            if (obtained) "obtained_at=recent" else null,
        ).joinToString(" ") + " -> Hermes answers ${answers ?: "no key"}"
    }

    private fun case(
        access: String? = null, agent: String? = null, scope: String? = null, expiresAt: String? = null,
        agentExpiresAt: String? = null, obtained: Boolean = false, answers: String?,
    ) = Case(access, agent, scope, expiresAt, agentExpiresAt, obtained, answers)

    private val cases = listOf(
        case(access = "ok", answers = "access"),
        case(access = "multi", answers = "access"),
        case(access = "comma", answers = "access"),
        case(access = "scp_list", answers = "access"),
        case(access = "noscope", answers = null),
        case(access = "wrongscope", answers = null),
        case(access = "expired", answers = null),
        case(access = "expiring", answers = null),
        case(access = "noexp", answers = null),
        case(access = "skewed", answers = null),
        case(access = "opaque", answers = null),
        case(access = "onedot", answers = null),
        case(access = "fourdot", answers = null),
        case(access = "blank", answers = null),
        case(access = "noscope", scope = "inference:invoke", expiresAt = "future", answers = "access"),
        case(access = "wrongscope", scope = "inference:invoke", expiresAt = "future", answers = "access"),
        case(access = "noscope", scope = "openid", expiresAt = "future", answers = null),
        case(access = "noexp", expiresAt = "future", answers = "access"),
        case(access = "noexp", expiresAt = "past", answers = null),
        case(access = "noexp", expiresAt = "future", obtained = true, answers = "access"),
        case(access = "ok", expiresAt = "past", answers = "access"),
        case(access = "ok", expiresAt = "past", obtained = true, answers = "access"),
        case(access = "expired", obtained = true, answers = "access"),
        case(access = "expired", expiresAt = "future", obtained = true, answers = "access"),
        case(access = "skewed", obtained = true, answers = "access"),
        case(access = "expiring", expiresAt = "future", obtained = true, answers = null),
        case(access = "opaque", scope = "inference:invoke", expiresAt = "future", obtained = true, answers = null),
        case(agent = "ok", access = "ok", answers = "agent"),
        case(agent = "ok", access = "opaque", answers = "agent"),
        case(agent = "ok", answers = "agent"),
        case(agent = "multi", access = "comma", answers = "agent"),
        case(agent = "opaque", access = "ok", answers = "access"),
        case(agent = "noscope", access = "ok", answers = "access"),
        case(agent = "wrongscope", access = "multi", answers = "access"),
        case(agent = "expired", access = "ok", answers = "access"),
        case(agent = "expiring", access = "scp_list", answers = "access"),
        case(agent = "blank", access = "ok", answers = "access"),
        case(agent = "onedot", access = "ok", answers = "access"),
        case(agent = "fourdot", access = "ok", answers = "access"),
        case(agent = "noexp", access = "ok", answers = "access"),
        case(agent = "opaque", access = "opaque", answers = null),
        case(agent = "noscope", access = "noscope", answers = null),
        case(agent = "expired", access = "expired", answers = null),
        case(agent = "scp_list", access = "noexp", answers = "agent"),
        case(agent = "comma", access = "blank", answers = "agent"),
        case(agent = "noexp", access = "ok", agentExpiresAt = "future", answers = "agent"),
        case(agent = "noexp", access = "ok", agentExpiresAt = "past", answers = "access"),
        case(agent = "ok", access = "ok", agentExpiresAt = "future", answers = "agent"),
        case(agent = "ok", access = "ok", agentExpiresAt = "past", answers = "agent"),
    )

    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    private fun jwt(tag: String, claims: String) =
        base64.encode("""{"alg":"none","tag":"$tag"}""".encodeToByteArray()) + "." + base64.encode(claims.encodeToByteArray()) + ".sig"

    private fun token(kind: String?, tag: String, now: Long): String? = when (kind) {
        null -> null
        "ok" -> jwt(tag, """{"scope":"inference:invoke","exp":${now + 3600},"iat":${now - 60}}""")
        "multi" -> jwt(tag, """{"scope":"openid inference:invoke","exp":${now + 3600},"iat":${now - 60}}""")
        "comma" -> jwt(tag, """{"scope":"openid,inference:invoke","exp":${now + 3600}}""")
        "scp_list" -> jwt(tag, """{"scp":["inference:invoke"],"exp":${now + 3600}}""")
        "noscope" -> jwt(tag, """{"exp":${now + 3600},"iat":${now - 60}}""")
        "wrongscope" -> jwt(tag, """{"scope":"openid profile","exp":${now + 3600}}""")
        "expired" -> jwt(tag, """{"scope":"inference:invoke","exp":${now - 3600},"iat":${now - 4500}}""")
        "expiring" -> jwt(tag, """{"scope":"inference:invoke","exp":${now + 60}}""")
        "noexp" -> jwt(tag, """{"scope":"inference:invoke"}""")
        "skewed" -> jwt(tag, """{"scope":"inference:invoke","exp":${now - 200},"iat":${now - 1100}}""")
        "opaque" -> "opaque-$tag"
        "onedot" -> "a.b$tag"
        "fourdot" -> jwt(tag, """{"scope":"inference:invoke","exp":${now + 3600}}""") + ".x.y"
        "blank" -> "   "
        else -> error(kind)
    }

    /** The shape Hermes writes: `datetime.isoformat()` of an aware UTC time. */
    private fun iso(ms: Long) = Instant.fromEpochMilliseconds(ms).toString().removeSuffix("Z") + "+00:00"

    private fun at(which: String?, ms: Long): String? = when (which) {
        "future" -> iso(ms + 3_600_000)
        "past" -> iso(ms - 3_600_000)
        else -> null
    }

    @Test fun aNousRowAnswersTheKeyHermesWouldSend() = runTest {
        val wrong = ArrayList<String>()
        for (c in cases) {
            val ms = Clock.System.now().toEpochMilliseconds()
            val access = token(c.access, "a", ms / 1000)
            val agent = token(c.agent, "k", ms / 1000)
            val row = linkedMapOf<String, Any?>(
                "id" to "n1", "label" to "n1", "auth_type" to "oauth", "priority" to 0, "source" to "device_code",
                "inference_base_url" to "https://inference-api.nousresearch.com/v1",
            )
            access?.let { row["access_token"] = it }
            agent?.let { row["agent_key"] = it }
            c.scope?.let { row["scope"] = it }
            at(c.expiresAt, ms)?.let { row["expires_at"] = it }
            at(c.agentExpiresAt, ms)?.let { row["agent_key_expires_at"] = it }
            if (c.obtained) row["obtained_at"] = iso(ms - 30_000)
            val files = InMemoryFileOperations()
            files.write("/h/auth.json", jsonOf(mapOf("credential_pool" to mapOf("nous" to listOf(row)))).encodeToByteArray())
            val source = HermesCredentialSource(hermesHome = "/h", explicitFileOps = files, getenv = { null })
            val got = source.read("llm.nous.key".toKeyPath())
            val want = when (c.answers) { "agent" -> agent; "access" -> access; else -> null }
            if (got != want) {
                val which = when (got) { null -> "no key"; agent -> "agent_key"; access -> "access_token"; else -> "another token" }
                wrong += "$c, this source answers $which"
            }
        }
        assertTrue(wrong.isEmpty(), "${wrong.size} of ${cases.size} rows answer a key other than Hermes':\n" + wrong.joinToString("\n"))
    }

    @Test fun theRealRowShapeStillAnswers() = runTest {
        // what ~/.hermes/auth.json holds after a device-code login: the two tokens are one token and both deadlines are its exp
        val ms = Clock.System.now().toEpochMilliseconds()
        val key = token("ok", "a", ms / 1000)!!
        val row = mapOf(
            "id" to "6cb4d0", "label" to "me@example.com", "auth_type" to "oauth", "priority" to 0, "source" to "device_code",
            "access_token" to key, "agent_key" to key, "refresh_token" to "r", "last_status" to "ok", "scope" to "inference:invoke",
            "expires_at" to iso(ms + 3_600_000), "agent_key_expires_at" to iso(ms + 3_600_000),
            "obtained_at" to iso(ms - 60_000), "agent_key_obtained_at" to iso(ms - 60_000),
            "inference_base_url" to "https://inference-api.nousresearch.com/v1",
        )
        val files = InMemoryFileOperations()
        files.write("/h/auth.json", jsonOf(mapOf("credential_pool" to mapOf("nous" to listOf(row)))).encodeToByteArray())
        val source = HermesCredentialSource(hermesHome = "/h", explicitFileOps = files, getenv = { null })
        assertEquals(key, source.read("llm.nous.key".toKeyPath()))
        assertEquals("https://inference-api.nousresearch.com/v1", source.read("llm.nous.base_url".toKeyPath()))
    }
}
