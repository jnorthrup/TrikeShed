package borg.trikeshed.hermes

import borg.trikeshed.common.File
import borg.trikeshed.platform.HostSystem

/**
 * Hermes' AMBIENT launch — the `model:` block of `$HERMES_HOME/config.yaml`,
 * resolved the way Hermes resolves it when no session row pins a runtime.
 *
 * This is the rung the daemon's brain ladder was missing: `HermesActiveSession`
 * mirrors `SessionDB.session_gateway_runtime` (the persisted route of the row
 * Hermes would resume), and when that yields no provider Hermes' resume path
 * "falls back to ambient config resolution" —
 * `hermes_cli.runtime_provider.resolve_runtime_provider`, which for the profile
 * the daemon shares (`~/.hermes/profiles/src-trikeshed`) reads exactly this
 * block. The daemon used to jump from the session row straight to its own
 * static roster, so the model Hermes launches in that profile was never the
 * model the daemon ran. Mirrored from the donor, in its order:
 *
 *  - model  = `model.default` (Hermes: `model_cfg.get("default") or model_cfg.get("model")`)
 *  - provider = `model.provider`; base_url = `model.base_url` (a named provider
 *    without one gets it from the KeyMux `llm.<provider>.base_url` lane, the
 *    daemon's mirror of Hermes' provider table)
 *  - api_mode = `model.api_mode` else `chat_completions` (Hermes also sniffs the
 *    url via `_detect_api_mode_for_url`; the daemon's BrainClient only speaks
 *    chat_completions, so the caller gates on the mode)
 *  - api_key, first usable of (`_resolve_named_custom_runtime`'s candidate
 *    list): the KeyMux `llm.<provider>.key` lane for a named provider (Hermes'
 *    credential pool comes first there too), `model.api_key` with its
 *    `${VAR}` / `${env:VAR}` refs expanded, `model.key_env`, the host-gated
 *    OPENAI_API_KEY / OPENROUTER_API_KEY, then `_host_derived_api_key` —
 *    `<VENDOR>_API_KEY` from the registrable hostname label.
 *
 * `${VAR}` refs resolve against the process env, then `$HERMES_HOME/.env`, then
 * `~/.hermes/.env` — Hermes seeds `os.environ` from the profile's `.env` at
 * startup (`hermes_cli.env_loader`), the daemon does not, so the file chain
 * stands in for that seeding. The YAML reader is deliberately tiny: the block
 * is flat `key: value` scalars, and no YAML library is on the classpath.
 */
object HermesConfigDefault {

    /** The raw `model:` block — every value still un-expanded. */
    data class Block(
        val model: String?,
        val provider: String?,
        val baseUrl: String?,
        val apiMode: String?,
        val apiKey: String?,
        val keyEnv: String?,
    )

    /** A launch the daemon can hand straight to a single-endpoint BrainClient. */
    data class Launch(
        val model: String,
        val provider: String,
        val baseUrl: String,
        val apiMode: String,
        val apiKey: String,
        /** Where the key came from — never the key itself. */
        val keySource: String,
        val configFile: String,
    )

    sealed class Outcome {
        data class Pinned(val launch: Launch) : Outcome()
        data class Unavailable(val reason: String) : Outcome()
    }

    fun configFile(hermesHome: String): File = File(hermesHome).resolve("config.yaml")

