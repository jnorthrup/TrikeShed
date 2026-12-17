@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package borg.trikeshed.host

import borg.trikeshed.collections.MinMaxHeap
import borg.trikeshed.context.Drain
import borg.trikeshed.lib.*
import borg.trikeshed.reiser4.*
import borg.trikeshed.userspace.*
import borg.trikeshed.userspace.UringOp.Companion.UringSubmission
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.ByteOrder
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel as Queue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.coroutines.CoroutineContext

/** A descriptor an OPENAT completion gave: the caller's name for one open object of the server, never a host's fd. */
typealias Descriptor = Int

/** What a CQE carries for a failed effect: a Linux errno, negated. */
typealias Errno = Int

/**
 * A reiser4 volume as a ring's backend: the file server of a host with no kernel beneath it.
 *
 * [FunctionalUringFacade] is the one submission and completion contract. Here its effects are answered from a
 * [Reiser4Vfs] over a Volume, not by an operating system: a submission is admitted by a send into the bounded
 * [input], one worker under [supervisor] answers them in order from the tree, and each answer is the CQE the ring
 * reaps. The same ring therefore runs over a kernel's io_uring, over a host's emulation, or over this, and what backs
 * the Volume (a file through another ring, memory, a block device) is not the server's to know.
 *
 * It serves OPENAT, CLOSE, READ, STATX and GETDENTS. [Reiser4Vfs] is the read path, so an open for writing is -EROFS
 * and every other operation -EOPNOTSUPP. STATX and GETDENTS answer through [facade], the metadata policy applied where
 * the metadata is made: times on the policy's grid, inodes as the policy shows them.
 *
 * Open objects are an ordered set, a [MinMaxHeap] keyed by descriptor whose payload is the row of the object's
 * columns ([objects], [cursors]); nothing is hashed. A new descriptor is one past the greatest open.
 */
