package borg.trikeshed.f2fs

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
 * The real image: one made by mkfs.f2fs, through BtrfsUringFileVolume (the existing file-backed userspace.nio.Volume, read-only,
 * over the uring channel). mkfs.f2fs is a Linux tool and none runs on this host, so the image does not exist here and the test
 * is skipped with that reason. It is the oracle tier: the hand-built records of F2fsFixture prove the code reads what was read in
 * the C, and only an image made by the C's own tool can say the C was read right. When the file appears at [path] this runs.
 */
class F2fsRealImageTest {
    private val path = File(java.lang.System.getProperty("user.home"), ".hermes/profiles/src-trikeshed/cache/scratch/f2fs/test.f2fs")

    @Test
    fun theRealImagesRootInodeIsADirectoryWithItsNodeBlocks() {
        assumeTrue(path.isFile, "no real f2fs image exists on this host: mkfs.f2fs is a Linux tool and none was made; expected $path")
        runBlocking {
            coroutineScope {
                val channel = UringChannels.open(this, 8)
                var volume: BtrfsUringFileVolume? = null
                try {
                    volume = BtrfsUringFileVolume.open(channel, path.path, 4096, path.length() / 4096, create = false, resize = false,
                        backendReport = currentNioCapabilityReport(), readOnly = true)
                    val image = F2fsImage.open(volume)
                    val root = image.inode(image.sb.rootIno)
                    println("real f2fs image: ${image.sb.segmentCount} segments, checkpoint ${image.checkpoint.version}, root mode 0x${root.mode.toString(16)}, ${image.nodeBlocks(image.sb.rootIno).size} root node blocks")
                    assertEquals(0x4000, root.mode and 0xf000)
                    assertTrue(image.nodeBlocks(image.sb.rootIno).size >= 1)
                } finally {
                    try { volume?.drain() } finally { channel.drain() }
                }
            }
        }
    }
}
