package borg.trikeshed.userspace.nio.file

import borg.trikeshed.userspace.ChannelsImpl
import borg.trikeshed.userspace.FileImpl
import borg.trikeshed.userspace.FilesImpl
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.channels.FileChannel
import borg.trikeshed.userspace.nio.channels.SeekableByteChannel
import borg.trikeshed.userspace.nio.file.attribute.BasicFileAttributes
import borg.trikeshed.userspace.nio.file.attribute.FileAttribute
import borg.trikeshed.userspace.nio.file.attribute.FileAttributeView
import borg.trikeshed.userspace.nio.file.attribute.FileTime
import borg.trikeshed.userspace.nio.file.attribute.PosixFilePermission
import borg.trikeshed.userspace.nio.file.attribute.UserPrincipal
import borg.trikeshed.userspace.nio.charset.Charset
import borg.trikeshed.userspace.nio.charset.StandardCharsets

/**
 * NIO Files facade — delegates to expect/actual [FilesImpl].
 *
 * Mirrors java.nio.file.Files API.
 * For async operations, use [FileOperations] SPI via CoroutineContext.
 */
public object Files {
    // ── Factory ──────────────────────────────────────────────────────────────

    public fun open(path: String, readOnly: Boolean = true): File {
        val impl = FilesImpl.open(path, readOnly)
        return File(impl)
    }

    // ByteChannel factories
    public fun newByteChannel(path: Path, options: Set<OpenOption>, vararg attrs: FileAttribute<*>): SeekableByteChannel =
        FileChannel.open(path, options, *attrs)
    public fun newByteChannel(path: Path, vararg options: OpenOption): SeekableByteChannel =
        FileChannel.open(path, *options)

    // Read operations
    public fun readAllBytes(path: Path): ByteArray {
        val ch = FileChannel.open(path, StandardOpenOption.READ)
        val sz = size(path).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val bytes = ByteArray(sz)
        val buf = ByteBuffer(bytes)
        ch.use { it.read(buf) }
        return bytes
    }

    public fun readString(path: Path, charset: Charset = StandardCharsets.UTF_8): String =
        charset.decode(ByteBuffer.wrap(readAllBytes(path)))

    public fun readAllLines(path: Path, charset: Charset = StandardCharsets.UTF_8): List<String> =
        linesOf(readString(path, charset))
    public fun readAllLines(path: Path): List<String> = readAllLines(path, StandardCharsets.UTF_8)

