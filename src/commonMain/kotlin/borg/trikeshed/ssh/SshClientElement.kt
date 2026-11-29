package borg.trikeshed.ssh

import borg.trikeshed.context.Drain
import borg.trikeshed.context.nuid.*
import borg.trikeshed.lib.*
import borg.trikeshed.reactor.ReactorAction
import borg.trikeshed.reactor.ReactorEndpoint
import borg.trikeshed.reactor.ReactorResult
import kotlin.coroutines.CoroutineContext

/**
 * Concentric SSH client element: a [SshConnection] reached only by NUIDs whose capability matches [authorization] and whose
 * subnet lies inside it (Capability x Subnet containment). The verb `exec` runs the payload as a remote command and answers
 * `ok` with its stdout on exit status 0, otherwise `error` with its stderr.
 */
class SshClientElement(val authorization: SshScope, val connection: SshConnection) : CoroutineContext.Element, Drain, ReactorEndpoint {
    companion object Key : CoroutineContext.Key<SshClientElement>

    override val key: CoroutineContext.Key<SshClientElement> get() = Key

    fun error(action: ReactorAction, text: String): ReactorResult = action.a j ("error" j text.encodeToByteArray())

    override suspend fun invoke(action: ReactorAction): ReactorResult {
        val nuid: Nuid = action.a
        val capability: Capability = nuid.capability
        val subnet: Subnet = nuid.subnet
        if (!(capability matches authorization.capability)) return error(action, "Capability rejected for concentric SSH scope")
        if (!(authorization.subnet contains subnet)) return error(action, "Subnet outside concentric authorization boundary")
        return when (action.b.a) {
            "exec" -> {
                val result = connection.exec(action.b.b.decodeToString())
                if (result.exitStatus == 0) action.a j ("ok" j result.stdout) else action.a j ("error" j result.stderr)
            }
            else -> error(action, "Unsupported SSH verb ${action.b.a}")
        }
    }

    override suspend fun drain() = connection.drain()
}
