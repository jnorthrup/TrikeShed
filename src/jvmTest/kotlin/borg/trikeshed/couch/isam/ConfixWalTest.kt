package borg.trikeshed.couch.isam

import borg.trikeshed.parse.confix.confixDoc
import borg.trikeshed.userspace.nio.file.spi.FileOperations
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * What `ConfixWal.append` does to its file. `FileOperations` has no append, and the NIO `Path.of` the method used to try first throws on every target
 * ("NIO common stub", gaps core's C80), so the log is replaced whole on each append: the replacement must be atomic (`write` truncates before it
 * writes, so a crash inside it left a log without its earlier frames), and the log is read once and kept (it was read in full on every append: 43 MB
 * read for 1,000 appends of a 86 KB log, 4.07 times more for each doubling). The frame format is pinned here too: nothing else checks it.
 */
class ConfixWalTest {
    @TempDir lateinit var directory: Path

    private val file get() = directory.resolve("confix.wal").toString()

    /** The real file operations, counting what the log costs and able to crash the way a truncating write does. */
    private class Recording(val inner: FileOperations) : FileOperations by inner {
        var reads = 0
        var truncatingWrites = 0
        var atomicWrites = 0
        var crashNext = false
        override fun readAllBytes(filename: String): ByteArray { reads++; return inner.readAllBytes(filename) }
        override fun write(filename: String, bytes: ByteArray) {
            truncatingWrites++
            if (crashNext) { inner.write(filename, ByteArray(0)); error("crash after the file was truncated") }
            inner.write(filename, bytes)
        }
        override fun writeAtomically(filename: String, bytes: ByteArray) {
            if (crashNext) error("crash before the rename: the destination was never touched")
            atomicWrites++
            inner.writeAtomically(filename, bytes)
        }
    }

    private fun frame(sequence: Long, id: String, rev: String, doc: String): ByteArray {
        val i = id.encodeToByteArray(); val r = rev.encodeToByteArray(); val d = doc.encodeToByteArray()
        return ByteBuffer.allocate(8 + 4 + i.size + 4 + r.size + 4 + d.size)
            .putLong(sequence).putInt(i.size).put(i).putInt(r.size).put(r).putInt(d.size).put(d).array()
    }

    @Test fun theLogIsTheFramesInOrderEachOfTheFormatReplayReads() {
        val wal = ConfixWal(file, JvmFileOperations())
        assertEquals(1L, wal.append("a", "1-x", confixDoc("""{"n":1}""")))
        assertEquals(2L, wal.append("b", "1-y", confixDoc("""{"n":22}""")))
        val expected = frame(0, "a", "1-x", """{"n":1}""") + frame(1, "b", "1-y", """{"n":22}""")
        assertContentEquals(expected, java.nio.file.Files.readAllBytes(directory.resolve("confix.wal")))
    }

    @Test fun aLogIsReadAtMostOnceHoweverManyFramesAreAppended() {
        val ops = Recording(JvmFileOperations())
        val wal = ConfixWal(file, ops)
        repeat(20) { wal.append("doc-$it", "1-r", confixDoc("""{"n":$it}""")) }
        assertEquals(0, ops.reads, "a log this writer started is never read: it holds what it wrote")
        val reopened = Recording(JvmFileOperations())
        val again = ConfixWal(file, reopened)
        repeat(5) { again.append("more-$it", "1-r", confixDoc("""{"n":$it}""")) }
        assertEquals(1, reopened.reads, "a log that already holds frames is read once, by the first append")
    }

    @Test fun aLogIsReplacedOnlyAtomically() {
        val ops = Recording(JvmFileOperations())
        val wal = ConfixWal(file, ops)
        repeat(6) { wal.append("doc-$it", "1-r", confixDoc("""{"n":$it}""")) }
        assertEquals(0, ops.truncatingWrites, "a write that truncates before it writes loses the earlier frames when it is cut short")
        assertEquals(6, ops.atomicWrites)
    }

    @Test fun aCrashInsideAnAppendLeavesTheLogItHad() {
        val ops = Recording(JvmFileOperations())
        val wal = ConfixWal(file, ops)
        wal.append("a", "1-x", confixDoc("""{"n":1}"""))
        wal.append("b", "1-y", confixDoc("""{"n":2}"""))
        val before = java.nio.file.Files.readAllBytes(directory.resolve("confix.wal"))
        ops.crashNext = true
        assertFailsWith<IllegalStateException> { wal.append("c", "1-z", confixDoc("""{"n":3}""")) }
        assertContentEquals(before, java.nio.file.Files.readAllBytes(directory.resolve("confix.wal")), "the two frames written before the crash are still there")
        ops.crashNext = false
        assertEquals(3L, wal.append("c", "1-z", confixDoc("""{"n":3}""")), "the frame that did not land is appended again under the next number")
        assertContentEquals(before + frame(2, "c", "1-z", """{"n":3}"""), java.nio.file.Files.readAllBytes(directory.resolve("confix.wal")))
    }
}
