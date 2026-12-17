package borg.trikeshed.userspace.nio.file

import borg.trikeshed.common.Files as PlatformFiles

/**
 * A path of [DefaultFileSystem]: the text with "/" separators, redundant ones and a trailing
 * one dropped (the root keeps it), parsed into its names on demand.
 *
 * The shape and the semantics are the JDK's UnixPath - the string algebra (names, normalize,
 * resolve, relativize) is answered here with no disk access; an operation that must reach the
 * platform goes through [borg.trikeshed.common.Files] (the platform file object) or the
 * channel. The JDK's null returns (a relative path's root, a root's file name) are null here
 * too; the interface says `Path?` for them.
 */
public class UnixPath internal constructor(
    private val fileSystem: FileSystem,
    path: String,
) : Path {
    private val text: String = normalized(path)

    /**
     * The JDK's names: "/" has none, and the empty path has one, the empty name, so a
     * path's name count is its own.
     */
    private val names: List<String> =
        if (text.isEmpty()) listOf("") else text.split('/').filter { it.isNotEmpty() }

    override fun getFileSystem(): FileSystem = fileSystem

    override fun isAbsolute(): Boolean = text.startsWith("/")

    override fun getRoot(): Path? = if (isAbsolute()) fileSystem.getPath("/") else null

    override fun getFileName(): Path? = if (names.isEmpty()) null else fileSystem.getPath(names.last())

    override fun getParent(): Path? {
        if (names.isEmpty()) return null
        if (names.size == 1) return if (isAbsolute()) fileSystem.getPath("/") else null
        val parent = names.dropLast(1).joinToString("/")
        return fileSystem.getPath(if (isAbsolute()) "/$parent" else parent)
    }

    override fun getNameCount(): Int = names.size

    override fun getName(p0: Int): Path = fileSystem.getPath(names[p0])

    override fun subpath(p0: Int, p1: Int): Path {
        require(0 <= p0 && p0 <= p1 && p1 <= names.size) {
            "begin $p0, end $p1, name count ${names.size}"
        }
        if (p0 == p1) return fileSystem.getPath("")
        return fileSystem.getPath(names.subList(p0, p1).joinToString("/"))
    }

    override fun startsWith(p0: Path): Boolean {
        if (p0 == this) return true
        if (p0.isAbsolute() != isAbsolute()) return false
        val other = namesIn(p0)
        return other.size <= names.size && names.subList(0, other.size) == other
    }

    override fun startsWith(p0: String): Boolean = startsWith(fileSystem.getPath(p0))

    override fun endsWith(p0: Path): Boolean {
        if (p0 == this) return true
        if (p0.isAbsolute() && !isAbsolute()) return false
        val other = namesIn(p0)
        if (other.isEmpty()) return names.isEmpty()
        return other.size <= names.size &&
            names.subList(names.size - other.size, names.size) == other
    }

    override fun endsWith(p0: String): Boolean = endsWith(fileSystem.getPath(p0))

    override fun normalize(): Path {
        val out = ArrayList<String>()
        for (name in names) {
            when (name) {
                "." -> {}
                ".." -> if (out.isNotEmpty() && out.last() != "..") out.removeAt(out.size - 1)
                    else if (!isAbsolute()) out.add("..")
                else -> out.add(name)
            }
        }
        if (out.isEmpty()) return fileSystem.getPath(if (isAbsolute()) "/" else "")
        val body = out.joinToString("/")
        return fileSystem.getPath(if (isAbsolute()) "/$body" else body)
    }

    override fun resolve(p0: Path): Path {
        if (p0.isAbsolute()) return p0
        val other = p0.toString()
        if (other.isEmpty()) return this
        if (text.isEmpty()) return p0
        return fileSystem.getPath("$text/$other")
    }

    override fun resolve(p0: String): Path = resolve(fileSystem.getPath(p0))

    override fun resolve(p0: Path, vararg p1: Path): Path = p1.fold(resolve(p0)) { path, next -> path.resolve(next) }

    override fun resolve(p0: String, vararg p1: String): Path =
        p1.fold(resolve(p0)) { path, next -> path.resolve(next) }

    override fun resolveSibling(p0: Path): Path = getParent()?.resolve(p0) ?: p0

    override fun resolveSibling(p0: String): Path = resolveSibling(fileSystem.getPath(p0))

    override fun relativize(p0: Path): Path {
        if (p0 == this) return fileSystem.getPath("")
        require(p0.isAbsolute() == isAbsolute()) { "'other' is different type of Path" }
        require(getRoot()?.toString() == p0.getRoot()?.toString()) { "'other' has different root" }
        val mine = names
        val other = namesIn(p0)
        var common = 0
        while (common < mine.size && common < other.size && mine[common] == other[common]) common++
        val out = ArrayList<String>()
        for (i in common until mine.size) out.add("..")
        for (i in common until other.size) out.add(other[i])
        return fileSystem.getPath(out.joinToString("/"))
    }

    override fun toUri(): String = "file://" + uriEncoded(toAbsolutePath().toString())

    override fun toAbsolutePath(): Path {
        if (isAbsolute()) return this
        return fileSystem.getPath(PlatformFiles.cwd()).resolve(this)
    }

    override fun toRealPath(vararg p0: LinkOption): Path {
        val real = toAbsolutePath().normalize()
        if (!PlatformFiles.exists(real.toString())) throw NoSuchFileException(toString())
        return real
    }

    override fun toFile(): Any = text

    override fun register(
        p0: WatchService,
        p1: Array<WatchEvent.Kind<*>>,
        vararg p2: WatchEvent.Modifier,
    ): WatchKey = throw UnsupportedOperationException("no watch service exists: nothing in this tree watches a directory")

    override fun register(p0: WatchService, vararg p1: WatchEvent.Kind<*>): WatchKey =
        throw UnsupportedOperationException("no watch service exists: nothing in this tree watches a directory")

    override fun iterator(): kotlin.collections.Iterator<Path> = names.map { fileSystem.getPath(it) }.iterator()

    override fun compareTo(other: Path): Int {
        if (other.getFileSystem() !== fileSystem) throw ClassCastException("$other is not on $fileSystem")
        return text.compareTo(other.toString())
    }

    override fun equals(other: Any?): Boolean =
        other is UnixPath && other.fileSystem === fileSystem && other.text == text

    override fun hashCode(): Int = text.hashCode() xor fileSystem.hashCode()

    override fun toString(): String = text
}