    /** The JDK's readLine splitting: \n, \r and \r\n end a line, and a trailing one ends none. */
    private fun linesOf(text: String): List<String> {
        val lines = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' || c == '\r') {
                lines.add(text.substring(start, i))
                if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                start = i + 1
            }
            i++
        }
        if (start < text.length) lines.add(text.substring(start))
        return lines
    }

    // Write operations
    /** The JDK's default options for a write that names none: create, truncate, write. */
    private val WRITE_DEFAULTS: Set<OpenOption> =
        setOf(StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)

    public fun write(path: Path, bytes: ByteArray, vararg options: OpenOption): Path {
        val ch = FileChannel.open(path, if (options.isEmpty()) WRITE_DEFAULTS else options.toSet())
        ch.use { it.write(ByteBuffer(bytes)) }
        return path
    }

    public fun write(path: Path, lines: Iterable<CharSequence>, charset: Charset = StandardCharsets.UTF_8, vararg options: OpenOption): Path {
        val text = StringBuilder()
        for (line in lines) text.append(line).append('\n')
        return write(path, charset.encode(text.toString()).array(), *options)
    }
    public fun write(path: Path, lines: Iterable<CharSequence>, vararg options: OpenOption): Path =
        write(path, lines, StandardCharsets.UTF_8, *options)

    public fun writeString(path: Path, csq: CharSequence, vararg options: OpenOption): Path =
        write(path, StandardCharsets.UTF_8.encode(csq.toString()).array(), *options)
    public fun writeString(path: Path, csq: CharSequence, charset: Charset, vararg options: OpenOption): Path =
        write(path, charset.encode(csq.toString()).array(), *options)

    // Attribute queries
    public fun exists(path: Path, vararg options: LinkOption): Boolean =
        FilesImpl.let { facade ->
            try { facade.open(path.toString(), readOnly = true); true }
            catch (_: Exception) { false }
        }

    public fun notExists(path: Path, vararg options: LinkOption): Boolean = !exists(path, *options)

    public fun size(path: Path): Long {
        val ch = FileChannel.open(path, StandardOpenOption.READ)
        return ch.use { it.size() }
    }

    public fun isDirectory(path: Path, vararg options: LinkOption): Boolean = borg.trikeshed.common.Files.isDir(path.toString())
    public fun isRegularFile(path: Path, vararg options: LinkOption): Boolean = borg.trikeshed.common.Files.isFile(path.toString())
    public fun isHidden(path: Path): Boolean = path.getFileSystem().provider().isHidden(path)
    public fun isReadable(path: Path): Boolean = exists(path)
    public fun isWritable(path: Path): Boolean = exists(path)
    public fun isExecutable(path: Path): Boolean = false

    public fun getLastModifiedTime(path: Path, vararg options: LinkOption): FileTime = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun setLastModifiedTime(path: Path, time: FileTime): Path = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun getOwner(path: Path, vararg options: LinkOption): UserPrincipal = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun setOwner(path: Path, owner: UserPrincipal): Path = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun isSymbolicLink(path: Path): Boolean = TODO("lstat")
    public fun isSameFile(path: Path, other: Path): Boolean = path.getFileSystem().provider().isSameFile(path, other)
    public fun mismatch(path: Path, other: Path): Long = TODO("memcmp")

    // Directory operations
    public fun createDirectory(path: Path, vararg attrs: FileAttribute<*>): Path {
        path.getFileSystem().provider().createDirectory(path, *attrs)
        return path
    }
    public fun createDirectories(path: Path, vararg attrs: FileAttribute<*>): Path {
        val missing = ArrayList<Path>()
        var p: Path? = path.toAbsolutePath()
        while (p != null && !exists(p)) {
            missing.add(p)
            p = p.getParent()
        }
        for (i in missing.indices.reversed()) path.getFileSystem().provider().createDirectory(missing[i], *attrs)
        return path
    }
    public fun createFile(path: Path, vararg attrs: FileAttribute<*>): Path = TODO("creat")
    public fun createTempFile(dir: Path?, prefix: String?, suffix: String?, vararg attrs: FileAttribute<*>): Path = TODO("mkstemp")
    public fun createTempFile(prefix: String?, suffix: String?, vararg attrs: FileAttribute<*>): Path = createTempFile(null, prefix, suffix, *attrs)
    public fun createTempDirectory(dir: Path?, prefix: String?, vararg attrs: FileAttribute<*>): Path = TODO("mkdtemp")
    public fun createTempDirectory(prefix: String?, vararg attrs: FileAttribute<*>): Path = createTempDirectory(null, prefix, *attrs)
    public fun delete(path: Path): Unit = path.getFileSystem().provider().delete(path)
    public fun deleteIfExists(path: Path): Boolean = path.getFileSystem().provider().deleteIfExists(path)

    private val ACCEPT_ALL: DirectoryStream.Filter<Path> = object : DirectoryStream.Filter<Path> {
        override fun accept(p0: Path): Boolean = true
    }

    public fun list(path: Path): Sequence<Path> {
        val stream = newDirectoryStream(path)
        try {
            return stream.iterator().asSequence().toList().asSequence()
        } finally {
            stream.close()
        }
    }
    public fun newDirectoryStream(path: Path): DirectoryStream<Path> = newDirectoryStream(path, ACCEPT_ALL)
    public fun newDirectoryStream(path: Path, glob: String): DirectoryStream<Path> {
        val matcher = path.getFileSystem().getPathMatcher("glob:$glob")
        return newDirectoryStream(path, object : DirectoryStream.Filter<Path> {
            override fun accept(p0: Path): Boolean = p0.getFileName()?.let { matcher.matches(it) } ?: false
        })
    }
    public fun newDirectoryStream(path: Path, filter: DirectoryStream.Filter<in Path>): DirectoryStream<Path> =
        path.getFileSystem().provider().newDirectoryStream(path, filter)

    public fun lines(path: Path, charset: Charset = StandardCharsets.UTF_8): Sequence<String> = readString(path, charset).lineSequence()
    public fun lines(path: Path): Sequence<String> = lines(path, StandardCharsets.UTF_8)

    public fun walk(path: Path, maxDepth: Int, vararg options: FileVisitOption): Sequence<Path> = TODO("walk")
    public fun walk(path: Path, vararg options: FileVisitOption): Sequence<Path> = walk(path, Int.MAX_VALUE, *options)
    public fun walkFileTree(path: Path, options: Set<FileVisitOption>, maxDepth: Int, visitor: FileVisitor<in Path>): Path = TODO("walkFileTree")
    public fun walkFileTree(path: Path, visitor: FileVisitor<in Path>): Path = TODO("walkFileTree")
    public fun find(path: Path, maxDepth: Int, matcher: (Path, BasicFileAttributes) -> Boolean, vararg options: FileVisitOption): Sequence<Path> = TODO("find")

    // Copy/move/link
    public fun copy(src: Path, dst: Path, vararg options: CopyOption): Path {
        src.getFileSystem().provider().copy(src, dst, *options)
        return dst
    }
    public fun move(src: Path, dst: Path, vararg options: CopyOption): Path {
        src.getFileSystem().provider().move(src, dst, *options)
        return dst
    }
    public fun createLink(link: Path, existing: Path): Path = TODO("link")
    public fun createSymbolicLink(link: Path, target: Path, vararg attrs: FileAttribute<*>): Path = TODO("symlink")
    public fun readSymbolicLink(link: Path): Path = link.getFileSystem().provider().readSymbolicLink(link)

    // Attributes
    public fun <A : BasicFileAttributes> readAttributes(path: Path, type: kotlin.reflect.KClass<A>, vararg options: LinkOption): A = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun readAttributes(path: Path, attributes: String, vararg options: LinkOption): Map<String, Any> = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun setAttribute(path: Path, attribute: String, value: Any, vararg options: LinkOption): Path = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun getAttribute(path: Path, attribute: String, vararg options: LinkOption): Any = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun getPosixFilePermissions(path: Path, vararg options: LinkOption): Set<PosixFilePermission> = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun setPosixFilePermissions(path: Path, perms: Set<PosixFilePermission>): Path = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun <V : FileAttributeView> getFileAttributeView(path: Path, type: kotlin.reflect.KClass<V>, vararg options: LinkOption): V = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")

    // Streams
    public fun newInputStream(path: Path, vararg options: OpenOption): Any = TODO("InputStream")
    public fun newOutputStream(path: Path, vararg options: OpenOption): Any = TODO("OutputStream")
    public fun newBufferedReader(path: Path, charset: Charset = StandardCharsets.UTF_8): Any = TODO("BufferedReader")
    public fun newBufferedWriter(path: Path, charset: Charset = StandardCharsets.UTF_8, vararg options: OpenOption): Any = TODO("BufferedWriter")
    public fun copy(`in`: Any, path: Path, vararg options: CopyOption): Long = TODO("copy stream->file")
    public fun copy(path: Path, out: Any): Long = TODO("copy file->stream")
    public fun getFileStore(path: Path): FileStore = throw UnsupportedOperationException("Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.")
    public fun probeContentType(path: Path): String = TODO("content type")
}