@file:Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING", "RedundantVisibilityModifier", "unused")

package borg.trikeshed.userspace.nio.file

// Generated from Amazon Corretto JDK 25 java.base NIO public/protected API via javap.
// Declarations intentionally mirror JDK taxonomy and contain no implementations.
public class Paths {
    companion object {
        fun `get`(p0: String, vararg p1: String): borg.trikeshed.userspace.nio.file.Path =
            DefaultFileSystem.getPath(p0, *p1)
        fun `get`(p0: String): borg.trikeshed.userspace.nio.file.Path = DefaultFileSystem.getPath(p0)
    }
}
