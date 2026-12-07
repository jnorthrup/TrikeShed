package borg.trikeshed.ssh

import borg.trikeshed.context.Drain
import borg.trikeshed.torrent.PeerAddress
import borg.trikeshed.torrent.PeerStream
import borg.trikeshed.torrent.TorrentTcpListener
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlin.coroutines.CoroutineContext

/**
 * SSH server element: every accepted wire is a child of [supervisor] that runs [SshConnection.accept] and then serves the
 * connection until the peer ends it or [drain] stops admission. [drain] closes the listeners, drains each connection and joins
 * every child.
 *
 * A wire costs a descriptor and a coroutine from the moment it is accepted, and nothing it sends has been checked until it
 * authenticates. So two bounds hold before that: a wire that has not authenticated in [loginGraceMillis] is disconnected, and at
 * most [maxStartups] wires may be logging in at once (OpenSSH's `LoginGraceTime` and `MaxStartups`); the next wire is closed
 * before a byte of it is read. An authenticated connection holds no start-up slot.
 */
class SshServerElement(
    val hostKeys: List<SshSigner>,
    val authenticator: SshAuthenticator,
    val sessions: SshCommandHandler,
    context: CoroutineContext,
    val direct: SshDirectHandler? = null,
    val preference: SshPreference = SshPreference(),
    val rekeyBytes: Long = 1L shl 30,
    val loginGraceMillis: Long = SshConnection.LOGIN_GRACE_MILLIS,
    val maxStartups: Int = MAX_STARTUPS,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<SshServerElement> {
        /** OpenSSH's `MaxStartups` default: the number of connections still logging in at which it begins to refuse. */
        const val MAX_STARTUPS = 10
    }

    override val key: CoroutineContext.Key<SshServerElement> get() = Key

    val supervisor: CompletableJob = SupervisorJob(context[Job])
    val scope = CoroutineScope(context.minusKey(Job) + supervisor)
    val stop = CompletableDeferred<Unit>()
    private val startups = Semaphore(maxStartups)

    /** One accepted [wire]: key exchange, authentication, then the connection. A failed handshake ends the child quietly. */
    fun serve(wire: PeerStream): Job = scope.launch {
        if (!startups.tryAcquire()) {
            withContext(NonCancellable) { runCatching { wire.close() } }
            return@launch
        }
        val connection = try {
            SshConnection.accept(this, wire, hostKeys, authenticator, sessions, direct, preference, rekeyBytes, loginGraceMillis)
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Throwable) {
            return@launch
        } finally {
            startups.release()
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
