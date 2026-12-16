package borg.trikeshed.jffs2

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The real image: a file made by mkfs.jffs2 (mtd-utils), scanned through a Volume. None exists on the host this was written on
 * (no mkfs.jffs2, no *.jffs2 file), so the test is skipped with that reason and nothing here has been run against a real medium: every
 * check of the real format is the hand-built hex of Jffs2NodeTest, Jffs2ScanTest and Jffs2ReadTest. Where the file is present it is read
 * in mkfs.jffs2's defaults, little-endian (the host's order on x86 and arm) and 64 KiB erase blocks (`-e`).
 */
class Jffs2RealImageTest {
    private val path = File(java.lang.System.getProperty("user.home"), ".hermes/profiles/src-trikeshed/cache/scratch/jffs2/test.jffs2")

    @Test
    fun theRealImageScansAndHoldsInodeNodes() {
        assumeTrue(path.isFile, "no real jffs2 image exists on this host: $path is absent, and mkfs.jffs2 (mtd-utils) is not installed to make one")
        val bytes = path.readBytes()
        assertTrue(bytes.size % 4096 == 0, "an image of ${bytes.size} bytes is not whole 4096-byte blocks")
        val nodes = runBlocking {
            val volume = InMemoryVolume(4096, bytes.size / 4096L)
            volume.write(0, ByteBuffer.wrap(bytes))
            volume.flash().scanMedium(LE, 65536)
        }
        println("real image ${path.name}: ${bytes.size} bytes, ${nodes.size} nodes: " + nodes.view.groupingBy { it.kind?.name ?: "0x${it.nodetype.toString(16)}" }.eachCount())
        assertTrue(nodes.size > 0, "no node found in ${bytes.size} bytes: the wrong byte order or erase block size for this image?")
        assertTrue(nodes.view.any { it.kind == Jffs2NodeType.JFFS2_NODETYPE_INODE }, "no inode node among ${nodes.size} nodes")
    }
}
