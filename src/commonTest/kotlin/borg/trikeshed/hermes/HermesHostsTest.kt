package borg.trikeshed.hermes

import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * What the daemon's mirror of Hermes' launch resolution says about a host and a secret, against Hermes' own functions run over the
 * same inputs (`hermes_cli.runtime_provider._host_derived_api_key`, `utils.urls.base_url_host_matches`,
 * `hermes_cli.auth.has_usable_secret`, `a428f5344f`). The expected values are what those functions answered; the one place the mirror
 * is deliberately stricter is named where it is tested. The reason it matters: `_host_derived_api_key` skips OPENAI, OPENROUTER and
 * OLLAMA because those keys go only to their own hosts (GHSA-76xc-57q6-vm5m), and a mirror without that skip sends them to any host
 * whose registrable label is the vendor's (`openai.xyz`).
 */
class HermesHostsTest {
    /** What Hermes' own `_host_derived_api_key` looked up for each base URL (its `get_secret_str` recorded the name; none = it looked up nothing), run at `a428f5344f`. */
    private val hostDerived: List<Pair<String, String?>> = listOf(
        "https://api.deepseek.com/v1" to "DEEPSEEK_API_KEY",
        "https://api.openai.com/v1" to null,
        "https://openrouter.ai/api/v1" to null,
        "https://api.x.ai/v1" to "X_API_KEY",
        "https://generativelanguage.googleapis.com/v1beta" to "GOOGLEAPIS_API_KEY",
        "https://api.anthropic.com" to "ANTHROPIC_API_KEY",
        "http://localhost:11434/v1" to null,
        "http://127.0.0.1:8080" to null,
        "http://10.0.0.5/v1" to null,
        "http://[::1]:8080/v1" to null,
        "https://host:8080/v1" to null,
        "https://user:pw@api.deepseek.com/v1" to "DEEPSEEK_API_KEY",
        "https://API.DEEPSEEK.COM/V1" to "DEEPSEEK_API_KEY",
        "https://api.deepseek.com./v1" to "DEEPSEEK_API_KEY",
        "api.deepseek.com/v1" to "DEEPSEEK_API_KEY",
        "api.deepseek.com" to "DEEPSEEK_API_KEY",
        "HTTPS://api.deepseek.com" to "DEEPSEEK_API_KEY",
        "https://openai.xyz/v1" to null,
        "https://api.openai.xyz/v1" to null,
        "https://chat.openai.fake" to null,
        "https://ollama.example/v1" to null,
        "https://openrouter.example/v1" to null,
        "https://ollama.com/api" to null,
        "https://3m.com/v1" to null,
        "https://a.b" to "A_API_KEY",
        "https://a" to null,
        "https://.com" to null,
        "https://api.api.vendor.com" to "VENDOR_API_KEY",
        "https://www.api.vendor.com/v1" to "VENDOR_API_KEY",
        "https://m\u00fcnchen.example.de/v1" to "EXAMPLE_API_KEY",
        "https://foo_bar.example.com" to "EXAMPLE_API_KEY",
        "https://vendor.co.uk/v1" to "CO_API_KEY",
        "https://x.y.z.w.vendor.io" to "VENDOR_API_KEY",
        "https://api.deepseek.com.attacker.test/v1" to "ATTACKER_API_KEY",
        "https://proxy.test/api.deepseek.com/v1" to "PROXY_API_KEY",
        "https://api.deepseek.com:443/v1" to "DEEPSEEK_API_KEY",
        "https://api.deepseek.com?x=1" to "DEEPSEEK_API_KEY",
        "https://api.deepseek.com#f" to "DEEPSEEK_API_KEY",
        "https://api.deepseek.com@evil.test/v1" to "EVIL_API_KEY",
        "https://evil.test@api.deepseek.com/v1" to "DEEPSEEK_API_KEY",
        "  https://api.deepseek.com/v1  " to "DEEPSEEK_API_KEY",
        "" to null,
        "https://" to null,
        "//api.deepseek.com/v1" to null,
        "ftp://api.mistral.ai" to "MISTRAL_API_KEY",
        "https://api.mistral.ai:abc/v1" to "MISTRAL_API_KEY",
        "https://us-east-1.example.amazonaws.com" to "AMAZONAWS_API_KEY",
        "https://api.together.xyz/v1" to "TOGETHER_API_KEY",
        "https://api-inference.huggingface.co" to "HUGGINGFACE_API_KEY",
        "https://api.moonshot.cn/v1" to "MOONSHOT_API_KEY",
        "https://1password.com/v1" to null,
        "https://9.9.9.9" to null,
        "https://api.2captcha.com" to null,
        "https://foo.local" to "FOO_API_KEY",
        "https://api.fireworks.ai/inference/v1" to "FIREWORKS_API_KEY",
        "https://dashscope.aliyuncs.com/compatible-mode/v1" to "ALIYUNCS_API_KEY",
        "https://openrouter.ai.evil.test" to "EVIL_API_KEY",
        "https://sub.openrouter.ai/api" to null,
        "https://ollama.com.evil.test" to "EVIL_API_KEY",
        "https://Api.OpenAI.com/v1" to null,
        "https://api.openai.com/v1/" to null,
        "https://ai.azure.openai.azure.com" to "AZURE_API_KEY",
        "https://x.openai.azure.com" to "AZURE_API_KEY",
    )