class Reiser4FileServer(
    parent: CoroutineScope,
    val vfs: Reiser4Vfs,
    val root: Reiser4StatData,
    val facade: MetadataFacade = MetadataFacade.MAXIMUM,
    val entries: Int = 256,
) : CoroutineContext.Element, UserspaceChannelBackend, Drain {
    companion object Key : CoroutineContext.Key<Reiser4FileServer> {
        /** [vfs]'s server, opened on the directory whose stat-data is the tree's first item: a format40 tree's root. */
        suspend fun open(
            scope: CoroutineScope,
            vfs: Reiser4Vfs,
            facade: MetadataFacade = MetadataFacade.MAXIMUM,
            entries: Int = 256,
        ): Reiser4FileServer {
            val first = vfs.items(null, 1)
            require(first.size == 1 && first[0].key.type == Reiser4ItemType.STAT_DATA) { "a reiser4 tree begins with its root directory's stat-data" }
            return Reiser4FileServer(scope, vfs, Reiser4StatData.parse(first[0]), facade, entries)
        }

        const val ENOENT = 2
        const val EIO = 5
        const val EBADF = 9
        const val EAGAIN = 11
        const val ENOTDIR = 20
        const val EISDIR = 21
        const val EINVAL = 22
        const val EMFILE = 24
        const val EROFS = 30
        const val EOPNOTSUPP = 95
        const val ECANCELED = 125

        /** linux/stat.h: the statx fields a stat-data always answers (type, mode, nlink, ino, size), and those of its unix extension (uid, gid, atime, mtime, ctime). */
        const val STATX_ALWAYS = 0x307
        const val STATX_UNIX = 0xf8

        /** linux_dirent64 before its name: d_ino, d_off, d_reclen, d_type. */
        const val DIRENT_HEADER = 19
    }

    init {
        require(entries > 0) { "a server of no entries" }
        require(root.isDirectory) { "the root is not a directory: mode ${root.mode.toString(8)}" }
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])

    /** The port: admission is the send, and a closed port admits nothing. */
    val input = Queue<UringSubmission>(entries)

    /** The answers not reaped yet. [admitted] bounds them: no more are in the port, in service or here than [entries]. */
    val completions = Queue<SelectionResult>(entries)
    val posted = Queue<Unit>(Queue.CONFLATED)
    val admitted = AtomicInt(0)
    val ready = AtomicInt(0)

    /** One answer at a time reads and writes the open objects. */
    val table = Mutex()
    val descriptors = MinMaxHeap(entries)
    val objects = arrayOfNulls<Reiser4StatData>(entries)

    /** By row: a file's position for a read that names none, a directory's next entry. */
    val cursors = LongArray(entries)

    override val capabilities: Long = UringOp.caps(UringOp.OPENAT, UringOp.CLOSE, UringOp.READ, UringOp.STATX, UringOp.GETDENTS)
    override val deferredCapabilities: Long get() = capabilities
    override val availability: String = "emulated: reiser4 file server"

    val worker: Job = CoroutineScope(parent.coroutineContext + supervisor + this).launch {
        for (sqe in input) post(table.withLock { serve(sqe) }, sqe.userData)
    }

    /** Null when the port took [sqe]; else what it is refused with at once. */
    fun admit(sqe: UringSubmission): Errno? = when {
        capabilities and sqe.opcode.mask == 0L -> -EOPNOTSUPP
        admitted.incrementAndFetch() > entries -> { admitted.decrementAndFetch(); -EAGAIN }
        input.trySend(sqe).isSuccess -> null
        else -> { admitted.decrementAndFetch(); -ECANCELED }
    }

    fun post(res: Int, userData: Long) {
        check(completions.trySend(SelectionResult(res, userData)).isSuccess) { "an answer with no room: more were admitted than $entries" }
        ready.incrementAndFetch()
        posted.trySend(Unit)
    }

    /** The answers are deferred: only a refusal comes back here. */
    override fun submitDeferredBatch(submissions: List<UringSubmission>): List<SelectionResult> {
        val refused = mutableListOf<SelectionResult>()
        for (sqe in submissions) admit(sqe)?.let { refused.add(SelectionResult(it, sqe.userData)) }
        return refused
    }

    override fun submitBatch(submissions: List<UringSubmission>): List<SelectionResult> = submitDeferredBatch(submissions)

    /** Every answer posted so far; it never waits, whatever [minComplete] asks. */
    override fun reapCompletions(minComplete: Int): List<SelectionResult> {
        val reaped = mutableListOf<SelectionResult>()
        while (true) reaped.add(completions.tryReceive().getOrNull() ?: break)
        ready.addAndFetch(-reaped.size)
        admitted.addAndFetch(-reaped.size)
        return reaped
    }

    override suspend fun awaitCompletions() {
        while (ready.load() == 0) posted.receive()
    }

    /** What still waits in the port is answered -ECANCELED; what the worker holds is answered by it. */
    override fun cancelPending() {
        while (true) post(-ECANCELED, (input.tryReceive().getOrNull() ?: break).userData)
    }

    /** A caller with no ring: each submission answered in turn, between the worker's. */
    override suspend fun batchEnqueue(submissions: Series<UringSubmission>): Series<UringCompletion> {
        val res = IntArray(submissions.size)
        for (i in 0 until submissions.size) res[i] = table.withLock { serve(submissions[i]) }
        return submissions.size j { i: Int -> UringCompletion(submissions[i].userData, res[i], 0) }
    }

    override fun close() {
        input.close()
    }

    override suspend fun drain() {
        input.close()
        worker.join()
        supervisor.complete()
        supervisor.join()
    }

    /** One submission's result: what the operation returns, or the negated errno of what the tree refused. */
    suspend fun serve(sqe: UringSubmission): Int = try {
        when (sqe.opcode) {
            UringOp.OPENAT -> openat(sqe)
            UringOp.CLOSE -> release(sqe.fd)
            UringOp.READ -> read(sqe)
            UringOp.STATX -> statx(sqe)
            UringOp.GETDENTS -> getdents(sqe)
            else -> -EOPNOTSUPP
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (refused: IllegalArgumentException) {
        -EIO
    } catch (refused: IllegalStateException) {
        -EIO
    }

    /** The row of [descriptor]'s columns, or -1 when it is not open. */
    fun rowOf(descriptor: Descriptor): Int {
        val slot = descriptors.indexOf(descriptor.toLong())
        return if (slot < 0) -1 else descriptors.payload(slot).toInt()
    }

    /** The path a submission's window begins with: [UringSubmission.len] bytes of it. */
    fun pathOf(sqe: UringSubmission, window: ByteBuffer): String {
        val from = window.arrayOffset() + window.position()
        return window.array().decodeToString(from, from + sqe.len)
    }

    /** The object [path] names from [dfd]: from the root for AT_FDCWD and for a path from `/`, else from an open directory. */
    suspend fun named(dfd: Descriptor, path: String): Either<Errno, Reiser4StatData> {
        val from = if (dfd == UringOp.AT_FDCWD || path.startsWith('/')) root
        else rowOf(dfd).let { if (it < 0) return Either.left(-EBADF) else objects[it]!! }
        if (!from.isDirectory) return Either.left(-ENOTDIR)
        val key = vfs.resolve(from.key, path) ?: return Either.left(-ENOENT)
        val item = vfs.lookup(key).item ?: return Either.left(-ENOENT)
        return Either.right(Reiser4StatData.parse(item))
    }

    suspend fun openat(sqe: UringSubmission): Int {
        val flags = sqe.offset.toInt()
        if (flags and (UringOp.O_WRONLY or UringOp.O_RDWR or UringOp.O_CREAT or UringOp.O_TRUNC or UringOp.O_APPEND) != 0) return -EROFS
        val window = sqe.buffer ?: return -EINVAL
        val stat = named(sqe.fd, pathOf(sqe, window)).let { it.rightOrNull ?: return it.leftOrNull!! }
        if (flags and UringOp.O_DIRECTORY != 0 && !stat.isDirectory) return -ENOTDIR
        if (descriptors.size == descriptors.capacity) return -EMFILE
        val descriptor = if (descriptors.size == 0) 0L else descriptors.maxKey + 1
        if (descriptor > Int.MAX_VALUE) return -EMFILE
        val row = objects.indexOfFirst { it == null }
        objects[row] = stat
        cursors[row] = 0
        descriptors.push(descriptor, row.toLong())
        return descriptor.toInt()
    }

    fun release(descriptor: Descriptor): Int {
        val slot = descriptors.indexOf(descriptor.toLong())
        if (slot < 0) return -EBADF
        objects[descriptors.payload(slot).toInt()] = null
        descriptors.remove(slot)
        return 0
    }

    /** A regular file's bytes into the window, from the submission's offset, or from the descriptor's position (and past it) when the offset is negative. */
    suspend fun read(sqe: UringSubmission): Int {
        val row = rowOf(sqe.fd)
        if (row < 0) return -EBADF
        val stat = objects[row]!!
        if (stat.isDirectory) return -EISDIR
        if (!stat.isRegular) return -EINVAL
        val window = sqe.buffer ?: return -EINVAL
        if (sqe.len < 0 || sqe.len > window.remaining() || window.isReadOnly()) return -EINVAL
        val at = if (sqe.offset < 0) cursors[row] else sqe.offset
        val bytes = vfs.read(stat.objectId, at, sqe.len)
        window.put(ByteArray(bytes.size) { bytes[it] })
        if (sqe.offset < 0) cursors[row] = at + bytes.size
        return bytes.size
    }

    /** linux/stat.h `struct statx` behind the path, in host order: only what the stat-data holds, and the mask says which. */
    suspend fun statx(sqe: UringSubmission): Int {
        val window = sqe.buffer ?: return -EINVAL
        val path = pathOf(sqe, window)
        val stat = if (path.isEmpty()) {
            if (sqe.operationFlags and UringOp.AT_EMPTY_PATH == 0) return -ENOENT
            if (sqe.fd == UringOp.AT_FDCWD) root else rowOf(sqe.fd).let { if (it < 0) return -EBADF else objects[it]!! }
        } else named(sqe.fd, path).let { it.rightOrNull ?: return it.leftOrNull!! }
        val unix = stat.unix
        val seen = facade.view(FileMetadata(path, stat.size, unix?.mtime ?: 0, unix?.ctime ?: 0, unix?.atime ?: 0, stat.objectId))
        val out = ByteBuffer.wrap(window.array(), window.arrayOffset() + window.position() + sqe.len + 1, UringOp.STATX_SIZE).order(ByteOrder.nativeOrder())
        for (i in 0 until UringOp.STATX_SIZE) out.put(i, 0)
        out.putInt(0x00, if (unix == null) STATX_ALWAYS else STATX_ALWAYS or STATX_UNIX)
        out.putInt(0x10, stat.nlink.toInt())
        out.putShort(0x1c, stat.mode.toShort())
        out.putLong(0x20, seen.inode)
        out.putLong(0x28, seen.size)
        if (unix != null) {
            out.putInt(0x14, unix.uid.toInt())
            out.putInt(0x18, unix.gid.toInt())
            out.putLong(0x40, seen.atimeSeconds)
            out.putLong(0x60, seen.ctimeSeconds)
            out.putLong(0x70, seen.mtimeSeconds)
        }
        return 0
    }

    /** linux_dirent64 records into the window, as many whole ones as fit from the directory's next entry; 0 at its end. */
    suspend fun getdents(sqe: UringSubmission): Int {
        val row = rowOf(sqe.fd)
        if (row < 0) return -EBADF
        val stat = objects[row]!!
        if (!stat.isDirectory) return -ENOTDIR
        val window = sqe.buffer ?: return -EINVAL
        val listed = vfs.entries(stat.objectId)
        var next = cursors[row].toInt()
        var written = 0
        while (next < listed.size) {
            val entry = listed[next]
            val length = (DIRENT_HEADER + entry.name.size + 1 + 7) and 7.inv()
            if (length > window.remaining()) break
            val record = ByteArray(length)
            val fields = ByteBuffer.wrap(record).order(ByteOrder.nativeOrder())
            fields.putLong(0, facade.view(FileMetadata("", inode = entry.target.objectId)).inode)
            fields.putLong(8, next + 1L)
            fields.putShort(16, length.toShort())
            fields.put(18, UringOp.DT_UNKNOWN.toByte())
            for (k in 0 until entry.name.size) record[DIRENT_HEADER + k] = entry.name[k]
            window.put(record)
            written += length
            next++
        }
        if (written == 0 && next < listed.size) return -EINVAL
        cursors[row] = next.toLong()
        return written
    }
}
