package borg.trikeshed.host

import borg.trikeshed.agent.keymux.*
import borg.trikeshed.agent.modelmux.*
import borg.trikeshed.agent.modelmux.acp.*
import borg.trikeshed.htx.HtxElement
import borg.trikeshed.htx.openHtxElement
import borg.trikeshed.lib.*
import borg.trikeshed.modelmux.BrainClient
import borg.trikeshed.mux.McpStdio
import borg.trikeshed.userspace.nio.channels.spi.EgressAllowlist
import borg.trikeshed.userspace.nio.channels.spi.ProcessOperations
import borg.trikeshed.userspace.nio.file.spi.FileOperations
import borg.trikeshed.userspace.nio.spi.NioSupervisor
import borg.trikeshed.userspace.reactor.MuxReactorElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * The mux commands: `keymux` lists where KeyMux looks and which providers have a key, `modelmux models` lists what
 * ModelMux routes to, and `modelmux chat <text>` is one chat turn. Each reads its KeyMux and ModelMux from the
 * [MuxReactorElement] of its coroutine context, which [compose] opens and drains around it; [run] is the binding's
 * blocking edge, as `ask` is for [installModelCommands]. A key is told as PRESENT or ABSENT and by the name of the
 * source that answered, never by its value.
 *
 * `chat` reads `--model <id>` and `--base-url <u>` as `mux chat` does: each takes the next word, wherever it stands,
 * and every other word is the prompt. The two name one model at one endpoint ([namedModelMux]) and come together.
 */
fun Host.installMuxCommands(
    compose: suspend (suspend () -> CommandResult) -> CommandResult = ::muxComposition,
    run: (suspend () -> CommandResult) -> CommandResult,
) {
    fun composed(name: String, body: suspend () -> CommandResult): CommandResult =
        try {
            run { compose(body) }
        } catch (failure: Throwable) {
            CommandResult(1, err = "$name: ${printable(failure)}\n")
        }
    commands.register(
        Command("keymux", description = "where keys are looked for, and which providers have one") { args ->
            if (args.isBlank()) composed("keymux", ::keymuxSources)
            else CommandResult(2, err = "keymux: takes no argument\n")
        },
    )
    commands.register(
        Command("modelmux", description = MODELMUX_USAGE) { args ->
            val verb = args.takeWhile { !it.isWhitespace() }
            val text = args.drop(verb.length).trim()
            val words = CharSeries(text).splitWs() α CharSeries::asString
            val flags = s_["--model", "--base-url"]
            fun flag(name: String): String? =
                words.view.indexOf(name).let { if (it >= 0 && it + 1 < words.size) words[it + 1] else null }
            val model = flag("--model")
            val baseUrl = flag("--base-url")
            val prompt = words.view.filterIndexed { i, word -> word !in flags && (i == 0 || words[i - 1] !in flags) }.joinToString(" ")
            when {
                verb == "models" && text.isEmpty() -> composed("modelmux", ::modelmuxModels)
                verb == "chat" && words.view.none { it in flags } && text.isNotEmpty() -> composed("modelmux") { modelmuxChat(text) }
                verb == "chat" && model != null && baseUrl != null && prompt.isNotEmpty() ->
                    composed("modelmux") { modelmuxChat(prompt, model, baseUrl) }
                else -> CommandResult(2, err = "modelmux: $MODELMUX_USAGE\n")
            }
        },
    )
}

const val MODELMUX_USAGE = "models | chat [--model <id> --base-url <u>] <text>"

/**
 * A failure raised below these commands, as text for a terminal: its message through [McpStdio.printable], or its class
 * name when it has no message or the message holds a URL or an `@`: either may carry `user:token@`, and HTX names a
 * host it could not reach without its scheme.
 */
fun printable(failure: Throwable): String =
    failure.message?.takeUnless { "://" in it || '@' in it }?.let(McpStdio::printable) ?: failure::class.simpleName ?: "Throwable"

/**
 * The composition one mux command runs in, as [borg.trikeshed.mux.McpStdio.serve] builds it: the NIO supervisor's
 * providers, the operator KeyMux over them, [BrainClient]'s roster as the ModelMux, the HTX transport, and the reactor
 * element that carries both muxes to [body]. What is opened here is drained before the result is returned: reactor,
 * transport, supervisor. A drain that fails after [body] answered is a line of that answer's err, not its replacement;
 * one that fails after [body] failed is suppressed under that failure.
 */
