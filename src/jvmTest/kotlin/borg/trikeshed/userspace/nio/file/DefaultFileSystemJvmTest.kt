package borg.trikeshed.userspace.nio.file

import borg.trikeshed.userspace.nio.file.spi.DefaultFileSystemProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The path and the provider against the host file system, through the uring-emulated channel. */
class DefaultFileSystemJvmTest {
    @Test
    fun aHostFileIsReachableThroughAPath() {
        val hosts = Paths.get("/etc/hosts")
        assertTrue(Files.exists(hosts))
        assertTrue(Files.readAllLines(hosts).isNotEmpty())
        assertTrue(hosts.toRealPath().isAbsolute())
    }

    @Test
    fun roundTripThroughTheUringChannel() {
        val dir = borg.trikeshed.common.Files.createTempDir("path-test-")
        try {
            val file = Paths.get(dir).resolve("a.txt")
            Files.writeString(file, "one\ntwo\n")
            assertEquals(listOf("one", "two"), Files.readAllLines(file))
            val stream = DefaultFileSystemProvider.newDirectoryStream(
                Paths.get(dir),
                object : DirectoryStream.Filter<Path> {
                    override fun accept(p0: Path): Boolean = true
                },
            )
            try {
                assertTrue(stream.iterator().asSequence().any { it.getFileName()!!.toString() == "a.txt" })
            } finally {
                stream.close()
            }
            Files.delete(file)
            assertTrue(!Files.exists(file))
        } finally {
            borg.trikeshed.common.Files.deleteRecursively(dir)
        }
    }

    @Test
    fun directoryOperationsThroughTheFacade() {
        val dir = borg.trikeshed.common.Files.createTempDir("path-dir-")
        try {
            val sub = Paths.get(dir).resolve("x/y")
            Files.createDirectories(sub)
            assertTrue(Files.isDirectory(sub))
            val file = sub.resolve("b.txt")
            Files.writeString(file, "b")
            val copy = sub.resolve("c.txt")
            Files.copy(file, copy)
            assertTrue(Files.isRegularFile(copy))
            assertEquals(
                listOf("b.txt", "c.txt"),
                Files.list(sub).map { it.getFileName()!!.toString() }.sorted().toList(),
            )
            val globbed = Files.newDirectoryStream(sub, "*.txt")
            try {
                assertEquals(2, globbed.count())
            } finally {
                globbed.close()
            }
            val moved = sub.resolve("d.txt")
            Files.move(copy, moved)
            assertTrue(Files.exists(moved))
            assertTrue(!Files.exists(copy))
            Files.delete(moved)
            Files.delete(file)
            assertEquals(0, Files.list(sub).count())
        } finally {
            borg.trikeshed.common.Files.deleteRecursively(dir)
        }
    }
}
