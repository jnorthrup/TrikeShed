package borg.trikeshed.kernel

import borg.trikeshed.btrfs.BtrfsRaidVolume
import borg.trikeshed.btrfs.BtrfsVolumeLayout
import borg.trikeshed.lib.j
import borg.trikeshed.lib.s_
import borg.trikeshed.userspace.nio.InMemoryVolume
import borg.trikeshed.userspace.volume.Volume
import borg.trikeshed.userspace.volume.asByteVolume
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PoolReplicationTest {
    /** A block member backed by one byte image, so reads and writes are observable. */
    class Member(override val capacity: Long = 1000, override val blockSize: Int = 512) : Volume {
        val image = ByteArray((capacity * blockSize).toInt())
        override suspend fun read(lba: Long, count: Int): ByteArray {
            val at = (lba * blockSize).toInt()
            return image.copyOfRange(at, at + count * blockSize)
        }
        override suspend fun write(lba: Long, data: ByteArray) {
            data.copyInto(image, (lba * blockSize).toInt())
        }
        override suspend fun sync() {}
    }

    @Test fun copyLeavesTheSourceAndMoveClearsIt() = runTest {
        val source = Member().also { it.image.fill(7) }
        val target = Member()
        val from = StoragePool("from", 1 j { source })
        val to = StoragePool("to", 1 j { target })
        val element = PoolReplicationElement(coroutineContext)
        val copied = element.replicate(PoolReplication(from, to, count = 4))
        assertEquals(4 * 512, copied.bytes)
        assertFalse(copied.moved)
        assertEquals(7, target.image[0].toInt())
        assertEquals(7, source.image[0].toInt())
        val moved = element.replicate(PoolReplication(from, to, count = 4, move = true))
        assertTrue(moved.moved)
        assertEquals(0, source.image[0].toInt())
        assertEquals(0, source.image[4 * 512 - 1].toInt())
        assertEquals(7, source.image[4 * 512].toInt())
        element.drain()
    }

    @Test fun theWorkerAnswersEveryAdmittedRequest() = runTest {
        val from = StoragePool("from", 1 j { Member() })
        val to = StoragePool("to", 1 j { Member() })
        val element = PoolReplicationElement(coroutineContext)
        element.requests.trySend(PoolReplication(from, to, count = 2))
        runCurrent()
        val receipt = element.receipts.tryReceive().getOrNull()
        assertNotNull(receipt)
        assertEquals(2 * 512, receipt.bytes)
        element.drain()
    }

    @Test fun aTargetTooSmallIsRefusedBeforeAnyWrite() = runTest {
        val from = StoragePool("from", 1 j { Member(capacity = 1000) })
        val to = StoragePool("to", 1 j { Member(capacity = 2) })
        val element = PoolReplicationElement(coroutineContext)
        var refused = false
        try {
            element.replicate(PoolReplication(from, to, count = 3))
        } catch (expected: IllegalArgumentException) {
            refused = true
        }
        assertTrue(refused)
        element.drain()
    }

    @Test fun aRaid1VolumeMirrorsReplicatedBytes() = runTest {
        val a = InMemoryVolume(512, 1000)
        val b = InMemoryVolume(512, 1000)
        val raid = BtrfsRaidVolume.create(this, BtrfsVolumeLayout.RAID1, s_[a, b])
        try {
            val source = Member().also { it.image.fill(9) }
            val element = PoolReplicationElement(coroutineContext)
            val receipt = element.replicate(
                PoolReplication(StoragePool("from", 1 j { source }), StoragePool("raid", 1 j { raid.asByteVolume() }), count = 2))
            assertEquals(2 * 512, receipt.bytes)
            assertEquals(9, a.read(0, 1).get().toInt())
            assertEquals(9, b.read(0, 1).get().toInt())
            element.drain()
        } finally {
            raid.drain()
        }
    }
}
