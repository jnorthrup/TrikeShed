package borg.trikeshed.userspace.nio.file.spi

import borg.trikeshed.userspace.nio.channels.AsynchronousFileChannel
import borg.trikeshed.userspace.nio.channels.FileChannel
import borg.trikeshed.userspace.nio.channels.SeekableByteChannel
import borg.trikeshed.userspace.nio.file.AccessMode
import borg.trikeshed.userspace.nio.file.CopyOption
import borg.trikeshed.userspace.nio.file.DefaultFileSystem
import borg.trikeshed.userspace.nio.file.DirectoryNotEmptyException
import borg.trikeshed.userspace.nio.file.DirectoryStream
import borg.trikeshed.userspace.nio.file.FileAlreadyExistsException
import borg.trikeshed.userspace.nio.file.FileStore
import borg.trikeshed.userspace.nio.file.FileSystem
import borg.trikeshed.userspace.nio.file.FileSystemNotFoundException
import borg.trikeshed.userspace.nio.file.LinkOption
import borg.trikeshed.userspace.nio.file.NoSuchFileException
import borg.trikeshed.userspace.nio.file.NotDirectoryException
import borg.trikeshed.userspace.nio.file.OpenOption
import borg.trikeshed.userspace.nio.file.Path
import borg.trikeshed.userspace.nio.file.StandardCopyOption
import borg.trikeshed.userspace.nio.file.attribute.BasicFileAttributes
import borg.trikeshed.userspace.nio.file.attribute.FileAttribute
import borg.trikeshed.userspace.nio.file.attribute.FileAttributeView
import borg.trikeshed.userspace.nio.IOException
import kotlin.reflect.KClass
import borg.trikeshed.common.Files as PlatformFiles

/**
 * The provider of [DefaultFileSystem], scheme "file".
 *
 * What the platform file object answers is implemented; what it cannot answer - attribute
 * views, file stores, watch services, links, stream types - is refused with the reason,
 * never silently. The byte-level work is the channel's ([FileChannel] over the uring backend).
 */
public object DefaultFileSystemProvider : FileSystemProvider() {
    override fun getScheme(): String = "file"

    override fun newFileSystem(p0: String, p1: Map<String, *>): FileSystem = oneFileSystem()

    override fun getFileSystem(p0: String): FileSystem =
        if (p0 == "file:" || p0.startsWith("file:")) DefaultFileSystem
        else throw FileSystemNotFoundException(p0)

    override fun getPath(p0: String): Path = DefaultFileSystem.getPath(p0)

    override fun newFileSystem(p0: Path, p1: Map<String, *>): FileSystem = oneFileSystem()

    override fun newInputStream(p0: Path, vararg p1: OpenOption): Any =
        throw UnsupportedOperationException("no InputStream type exists in this shim: read through newByteChannel")

    override fun newOutputStream(p0: Path, vararg p1: OpenOption): Any =
        throw UnsupportedOperationException("no OutputStream type exists in this shim: write through newByteChannel")

    override fun newFileChannel(
        p0: Path,
        p1: Set<out OpenOption>,
        vararg p2: FileAttribute<*>,
    ): FileChannel = FileChannel.open(p0, p1, *p2)

    override fun newAsynchronousFileChannel(
        p0: Path,
        p1: Set<out OpenOption>,
        p2: Any,
        vararg p3: FileAttribute<*>,
    ): AsynchronousFileChannel =
        throw UnsupportedOperationException("no asynchronous channel exists in this tree")

    override fun newByteChannel(
        p0: Path,
        p1: Set<out OpenOption>,
        vararg p2: FileAttribute<*>,
    ): SeekableByteChannel = FileChannel.open(p0, p1, *p2)

    override fun newDirectoryStream(
        p0: Path,
        p1: DirectoryStream.Filter<in Path>,
    ): DirectoryStream<Path> {
        if (!PlatformFiles.exists(p0.toString())) throw NoSuchFileException(p0.toString())
        if (!PlatformFiles.isDir(p0.toString())) throw NotDirectoryException(p0.toString())
        val entries = PlatformFiles.listDir(p0.toString())
            .filter { it != "." && it != ".." }
            .sorted()
            .map { p0.resolve(it) }
            .filter { p1.accept(it) }
        return UnixDirectoryStream(entries)
    }

    override fun createDirectory(p0: Path, vararg p1: FileAttribute<*>) {
        if (PlatformFiles.exists(p0.toString())) throw FileAlreadyExistsException(p0.toString())
        val parent = p0.toAbsolutePath().getParent()
        if (parent != null && !PlatformFiles.exists(parent.toString())) throw NoSuchFileException(parent.toString())
        PlatformFiles.mkdirs(p0.toString())
    }

