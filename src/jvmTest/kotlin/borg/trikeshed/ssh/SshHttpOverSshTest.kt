package borg.trikeshed.ssh

import borg.trikeshed.lib._l
import borg.trikeshed.torrent.PeerAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `ssh -W` through [SshServerElement] with [tcpDirect] to a local HTTP server: HTTP over the SSH channel. */
class SshHttpOverSshTest {
    fun onPath(name: String): File? = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
        .flatMap { File(it, name).let { f -> if (f.canExecute()) listOf(f) else listOf(f, File(f.parentFile, "$name.exe")) } }
        .firstOrNull { it.canExecute() }

    @Test fun openSshForwardsHttpThroughTheDirectChannel() = runBlocking(Dispatchers.Default) {
        val ssh = onPath("ssh")
        val keygen = onPath("ssh-keygen")
        assumeTrue(ssh != null && keygen != null, "no OpenSSH client on PATH")
        val http = ServerSocket(0)
        val httpPort = http.localPort
        val serving = launch(Dispatchers.IO) {
            while (true) {
                val socket = try { http.accept() } catch (_: Exception) { break }
                socket.use {
                    it.getInputStream().read(ByteArray(4096))
                    it.getOutputStream().write("HTTP/1.0 200 OK\r\nContent-Length: 10\r\n\r\nhello http".encodeToByteArray())
                }
            }
        }
        val dir = Files.createTempDirectory("trikeshed-http-ssh").toFile()
        val server = SshServerElement(_l[SshEd25519Key.generate()], object : SshAuthenticator {
            override suspend fun publicKey(user: String, key: SshPublicKey) = key == SshPublicKey.parse(File(dir, "id.pub").readText())
        }, SshCommandHandler { _, channel ->
            channel.write("no exec here".encodeToByteArray())
            1
        }, coroutineContext, direct = tcpDirect(this))
        try {
            val identity = File(dir, "id")
            assertEquals(0, ProcessBuilder(keygen!!.path, "-q", "-t", "ed25519", "-N", "", "-f", identity.path).start().waitFor())
            val port = ServerSocket(0).use { it.localPort }
            server.listen(PeerAddress("127.0.0.1", port))
            val process = ProcessBuilder(
                ssh!!.path, "-p", "$port", "-i", identity.path, "-o", "IdentitiesOnly=yes",
                "-o", "StrictHostKeyChecking=no", "-o", "UserKnownHostsFile=${File(dir, "known_hosts").path}", "-o", "BatchMode=yes",
                "-o", "ConnectTimeout=10", "-o", "LogLevel=ERROR", "-W", "127.0.0.1:$httpPort", "127.0.0.1",
            ).redirectErrorStream(true).start()
            // Keep stdin open until the response is read: a client EOF on direct-tcpip ends the tunnel
            // (PeerStream has no half-close), and the HTTP answer would race the close.
            val request = process.outputStream
            request.write("GET / HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n".encodeToByteArray())
            request.flush()
            val response = withContext(Dispatchers.IO) { process.inputStream.readBytes() }.decodeToString()
            request.close()
            assertTrue(process.waitFor(30, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue(), "exit ${process.exitValue()} response: $response")
            assertTrue(response.contains("hello http"), "response: $response")
        } finally {
            server.drain()
            http.close()
            serving.cancel()
            dir.deleteRecursively()
        }
    }
}
