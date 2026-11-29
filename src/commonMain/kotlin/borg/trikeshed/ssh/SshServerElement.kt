package borg.trikeshed.ssh

import borg.trikeshed.context.Drain
import borg.trikeshed.torrent.PeerAddress
import borg.trikeshed.torrent.PeerStream
import borg.trikeshed.torrent.TorrentTcpListener
import kotlinx.coroutines.*
import kotlin.coroutines.CoroutineContext

/**
 * SSH server element: every accepted wire is a child of [supervisor] that runs [SshConnection.accept] and then serves the
 * connection until the peer ends it or [drain] stops admission. [drain] closes the listeners, drains each connection and joins
 * every child.
 */
class SshServerElement(
    val hostKeys: List<SshSigner>,
    val authenticator: SshAuthenticator,
    val sessions: SshCommandHandler,
    context: CoroutineContext,
    val direct: SshDirectHandler? = null,
    val preference: SshPreference = SshPreference(),
    val rekeyBytes: Long = 1L shl 30,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<SshServerElement>

    override val key: CoroutineContext.Key<SshServerElement> get() = Key

    val supervisor: CompletableJob = SupervisorJob(context[Job])
    val scope = CoroutineScope(context.minusKey(Job) + supervisor)
    val stop = CompletableDeferred<Unit>()

    /** One accepted [wire]: key exchange, authentication, then the connection. A failed handshake ends the child quietly. */
    fun serve(wire: PeerStream): Job = scope.launch {
        val connection = try {
            SshConnection.accept(this, wire, hostKeys, authenticator, sessions, direct, preference, rekeyBytes)
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Throwable) {
            return@launch
        }
        val watcher = launch {
            stop.await()
            connection.drain()
        }
        connection.join()
        watcher.cancel()
    }

    /** Binds [address] (a concrete IPv4 address and port) and serves each accepted connection; the job ends when [drain] closes the listener. */
    suspend fun listen(address: PeerAddress): Job {
        val listener = TorrentTcpListener.bind(scope, address)
        return scope.launch {
            val closer = launch {
                stop.await()
                listener.close()
            }
            try {
                while (true) serve(listener.accept())
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Throwable) {
            } finally {
                withContext(NonCancellable) { listener.close() }
                closer.cancel()
            }
        }
    }

    override suspend fun drain() {
        stop.complete(Unit)
        supervisor.complete()
        supervisor.join()
    }
}