    override fun createSymbolicLink(p0: Path, p1: Path, vararg p2: FileAttribute<*>) {
        throw UnsupportedOperationException("no symlink creation: the platform file object has no symlink call")
    }

    override fun createLink(p0: Path, p1: Path) {
        throw UnsupportedOperationException("no hard link creation: the platform file object has no link call")
    }

    override fun delete(p0: Path) {
        if (!PlatformFiles.exists(p0.toString())) throw NoSuchFileException(p0.toString())
        if (PlatformFiles.isDir(p0.toString()) && PlatformFiles.listDir(p0.toString()).isNotEmpty()) {
            throw DirectoryNotEmptyException(p0.toString())
        }
        PlatformFiles.deleteRecursively(p0.toString())
    }

    override fun deleteIfExists(p0: Path): Boolean {
        if (!PlatformFiles.exists(p0.toString())) return false
        delete(p0)
        return true
    }

    override fun readSymbolicLink(p0: Path): Path =
        throw UnsupportedOperationException("no link target is readable: the platform file object has no readlink")

    override fun copy(p0: Path, p1: Path, vararg p2: CopyOption) {
        if (PlatformFiles.isDir(p0.toString())) {
            throw UnsupportedOperationException("directory copy is not implemented: a file's bytes only")
        }
        if (PlatformFiles.exists(p1.toString()) && p2.none { it == StandardCopyOption.REPLACE_EXISTING }) {
            throw FileAlreadyExistsException(p1.toString())
        }
        PlatformFiles.write(p1.toString(), PlatformFiles.readAllBytes(p0.toString()))
    }

    override fun move(p0: Path, p1: Path, vararg p2: CopyOption) {
        if (PlatformFiles.exists(p1.toString()) && p2.none { it == StandardCopyOption.REPLACE_EXISTING }) {
            throw FileAlreadyExistsException(p1.toString())
        }
        if (!PlatformFiles.rename(p0.toString(), p1.toString())) {
            throw IOException("the platform refused to rename $p0 to $p1")
        }
    }

    override fun isSameFile(p0: Path, p1: Path): Boolean {
        if (!PlatformFiles.exists(p0.toString())) throw NoSuchFileException(p0.toString())
        if (!PlatformFiles.exists(p1.toString())) throw NoSuchFileException(p1.toString())
        return p0.toAbsolutePath().normalize().toString() == p1.toAbsolutePath().normalize().toString()
    }

    override fun isHidden(p0: Path): Boolean = p0.getFileName()?.toString()?.startsWith(".") ?: false

    override fun getFileStore(p0: Path): FileStore =
        throw UnsupportedOperationException("no file store model exists: nothing here reports space or a device")

    override fun checkAccess(p0: Path, vararg p1: AccessMode) {
        if (!PlatformFiles.exists(p0.toString())) throw NoSuchFileException(p0.toString())
        if (p1.any { it != AccessMode.READ }) {
            throw UnsupportedOperationException(
                "only read access is answerable: the platform file object reports existence, not permissions",
            )
        }
    }

    override fun <V : FileAttributeView> getFileAttributeView(
        p0: Path,
        p1: KClass<V>,
        vararg p2: LinkOption,
    ): V = rejectedAttributes()

    override fun <A : BasicFileAttributes> readAttributes(
        p0: Path,
        p1: KClass<A>,
        vararg p2: LinkOption,
    ): A = rejectedAttributes()

    override fun readAttributes(p0: Path, p1: String, vararg p2: LinkOption): Map<String, Any> =
        rejectedAttributes()

    override fun setAttribute(p0: Path, p1: String, p2: Any, vararg p3: LinkOption) {
        rejectedAttributes<Unit>()
    }

    override fun exists(p0: Path, vararg p1: LinkOption): Boolean = PlatformFiles.exists(p0.toString())

    override fun <A : BasicFileAttributes> readAttributesIfExists(
        p0: Path,
        p1: KClass<A>,
        vararg p2: LinkOption,
    ): A = rejectedAttributes()

    private fun oneFileSystem(): FileSystem =
        throw UnsupportedOperationException("one file system exists, the platform's: no other can be made")

    private fun <T> rejectedAttributes(): T = throw UnsupportedOperationException(
        "Deterministically rejected: xattr/mode/stat attribute accessors are not supported by policy.",
    )
}

/** The entries a directory listing produced, in the order given; closing it frees nothing. */
public class UnixDirectoryStream internal constructor(
    private val entries: List<Path>,
) : DirectoryStream<Path> {
    override fun iterator(): kotlin.collections.Iterator<Path> = entries.iterator()

    override fun close() {}
}
