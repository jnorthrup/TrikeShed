package borg.trikeshed.kernel

import borg.trikeshed.btrfs.BtrfsRaidGeometry
import borg.trikeshed.btrfs.BtrfsVolumeLayout
import borg.trikeshed.context.StreamTransport
import borg.trikeshed.lib.Series
import borg.trikeshed.lib.get
import borg.trikeshed.lib.j
import borg.trikeshed.lib.s_
import borg.trikeshed.lib.size
import borg.trikeshed.lib.view
import borg.trikeshed.userspace.volume.Volume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Free bytes of a member volume right now. A bare [Volume] knows only its capacity, so a platform supplies the live number. */
fun interface FreeSpace {
    fun freeBytes(member: Volume): Long

    companion object {
        /** The only fact a bare volume carries: none of its capacity is in use. */
        val capacity: FreeSpace = FreeSpace { it.capacity * it.blockSize }
    }
}

/** One pool of members and its role in the datalake. */
data class StoragePool(
    val name: String,
    val members: Series<Volume>,
    /** Receives staged writes other pools read. */
    val staging: Boolean = false,
    /** Its state may be seeded to satellite nodes over the SCTP transport. */
    val sharing: Boolean = false,
)

/** The layout a pool runs at the space it has: the most fault-tolerant one that holds the required bytes. */
data class PoolPlan(
    val layout: BtrfsVolumeLayout,
    val geometry: BtrfsRaidGeometry,
    val freeBytes: Long,
    val capacityBytes: Long,
)

/** One pool as read now; [plan] is null when no admitted layout holds the required bytes. */
data class PoolReading(val pool: StoragePool, val plan: PoolPlan?)

/**
 * Layout preference, most fault-tolerant first, capacity last: RAID1 tolerates every member but one,
 * RAID6 two, RAID5 and RAID10 one, the rest none. A layout is only a candidate while it holds the requirement.
 */
val poolLayouts: Series<BtrfsVolumeLayout> = s_[
    BtrfsVolumeLayout.RAID1, BtrfsVolumeLayout.RAID6, BtrfsVolumeLayout.RAID5,
    BtrfsVolumeLayout.RAID10, BtrfsVolumeLayout.RAID0, BtrfsVolumeLayout.SINGLE, BtrfsVolumeLayout.SPAN,
]

/** Whether [layout] can be formed from [members] members: the geometry's own admission, read without building. */
fun admits(layout: BtrfsVolumeLayout, members: Int): Boolean = when (layout) {
    BtrfsVolumeLayout.SINGLE, BtrfsVolumeLayout.DUP -> members == 1
    BtrfsVolumeLayout.RAID0, BtrfsVolumeLayout.RAID1 -> members >= 2
    BtrfsVolumeLayout.RAID5 -> members in 2..256
    BtrfsVolumeLayout.RAID10 -> members >= 4 && members % 2 == 0
    BtrfsVolumeLayout.RAID6 -> members in 3..257
    BtrfsVolumeLayout.SPAN -> members >= 1
}

/** The live reading of [pool]: free bytes from [space], and the first admitted layout in [poolLayouts] that holds [requiredBytes]. */
fun plan(pool: StoragePool, requiredBytes: Long = 0, space: FreeSpace = FreeSpace.capacity): PoolReading {
    val members = pool.members.size
    if (members == 0) return PoolReading(pool, null)
    val blockSize = pool.members[0].blockSize
    require((0 until members).all { pool.members[it].blockSize == blockSize }) { "Pool ${pool.name} mixes block sizes" }
    val free = (0 until members).fold(0L) { sum, i ->
        val member = pool.members[i]
        sum + space.freeBytes(member).coerceIn(0L, member.capacity * member.blockSize)
    }
    val capacities: Series<Long> = members j { i: Int -> pool.members[i].capacity }
    val requiredBlocks = if (requiredBytes <= 0) 0 else (requiredBytes + blockSize - 1) / blockSize
    val chosen = poolLayouts.view.firstNotNullOfOrNull { layout ->
        if (!admits(layout, members)) null
        else runCatching { BtrfsRaidGeometry(layout, capacities) }.getOrNull()?.takeIf { it.capacity >= requiredBlocks }
    }
    return PoolReading(pool, chosen?.let { PoolPlan(it.layout, it, free, it.capacity * blockSize) })
}

/**
 * CCEK element: a supervised monitor over [pools]. Each tick reads every pool; a sharing pool whose plan
 * changed opens one stream on [transport] and sends its manifest. The Job and the channels are the
 * lifecycle: [drain] cancels the monitor, completes the supervisor and joins it.
 */
class StoragePoolElement(
    context: CoroutineContext,
    val pools: Series<StoragePool>,
    val space: FreeSpace = FreeSpace.capacity,
    val requiredBytes: Long = 0,
    val pollMillis: Long = 1_000,
    val transport: StreamTransport? = null,
) : AbstractCoroutineContextElement(Key), KernelLifecycle {
    companion object Key : CoroutineContext.Key<StoragePoolElement>

    override val id: KernelId = KernelId("storage-pool")
    val supervisor: CompletableJob = SupervisorJob(requireNotNull(context[Job]) { "StoragePool requires an owning Job" })
    val scope: CoroutineScope = CoroutineScope(context + supervisor)
    val latest: MutableStateFlow<Series<PoolReading>> = MutableStateFlow(readings())
    /** The last reading of every pool, in pool order. */
    val readings: StateFlow<Series<PoolReading>> = latest.asStateFlow()
    /** The last plan sent per sharing pool, so a tick sends only a change. */
    val shared: MutableMap<String, PoolPlan?> = mutableMapOf()
    val monitor: Job = scope.launch {
        while (isActive) {
            val next = readings()
            latest.value = next
            next.view.forEach { share(it) }
            delay(pollMillis)
        }
    }

    fun readings(): Series<PoolReading> = pools.size j { i -> plan(pools[i], requiredBytes, space) }

    /** One stream per changed plan of a sharing pool; the manifest is its only message. */
    suspend fun share(reading: PoolReading) {
        val transport = transport ?: return
        if (!reading.pool.sharing || samePlan(shared[reading.pool.name], reading.plan)) return
        shared[reading.pool.name] = reading.plan
        val stream = transport.openStream()
        stream.send.send(manifest(reading))
        stream.send.close()
    }

    override suspend fun drain() {
        monitor.cancelAndJoin()
        supervisor.complete()
        supervisor.join()
    }
}

/** Plans compare by what they promise, layout and bytes: [plan] rebuilds the geometry instance on every read. */
fun samePlan(a: PoolPlan?, b: PoolPlan?): Boolean =
    a?.layout == b?.layout && a?.capacityBytes == b?.capacityBytes && a?.freeBytes == b?.freeBytes

/** The text a sharing pool publishes: its role and its plan in plain lines. */
fun manifest(reading: PoolReading): ByteArray = buildString {
    append("pool ").append(reading.pool.name).append('\n')
    append("role ").append(if (reading.pool.staging) "staging" else "live").append('\n')
    append("members ").append(reading.pool.members.size).append('\n')
    append("layout ").append(reading.plan?.layout ?: "-").append('\n')
    append("free ").append(reading.plan?.freeBytes ?: 0).append('\n')
    append("capacity ").append(reading.plan?.capacityBytes ?: 0).append('\n')
}.encodeToByteArray()
