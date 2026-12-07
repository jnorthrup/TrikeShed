package borg.trikeshed.userspace.nio.channels

import borg.trikeshed.userspace.FunctionalUringFacade
import borg.trikeshed.userspace.Statx
import borg.trikeshed.userspace.UringOp
import borg.trikeshed.userspace.UringOp.Companion.UringSubmission
import borg.trikeshed.userspace.execute
import borg.trikeshed.userspace.nio.file.File
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.IOException
import borg.trikeshed.userspace.nio.UringIOException
import borg.trikeshed.userspace.nio.file.spi.DescriptorDuplication
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.channels.Channel

internal class UringFileChannel(
    private val file: File,
    private val channel: FunctionalUringFacade,
    private val readable: Boolean = true,
    private val writable: Boolean = true,
) : FileChannel() {
    private val descriptorGate = SynchronizedObject()
    private var pos: Long = 0
    private var nextToken: Long = 1
    private var open: Boolean = true

    override fun implCloseChannel() = close()

    companion object {
        /** The most one FALLOCATE SQE asks for: its length is the SQE's 32-bit len. */
        const val FALLOCATE_STEP = 1 shl 30
    }
    override fun begin() {}
    override fun end(completed: Boolean) {}

    private fun checkOpen() { if (!isOpen()) throw ClosedChannelException() }

    private fun execute(op: UringOp, buffer: ByteBuffer? = null, offset: Long = 0, len: Int = buffer?.remaining() ?: 0): Int {
        checkOpen()
        val token = nextToken++
        val start = buffer?.position() ?: 0
        val remaining = buffer?.remaining() ?: 0
        channel.enqueue(UringSubmission(op, file.id, 0, len, offset, userData = token, buffer = buffer))
        channel.submit()
        val completion = channel.wait(1).singleOrNull()
        if (completion == null || completion.userData != token) throw IOException("Invalid $op completion for token $token")
        val count = completion.res
        if (count < 0) throw UringIOException(op, count)
        if (buffer != null) {
            if (count > remaining || buffer.position() != start + maxOf(0, count)) {
                throw IOException("Invalid $op transfer: count=$count remaining=$remaining position=${buffer.position()}")
            }
        } else if (count != 0) throw IOException("Invalid $op completion: $count")
        return count
    }

    override fun close(): Unit = synchronized(descriptorGate) {
        if (!open) return@synchronized
        var failure: Throwable? = null
        try { execute(UringOp.CLOSE) } catch (caught: Throwable) {
            failure = caught
            runCatching { file.close() }.exceptionOrNull()?.let { if (it !== caught) caught.addSuppressed(it) }
        } finally {
            open = false
            try { channel.closeNow() } catch (caught: Throwable) {
                if (failure == null) failure = caught else if (failure !== caught) failure.addSuppressed(caught)
            }
        }
        failure?.let { throw it }
        Unit
    }

    override fun isOpen(): Boolean = open && file.isOpen()

    internal override fun pin(operations: DescriptorDuplication): PinnedFile {
        val owned = synchronized(descriptorGate) {
            checkOpen()
            if (!readable) throw NonReadableChannelException()
            File.fromFd(operations.duplicateDescriptor(file.id))
        }
        return PinnedFile(owned, channel.trace)
    }

    override fun read(dst: ByteBuffer): Int = read(dst, pos).also { if (it > 0) pos += it }

    override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int): Long {
        checkOpen()
        if (!readable) throw NonReadableChannelException()
        require(offset >= 0 && length >= 0 && offset <= dsts.size - length)
        var total: Long = 0
        for (i in offset until offset + length) {
            if (!dsts[i].hasRemaining()) continue
            val n = read(dsts[i])
            if (n < 0) return if (total == 0L) -1 else total
            total += n
            if (dsts[i].hasRemaining()) break
        }
        return total
    }

    override fun read(dsts: Array<out ByteBuffer>): Long = read(dsts, 0, dsts.size)

    override fun write(src: ByteBuffer): Int = write(src, pos).also { pos += it }

    override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int): Long {
        checkOpen()
        if (!writable) throw NonWritableChannelException()
        require(offset >= 0 && length >= 0 && offset <= srcs.size - length)
        var total: Long = 0
        for (i in offset until offset + length) {
            val n = write(srcs[i])
            total += n
            if (srcs[i].hasRemaining()) break
        }
        return total
    }

    override fun write(srcs: Array<out ByteBuffer>): Long = write(srcs, 0, srcs.size)

    override fun position(): Long { checkOpen(); return pos }
    override fun position(newPosition: Long): FileChannel { checkOpen(); require(newPosition >= 0); pos = newPosition; return this }
    override fun size(): Long {
        checkOpen()
        val statx = UringOp.Companion.Submissions.statx(file.id, "", UringOp.AT_EMPTY_PATH, UringOp.STATX_BASIC_STATS, nextToken++)
        val result = channel.execute(statx)
        if (result != 0) throw UringIOException(UringOp.STATX, result)
        return Statx.of(statx).stx_size.toLong().also { if (it < 0) throw IOException("File size unavailable") }
    }

    /** Snapshot of the opened descriptor, not its pathname. */
    internal fun identity(): FileStamp {
        checkOpen()
        val submission = UringOp.Companion.Submissions.statx(file.id, "", UringOp.AT_EMPTY_PATH, UringOp.STATX_BASIC_STATS, nextToken++)
        val result = channel.execute(submission)
        if (result != 0) throw UringIOException(UringOp.STATX, result)
        return fileIdentity(Statx.of(submission))
    }

    override fun truncate(size: Long): FileChannel {
        checkOpen()
        if (!writable) throw NonWritableChannelException()
        require(size >= 0)
        if (size < size()) execute(UringOp.FTRUNCATE, offset = size)
        if (pos > size) pos = size
        return this
    }

    override fun fallocate(position: Long, count: Long) {
        checkOpen()
        if (!writable) throw NonWritableChannelException()
        require(position >= 0 && count >= 0)
        var at = position
        while (at < position + count) {
            val len = minOf(position + count - at, FALLOCATE_STEP.toLong()).toInt()
            execute(UringOp.FALLOCATE, offset = at, len = len)
            at += len
        }
    }

    override fun ftruncate(size: Long) {
        checkOpen()
        if (!writable) throw NonWritableChannelException()
        require(size >= 0)
        execute(UringOp.FTRUNCATE, offset = size)
        if (pos > size) pos = size
    }

    override fun force(metaData: Boolean) {
        execute(UringOp.FSYNC)
    }

    override fun transferTo(position: Long, count: Long, target: WritableByteChannel): Long {
        checkOpen()
        if (!readable) throw NonReadableChannelException()
        require(position >= 0 && count >= 0 && position <= Long.MAX_VALUE - count)
        val buf = ByteBuffer.allocate(minOf(count, 65536L).toInt())
        var total = 0L
        while (total < count) {
            buf.clear()
            buf.limit(minOf(buf.capacity().toLong(), count - total).toInt())
            val n = read(buf, position + total)
            if (n <= 0) break
            buf.flip()
            while (buf.hasRemaining()) {
                val start = buf.position()
                val remaining = buf.remaining()
                val written = target.write(buf)
                if (written < 0 || written > remaining || buf.position() != start + written) throw IOException("Invalid transfer write")
                if (written == 0) return total
                total += written
            }
        }
        return total
    }

    override fun transferFrom(src: ReadableByteChannel, position: Long, count: Long): Long {
        checkOpen()
        if (!writable) throw NonWritableChannelException()
        require(position >= 0 && count >= 0 && position <= Long.MAX_VALUE - count)
        if (position > size()) return 0
        var total = 0L
        val buf = ByteBuffer.allocate(minOf(count, 65536L).toInt())
        while (total < count) {
            buf.clear()
            buf.limit(minOf(buf.capacity().toLong(), count - total).toInt())
            val n = src.read(buf)
            if (n < -1 || n > buf.limit() || buf.position() != maxOf(0, n)) throw IOException("Invalid transfer read")
            if (n <= 0) break
            buf.flip()
            while (buf.hasRemaining()) {
                val written = write(buf, position + total)
                if (written == 0) return total
                total += written
            }
        }
        return total
    }

    override fun read(dst: ByteBuffer, position: Long): Int {
        checkOpen()
        if (!readable) throw NonReadableChannelException()
        require(position >= 0 && position <= Long.MAX_VALUE - dst.remaining())
        if (!dst.hasRemaining()) return 0
        val count = execute(UringOp.READ, dst, position)
        return if (count == 0) -1 else count
    }

    override fun write(src: ByteBuffer, position: Long): Int {
        checkOpen()
        if (!writable) throw NonWritableChannelException()
        require(position >= 0 && position <= Long.MAX_VALUE - src.remaining())
        if (!src.hasRemaining()) return 0
        return execute(UringOp.WRITE, src, position)
    }

    override fun map(mode: MapMode, position: Long, size: Long): borg.trikeshed.userspace.MemoryMapping {
        checkOpen()
        if (!readable) throw NonReadableChannelException()
        require(position >= 0 && size > 0 && position <= Long.MAX_VALUE - size) { "Invalid file mapping range" }
        val protection = when (mode) {
            MapMode.READ_ONLY -> 1
            MapMode.READ_WRITE, MapMode.PRIVATE -> {
                if (mode === MapMode.READ_WRITE && !writable) throw NonWritableChannelException()
                3
            }
            else -> throw IllegalArgumentException("Unknown mapping mode")
        }
        val flags = if (mode === MapMode.PRIVATE) 2 else 1
        val end = position + size
        if (end > size()) {
            if (!writable) throw NonWritableChannelException()
            execute(UringOp.FTRUNCATE, offset = end)
        }
        return borg.trikeshed.userspace.mapFileMemory(size, protection, flags, file.id, position, channel.trace)
    }

    override fun lock(position: Long, size: Long, shared: Boolean): FileLock =
        throw UnsupportedOperationException("File locking is not implemented")
    override fun lock(): FileLock = lock(0, Long.MAX_VALUE, false)
    override fun tryLock(position: Long, size: Long, shared: Boolean): FileLock? =
        throw UnsupportedOperationException("File locking is not implemented")
    override fun tryLock(): FileLock? = tryLock(0, Long.MAX_VALUE, false)
}

