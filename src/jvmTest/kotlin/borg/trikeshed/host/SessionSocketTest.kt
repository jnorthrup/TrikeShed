package borg.trikeshed.host

import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SessionSocketTest {
    private val socket = Files.createTempDirectory("host").resolve("s.sock")

    @AfterTest
    fun cleanup() {
        Files.deleteIfExists(socket)
    }

    @Test
    fun theSocketServesRequestsAndKeepsState() {
        thread(isDaemon = true) { serveSession(socket.toString()) }
        var tries = 0
        while (!Files.exists(socket) && tries++ < 200) Thread.sleep(10)

        SocketChannel.open(UnixDomainSocketAddress.of(socket)).use { ch ->
            val reader = Channels.newReader(ch, Charsets.UTF_8.newDecoder(), -1).buffered()
            val writer = Channels.newWriter(ch, Charsets.UTF_8.newEncoder(), -1).buffered()
            fun ask(text: String): SessionMessage.Reply {
                writer.write(SessionWire.encode(SessionMessage.Request("1", text)))
                writer.write("\n")
                writer.flush()
                return SessionWire.decode(reader.readLine()) as SessionMessage.Reply
            }
            assertEquals("hi\n", ask("echo hi").out)
            ask("cd /a")
            assertEquals("/a\n", ask("pwd").out) // the connection keeps the session's state
            assertEquals(2, ask("echo \$(unclosed").code) // a refusal is code 2
        }
    }
}
