package borg.trikeshed.kernel

import borg.trikeshed.btrfs.BtrfsVolumeLayout
import borg.trikeshed.context.StreamHandle
import borg.trikeshed.context.StreamTransport
import borg.trikeshed.lib.j
import borg.trikeshed.sctp.SctpElement
import borg.trikeshed.userspace.volume.Volume
import borg.trikeshed.util.oroboros.NgSctpGateway
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoragePoolTest {
    class Member(override val capacity: Long, override val blockSize: Int = 512) : Volume {
        override suspend fun read(lba: Long, count: Int): ByteArray = ByteArray(count * blockSize)
        override suspend fun write(lba: Long, data: ByteArray) {}
        override suspend fun sync() {}
    }

    fun pool(members: Int, capacity: Long = 1000, staging: Boolean = false, sharing: Boolean = false) =
        StoragePool("pool-$members-$staging-$sharing", members j { Member(capacity) }, staging, sharing)

    /** The send side of every stream opened, kept so the test can read what was sent. */
    class RecordingTransport : StreamTransport {
        companion object Key : CoroutineContext.Key<RecordingTransport>
        val streams = mutableListOf<Channel<ByteArray>>()
        override val key: CoroutineContext.Key<*> get() = Key
        override val activeStreams: Int get() = streams.size
        override suspend fun openStream(): StreamHandle {
            val out = Channel<ByteArray>(Channel.BUFFERED)
            streams += out
            return StreamHandle(streams.size, out, Channel(Channel.BUFFERED))
        }
    }

    @Test fun oneMemberPlansSingle() {
        val reading = plan(pool(1))
        assertEquals(BtrfsVolumeLayout.SINGLE, reading.plan?.layout)
        assertEquals(1000L * 512, reading.plan?.capacityBytes)
    }

    @Test fun redundancyIsChosenOnlyWhenSpacePermits() {
        assertEquals(BtrfsVolumeLayout.RAID1, plan(pool(2)).plan?.layout)
        // One byte over the mirror's capacity: RAID0 holds twice as much.
        assertEquals(BtrfsVolumeLayout.RAID0, plan(pool(2), 1000L * 512 + 1).plan?.layout)
        assertNull(plan(pool(1), 1000L * 512 + 1).plan)
    }

    @Test fun parityNeedsItsMembers() {
        assertFalse(admits(BtrfsVolumeLayout.RAID6, 2))
        assertTrue(admits(BtrfsVolumeLayout.RAID5, 3))
        assertFalse(admits(BtrfsVolumeLayout.RAID10, 3))
        assertTrue(admits(BtrfsVolumeLayout.RAID10, 4))
        // Three members: a mirror first, RAID5 once the mirror's one-lane capacity is exceeded.
        assertEquals(BtrfsVolumeLayout.RAID1, plan(pool(3)).plan?.layout)
        assertEquals(BtrfsVolumeLayout.RAID5, plan(pool(3), 1000L * 512 + 1).plan?.layout)
    }

    @Test fun freeSpaceSumsTheOraclePerMember() {
        val reading = plan(pool(2), 0, FreeSpace { member -> 100L * member.blockSize })
        assertEquals(2 * 100L * 512, reading.plan?.freeBytes)
    }

    @Test fun theMonitorReadsAndSharesOncePerChange() = runTest {
        val transport = RecordingTransport()
        val element = StoragePoolElement(coroutineContext, 1 j { pool(2, sharing = true) }, transport = transport)
        runCurrent()
        assertEquals(1, transport.streams.size)
        val text = transport.streams[0].tryReceive().getOrNull()?.decodeToString()
        assertTrue(text != null && text.contains("layout RAID1"), text ?: "nothing sent")
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(1, transport.streams.size)
        element.drain()
    }

    @Test fun aStagingPoolThatDoesNotShareSendsNothing() = runTest {
        val transport = RecordingTransport()
        val element = StoragePoolElement(coroutineContext, 1 j { pool(1, staging = true) }, transport = transport)
        runCurrent()
        assertEquals(0, transport.streams.size)
        element.drain()
    }

    @Test fun aSharingPoolStagesItsManifestOverNgSctp() = runTest {
        val sctp = SctpElement()
        val element = StoragePoolElement(coroutineContext, 1 j { pool(2, sharing = true) }, transport = NgSctpGateway(sctp).transport)
        runCurrent()
        assertEquals(1, sctp.streams.size)
        element.drain()
    }
}