    /** `hermes_cli.auth.has_usable_secret` for each value (`min_length` 4, its placeholder set and its placeholder shapes). */
    private val usable: List<Pair<String, Boolean>> = listOf(
        "" to false,
        "   " to false,
        "abc" to false,
        "abcd" to true,
        "changeme" to false,
        "CHANGEME" to false,
        "your_api_key" to false,
        "your_api_key_here" to false,
        "YOUR_KEY_HERE" to false,
        "your-api-key" to false,
        "placeholder" to false,
        "PLACEHOLDER-1" to true,
        "example" to false,
        "dummy" to false,
        "null" to false,
        "none" to false,
        "None" to false,
        "no-key-required" to true,
        "***" to false,
        "*" to false,
        "xxxx" to false,
        "XXXXXXXX" to false,
        "sk-xxxxxxxx" to false,
        "sk-XXXX" to false,
        "ghp_xxx" to false,
        "hf_xxx" to false,
        "x-x-x-x" to false,
        "\${VAR}" to true,
        "\${env:VAR}" to true,
        "sk-real-looking-1234567890" to true,
        "sk-" to false,
        "sk" to false,
        "my-key" to true,
        "  spaced-key  " to true,
        "a1b2" to true,
        "abc " to false,
        "Bearer abc" to true,
        "tok" to false,
        "key1" to true,
        "your_token_here" to false,
        "YOUR_API_KEY" to false,
    )

    /** `utils.urls.base_url_host_matches` for each URL and domain. */
    private val matches: List<Triple<String, String, Boolean>> = listOf(
        Triple("https://api.openai.com/v1", "openai.com", true),
        Triple("https://api.openai.com/v1", "openai.azure.com", false),
        Triple("https://api.openai.com/v1", "openrouter.ai", false),
        Triple("https://api.openai.com/v1", "ollama.com", false),
        Triple("https://openai.com", "openai.com", true),
        Triple("https://openai.com", "openai.azure.com", false),
        Triple("https://openai.com", "openrouter.ai", false),
        Triple("https://openai.com", "ollama.com", false),
        Triple("https://x.openai.com.evil.test", "openai.com", false),
        Triple("https://x.openai.com.evil.test", "openai.azure.com", false),
        Triple("https://x.openai.com.evil.test", "openrouter.ai", false),
        Triple("https://x.openai.com.evil.test", "ollama.com", false),
        Triple("https://evil.test/openai.com", "openai.com", false),
        Triple("https://evil.test/openai.com", "openai.azure.com", false),
        Triple("https://evil.test/openai.com", "openrouter.ai", false),
        Triple("https://evil.test/openai.com", "ollama.com", false),
        Triple("https://Api.OpenAI.com", "openai.com", true),
        Triple("https://Api.OpenAI.com", "openai.azure.com", false),
        Triple("https://Api.OpenAI.com", "openrouter.ai", false),
        Triple("https://Api.OpenAI.com", "ollama.com", false),
        Triple("https://api.openai.com.", "openai.com", true),
        Triple("https://api.openai.com.", "openai.azure.com", false),
        Triple("https://api.openai.com.", "openrouter.ai", false),
        Triple("https://api.openai.com.", "ollama.com", false),
        Triple("api.openai.com/v1", "openai.com", true),
        Triple("api.openai.com/v1", "openai.azure.com", false),
        Triple("api.openai.com/v1", "openrouter.ai", false),
        Triple("api.openai.com/v1", "ollama.com", false),
        Triple("https://user@openai.com", "openai.com", true),
        Triple("https://user@openai.com", "openai.azure.com", false),
        Triple("https://user@openai.com", "openrouter.ai", false),
        Triple("https://user@openai.com", "ollama.com", false),
        Triple("https://openai.com:8443", "openai.com", true),
        Triple("https://openai.com:8443", "openai.azure.com", false),
        Triple("https://openai.com:8443", "openrouter.ai", false),
        Triple("https://openai.com:8443", "ollama.com", false),
        Triple("https://notopenai.com", "openai.com", false),
        Triple("https://notopenai.com", "openai.azure.com", false),
        Triple("https://notopenai.com", "openrouter.ai", false),
        Triple("https://notopenai.com", "ollama.com", false),
        Triple("https://sub.openrouter.ai", "openai.com", false),
        Triple("https://sub.openrouter.ai", "openai.azure.com", false),
        Triple("https://sub.openrouter.ai", "openrouter.ai", true),
        Triple("https://sub.openrouter.ai", "ollama.com", false),
        Triple("https://openrouter.ai.evil", "openai.com", false),
        Triple("https://openrouter.ai.evil", "openai.azure.com", false),
        Triple("https://openrouter.ai.evil", "openrouter.ai", false),
        Triple("https://openrouter.ai.evil", "ollama.com", false),
        Triple("https://my.openai.azure.com", "openai.com", false),
        Triple("https://my.openai.azure.com", "openai.azure.com", true),
        Triple("https://my.openai.azure.com", "openrouter.ai", false),
        Triple("https://my.openai.azure.com", "ollama.com", false),
        Triple("https://openai.azure.com", "openai.com", false),
        Triple("https://openai.azure.com", "openai.azure.com", true),
        Triple("https://openai.azure.com", "openrouter.ai", false),
        Triple("https://openai.azure.com", "ollama.com", false),
        Triple("", "openai.com", false),
        Triple("", "openai.azure.com", false),
        Triple("", "openrouter.ai", false),
        Triple("", "ollama.com", false),
        Triple("https://", "openai.com", false),
        Triple("https://", "openai.azure.com", false),
        Triple("https://", "openrouter.ai", false),
        Triple("https://", "ollama.com", false),
    )

