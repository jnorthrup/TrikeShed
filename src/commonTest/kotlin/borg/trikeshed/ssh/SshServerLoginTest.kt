package borg.trikeshed.ssh

import borg.trikeshed.lib._l
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What [SshServerElement] does with a wire that has not logged in (ledger row S85). Nothing a wire sends has been checked until it
 * authenticates, yet it holds a descriptor and a coroutine from the moment it is accepted: a peer that connects and says nothing, or
 * stops halfway through the key exchange, kept both for as long as it liked, and any number of them could. The server now drops a wire
 * that has not authenticated in the login grace (120 s) and closes a wire at once when the maximum logging in (10) are already waiting;
 * a wire that has authenticated holds no slot. The time is the test scheduler's, so the 120 s take no time here.
 */
class SshServerLoginTest {
    private val hostKey = SshEd25519Key.generate()
    private val userKey = SshEd25519Key.generate()
    private val authenticator = object : SshAuthenticator {
        override suspend fun publicKey(user: String, key: SshPublicKey) = user == "jim" && key == userKey.publicKey
    }
    private val sessions = SshCommandHandler { _, _ -> 0 }

    private fun TestScope.server() = SshServerElement(_l[hostKey], authenticator, sessions, coroutineContext)

    /** Reads this end until the other end has closed, as a socket reads to the end of its stream; the bytes it got. */
    private suspend fun MemoryWire.readToEnd(): Int {
        var total = 0
        while (true) {
            val bytes = read(1 shl 16)
            if (bytes.isEmpty()) return total
            total += bytes.size
        }
    }

    /** A wire that is closed on the server's side: what its client end reads ends within [millis] of virtual time. */
    private suspend fun MemoryWire.endsWithin(millis: Long): Boolean = withTimeoutOrNull(millis) { readToEnd(); true } == true

    @Test fun aWireThatSaysNothingIsDisconnectedAtTheLoginGrace() = runTest {
        val server = server()
        try {
            val (client, wire) = memoryWires(1500)
            val job = server.serve(wire)
            val ended = withTimeoutOrNull(130_000) { job.join(); true }
            assertEquals(true, ended, "the wire of a peer that said nothing was still held after 130 s of virtual time")
            assertTrue(currentTime in 120_000..121_000, "it was dropped at $currentTime ms, not at the login grace of 120 s")
            assertTrue(client.endsWithin(1_000), "the server did not close its end")
        } finally {
            server.supervisor.cancel()
        }
    }

    @Test fun theWireAfterTheLastFreeLoginSlotIsClosedBeforeItIsRead() = runTest {
        val server = server()
        try {
            val waiting = List(SshServerElement.MAX_STARTUPS) { memoryWires(1500) }
            val held = waiting.map { server.serve(it.second) }
            runCurrent()
            assertTrue(held.none { it.isCompleted }, "a wire inside the limit was refused")
            val (client, extra) = memoryWires(1500)
            val refused = server.serve(extra)
            runCurrent()
            assertTrue(refused.isCompleted, "the ${SshServerElement.MAX_STARTUPS + 1}th wire still logging in was admitted")
            assertEquals(0L, currentTime, "it was refused after $currentTime ms, not at once")
            assertTrue(client.endsWithin(1_000), "the refused wire was not closed")
            // the slots come back when those logins end: after the grace the next wire is waited for again
            withTimeoutOrNull(130_000) { held.forEach { it.join() }; true }
            val later = server.serve(memoryWires(1500).second)
            runCurrent()
            assertFalse(later.isCompleted, "the slots did not come back when the logins ended")
        } finally {
            server.supervisor.cancel()
        }
    }

    @Test fun aWireThatHasLoggedInHoldsNoSlot() = runTest {
        val server = server()
        val clients = ArrayList<SshConnection>()
        try {
            // one more connection than there are slots, every one of them authenticated and still open
            repeat(SshServerElement.MAX_STARTUPS + 1) {
                val (clientWire, serverWire) = memoryWires(1500)
                server.serve(serverWire)
                clients += SshConnection.connect(
                    this, clientWire, "jim", _l[SshCredential.Key(userKey)], SshHostKeyPolicy.pinned(hostKey.publicKey.fingerprint),
                )
            }
            val waiting = server.serve(memoryWires(1500).second)
            runCurrent()
            assertFalse(waiting.isCompleted, "a wire was refused while only logged-in connections were open")
        } finally {
            clients.forEach { runCatching { it.drain() } }
            server.supervisor.cancel()
        }
    }

    @Test fun theLimitsAreTheServersOwn() = runTest {
        val server = SshServerElement(_l[hostKey], authenticator, sessions, coroutineContext, loginGraceMillis = 5_000, maxStartups = 1)
        try {
            val first = server.serve(memoryWires(1500).second)
            val refused = server.serve(memoryWires(1500).second)
            runCurrent()
            assertFalse(first.isCompleted, "the one wire inside the limit was refused")
            assertTrue(refused.isCompleted, "a second wire was admitted with one slot")
            assertEquals(true, withTimeoutOrNull(10_000) { first.join(); true }, "the wire was held past a login grace of 5 s")
            assertEquals(5_000L, currentTime)
        } finally {
            server.supervisor.cancel()
        }
    }
}
