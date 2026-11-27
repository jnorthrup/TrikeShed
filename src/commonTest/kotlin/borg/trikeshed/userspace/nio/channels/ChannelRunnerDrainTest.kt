package borg.trikeshed.userspace.nio.channels

import borg.trikeshed.lib._a
import borg.trikeshed.lib._l
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.channels.spi.ChannelOperations
import borg.trikeshed.userspace.nio.channels.spi.ChannelResult
import borg.trikeshed.userspace.nio.channels.spi.ReactorOperations
import borg.trikeshed.userspace.nio.channels.spi.ReactorSignal
import borg.trikeshed.userspace.reactor.Interest
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration

/**
 * [ChannelRunner.drain] releases the socket ring once however many callers drain at once, and attempts every
 * descriptor it owns when one close fails.
 */
class ChannelRunnerDrainTest {
    /** A ring answering each SQE at submit: SOCKET with the next descriptor, CONNECT with 0, CLOSE with [closeResult]. */
    private class Ring(private val closeResult: (Int) -> Int) : ChannelOperations.ChannelHandle {
        override val id = 1
        val closed = mutableListOf<Int>()
        var released = 0
        private var next = 100
        private val prepared = mutableListOf<ChannelResult>()
        private val answered = mutableListOf<ChannelResult>()

        override fun read(buffer: ByteBuffer, offset: Long) = -1
        override fun write(buffer: ByteBuffer, offset: Long) = -1
        override fun prepSocket(domain: Int, type: Int, protocol: Int, userData: Long): Int =
            0.also { prepared.add(ChannelResult(-1, next++, userData)) }
        override fun prepConnect(fd: Int, address: ByteBuffer, userData: Long): Int =
            0.also { prepared.add(ChannelResult(fd, 0, userData)) }
        override fun prepClose(fd: Int, userData: Long): Int =
            0.also { closed.add(fd); prepared.add(ChannelResult(fd, closeResult(fd), userData)) }
        override fun submit(): Int = prepared.size.also { answered.addAll(prepared); prepared.clear() }
        override fun wait(minComplete: Int): List<ChannelResult> = answered.toList().also { answered.clear() }
        override fun close() { released++ }
    }

    private class Operations(private val ring: Ring) : ChannelOperations {
        override fun openChannel(entries: Int) = ring
        override fun resolve(host: String): ByteArray = _a[127.toByte(), 0, 0, 1]
    }

    /** Readiness that never arrives: polling parks until the runner cancels it. */
    private class Silence : ReactorOperations {
        override fun register(fd: Int, interests: Set<Interest>, userData: Long) {}
        override fun deregister(fd: Int) {}
        override suspend fun poll(timeout: Duration): List<ReactorSignal> = awaitCancellation()
    }

    /** Readiness that never arrives, whose next deregister fails once [failNext] is set. */
    private class Fragile : ReactorOperations {
        var failNext = false
        override fun register(fd: Int, interests: Set<Interest>, userData: Long) {}
        override fun deregister(fd: Int) { if (failNext) { failNext = false; throw IllegalStateException("deregister $fd") } }
        override suspend fun poll(timeout: Duration): List<ReactorSignal> = awaitCancellation()
    }

    @Test
    fun concurrentDrainsReleaseTheRingOnce() = runTest {
        val ring = Ring { 0 }
        val runner = ChannelRunner(Operations(ring), Silence())
        runner.run(this)
        runner.tcpDial("loopback", 9)
        val first = async { runner.drain() }
        val second = async { runner.drain() }
        first.await()
        second.await()
        assertEquals(1, ring.released)
        assertEquals(_l[100], ring.closed)
    }

    @Test
    fun drainAfterDrainReturns() = runTest {
        val ring = Ring { 0 }
        val runner = ChannelRunner(Operations(ring), Silence())
        runner.run(this)
        runner.drain()
        runner.drain()
        assertEquals(1, ring.released)
    }

    @Test
    fun failedCloseDoesNotSkipTheRemainingDescriptors() = runTest {
        val ring = Ring { if (it == 100) -9 else 0 }
        val runner = ChannelRunner(Operations(ring), Silence())
        runner.run(this)
        runner.tcpDial("loopback", 9)
        runner.tcpDial("loopback", 9)
        runner.tcpDial("loopback", 9)
        assertFailsWith<IllegalStateException> { runner.drain() }
        assertEquals(_l[100, 101, 102], ring.closed)
        assertEquals(1, ring.released)
    }

    @Test
    fun failedDeregisterDoesNotSkipTheRelease() = runTest {
        val ring = Ring { 0 }
        val reactor = Fragile()
        val runner = ChannelRunner(Operations(ring), reactor)
        runner.run(this)
        val fd = runner.tcpDial("loopback", 9)
        val reading = launch { runCatching { runner.readAsync(fd) } }
        yield()
        reactor.failNext = true
        assertFailsWith<IllegalStateException> { runner.drain() }
        assertEquals(_l[fd], ring.closed)
        assertEquals(1, ring.released)
        reading.join()
    }
}
