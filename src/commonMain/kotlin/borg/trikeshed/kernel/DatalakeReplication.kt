package borg.trikeshed.kernel

import borg.trikeshed.lib.get
import borg.trikeshed.userspace.volume.Volume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * One datalake replication: [count] blocks at [lba] of [from]'s first member copied to [to]'s.
 * [move] is the only way the source is ever cleared, and it is off by default: localization is by copy.
 */
data class PoolReplication(
    val from: StoragePool,
    val to: StoragePool,
    val count: Int,
    val lba: Long = 0,
    val move: Boolean = false,
)

/** What one replication committed: the bytes copied, and whether the source was cleared. */
data class PoolReceipt(val request: PoolReplication, val bytes: Int, val moved: Boolean)

/**
 * CCEK element: a supervised worker over [requests] that answers each on [receipts].
 * The channels and the Job are the lifecycle: [drain] closes admission, finishes in flight,
 * joins the worker and the supervisor.
 */
class PoolReplicationElement(
    context: CoroutineContext,
    val requests: Channel<PoolReplication> = Channel(Channel.BUFFERED),
    capacity: Int = 16,
) : AbstractCoroutineContextElement(Key), KernelLifecycle {
    companion object Key : CoroutineContext.Key<PoolReplicationElement>

    override val id: KernelId = KernelId("pool-replication")
    val supervisor: CompletableJob = SupervisorJob(requireNotNull(context[Job]) { "Replication requires an owning Job" })
    val scope: CoroutineScope = CoroutineScope(context + supervisor)
    val receipts: Channel<PoolReceipt> = Channel(capacity)
    val worker: Job = scope.launch {
        for (request in requests) receipts.send(replicate(request))
    }

    /** Copy, then clear only for a move: a copy never touches the source. */
    suspend fun replicate(request: PoolReplication): PoolReceipt {
        require(request.count >= 0 && request.lba >= 0) { "negative range" }
        val source: Volume = request.from.members[0]
        val target: Volume = request.to.members[0]
        require(request.lba + request.count <= target.capacity) { "target pool ${request.to.name} cannot hold the range" }
        val bytes = source.read(request.lba, request.count)
        target.write(request.lba, bytes)
        target.sync()
        if (request.move) {
            source.write(request.lba, ByteArray(bytes.size))
            source.sync()
        }
        return PoolReceipt(request, bytes.size, request.move)
    }

    override suspend fun drain() {
        requests.close()
        worker.join()
        receipts.close()
        supervisor.complete()
        supervisor.join()
    }
}
