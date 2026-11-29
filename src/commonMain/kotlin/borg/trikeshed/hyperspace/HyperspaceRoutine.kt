package borg.trikeshed.hyperspace

import borg.trikeshed.agent.modelmux.acp.AcpMessage
import borg.trikeshed.agent.modelmux.acp.AcpResponse
import borg.trikeshed.lib.Series

// docs/gaps/serve.md S46 (open): no caller as of f9f2570dc (grep over src and utils), nor of JvmHyperspaceRoutine and HyperspaceLauncher.
/**
 * HyperspaceRoutine — embodied hyperspace without eval.
 *
 * Lives **inside the subVM** (`InProcessIsolate` / `ProcessIsolate`). The only
 * contract is `chat` — no tools, no AcpTool, no eval. User and model talk
 * directly; the host only transports.
 *
 * Common interface: no Graal, no Htx, no KeyMux. The JVM actual (`JvmHyperspaceRoutine`)
 * resolves raw keys via KeyMux and membranes the LLM call back to the host.
 */
interface HyperspaceRoutine : AutoCloseable {
    val modelId: String
    /** Embodied chat — no tools, no eval, just messages → response. Runs inside the subVM. */
    suspend fun chat(messages: Series<AcpMessage>): AcpResponse
}
