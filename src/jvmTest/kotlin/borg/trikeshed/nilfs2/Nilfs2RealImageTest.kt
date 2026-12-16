package borg.trikeshed.nilfs2

import borg.trikeshed.btrfs.BtrfsUringFileVolume
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.UringChannels
import borg.trikeshed.userspace.nio.spi.currentNioCapabilityReport
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An image made by mkfs.nilfs2, read through BtrfsUringFileVolume (the existing file-backed userspace.nio.Volume over the uring
 * channel, read-only). No mkfs.nilfs2 exists on this host, so no real image does either: the test is skipped with that reason and
 * the same chain is exercised on the hand-built image of Nilfs2ImageTest. The root inode's checks are nilfs_get_root_dentry's
 * ("corrupt root inode" unless it is a directory with blocks and a size).
 */
class Nilfs2RealImageTest {
    private val path = File(java.lang.System.getProperty("user.home"), ".hermes/profiles/src-trikeshed/cache/scratch/nilfs2/test.nilfs2")

    @Test
    fun theSuperBlockTheLogAndTheRootDirectoryOfARealImageRead() {
        assumeTrue(path.isFile, "no real nilfs2 image: $path is absent, and this host has no mkfs.nilfs2 to make one")
        runBlocking {
            coroutineScope {
                val channel = UringChannels.open(this, 8)
                var volume: BtrfsUringFileVolume? = null
                try {
                    volume = BtrfsUringFileVolume.open(channel, path.path, 4096, path.length() / 4096, create = false, resize = false,
                        backendReport = currentNioCapabilityReport(), readOnly = true)
                    val image = NilfsImage.open(volume)
                    assertEquals(NILFS_SUPER_MAGIC, image.sb.magic)
                    val root = image.inode(NILFS_ROOT_INO)
                    assertEquals(0x4000, root.mode and 0xf000, "the root is a directory")
                    assertTrue(root.blocks > 0 && root.size > 0)
                    assertTrue(image.fileBlocks(NILFS_ROOT_INO).size > 0)
                } finally {
                    try { volume?.drain() } finally { channel.drain() }
                }
            }
        }
    }
}
