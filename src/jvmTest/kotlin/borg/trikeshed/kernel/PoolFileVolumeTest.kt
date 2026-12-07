package borg.trikeshed.kernel

import borg.trikeshed.btrfs.BtrfsVolumeLayout
import borg.trikeshed.lib.j
import borg.trikeshed.userspace.volume.JvmFileVolume
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** A pool whose members are files: the storage a Mac clone can occupy on Windows. */
class PoolFileVolumeTest {
    @Test fun aFileMemberReadsBackWhatItWrote() = runBlocking {
        val file = File.createTempFile("trikeshed-pool", ".bin").also { it.deleteOnExit() }
        val volume = JvmFileVolume(file.path, blockSize = 512)
        try {
            volume.reserve(16)
            assertEquals(16, volume.capacity.toInt())
            volume.write(0, ByteArray(4 * 512) { 7 })
            volume.sync()
            assertEquals(16, volume.capacity.toInt())
            val back = volume.read(1, 2)
            assertEquals(2 * 512, back.size)
            assertEquals(7, back[0].toInt())
            volume.write(4, ByteArray(512) { 9 })
            assertEquals(9, volume.read(4, 1)[0].toInt())
        } finally {
            volume.close()
            file.delete()
        }
    }

    @Test fun aPoolPlansOverFileMembers() = runBlocking {
        val files = (0 until 2).map { File.createTempFile("trikeshed-pool", ".bin").also { f -> f.deleteOnExit() } }
        val members = files.map { JvmFileVolume(it.path, blockSize = 512) }
        try {
            members.forEach { it.write(0, ByteArray(1000 * 512)) }
            val pool = StoragePool("windows", 2 j { i: Int -> LocatedVolume(files[i].parent, members[i]) })
            val reading = plan(pool, space = filesystemFreeSpace { root -> File(root).usableSpace })
            assertEquals(BtrfsVolumeLayout.RAID1, reading.plan?.layout)
            assertEquals(2 * 1000L * 512, reading.plan?.freeBytes)
        } finally {
            members.forEach { it.close() }
            files.forEach { it.delete() }
        }
    }
}
