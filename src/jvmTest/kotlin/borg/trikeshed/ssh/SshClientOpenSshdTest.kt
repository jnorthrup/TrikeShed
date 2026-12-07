package borg.trikeshed.ssh

import borg.trikeshed.lib._l
import borg.trikeshed.torrent.PeerAddress
import borg.trikeshed.torrent.TorrentTcpStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The TrikeShed client against a real OpenSSH sshd on a high port: the half [SshOpenSshTest] does not cover.
 * sshd runs as the current user with its own host key, authorized_keys and pid file in a temp dir.
 */
class SshClientOpenSshdTest {
    fun onPath(name: String): File? = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).map { File(it, name) }.firstOrNull { it.canExecute() }

    @Test fun theClientExecutesAgainstRealSshd() = runBlocking(Dispatchers.Default) {
        val sshd = File("/usr/sbin/sshd").takeIf { it.canExecute() }
        val keygen = onPath("ssh-keygen")
        assumeTrue(sshd != null && keygen != null, "no sshd or ssh-keygen on this host")
        val dir = Files.createTempDirectory("trikeshed-sshd").toFile()
        val hostKey = File(dir, "host_key")
        val userKey = File(dir, "user_key")
        assertEquals(0, ProcessBuilder(keygen!!.path, "-q", "-t", "ed25519", "-N", "", "-f", hostKey.path).start().waitFor())
        assertEquals(0, ProcessBuilder(keygen.path, "-q", "-t", "ed25519", "-N", "", "-f", userKey.path).start().waitFor())
        File(dir, "authorized_keys").writeText(File(dir, "user_key.pub").readText())
        val port = ServerSocket(0).use { it.localPort }
        File(dir, "sshd_config").writeText(
            """
            Port $port
            ListenAddress 127.0.0.1
            HostKey ${hostKey.path}
            AuthorizedKeysFile ${File(dir, "authorized_keys").path}
            PasswordAuthentication no
            PubkeyAuthentication yes
            UsePAM no
            StrictModes no
            PidFile ${File(dir, "sshd.pid").path}
            LogLevel DEBUG1
            """.trimIndent())
        val sshdProcess = ProcessBuilder(sshd!!.path, "-D", "-e", "-f", File(dir, "sshd_config").path).start()
        try {
            var ready = false
            repeat(100) {
                if (!ready) {
                    ready = runCatching { Socket("127.0.0.1", port).close() }.isSuccess
                    if (!ready) Thread.sleep(50)
                }
            }
            assertTrue(ready, "sshd did not listen on $port")
            val wire = TorrentTcpStream.connect(this, PeerAddress("127.0.0.1", port), 5000)
            val hostPublic = SshEd25519Key.parse(hostKey.readText())
            val connection = SshConnection.connect(
                this, wire, System.getProperty("user.name"),
                _l[SshCredential.Key(SshEd25519Key.parse(userKey.readText()))],
                SshHostKeyPolicy.pinned(hostPublic.publicKey.fingerprint))
            try {
                val result = connection.exec("echo hello-sshd")
                assertEquals(0, result.exitStatus)
                assertTrue(result.stdout.decodeToString().contains("hello-sshd"), result.stdout.decodeToString())
            } finally {
                connection.drain()
            }
        } finally {
            sshdProcess.destroy()
            dir.deleteRecursively()
        }
    }
}
