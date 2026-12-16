package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The real image: a file made by mkfs.ubifs (mtd-utils), read through a Volume. None exists on the host this was written on (no mkfs.ubifs, no
 * *.ubifs or *.ubi file under the home directory), so the test is skipped with that reason and nothing here has been run against a real volume: every check of
 * the real format is the hand-built bytes of UbifsFixture.kt. Where the file is present it is read as the LEBs of one UBI volume end to end (an assumption about mkfs.ubifs's output that is not checked: its source is not in this tree), the LEB size taken
 * from the superblock node's own leb_size field (offset 36 of LEB 0), and must open, hold the root directory inode (UBIFS_ROOT_INO, 1) and a log that replays to a head.
 */
class UbifsRealImageTest {
    val path = File(java.lang.System.getProperty("user.home"), ".hermes/profiles/src-trikeshed/cache/scratch/ubifs/test.ubifs")

    @Test
    fun theRealImageOpensAndHoldsItsRootInode() {
        assumeTrue(path.isFile, "no real UBIFS image exists on this host: $path is absent, and mkfs.ubifs (mtd-utils) is not installed to make one")
        val bytes = path.readBytes()
        val lebSize = bytes.toSeries().le32int(36)
        assertTrue(lebSize > 0 && bytes.size % lebSize == 0, "an image of ${bytes.size} bytes is not whole LEBs of the $lebSize its superblock names")
        val image = runBlocking {
            val volume = InMemoryVolume(512, bytes.size / 512L)
            volume.write(0, ByteBuffer.wrap(bytes))
            UbifsImage.open(volume, lebSize)
        }
        println("real image ${path.name}: ${bytes.size} bytes, ${image.sb.lebCnt} LEBs of $lebSize, index root LEB ${image.master.rootLnum}:${image.master.rootOffs}, cmt_no ${image.master.cmtNo}")
        val root = assertNotNull(runBlocking { image.inode(1) }, "no inode node of the root directory (inode 1) in the index")
        println("root inode: mode 0x${root.mode.toString(16)}, nlink ${root.nlink}")
        val journal = runBlocking { image.journal() }
        println("journal: ${journal.refs.size} bud reference(s), log head LEB ${journal.headLnum}:${journal.headOffs}")
    }
}