    @Test fun aHostDerivesTheKeyNameHermesDerives() {
        assertEquals(emptyList(), hostDerived.mapNotNull { (url, name) -> HermesConfigDefault.hostDerivedKeyName(url).let { got -> if (got != name) "'$url': Hermes ${name ?: "none"}, here ${got ?: "none"}" else null } })
    }

    @Test fun aHostMatchesADomainWhereHermesSaysItDoes() {
        assertEquals(emptyList(), matches.mapNotNull { (url, domain, match) -> HermesConfigDefault.hostMatches(url, domain).let { got -> if (got != match) "'$url' ~ $domain: Hermes $match, here $got" else null } })
    }

    @Test fun aSecretIsUsableWhereHermesTakesItForAKey() {
        // This reader also refuses the three things Hermes lets through: its own runtime marker for "no key", an unexpanded ${ref}, and a value that says PLACEHOLDER.
        val stricter = setOf("no-key-required", "\${VAR}", "\${env:VAR}", "PLACEHOLDER-1")
        assertEquals(emptyList(), usable.mapNotNull { (value, hermes) ->
            val want = hermes && value !in stricter
            HermesConfigDefault.usableSecret(value).let { got -> if (got != want) "'$value': Hermes $hermes, expected $want, here $got" else null }
        })
    }

    private suspend fun launch(baseUrl: String, env: Map<String, String>, extra: String = ""): HermesConfigDefault.Outcome {
        val yaml = "model:\n  default: some-model\n  provider: custom\n  base_url: $baseUrl\n$extra"
        return HermesConfigDefault.resolve("/h", getenv = { env[it] }, readFile = { f -> if (f.path.endsWith("config.yaml")) yaml else null })
    }

    @Test fun anOpenAiKeyGoesToOpenAiAndToNoLookalike() = runTest {
        val env = mapOf("OPENAI_API_KEY" to "sk-live-0123456789abcdef", "OPENROUTER_API_KEY" to "sk-or-0123456789abcdef", "OLLAMA_API_KEY" to "ollama-0123456789abcdef")
        for (lookalike in listOf("https://openai.xyz/v1", "https://api.openai.xyz/v1", "https://chat.openai.fake", "https://openrouter.example/v1", "https://ollama.example/v1"))
            assertTrue(launch(lookalike, env) is HermesConfigDefault.Outcome.Unavailable, "a key of the vendor reached $lookalike")
        val own = launch("https://api.openai.com/v1", env) as HermesConfigDefault.Outcome.Pinned
        assertEquals("sk-live-0123456789abcdef", own.launch.apiKey)
        assertEquals("OPENAI_API_KEY", own.launch.keySource)
        val derived = launch("https://api.deepseek.com/v1", env + ("DEEPSEEK_API_KEY" to "ds-0123456789abcdef")) as HermesConfigDefault.Outcome.Pinned
        assertEquals("DEEPSEEK_API_KEY", derived.launch.keySource)
        val bare = launch("api.deepseek.com/v1", env + ("DEEPSEEK_API_KEY" to "ds-0123456789abcdef")) as HermesConfigDefault.Outcome.Pinned
        assertEquals("DEEPSEEK_API_KEY", bare.launch.keySource, "a base URL without a scheme names its host as Hermes reads it")
    }

    @Test fun aPlaceholderInTheConfigIsNotAKey() = runTest {
        for (placeholder in listOf("changeme", "your_api_key_here", "xxxx", "sk-xxxxxxxx", "none", "abc"))
            assertTrue(launch("https://api.example.com/v1", emptyMap(), "  api_key: $placeholder\n") is HermesConfigDefault.Outcome.Unavailable, placeholder)
        val real = launch("https://api.example.com/v1", emptyMap(), "  api_key: sk-real-0123456789\n") as HermesConfigDefault.Outcome.Pinned
        assertEquals("sk-real-0123456789", real.launch.apiKey)
    }
}
