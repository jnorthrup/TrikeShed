package borg.trikeshed.litebike

import borg.trikeshed.litebike.taxonomy.Protocol
import borg.trikeshed.userspace.nio.spi.NioSupervisor
import kotlinx.coroutines.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.*

/**
 * Where the daemon listens. A listener serves whoever can reach it, and this one runs programs, starts terminals and answers psql with
 * no password: with no address named it is the machine itself, and another machine reaches it only by the operator's word
 * (`OROBOROS_BIND`), or through an ssh tunnel to the loopback.
 */
class JvmLitebikeBindAddressTest {
    private fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    /** An address of this machine that is not the loopback, if it has one (a CI box with no network has none). */
    private fun otherAddress(): InetAddress? = NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
        .flatMap { it.inetAddresses.asSequence() }
        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }

    private suspend fun connect(host: String, port: Int): Socket? = withTimeout(10_000) {
        var socket: Socket? = null
        repeat(300) {
            socket = runCatching { Socket(host, port) }.getOrNull()
            if (socket != null) return@withTimeout socket
            delay(10)
        }
        null
    }

    private fun serving(host: String? = null, block: suspend (port: Int, slot: LitebikeListenerElement.ChannelWorkgroupSlot) -> Unit) = runBlocking {
        val port = freePort()
        val owner = SupervisorJob(coroutineContext[Job])
        val scope = CoroutineScope(owner + Dispatchers.IO + NioSupervisor(maxConcurrentIo = 1))
        val listener = LitebikeListenerElement(parentJob = owner).also { it.open() }
        val slot = listener.register(Protocol.Http)
        val binding = scope.launch {
            if (host == null) JvmLitebikeBindAdapter.bindAndServe(listener, port) else JvmLitebikeBindAdapter.bindAndServe(listener, port, host = host)
        }
        try { block(port, slot) } finally {
            binding.cancelAndJoin()
            listener.close()
            owner.cancelAndJoin()
        }
    }

    @Test fun aListenerThatWasNotToldWhereToBindIsReachedFromThisMachineOnly() {
        val other = otherAddress()
        assumeTrue(other != null, "this machine has no address but its loopback")
        serving { port, _ ->
            assertNotNull(connect("127.0.0.1", port), "the machine itself reaches it").close()
            val reached = runCatching { Socket(other!!, port) }
            reached.getOrNull()?.close()
            assertTrue(reached.isFailure, "${other!!.hostAddress}:$port answered: a listener nobody opened is on every interface")
        }
    }

    @Test fun anOperatorWhoNamesTheWildcardIsReachedOnEveryAddress() {
        val other = otherAddress()
        assumeTrue(other != null, "this machine has no address but its loopback")
        serving(host = "0.0.0.0") { port, _ ->
            assertNotNull(connect(other!!.hostAddress, port), "${other.hostAddress}:$port").close()
        }
    }

    @Test fun theSlotIsToldWhoTheRequestCameFrom() = serving { port, slot ->
        val socket = assertNotNull(connect("127.0.0.1", port))
        socket.getOutputStream().apply { write("GET /x HTTP/1.1\r\nHost: x\r\n\r\n".encodeToByteArray()); flush() }
        val message = withTimeout(5_000) { slot.consume() }
        assertEquals("127.0.0.1", message.peer)
        message.respond!!.invoke("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".encodeToByteArray())
        socket.close()
    }

    @Test fun noAddressMeansTheLoopbackAndTheOperatorsWordWins() {
        assertEquals("127.0.0.1", ListenAddress.of(null))
        assertEquals("127.0.0.1", ListenAddress.of("  "))
        assertEquals("0.0.0.0", ListenAddress.of("0.0.0.0"))
        assertEquals("192.168.8.149", ListenAddress.of(" 192.168.8.149 "))
    }

    @Test fun onlyTheMachineItselfIsTheLoopback() {
        for (host in listOf("127.0.0.1", "localhost", "::1", "[::1]", "127.1.2.3")) assertTrue(ListenAddress.isLoopback(host), host)
        for (host in listOf("0.0.0.0", "::", "192.168.8.149", "203.0.113.9")) assertFalse(ListenAddress.isLoopback(host), host)
    }

    @Test fun anIpv6AddressIsBracketedBesideItsPort() {
        assertEquals("127.0.0.1:8888", ListenAddress.socket("127.0.0.1", 8888))
        assertEquals("[::]:5433", ListenAddress.socket("::", 5433))
    }
}
