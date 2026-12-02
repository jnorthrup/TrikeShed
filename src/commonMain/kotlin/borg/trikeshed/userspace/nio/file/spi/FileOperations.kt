package borg.trikeshed.userspace.nio.file.spi

import borg.trikeshed.lib.Join
import borg.trikeshed.lib.Series
import kotlin.coroutines.CoroutineContext

/** Execution context for synchronous file adapters; preserves the caller's Job. */
expect val fileIoContext: CoroutineContext

/**
 * Platform filesystem operations — replaces [borg.trikeshed.lib.Files] expect object.
 *
 * Registered into [borg.trikeshed.context.SupervisorContextElement] by each platform.
 * Lives alongside [FileSystemProvider] in the NIO file SPI namespace.
 */
interface FileOperations : CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<FileOperations>
    override val key: CoroutineContext.Key<*> get() = Key

    /** Durability of [writeAtomically]; adapters must opt in to durable publication. */
    val durability: StorageDurability get() = StorageDurability.VOLATILE

    /** Acquire without waiting; the caller owns the returned lease and its descriptor. */
    fun acquireExclusiveLease(path: String): FileLease =
        throw UnsupportedOperationException("Exclusive filesystem leases are unavailable")

    /** Open a file and return a raw file descriptor (fd integer). */
    fun open(path: String, readOnly: Boolean = true): Int

    fun readAllLines(filename: String): List<String>
    fun readAllBytes(filename: String): ByteArray
    fun readString(filename: String): String
    fun write(filename: String, bytes: ByteArray)

    /**
     * Replace [filename] with [bytes] without exposing a partial destination.
     *
     * Durable filesystem adapters override this with a same-directory temporary
     * file, file fsync, atomic rename, and parent-directory fsync. The default is
     * deliberately the in-memory/non-durable fallback so existing test and
     * browser adapters retain their ordinary [write] semantics.
     */
    fun writeAtomically(filename: String, bytes: ByteArray) = write(filename, bytes)

    /**
     * Add [bytes] to the end of [filename], creating the file and its missing parents when absent.
     *
     * A durable adapter writes the frame and forces it, and reads nothing, so an append costs the size of
     * [bytes] and not of the file. The default is the answer without that: it reads the file and replaces it
     * with [writeAtomically], for adapters that cannot append. A reader that already holds the file sees the
     * appended bytes after an adapter that appends, and the old file after the default.
     */
    fun append(filename: String, bytes: ByteArray) {
        writeAtomically(filename, if (exists(filename)) readAllBytes(filename) + bytes else bytes)
    }

    fun write(filename: String, lines: List<String>)
    fun write(filename: String, string: String)
    fun cwd(): String
    fun exists(filename: String): Boolean
    fun streamLines(fileName: String, bufsize: Int = 64): Sequence<Join<Long, ByteArray>>
    fun iterateLines(fileName: String, bufsize: Int = 12): Iterable<Join<Long, Series<Byte>>>
    fun listDir(path: String): List<String>
    fun isDir(path: String): Boolean
    fun isFile(path: String): Boolean
    fun mkdirs(path: String)
    /** Atomically create one absent directory; parents must exist and any existing leaf, including a symlink, refuses. */
    fun createDirectory(path: String): Unit =
        throw UnsupportedOperationException("Exclusive directory creation is unavailable")
    /** Move an entry without replacing an existing destination. */
    fun move(source: String, destination: String): Unit = TODO("Filesystem move is not bound on this target")
    fun deleteRecursively(path: String)
    fun resolvePath(vararg parts: String): String
    /** Resolve existing symlinks, including ancestors of a new path, before deriving storage siblings. */
    fun canonicalPath(path: String): String {
        if (durability == StorageDurability.DURABLE)
            throw UnsupportedOperationException("Canonical filesystem paths are unavailable")
        return resolvePath(path)
    }
    fun readZip(path: String): List<Join<String, ByteArray>>
    fun createTempDir(prefix: String): String

    /** Last-modified epoch millis; 0 when unknown. */
    fun lastModified(filename: String): Long = 0L

    /** Close a file descriptor. Returns 0 on success. */
    fun close(fd: Int): Int
    /** Return file size in bytes. */
    fun size(fd: Int): Long
}
