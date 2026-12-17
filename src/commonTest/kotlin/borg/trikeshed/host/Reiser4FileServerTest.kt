package borg.trikeshed.host

import borg.trikeshed.lib.*
import borg.trikeshed.reiser4.*
import borg.trikeshed.userspace.*
import borg.trikeshed.userspace.UringOp.Companion.Submissions
import borg.trikeshed.userspace.UringOp.Companion.UringSubmission
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The file server through the ring it backs. The volume is Reiser4VfsTest's: root 42 holding `ctail`, `data`, `gap`,
 * `readme` (object 100, "hello world") and `unallocated-file-with-a-long-name`.
 */
class Reiser4FileServerTest {
    var tag = 0L

    fun mounted(): Reiser4Vfs = MountedReiser4(runBlocking { Reiser4Image.open(Reiser4VfsTest().volume()) })

    /** A ring over the server, both drained when [block] is done. */
    fun <T> served(entries: Int = 256, block: suspend (FunctionalUringFacade, Reiser4FileServer) -> T): T = runBlocking {
        val server = Reiser4FileServer.open(this, mounted(), entries = entries)
        val ring = FunctionalUringFacade.create(this, backend = server)
        try {
            block(ring, server)
        } finally {
            ring.drain()
            server.drain()
        }
    }

    suspend fun FunctionalUringFacade.one(sqe: UringSubmission): Int = batchEnqueue(s_[sqe])[0].res

    fun read(fd: Int, count: Int, offset: Long) = UringSubmission(UringOp.READ, fd, 0, count, offset, userData = ++tag, buffer = ByteBuffer(count))

    fun text(sqe: UringSubmission, count: Int) = sqe.buffer!!.array().decodeToString(0, count)

    @Test
    fun aFileIsOpenedReadAndClosedThroughTheRing() = served { ring, _ ->
        val fd = ring.one(Submissions.openat("readme", userData = ++tag))
        assertEquals(0, fd)
        val whole = read(fd, 64, 0)
        assertEquals(11, ring.one(whole))
        assertEquals("hello world", text(whole, 11))
        val head = read(fd, 5, -1)
        val tail = read(fd, 64, -1)
        assertEquals(5, ring.one(head))
        assertEquals(6, ring.one(tail))
        assertEquals("hello", text(head, 5))
        assertEquals(" world", text(tail, 6))
        assertEquals(0, ring.one(read(fd, 64, -1)))
        assertEquals(0, ring.one(Submissions.close(fd, ++tag)))
        assertEquals(-Reiser4FileServer.EBADF, ring.one(read(fd, 1, 0)))
    }

    @Test
    fun statxAnswersTheStatDataThroughTheMetadataFacade() = served { ring, server ->
        val sqe = Submissions.statx(UringOp.AT_FDCWD, "readme", 0, UringOp.STATX_BASIC_STATS, ++tag)
        assertEquals(0, ring.one(sqe))
        val statx = Statx.of(sqe)
        assertEquals(11uL, statx.stx_size)
        assertEquals(0x81a4, statx.stx_mode)
        assertEquals(1u, statx.stx_nlink)
        assertEquals(server.facade.view(FileMetadata("", inode = 100)).inode.toULong(), statx.stx_ino)
        assertTrue(!server.facade.policy.virtualizeInodes || statx.stx_ino != 100uL)
        // the stat-data's unix extension (the fixture's owner 1000:1001): the owner as it is, each time on the policy's grid
        assertEquals(Reiser4FileServer.STATX_ALWAYS or Reiser4FileServer.STATX_UNIX, statx.buffer.getInt(0))
        assertEquals(1000u, statx.stx_uid)
        assertEquals(1001, statx.buffer.getInt(0x18))
        val unix = server.vfs.stat(100)!!.unix!!
        val quantum = server.facade.policy.timestampQuantumSeconds
        for ((at, real) in _l[0x40 j unix.atime, 0x60 j unix.ctime, 0x70 j unix.mtime]) {
            val answered = statx.buffer.getLong(at)
            assertEquals(0L, (answered - server.facade.policy.syntheticEpoch) % quantum)
            assertTrue(answered <= real && real - answered < quantum, "time $real answered as $answered")
        }
    }

    @Test
    fun getdentsListsADirectoryInKeyOrderAndEndsWithZero() = served { ring, _ ->
        val dir = ring.one(Submissions.openat("/", UringOp.O_DIRECTORY, ++tag))
        val window = ByteBuffer(4096)
        val written = ring.one(Submissions.getdents(dir, window, ++tag))
        val records = ByteBuffer.wrap(window.array(), 0, written).order(ByteOrder.nativeOrder())
        val names = mutableListOf<String>()
        var at = 0
        while (at < written) {
            val length = records.getShort(at + 16).toInt()
            names.add(window.array().decodeToString(at + Reiser4FileServer.DIRENT_HEADER, at + length).trimEnd('\u0000'))
            at += length
        }
        assertEquals(_l[".", "..", "ctail", "data", "gap", "readme", "unallocated-file-with-a-long-name"], names)
        assertEquals(0, ring.one(Submissions.getdents(dir, ByteBuffer(4096), ++tag)))
    }

    @Test
    fun whatTheTreeDoesNotHoldAndWhatTheServerDoesNotServeIsRefusedByErrno() = served { ring, server ->
        assertEquals(-Reiser4FileServer.ENOENT, ring.one(Submissions.openat("missing", userData = ++tag)))
        assertEquals(-Reiser4FileServer.EROFS, ring.one(Submissions.openat("readme", UringOp.O_WRONLY, ++tag)))
        assertEquals(-Reiser4FileServer.ENOTDIR, ring.one(Submissions.openat("readme", UringOp.O_DIRECTORY, ++tag)))
        val mkdir = Submissions.mkdirat(UringOp.AT_FDCWD, "made", 493, ++tag)
        assertEquals(_l[SelectionResult(-Reiser4FileServer.EOPNOTSUPP, mkdir.userData)], server.submitDeferredBatch(_l[mkdir]))
    }

    @Test
    fun thePortAdmitsNoMoreThanItsEntriesAndEachAdmittedSubmissionGetsOneCompletion() = served(entries = 2) { _, server ->
        val three = _l[Submissions.close(7, ++tag), Submissions.close(8, ++tag), Submissions.close(9, ++tag)]
        assertEquals(_l[SelectionResult(-Reiser4FileServer.EAGAIN, three[2].userData)], server.submitDeferredBatch(three))
        val reaped = mutableListOf<SelectionResult>()
        while (reaped.size < 2) {
            server.awaitCompletions()
            reaped.addAll(server.reapCompletions(0))
        }
        assertEquals(_s[SelectionResult(-Reiser4FileServer.EBADF, three[0].userData), SelectionResult(-Reiser4FileServer.EBADF, three[1].userData)], reaped.toSet())
        // reaped, the two places are free again
        assertEquals(0, server.submitDeferredBatch(_l[Submissions.close(7, ++tag)]).size)
        server.awaitCompletions()
        assertEquals(1, server.reapCompletions(0).size)
    }

    @Test
    fun aDrainedServerAdmitsNothingAndItsSupervisorIsComplete() = runBlocking {
        val server = Reiser4FileServer.open(this, mounted())
        server.drain()
        assertEquals(_l[SelectionResult(-Reiser4FileServer.ECANCELED, 1)], server.submitDeferredBatch(_l[Submissions.close(0, 1)]))
        assertTrue(server.supervisor.isCompleted)
    }
}
