package borg.trikeshed.host

import borg.trikeshed.agent.keymux.FixedKeySource
import borg.trikeshed.agent.keymux.HarnessRegistry
import borg.trikeshed.agent.keymux.KeyMux
import borg.trikeshed.agent.keymux.LlmAuth
import borg.trikeshed.agent.modelmux.ModelHttpFailure
import borg.trikeshed.agent.modelmux.ModelMux
import borg.trikeshed.agent.modelmux.ModelScript
import borg.trikeshed.agent.modelmux.ModelScriptCue
import borg.trikeshed.agent.modelmux.acp.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.reactor.MuxReactorElement
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MuxCommandsTest {
    val secret = "sk-live-0123456789abcdef"

    /**
     * A host whose mux commands run over [keys] and one scripted groq card: no file, no environment, no socket.
     * [exchange] runs inside each chat turn, where a provider's failure would be raised.
     */
    fun host(keys: KeyMux, exchange: suspend (Int) -> Unit = {}): Host {
        val script = ModelScript.register(ModelScript("host-mux-commands", emptySeries(), "scripted answer", exchange = exchange))
        val mux = ModelMux(keys) { model(id = "scripted-chat", caps = _s["chat"], baseUrl = script, provider = "groq") }
        val host = Host()
        host.installMuxCommands(
            compose = { body ->
                val reactor = MuxReactorElement(keyMux = keys, modelMuxProvider = { mux })
                try { withContext(reactor) { body() } } finally { reactor.close() }
            },
        ) { body -> runBlocking { body() } }
        return host
    }

    suspend fun Host.command(line: String): CommandResult = (line(line) as HostOutcome.Command).result

    @Test
    fun withNoKeyEveryProviderIsAbsent() = runTest {
        val keymux = host(KeyMux { }).command("keymux")
        assertEquals(1, keymux.code)
        val rows = keymux.out.lines().filter { it.startsWith("provider") }
        assertEquals(HarnessRegistry.providers.size, rows.size)
        assertTrue(rows.all { it.endsWith("ABSENT") }, keymux.out)
        assertTrue(keymux.out.endsWith("0 of ${HarnessRegistry.providers.size} providers resolve a key\n"), keymux.out)
    }

    @Test
    fun withNoKeyNoModelIsRouted() = runTest {
        val host = host(KeyMux { })
        val models = host.command("modelmux models")
        assertEquals(1, models.code)
        assertEquals("scripted-chat  " + "groq".padEnd(24) + "  ABSENT\n0 of 1 models have a key\n", models.out)
        assertEquals(CommandResult(1, err = "modelmux: no model has a key\n"), host.command("modelmux chat hi"))
    }

    @Test
    fun aPresentKeyIsToldBySourceNeverByValue() = runTest {
        val host = host(KeyMux { bind("llm.groq.key", FixedKeySource(secret, name = "fake")) })
        val keymux = host.command("keymux")
        val models = host.command("modelmux models")
        val chat = host.command("modelmux chat hi")
        assertEquals(0, keymux.code)
        assertTrue("source    " + "llm.groq.key".padEnd(20) + "  fake\n" in keymux.out, keymux.out)
        assertTrue("provider  " + "groq".padEnd(20) + "  PRESENT  fake\n" in keymux.out, keymux.out)
        assertTrue(keymux.out.endsWith("1 of ${HarnessRegistry.providers.size} providers resolve a key\n"), keymux.out)
        assertEquals(CommandResult(0, "scripted-chat  " + "groq".padEnd(24) + "  PRESENT\n1 of 1 models have a key\n"), models)
        assertEquals(CommandResult(0, "scripted answer\n"), chat)
        for (result in s_[keymux, models, chat].view) assertFalse(secret in result.out + result.err)
    }

    @Test
    fun aNamedModelAtANamedBaseUrlAnswersWithNoKey() = runTest {
        val cue = ModelScriptCue("say hello", s_["named answer"])
        val script = ModelScript("host-mux-named", s_[cue], "the prompt did not arrive whole")
        val url = ModelScript.register(script)
        val host = host(KeyMux { })
        assertEquals(CommandResult(0, "named answer\n"), host.command("modelmux chat --model free-proxy --base-url $url say hello"))
        assertEquals(CommandResult(0, "named answer\n"), host.command("modelmux chat say --base-url $url hello --model free-proxy"))
        assertEquals(2, script.calls)
        val mux = namedModelMux(KeyMux { }, "free-proxy", url)
        assertEquals("free-proxy", mux.listModels("chat").view.single().id)
        assertEquals(url, mux.configuredBaseUrl("free-proxy"))
        assertEquals(LlmAuth.NONE, mux.auth("free-proxy"))
        val usage = CommandResult(2, err = "modelmux: $MODELMUX_USAGE\n")
        assertEquals(usage, host.command("modelmux chat --model free-proxy say hello"))
        assertEquals(usage, host.command("modelmux chat --base-url $url say hello"))
        assertEquals(usage, host.command("modelmux chat --model free-proxy --base-url $url"))
        assertEquals(usage, host.command("modelmux chat say hello --model"))
    }

    @Test
    fun anHttpFailureIsToldByItsStatusAlone() = runTest {
        val keys = KeyMux { bind("llm.groq.key", FixedKeySource(secret, name = "fake")) }
        val chat = host(keys) { throw ModelHttpFailure(401, "body repeats $secret") }.command("modelmux chat hi")
        assertEquals(CommandResult(1, err = "modelmux: chat failed: HTTP 401\n"), chat)
    }

    @Test
    fun aFailureThatNamesAUrlPrintsNoUrl() = runTest {
        val keys = KeyMux { bind("llm.groq.key", FixedKeySource(secret, name = "fake")) }
        val url = host(keys) { error("Unsupported HTX scheme in URL: ftp://user:$secret@provider.invalid/v1") }.command("modelmux chat hi")
        assertEquals(CommandResult(1, err = "modelmux: chat failed: IllegalStateException\n"), url)
        val userinfo = host(keys) { error("HTX could not resolve $secret@provider.invalid for CONNECT") }.command("modelmux chat hi")
        assertEquals(CommandResult(1, err = "modelmux: chat failed: IllegalStateException\n"), userinfo)
        val peer = host(keys) { error("not an HTTP response: \u001b[2J\u0007") }.command("modelmux chat hi")
        assertEquals(CommandResult(1, err = "modelmux: chat failed: not an HTTP response: ?[2J?\n"), peer)
    }

    @Test
    fun aFailingCompositionIsOnePlainLine() = runTest {
        val host = Host()
        host.installMuxCommands(compose = { error("no filesystem service") }) { body -> runBlocking { body() } }
        assertEquals(CommandResult(1, err = "keymux: no filesystem service\n"), host.command("keymux"))
        assertEquals(CommandResult(1, err = "modelmux: no filesystem service\n"), host.command("modelmux chat hi"))
    }

    @Test
    fun whatIsNotAVerbIsAUsageError() = runTest {
        val host = host(KeyMux { })
        val usage = CommandResult(2, err = "modelmux: models | chat [--model <id> --base-url <u>] <text>\n")
        assertEquals(usage, host.command("modelmux"))
        assertEquals(usage, host.command("modelmux chat"))
        assertEquals(CommandResult(2, err = "keymux: takes no argument\n"), host.command("keymux all"))
    }
}
