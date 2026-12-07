package borg.trikeshed.kernel

import borg.trikeshed.lib.j
import borg.trikeshed.userspace.volume.Volume
import kotlin.test.Test
import kotlin.test.assertEquals

class PoolLocationTest {
    class Member(override val capacity: Long = 100, override val blockSize: Int = 512) : Volume {
        override suspend fun read(lba: Long, count: Int): ByteArray = ByteArray(count * blockSize)
        override suspend fun write(lba: Long, data: ByteArray) {}
        override suspend fun sync() {}
    }

    @Test fun aLocatedMemberDelegatesAndCarriesItsRoot() {
        val located = LocatedVolume("/mnt/pool-a", Member())
        assertEquals(100L, located.capacity)
        assertEquals(512, located.blockSize)
        assertEquals("/mnt/pool-a", located.root)
    }

    @Test fun freeSpaceFollowsTheLocation() {
        val space = filesystemFreeSpace { root -> if (root == "/mnt/pool-a") 40L * 512 else 7L }
        assertEquals(40L * 512, space.freeBytes(LocatedVolume("/mnt/pool-a", Member())))
        assertEquals(7L, space.freeBytes(LocatedVolume("/mnt/pool-b", Member())))
    }

    @Test fun anUnlocatedMemberReportsItsCapacity() {
        val space = filesystemFreeSpace { 0L }
        assertEquals(100L * 512, space.freeBytes(Member()))
    }

    @Test fun aPoolPlansFromItsLocations() {
        val pool = StoragePool("relocatable", 2 j { LocatedVolume("/mnt/pool-a", Member(capacity = 1000)) })
        val reading = plan(pool, space = filesystemFreeSpace { 100L * 512 })
        assertEquals(2 * 100L * 512, reading.plan?.freeBytes)
    }
}
