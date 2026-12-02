package borg.trikeshed.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The `model:` block as PyYAML reads it (measured: the 13 config.yaml of `~/.hermes` and the donor's `cli-config.yaml.example`, 84 of 84 fields
 * equal), and one shape Hermes keeps that the reader missed: Hermes saves config.yaml through ruamel, which preserves a comment a person wrote,
 * so `model:  # note` survives a save.
 */
class HermesConfigDefaultTest {
    @Test fun aCommentAfterTheBlockKeyIsNotPartOfIt() {
        val block = assertNotNull(HermesConfigDefault.parseModelBlock("model:  # the default launch\n  default: gpt-5\n  provider: openai # direct\n"))
        assertEquals("gpt-5", block.model)
        assertEquals("openai", block.provider)
        assertNull(HermesConfigDefault.parseModelBlock("model:#not-a-comment\n  default: gpt-5\n"), "model:#x is a different key")
    }

    @Test fun theBlockIsReadAsTheDonorsExampleWritesIt() {
        val yaml = """
            model:
              # Default model to use (can be overridden with --model flag)
              default: "anthropic/claude-opus-4.6"

              provider: "auto"
              base_url: 'https://openrouter.ai/api/v1'   # note
              api_key: null
              key_env: ~
              extra:
                nested: ignored
            terminal:
              provider: not-this-one
        """.trimIndent()
        val block = assertNotNull(HermesConfigDefault.parseModelBlock(yaml))
        assertEquals(listOf("anthropic/claude-opus-4.6", "auto", "https://openrouter.ai/api/v1", null, null),
            listOf(block.model, block.provider, block.baseUrl, block.apiKey, block.keyEnv))
    }
}
