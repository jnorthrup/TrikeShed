package borg.trikeshed.torrent

import borg.trikeshed.htx.HtxReactorElement
import borg.trikeshed.htx.openHtxElement
import borg.trikeshed.userspace.nio.channels.spi.JvmChannelOperations
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What a tracker may make the client hold (ledger row S86). An HTTP announce is read whole and parsed only when it is at most 2 MiB, but the
 * HTX request carried no limit of its own (`maxResponseBytes` is `Int.MAX_VALUE` until a caller sets it), so a tracker that went on sending was
 * read until the announce's 15 s ran out, however many bytes that was, and refused only then. The tracker here has 128 MiB to send.
 */
class TrackerClientBoundTest {
    private val infoHash = InfoHash(ByteArray(20) { it.toByte() })

    /** The bytes a tracker managed to send, and what the announce ended with, for an answer of 128 MiB that does or does not declare its length. */
    private fun announceToATrackerThatSends(declared: Boolean): Pair<Long, Throwable?> = runBlocking {
        val total = 128L shl 20
        val owner = SupervisorJob(coroutineContext[Job])
        val network = HtxReactorElement(JvmChannelOperations(), parentJob = owner)
        withContext(Dispatchers.IO + owner) { network.open() }
        val htx = openHtxElement(routeService = network, parentJob = owner)
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val sent = AtomicLong()
        val serving = CoroutineScope(Dispatchers.IO + owner).launch {
            server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader()
                while (!input.readLine().isNullOrEmpty()) { }
                val out = socket.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\n${if (declared) "Content-Length: $total\r\n" else ""}Connection: close\r\n\r\n".encodeToByteArray())
                val chunk = ByteArray(64 * 1024)
                try {
                    var left = total
                    while (left > 0) {
                        val n = minOf(left, chunk.size.toLong()).toInt()
                        out.write(chunk, 0, n)
                        sent.addAndGet(n.toLong())
                        left -= n
                    }
                } catch (_: IOException) { }
            }
        }
        try {
            val failure = withContext(htx) {
                runCatching {
                    withTimeout(60_000) {
                        TrackerClient().announce("http://127.0.0.1:${server.localPort}/announce", infoHash, ByteArray(20), 6881, 0, 0, 1, TrackerEvent.STARTED)
                    }
                }.exceptionOrNull()
            }
            withTimeout(30_000) { serving.join() }
            sent.get() to failure
        } finally {
            server.close()
            htx.close()
            network.drain()
            owner.complete()
            owner.join()
        }
    }

    @Test fun anAnswerThatDeclaresMoreThanTheLimitIsRefusedAtItsHead() {
        val (sent, failure) = announceToATrackerThatSends(declared = true)
        assertNotNull(failure, "an answer of 128 MiB was taken")
        assertTrue(sent < 32L shl 20, "the tracker got to send $sent bytes of a 128 MiB answer; the client should have stopped near 2 MiB")
    }

    @Test fun anAnswerThatNeverEndsIsRefusedAtTheLimit() {
        val (sent, failure) = announceToATrackerThatSends(declared = false)
        assertNotNull(failure, "an answer of 128 MiB was taken")
        assertTrue(sent < 32L shl 20, "the tracker got to send $sent bytes of a 128 MiB answer; the client should have stopped near 2 MiB")
    }
}
