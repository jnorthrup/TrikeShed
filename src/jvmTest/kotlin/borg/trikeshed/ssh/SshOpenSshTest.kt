package borg.trikeshed.ssh

import borg.trikeshed.lib._l
import borg.trikeshed.torrent.PeerAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/** The installed OpenSSH client against [SshServerElement] over loopback TCP, through the userspace uring sockets. */
class SshOpenSshTest {
    fun onPath(name: String): File? = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
        .flatMap { File(it, name).let { f -> if (f.canExecute()) listOf(f) else listOf(f, File(f.parentFile, "$name.exe")) } }
        .firstOrNull { it.canExecute() }

    @Test fun openSshClientRunsACommandUnderEveryCipherMacAndKeyExchange() = runBlocking(Dispatchers.Default) {
        val ssh = onPath("ssh")
        val keygen = onPath("ssh-keygen")
        assumeTrue(ssh != null && keygen != null, "no OpenSSH client on PATH")
        val dir = Files.createTempDirectory("trikeshed-ssh").toFile()
        val server = SshServerElement(_l[SshEd25519Key.generate()], object : SshAuthenticator {
            override suspend fun publicKey(user: String, key: SshPublicKey) = key == SshPublicKey.parse(File(dir, "id.pub").readText())
        }, SshCommandHandler { call, channel ->
            channel.write("hello ${call.command}".encodeToByteArray())
            7
        }, coroutineContext)
        try {
            val identity = File(dir, "id")
            assertEquals(0, ProcessBuilder(keygen!!.path, "-q", "-t", "ed25519", "-N", "", "-f", identity.path).start().waitFor())
            val port = ServerSocket(0).use { it.localPort }
            server.listen(PeerAddress("127.0.0.1", port))
            suspend fun run(vararg options: String): String {
                val process = ProcessBuilder(
                    _l[ssh!!.path, "-p", "$port", "-i", identity.path, "-o", "IdentitiesOnly=yes", "-o", "StrictHostKeyChecking=no",
                        "-o", "UserKnownHostsFile=${File(dir, "known_hosts").path}", "-o", "BatchMode=yes", "-o", "ConnectTimeout=10", "-o", "LogLevel=ERROR"] +
                        options + _l["127.0.0.1", "greet"],
                ).redirectErrorStream(true).start()
                val output = withContext(Dispatchers.IO) { process.inputStream.readBytes() }
                assertEquals(true, process.waitFor(30, TimeUnit.SECONDS))
                assertEquals(7, process.exitValue(), options.joinToString(" "))
                return output.decodeToString()
            }
            assertEquals("hello greet", run())
            for (cipher in SshAlgorithms.cipher) for (mac in SshAlgorithms.mac) {
                assertEquals("hello greet", run("-c", cipher, "-m", mac), "$cipher $mac")
                if (SshAlgorithms.aead(cipher)) break
            }
            for (kex in SshAlgorithms.kex) assertEquals("hello greet", run("-o", "KexAlgorithms=$kex"), kex)
        } finally {
            server.drain()
            dir.deleteRecursively()
        }
    }
}