suspend fun muxComposition(body: suspend () -> CommandResult): CommandResult {
    val nio = NioSupervisor()
    var transport: HtxElement? = null
    var reactor: MuxReactorElement? = null
    suspend fun drain() = withContext(NonCancellable) {
        try { reactor?.drain() }
        finally {
            try { transport?.drain() }
            finally { nio.drain() }
        }
    }
    val result = try {
        nio.open()
        val files = checkNotNull(nio.service<FileOperations>()) { "no filesystem service" }
        val keys = operatorKeyMux(files, processOps = nio.service<ProcessOperations>())
        val mux = BrainClient(keyMux = keys).modelMux()
        val ownedTransport = openHtxElement(nioSupervisor = nio)
        transport = ownedTransport
        val ownedReactor = MuxReactorElement(keyMux = keys, modelMuxProvider = { mux })
        reactor = ownedReactor
        ownedReactor.open()
        withContext(files + ownedTransport + ownedReactor) { body() }
    } catch (failure: Throwable) {
        try {
            drain()
        } catch (drained: Throwable) {
            // A supervisor that failed to open rethrows that same failure from its drain.
            if (drained !== failure) failure.addSuppressed(drained)
        }
        throw failure
    }
    return try {
        drain()
        result
    } catch (failure: Throwable) {
        result.copy(err = result.err + "drain failed: ${printable(failure)}\n")
    }
}

/** What [read] answers, or null when it fails: one unreadable credential store is an absent key, not a failed listing. */
suspend fun <T> resolved(read: suspend () -> T?): T? =
    try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }

/**
 * `keymux`: every binding in precedence order, then every [HarnessRegistry] provider with the source that answers
 * `llm.<provider>.key`. Its code is 1 when no provider resolves a key.
 */
suspend fun keymuxSources(): CommandResult {
    val keys = checkNotNull(currentCoroutineContext()[MuxReactorElement]?.keyMux()) { "no KeyMux in the coroutine context" }
    val providers = HarnessRegistry.providers
    var present = 0
    val out = buildString {
        for ((path, source) in keys.sources.view) append("source    ${path.padEnd(20)}  $source\n")
        for (provider in providers.view) {
            val source = resolved { keys.getWithSource("llm.${provider.id}.key").takeIf { !it.a.isNullOrBlank() }?.b }
            if (source != null) present++
            append("provider  ${provider.id.padEnd(20)}  ${if (source == null) "ABSENT" else "PRESENT  $source"}\n")
        }
        append("$present of ${providers.size} providers resolve a key\n")
    }
    return CommandResult(if (present > 0) 0 else 1, out)
}

/**
 * `modelmux models`: every chat card, padded to the longest id, its provider, and whether its key resolves. Its code is
 * 1 when none does.
 */
suspend fun modelmuxModels(): CommandResult {
    val mux = checkNotNull(currentCoroutineContext()[MuxReactorElement]?.modelMux()) { "no ModelMux in the coroutine context" }
    val cards = mux.listModels("chat")
    var keyed = 0
    val width = cards.view.maxOfOrNull { it.id.length } ?: 0
    val out = buildString {
        for (card in cards.view) {
            val admitted = resolved { mux.modelAdmission(card.id) } != null
            if (admitted) keyed++
            append("${card.id.padEnd(width)}  ${(card.providerTag ?: "-").padEnd(24)}  ${if (admitted) "PRESENT" else "ABSENT"}\n")
        }
        append("$keyed of ${cards.size} models have a key\n")
    }
    return CommandResult(if (keyed > 0) 0 else 1, out)
}

/**
 * The mux of `--model <id> --base-url <u>`: that one chat model at that base URL, as `mux chat` builds its own, for an
 * endpoint that wants no key. No credential is resolved for it and none is sent.
 */
fun namedModelMux(keys: KeyMux, model: String, baseUrl: String): ModelMux =
    ModelMux(keys) { model(id = model, caps = _s["chat"], baseUrl = baseUrl, auth = LlmAuth.NONE) }

/**
 * `modelmux chat <text>`: one user message to the first chat card whose key resolves and whose quota admits it, or to
 * [model] at [baseUrl] when both are named. A failure is one line: an HTTP failure is told by its status alone, because
 * a provider's error body may repeat the key, and any other by [printable].
 */
suspend fun modelmuxChat(text: String, model: String? = null, baseUrl: String? = null): CommandResult {
    val reactor = currentCoroutineContext()[MuxReactorElement]
    val (mux, id) = if (model != null && baseUrl != null)
        namedModelMux(checkNotNull(reactor?.keyMux()) { "no KeyMux in the coroutine context" }, model, baseUrl) j model
    else {
        val roster = checkNotNull(reactor?.modelMux()) { "no ModelMux in the coroutine context" }
        roster j (roster.listModels("chat").view.firstOrNull { resolved { roster.modelAdmission(it.id) }?.b == true }?.id
            ?: return CommandResult(1, err = "modelmux: no model has a key\n"))
    }
    // The destination the session dials, and no other: the card's, or the one the operator named.
    mux.session(id).getOrNull()?.baseUrl?.let(EgressAllowlist::allowUrl)
    val reply = mux.chat(modelId = id, messages = s_["user" j text])
    val failure = reply.exceptionOrNull() ?: return CommandResult(0, reply.getOrThrow().a + "\n")
    if (failure is CancellationException) throw failure
    val why = if (failure is ModelHttpFailure) "HTTP ${failure.status}" else printable(failure)
    return CommandResult(1, err = "modelmux: chat failed: $why\n")
}
