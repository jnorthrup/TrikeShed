package borg.trikeshed.userspace.nio.file

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The JDK's UnixPath string algebra, on the one file system this tree has. */
class UnixPathTest {
    private val fs = DefaultFileSystem
    private fun p(s: String): Path = fs.getPath(s)

    @Test
    fun namesRootParentAndFile() {
        val path = p("/a/b/c")
        assertEquals(3, path.getNameCount())
        assertEquals("a", path.getName(0).toString())
        assertEquals("c", path.getFileName()!!.toString())
        assertEquals("/", path.getRoot()!!.toString())
        assertEquals("/a/b", path.getParent()!!.toString())
        assertEquals("b/c", path.subpath(1, 3).toString())
        assertTrue(path.isAbsolute())
        assertTrue(!p("a/b").isAbsolute())
        assertNull(p("a").getParent())
        assertEquals("/", p("/a").getParent()!!.toString())
        assertNull(p("/").getFileName())
        assertNull(p("a/b").getRoot())
    }

    @Test
    fun theEmptyPathHasOneEmptyName() {
        assertEquals("", p("").toString())
        assertEquals(1, p("").getNameCount())
        assertEquals("", p("").getName(0).toString())
        assertNull(p("").getParent())
    }

    @Test
    fun redundantSeparatorsCollapseAndATrailingOneGoes() {
        assertEquals("/a/b", p("//a//b/").toString())
        assertEquals("/", p("/").toString())
        assertEquals("a", p("a/").toString())
        assertEquals("a/b", fs.getPath("a", "b").toString())
    }

    @Test
    fun normalizeResolvesDots() {
        assertEquals("a/c", p("a/./b/../c").normalize().toString())
        assertEquals("/a", p("/../a").normalize().toString())
        assertEquals("../b", p("a/../../b").normalize().toString())
        assertEquals("/", p("/..").normalize().toString())
        assertEquals("", p("a/..").normalize().toString())
        assertEquals("a", p("a/.").normalize().toString())
    }

    @Test
    fun resolve() {
        assertEquals("/a/b", p("/a").resolve("b").toString())
        assertEquals("/b", p("/a").resolve("/b").toString())
        assertEquals("b", p("").resolve("b").toString())
        assertEquals("a", p("a").resolve("").toString())
        assertEquals("a/b/c", p("a").resolve("b", "c").toString())
        assertEquals("a/b/c/d", p("a").resolve(p("b/c"), p("d")).toString())
        assertEquals("/a/c", p("/a/b").resolveSibling("c").toString())
    }

    @Test
    fun relativize() {
        assertEquals("../c", p("/a/b").relativize(p("/a/c")).toString())
        assertEquals("c", p("/a/b").relativize(p("/a/b/c")).toString())
        assertEquals("../..", p("/a/b").relativize(p("/")).toString())
        assertEquals("", p("/a").relativize(p("/a")).toString())
        assertEquals("../b", p("a").relativize(p("b")).toString())
        assertFailsWith<IllegalArgumentException> { p("a").relativize(p("/a")) }
        assertEquals("../c/d", p("a/b").relativize(p("a/c/d")).toString())
    }

    @Test
    fun prefixesAndSuffixes() {
        assertTrue(p("/a/b").startsWith("/a"))
        assertTrue(p("/a/b").startsWith(p("/a/b")))
        assertTrue(!p("a/b").startsWith("/a"))
        assertTrue(p("/a/b").endsWith("b"))
        assertTrue(p("/a/b").endsWith("a/b"))
        assertTrue(p("/a/b").endsWith("/b"))
        assertTrue(!p("a/b").endsWith("/b"))
        assertTrue(p("/a/b").endsWith(p("b")))
    }

    @Test
    fun iteration() {
        assertEquals(listOf("a", "b"), p("/a/b").iterator().asSequence().map { it.toString() }.toList())
        assertEquals(listOf(""), p("").iterator().asSequence().map { it.toString() }.toList())
    }

    @Test
    fun equalityAndOrder() {
        assertEquals(p("/a/b"), p("/a/b"))
        assertEquals(p("/a/b").hashCode(), p("/a/b").hashCode())
        assertTrue(p("/a/b").compareTo(p("/a/c")) < 0)
        assertTrue(p("/").compareTo(p("/a")) < 0)
    }

    @Test
    fun absolutePathIsTheWorkingDirectoryPlusIt() {
        val absolute = p("a").toAbsolutePath()
        assertTrue(absolute.isAbsolute())
        assertEquals(p(borg.trikeshed.common.Files.cwd()).resolve("a"), absolute)
    }

    @Test
    fun uri() {
        assertEquals("file:///a/b%20c", p("/a/b c").toUri())
        assertTrue(p("a").toUri().startsWith("file:///"))
    }

    @Test
    fun matchers() {
        val glob = fs.getPathMatcher("glob:*.kt")
        assertTrue(glob.matches(p("a.kt")))
        assertTrue(!glob.matches(p("d/a.kt")))
        val deep = fs.getPathMatcher("glob:**/*.kt")
        assertTrue(deep.matches(p("d/a.kt")))
        val regex = fs.getPathMatcher("regex:.*\\.md")
        assertTrue(regex.matches(p("/x/y.md")))
        assertFailsWith<UnsupportedOperationException> { fs.getPathMatcher("xml:a") }
    }

    @Test
    fun theFileSystemAndItsProvider() {
        assertEquals("file", fs.provider().getScheme())
        assertEquals("/", fs.getSeparator())
        assertEquals(listOf("/"), fs.getRootDirectories().map { it.toString() })
        assertEquals(setOf("basic"), fs.supportedFileAttributeViews())
        assertEquals(fs, FileSystems.getDefault())
        assertEquals(fs.getPath("x"), Paths.get("x"))
        assertEquals(fs.getPath("x"), Path.of("x"))
        assertEquals(fs.getPath("x/y"), Paths.get("x", "y"))
        assertEquals(fs, FileSystems.getFileSystem("file:"))
        assertEquals(fs, fs.provider().getFileSystem("file:"))
        assertFailsWith<FileSystemNotFoundException> { FileSystems.getFileSystem("http:") }
        assertFailsWith<UnsupportedOperationException> { FileSystems.newFileSystem("/x", mapOf<String, Any>()) }
        assertFailsWith<UnsupportedOperationException> { fs.newWatchService() }
        assertFailsWith<UnsupportedOperationException> { fs.getUserPrincipalLookupService() }
    }
}