    /**
     * Resolve the ambient launch for [hermesHome]. [keyLane] answers the KeyMux
     * `llm.<provider>.<field>` lanes for a NAMED provider (null for `custom`,
     * whose credentials live only in the config block and the env chain).
     */
    suspend fun resolve(
        hermesHome: String,
        getenv: (String) -> String? = { HostSystem.getenv(it) },
        readFile: (File) -> String? = { f -> f.takeIf { it.isFile() }?.readText() },
        keyLane: suspend (provider: String, field: String) -> String? = { _, _ -> null },
    ): Outcome {
        val file = configFile(hermesHome)
        val text = readFile(file) ?: return Outcome.Unavailable("no ${file.path}")
        val block = parseModelBlock(text) ?: return Outcome.Unavailable("${file.path} has no model: block")
        val model = block.model?.takeIf { it.isNotBlank() }
            ?: return Outcome.Unavailable("${file.path} model: block names no default model")
        val provider = block.provider?.trim()?.lowercase()?.takeIf { it.isNotBlank() && it != "auto" }
            ?: return Outcome.Unavailable("${file.path} model.provider is ${block.provider ?: "unset"} — Hermes resolves that from its provider table, which the daemon does not carry")
        val named = provider != "custom" && !provider.startsWith("custom:")
        val lookup = envChain(hermesHome, getenv, readFile)
        val baseUrl = block.baseUrl?.let { expandEnvRefs(it, lookup) }?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }
            ?: (if (named) keyLane(provider, "base_url")?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() } else null)
            ?: return Outcome.Unavailable("no base url for provider $provider (${file.path} model.base_url" + (if (named) " nor llm.$provider.base_url)" else ")"))
        val apiMode = block.apiMode?.trim()?.takeIf { it.isNotBlank() } ?: "chat_completions"

        val candidates: List<Pair<String, suspend () -> String?>> = listOf(
            "llm.$provider.key" to { if (named) keyLane(provider, "key") else null },
            "config model.api_key" to { block.apiKey?.let { expandEnvRefs(it, lookup) } },
            "config model.key_env" to { block.keyEnv?.let { lookup(it.trim()) } },
            "OPENAI_API_KEY" to { if (hostMatches(baseUrl, "openai.com") || hostMatches(baseUrl, "openai.azure.com")) lookup("OPENAI_API_KEY") else null },
            "OPENROUTER_API_KEY" to { if (hostMatches(baseUrl, "openrouter.ai")) lookup("OPENROUTER_API_KEY") else null },
            "host-derived" to { hostDerivedKeyName(baseUrl)?.let { name -> lookup(name)?.let { "$it\u0000$name" } } },
        )
        for ((source, get) in candidates) {
            val raw = get()?.trim()?.takeIf { it.isNotBlank() } ?: continue
            val (key, label) = raw.split('\u0000').let { if (it.size == 2) it[0] to it[1] else raw to source }
            if (!usableSecret(key)) continue
            return Outcome.Pinned(Launch(model, provider, baseUrl, apiMode, key, label, file.path))
        }
        return Outcome.Unavailable(
            "no key resolves for $model @ $baseUrl (provider $provider): " +
                "tried ${candidates.joinToString(", ") { it.first }}" +
                (block.apiKey?.let { " — model.api_key is $it" } ?: ""),
        )
    }

    /** The env chain Hermes' `${VAR}` refs see: process env, `$HERMES_HOME/.env`, `~/.hermes/.env`. */
    internal fun envChain(
        hermesHome: String,
        getenv: (String) -> String?,
        readFile: (File) -> String?,
    ): (String) -> String? {
        val files = LinkedHashSet<File>()
        files += File(hermesHome).resolve(".env")
        HostSystem.getProperty("user.home")?.let { files += File(it).resolve(".hermes/.env") }
        val dotenvs: List<Map<String, String>> by lazy { files.mapNotNull { f -> readFile(f)?.let { borg.trikeshed.agent.keymux.parseDotenv(it) } } }
        return { name ->
            getenv(name)?.takeIf { it.isNotBlank() }
                ?: dotenvs.firstNotNullOfOrNull { it[name]?.takeIf { v -> v.isNotBlank() } }
        }
    }

    /**
     * Expand `${VAR}` / `${env:VAR}` refs (Hermes `_expand_env_vars`). Null when
     * any ref has no value — an unset secret must not become the literal text.
     */
    internal fun expandEnvRefs(value: String, lookup: (String) -> String?): String? {
        var unresolved = false
        val out = REF.replace(value) { m ->
            val name = m.groupValues[1].trim().removePrefix("env:").trim()
            val v = lookup(name)
            if (v == null) unresolved = true
            v ?: ""
        }
        return if (unresolved) null else out
    }

    /**
     * Hermes `_host_derived_api_key`, as a NAME: the registrable label of the
     * hostname (after `api.` / `www.`) upper-cased + `_API_KEY`;
     * `https://api.deepseek.com/v1` → `DEEPSEEK_API_KEY`. Null for IPs,
     * loopback, ports, single-label hosts, a label that does not begin with a letter, and for OPENAI, OPENROUTER
     * and OLLAMA: those keys go to their own hosts only (the host-gated candidates of [resolve]; Hermes'
     * GHSA-76xc-57q6-vm5m), never to whichever host's label happens to be the vendor's (`openai.xyz`).
     */
    internal fun hostDerivedKeyName(baseUrl: String): String? {
        val host = hostOf(baseUrl) ?: return null
        if (host == "localhost" || ':' in host) return null
        if (host.substringAfterLast('.').any { it.isDigit() }) return null
        val labels = host.split('.').filter { it.isNotEmpty() }.toMutableList()
        while (labels.isNotEmpty() && labels.first() in setOf("api", "www")) labels.removeAt(0)
        if (labels.size < 2) return null
        val slug = labels[labels.size - 2].map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").uppercase()
        if (slug.isEmpty() || !slug[0].isLetter() || slug in OWN_HOST_KEYS) return null
        return "${slug}_API_KEY"
    }

    private val OWN_HOST_KEYS = setOf("OPENAI", "OPENROUTER", "OLLAMA")

    /** The flat `model:` block: `key: value` scalars one indent deep. */
    internal fun parseModelBlock(yaml: String): Block? {
        val lines = yaml.lines()
        val start = lines.indexOfFirst { MODEL_KEY.matches(it) }
        if (start < 0) return null
        val kv = LinkedHashMap<String, String>()
        var indent = -1
        for (line in lines.drop(start + 1)) {
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            val lead = line.length - line.trimStart().length
            if (lead == 0) break
            if (indent < 0) indent = lead
            if (lead != indent) continue // nested (a list, a sub-map) — not a scalar of this block
            val body = line.trim()
            val colon = body.indexOf(':')
            if (colon <= 0) continue
            val key = body.substring(0, colon).trim()
            val value = scalar(body.substring(colon + 1))
            if (value != null) kv[key] = value
        }
        return Block(
            model = kv["default"] ?: kv["model"],
            provider = kv["provider"],
            baseUrl = kv["base_url"],
            apiMode = kv["api_mode"],
            apiKey = kv["api_key"],
            keyEnv = kv["key_env"],
        )
    }

    private fun scalar(raw: String): String? {
        val v = raw.trim()
        if (v.isEmpty()) return null
        val quote = v[0]
        if (quote == '"' || quote == '\'') {
            // A quoted scalar ends at its closing quote; whatever follows (a comment) is not the value.
            val end = v.indexOf(quote, 1)
            return if (end > 0) v.substring(1, end) else v.substring(1)
        }
        val hash = v.indexOf(" #")
        val bare = if (hash >= 0) v.substring(0, hash).trim() else v
        return bare.takeIf { it.isNotEmpty() && it != "null" && it != "~" }
    }

    /**
     * Hermes `base_url_hostname`: the lower-cased host of `scheme://[user@]host[:port]/path` or of a bare `host[:port][/path]`,
     * without its trailing dot and, for an IPv6 literal, without its brackets. No java.net in commonMain.
     */
    private fun hostOf(url: String): String? {
        val raw = url.trim()
        if (raw.isEmpty()) return null
        val authority = (if ("://" in raw) raw.substringAfter("://") else raw)
            .substringBefore('/').substringBefore('?').substringBefore('#')
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith("[")) hostPort.substring(1).substringBefore(']') else hostPort.substringBefore(':')
        return host.lowercase().trimEnd('.').takeIf { it.isNotBlank() }
    }

    internal fun hostMatches(url: String, domain: String): Boolean {
        val host = hostOf(url) ?: return false
        return host == domain || host.endsWith(".$domain")
    }

    /**
     * Hermes `has_usable_secret` (four characters or more, not one of its placeholder values, not a placeholder shape), and three
     * refusals of this reader's own: Hermes' runtime marker for "no key", an unexpanded `${ref}`, and a value that says PLACEHOLDER.
     */
    internal fun usableSecret(s: String): Boolean {
        val v = s.trim()
        return v.length >= 4 && v.lowercase() !in PLACEHOLDER_SECRETS && !placeholderShape(v) &&
            v != "no-key-required" && !v.startsWith("\${") && !v.contains("PLACEHOLDER", ignoreCase = true)
    }

    private val PLACEHOLDER_SECRETS = setOf("*", "**", "***", "changeme", "your_api_key", "your_api_key_here", "your-api-key", "placeholder", "example", "dummy", "null", "none")

    /** Hermes `_is_placeholder_shape`: `your_..._here`, `sk-`, `ghp_` and `hf_` followed by nothing but x, and a run of x with spaces, dashes and underscores. */
    private fun placeholderShape(value: String): Boolean {
        val lowered = value.lowercase()
        if (lowered.startsWith("your_") && lowered.endsWith("_here")) return true
        for (prefix in listOf("sk-", "ghp_", "hf_")) if (lowered.startsWith(prefix)) {
            val tail = lowered.substring(prefix.length)
            if (tail.isNotEmpty() && tail.all { it == 'x' }) return true
        }
        val stripped = lowered.replace(" ", "").replace("-", "").replace("_", "")
        return stripped.isNotEmpty() && stripped.all { it == 'x' }
    }

    private val REF = Regex("""\$\{([^}]+)}""")

    /** The top-level `model:` key, alone on its line or followed by a comment (Hermes saves through ruamel, which keeps a person's comments). */
    private val MODEL_KEY = Regex("""model:(\s+#.*)?\s*""")
}
