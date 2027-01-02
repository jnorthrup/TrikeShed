package borg.trikeshed.reactor

import borg.trikeshed.lib.*
import borg.trikeshed.torrent.PeerAddress
import borg.trikeshed.torrent.TorrentTcpStream
import borg.trikeshed.userspace.nio.channels.SourcePorts
import kotlinx.coroutines.*
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** [TlsServerElement] on this target's own sockets and crypto, with [Tls13Client] at the other end: what a JVM's interop tests cannot say of a native target. */
class TlsServerLoopbackTest {
    @Test fun anEchoManyAtOnceAndADrain() = runBlocking<Unit>(Dispatchers.Default) {
        val authority = KeyAuthority.generate("loopback")
        val server = TlsServerElement.of(s_["localhost"], { connection ->
            while (true) connection.write(connection.read(65536).also { if (it.isEmpty()) return@of })
        }, coroutineContext + authority)
        val address = PeerAddress("127.0.0.1", SourcePorts.configured().range.random())
        server.listen(address)
        val codec = Tls13CodecBackend()
        suspend fun CoroutineScope.connect(): TlsConnection {
            val client = Tls13Client("localhost", true, s_[authority.anchor], codec.cipherSuites(TlsConfig()), codec.groups(TlsConfig()), emptyList(), KeyAuthority.CLOCK)
            return TlsConnection(TorrentTcpStream.connect(this, address, 5000), Tls13RecordSession(client), this, CompletableDeferred()).also { it.handshake() }
        }
        withTimeout(60_000) {
            (0 until 8).map { i ->
                launch {
                    val text = ByteArray(200_000) { (it * 7 + i).toByte() }
                    val connection = connect()
                    val writer = launch { connection.write(text) }
                    var echoed = ByteArray(0)
                    while (echoed.size < text.size) echoed += connection.read(65536)
                    writer.join()
                    assertContentEquals(text, echoed)
                    connection.close()
                }
            }.joinAll()
            coroutineScope {
                val idle = connect()
                server.drain()
                assertEquals(0, idle.read(1).size)
                idle.close()
                assertFails { connect() }
            }
        }
    }
}
