package borg.trikeshed.platform

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the build hands the test JVM: a class path is jars and directories, which a test that passes it to a child process relies on. */
class JvmTestClasspathTest {
    @Test
    fun everyEntryIsAnExistingJarOrDirectory() {
        val entries = System.getProperty("java.class.path").split(File.pathSeparator).filter { it.isNotEmpty() }
        val other = entries.map(::File).filterNot { it.isDirectory || (it.isFile && it.name.endsWith(".jar")) }
        assertEquals(emptyList(), other.map { it.name }, "of ${entries.size} entries")
    }
}