/** [first] and [more] joined with "/", as the JDK's `getPath` does; the constructor normalizes. */
internal fun unixPath(fileSystem: FileSystem, first: String, more: Array<out String>): Path {
    if (more.isEmpty()) return UnixPath(fileSystem, first)
    val sb = StringBuilder(first)
    for (part in more) {
        if (sb.isNotEmpty() && sb[sb.length - 1] != '/') sb.append('/')
        sb.append(part)
    }
    return UnixPath(fileSystem, sb.toString())
}

/** The names of any path, by the same rule [UnixPath] parses its own text with. */
private fun namesIn(path: Path): List<String> {
    if (path is UnixPath) return path.nameList()
    val text = path.toString()
    return if (text.isEmpty()) listOf("") else text.split('/').filter { it.isNotEmpty() }
}

/** The JDK's normalizeAndCheck: redundant separators collapsed, a trailing one dropped but the root's. */
private fun normalized(path: String): String {
    require('\u0000' !in path) { "Nul character not allowed" }
    val sb = StringBuilder(path.length)
    var slash = false
    for (c in path) {
        if (c == '/') {
            if (!slash) sb.append('/')
            slash = true
        } else {
            sb.append(c)
            slash = false
        }
    }
    val out = sb.toString()
    return if (out.length > 1 && out.endsWith('/')) out.dropLast(1) else out
}

private const val HEX = "0123456789ABCDEF"

/** The URI path form the JDK's UnixPath writes: everything but the unreserved set percent-encoded. */
private fun uriEncoded(path: String): String {
    val bytes = path.encodeToByteArray()
    val sb = StringBuilder(bytes.size)
    for (b in bytes) {
        val i = b.toInt() and 0xFF
        val c = i.toChar()
        if (i < 128 && (c.isLetterOrDigit() || c in "-._~/")) sb.append(c)
        else {
            sb.append('%')
            sb.append(HEX[i shr 4])
            sb.append(HEX[i and 0xF])
        }
    }
    return sb.toString()
}

/** The names as a list, for [namesIn] without re-parsing the text. */
private fun UnixPath.nameList(): List<String> = toString().let { text ->
    if (text.isEmpty()) listOf("") else text.split('/').filter { it.isNotEmpty() }
}
