package borg.trikeshed.userspace.nio.file

import borg.trikeshed.userspace.nio.file.attribute.UserPrincipalLookupService
import borg.trikeshed.userspace.nio.file.spi.DefaultFileSystemProvider
import borg.trikeshed.userspace.nio.file.spi.FileSystemProvider

/**
 * The one file system this tree has: the platform's, rooted at "/".
 *
 * Its paths are [UnixPath]; its provider is [DefaultFileSystemProvider], which answers through
 * the platform file object ([borg.trikeshed.common.Files]) and the uring channel. There is no
 * second file system to make, so the creating members of [FileSystems] refuse.
 */
public object DefaultFileSystem : FileSystem() {
    override fun provider(): FileSystemProvider = DefaultFileSystemProvider

    override fun close(): Unit = throw UnsupportedOperationException("the default file system cannot be closed")

    override fun isOpen(): Boolean = true

    override fun isReadOnly(): Boolean = false

    override fun getSeparator(): String = "/"

    override fun getRootDirectories(): Iterable<Path> = listOf(getPath("/"))

    override fun getFileStores(): Iterable<FileStore> = emptyList()

    override fun supportedFileAttributeViews(): Set<String> = setOf("basic")

    override fun getPath(p0: String, vararg p1: String): Path = unixPath(this, p0, p1)

    override fun getPathMatcher(p0: String): PathMatcher = pathMatcher(p0)

    override fun getUserPrincipalLookupService(): UserPrincipalLookupService =
        throw UnsupportedOperationException(
            "no principal service exists: users and groups are the platform's, with no lookup in this tree",
        )

    override fun newWatchService(): WatchService =
        throw UnsupportedOperationException("no watch service exists: nothing in this tree watches a directory")

    override fun toString(): String = "DefaultFileSystem[/]"
}

/**
 * A matcher of the two syntaxes the JDK requires, "glob:" and "regex:".
 *
 * The glob form is the JDK's subset: `*` and `?` stay inside one name, `**` crosses
 * separators, `[...]` is a character class (`!` negates), `{a,b}` an alternation, and `\`
 * escapes the next character.
 */
private fun pathMatcher(syntax: String): PathMatcher = when {
    syntax.startsWith("glob:") -> GlobMatcher(syntax.removePrefix("glob:"))
    syntax.startsWith("regex:") -> RegexMatcher(Regex(syntax.removePrefix("regex:")))
    else -> throw UnsupportedOperationException("syntax '$syntax' is not recognized (glob: or regex:)")
}

private class GlobMatcher(glob: String) : PathMatcher {
    private val regex = Regex(globToRegex(glob))
    override fun matches(p0: Path): Boolean = regex.matches(p0.toString())
}

private class RegexMatcher(private val regex: Regex) : PathMatcher {
    override fun matches(p0: Path): Boolean = regex.matches(p0.toString())
}

private fun globToRegex(glob: String): String {
    val sb = StringBuilder()
    var group = 0
    var i = 0
    while (i < glob.length) {
        val c = glob[i]
        when (c) {
            '\\' -> {
                i++
                if (i < glob.length) sb.append(Regex.escape(glob[i].toString()))
            }
            '*' -> if (i + 1 < glob.length && glob[i + 1] == '*') {
                sb.append(".*")
                i++
            } else sb.append("[^/]*")
            '?' -> sb.append("[^/]")
            '[' -> {
                var j = i + 1
                val cls = StringBuilder()
                if (j < glob.length && (glob[j] == '!' || glob[j] == '^')) {
                    cls.append('^')
                    j++
                }
                while (j < glob.length && glob[j] != ']') {
                    if (glob[j] == '\\') {
                        cls.append('\\')
                        j++
                    }
                    if (j < glob.length) cls.append(glob[j])
                    j++
                }
                if (j >= glob.length) sb.append("\\[") else {
                    sb.append('[').append(cls).append(']')
                    i = j
                }
            }
            '{' -> {
                sb.append('(')
                group++
            }
            '}' -> {
                sb.append(')')
                group--
            }
            ',' -> sb.append(if (group > 0) '|' else ',')
            else -> sb.append(Regex.escape(c.toString()))
        }
        i++
    }
    return sb.toString()
}