/** Ownership transfers to the opened channel; failure closes the duplicate. */
internal class PinnedFile(file: File, private val trace: borg.trikeshed.userspace.UringTrace?) : AutoCloseable {
    private val ownership = Channel<File>(1).apply { trySend(file).getOrThrow(); close() }
    fun open(): FileChannel {
        val file = ownership.tryReceive().getOrNull() ?: error("Pinned file already consumed")
        try {
            return UringFileChannel(file, UringChannels.open(trace = trace), readable = true, writable = false)
        } catch (failure: Throwable) {
            try { file.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }
    override fun close() { ownership.tryReceive().getOrNull()?.close() }
}

internal data class FileStamp(
    val major: UInt, val minor: UInt, val inode: ULong, val size: ULong,
    val modified: Long, val modifiedNanos: Int, val changed: Long, val changedNanos: Int,
)

/** Require identity and timestamps; the comparison does not freeze an external writer. */
internal fun fileIdentity(stat: Statx): FileStamp {
    check(stat.buffer.getInt(0) and 0x3c3 == 0x3c3 && stat.stx_ino != 0uL) { "File identity unavailable" }
    check(stat.stx_mode and 0xf000 == 0x8000) { "Source is not a regular file" }
    return FileStamp(stat.stx_dev_major, stat.stx_dev_minor, stat.stx_ino, stat.stx_size,
        stat.buffer.getLong(0x70), stat.buffer.getInt(0x78), stat.buffer.getLong(0x60), stat.buffer.getInt(0x68))
}
