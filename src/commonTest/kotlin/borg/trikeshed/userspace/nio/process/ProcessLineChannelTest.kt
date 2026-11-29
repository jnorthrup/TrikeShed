package borg.trikeshed.userspace.nio.process

import borg.trikeshed.userspace.nio.channels.spi.ProcessOperations
import borg.trikeshed.userspace.nio.channels.spi.ProcessOutput
import borg.trikeshed.userspace.nio.channels.spi.ProcessPipes
import borg.trikeshed.userspace.nio.channels.spi.ProcessResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** An exchange admitted to the channel is answered or failed, whichever way its worker ends. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProcessLineChannelTest {
    /** A child that never answers: its stdout read waits until cancelled, its stderr is empty. */
    private class Silent : ProcessPipes {
        var closed = false
        override suspend fun write(bytes: ByteArray) {}
        override suspend fun read(output: ProcessOutput, bytes: ByteArray): Int =
            if (output == ProcessOutput.Stderr) -1 else awaitCancellation()
        override suspend fun closeInput() {}
        override suspend fun awaitExit(): Int = 0
        override suspend fun close() { closed = true }
    }

    private class Operations(private val pipes: ProcessPipes) : ProcessOperations {
        override suspend fun exec(command: String, args: List<String>, stdin: ByteArray?, env: Map<String, String>): ProcessResult =
            error("exec is not part of this fixture")
        override suspend fun open(command: String, args: List<String>, env: Map<String, String>): ProcessPipes = pipes
    }

    @Test
    fun anExchangeHandedToAWorkerTheMonitorCancelsStillFails() = runTest {
        val pipes = Silent()
        val gate = CompletableDeferred<Unit>()
        val channel = ProcessLineChannel.open(CoroutineScope(coroutineContext + Operations(pipes)), "child", monitor = { gate.await(); error("monitor failed") })
        runCurrent()
        // The monitor's resume is queued first, then the request is handed to the parked worker: the monitor cancels the worker
        // before the worker's receive continues, so the receive drops the request it was handed.
        gate.complete(Unit)
        val reply = async(start = CoroutineStart.UNDISPATCHED) { runCatching { channel.exchange("ping") } }
        advanceUntilIdle()
        try {
            assertTrue(reply.isCompleted, "the admitted exchange waits for a worker that no longer exists")
            assertTrue(reply.await().isFailure)
        } finally {
            runCatching { channel.drain() }
        }
        assertTrue(pipes.closed)
    }
}
