package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.Volume
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A read-only Volume over a file: the JVM's binding for the test; the reads are the Volume's blocks. */
private class FileVolume(private val file: RandomAccessFile, override val blockSize: Int) : Volume {
    override val capacity: Long = file.length() / blockSize

    override suspend fun read(lba: Long, count: Int): ByteBuffer {
        val bytes = ByteArray(count * blockSize)
        file.seek(lba * blockSize)
        file.readFully(bytes)
        return ByteBuffer.wrap(bytes)
    }

    override suspend fun write(lba: Long, data: ByteBuffer) = throw UnsupportedOperationException("read-only")

    override suspend fun sync() = Unit
}

/**
 * The whole real image, mkfs.reiser4's 32 MiB test.reiser4 in the profile scratch, through a file-backed Volume.
 * Skipped with a reason when the file is absent; the same checks run on the hex-cut blocks in Reiser4ImageTest.
 */
class Reiser4RealImageTest {
    private val path = File(java.lang.System.getProperty("user.home"), ".hermes/profiles/src-trikeshed/cache/scratch/reiser4/test.reiser4")

    private fun <T> onImage(body: suspend (Reiser4Image) -> T): T {
        assumeTrue(path.isFile, "the real reiser4 image is absent: $path")
        return RandomAccessFile(path, "r").use { runBlocking { body(Reiser4Image.open(FileVolume(it, 4096))) } }
    }

    private fun key(locality: Long, type: Reiser4ItemType, objectId: Long) = Reiser4Key.of(locality, type, objectId, 0, large = true)

    @Test
    fun theSuperblocksOfTheRealFileRead() = onImage { image ->
        println("master: block size ${image.blockSize}, format40: blocks ${image.format.blockCount}, root ${image.format.rootBlock}, height ${image.format.treeHeight}, version ${image.format.version}, large keys ${image.format.largeKeys}")
        assertEquals(8192L, image.format.blockCount)
        assertEquals(23L, image.format.rootBlock)
        assertEquals(2, image.format.treeHeight)
        assertEquals(2L, image.format.version)
        assertTrue(image.format.largeKeys)
    }

    @Test
    fun theWalkAndTheLookupsOnTheRealFile() = onImage { image ->
        val walk = image.leftmostLeaf()
        println("walk: ${walk.path.joinToString(" / ")}; leaf range ${walk.range!!.a} .. ${walk.range!!.b}")
        assertEquals(listOf(23L, 24L), walk.path.map { it.block })
        val found = image.lookup(key(41, Reiser4ItemType.STAT_DATA, 42))
        println("lookup (41:1:42:0): ${found.path.joinToString(" / ")}; found ${found.found}")
        assertTrue(found.found)
        val none = image.lookup(key(0xFFFF, Reiser4ItemType.BODY, 1))
        println("lookup (65535:4:1:0): ${none.path.joinToString(" / ")}; found ${none.found}; leaf range ${none.range!!.a} .. ${none.range!!.b}")
        assertTrue(!none.found)
        assertEquals(2, none.position)
    }
}
