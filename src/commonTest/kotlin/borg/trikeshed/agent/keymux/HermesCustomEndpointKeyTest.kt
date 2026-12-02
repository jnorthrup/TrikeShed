package borg.trikeshed.agent.keymux

import borg.trikeshed.parse.jsonOf
import borg.trikeshed.userspace.nio.file.spi.InMemoryFileOperations
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What key a pool row of a custom endpoint answers. Hermes seeds the row `model_config` (or `config:<name>`) with the key it read from the
 * config as the row's `access_token`, and its writers (`hermes_cli/config_secret_refs.py`) put the name of the variable that holds a
 * custom endpoint's key into the config next to it (`key_env`, or `api_key: ${NAME}`): no Hermes reader derives that name from the URL.
 * This source derived `HERMES_CUSTOM_<HOST>_API_KEY` from the host alone, a name no release writes (the writers' names carry the port,
 * the path and a hash of the whole endpoint), and let it win over the key the row holds: a variable of that name, set for one endpoint of
 * a host, was sent to every other endpoint of the host.
 */
class HermesCustomEndpointKeyTest {
    private suspend fun answer(env: Map<String, String>, config: String): String? {
        val files = InMemoryFileOperations()
        val row = mapOf("id" to "model_config", "source" to "model_config", "auth_type" to "api_key", "priority" to 0,
            "access_token" to "the-key-in-the-row", "base_url" to "http://localhost:1234/v1")
        files.write("/h/auth.json", jsonOf(mapOf("credential_pool" to mapOf("custom" to listOf(row)))).encodeToByteArray())
        files.write("/h/config.yaml", config.encodeToByteArray())
        return HermesCredentialSource(hermesHome = "/h", explicitFileOps = files, getenv = { env[it] }).read("llm.custom.key".toKeyPath())
    }

    private val block = "model:\n  provider: custom\n  base_url: http://localhost:1234/v1\n"

    @Test fun aVariableNamedForTheHostAloneIsNotTheEndpointsKey() = runTest {
        assertEquals("the-key-in-the-row", answer(mapOf("HERMES_CUSTOM_LOCALHOST_API_KEY" to "another-endpoints-key"), block))
        assertEquals("the-key-in-the-row", answer(mapOf("HERMES_CUSTOM_LOCALHOST_1234_API_KEY" to "a-name-with-the-port"), block))
    }

    @Test fun theConfigsOwnReferenceStillWins() = runTest {
        assertEquals("from-key-env", answer(mapOf("MY_KEY" to "from-key-env"), block + "  key_env: MY_KEY\n"))
        assertEquals("from-ref", answer(mapOf("MY_KEY" to "from-ref"), block + "  api_key: \${MY_KEY}\n"))
        assertEquals("literal-key", answer(emptyMap(), block + "  api_key: literal-key\n"))
        assertEquals("the-key-in-the-row", answer(emptyMap(), block))
    }
}
