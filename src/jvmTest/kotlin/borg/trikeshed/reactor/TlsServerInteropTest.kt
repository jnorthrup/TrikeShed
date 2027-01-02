package borg.trikeshed.reactor

import borg.trikeshed.lib.*
import borg.trikeshed.torrent.PeerAddress
import kotlinx.coroutines.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.test.*

/** [TlsServerElement] under a [KeyAuthority]'s identity, over loopback TCP through the userspace uring sockets, judged by clients that are not ours. */
class TlsServerInteropTest {
    fun onPath(name: String): File? = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).map { File(it, name) }.firstOrNull { it.canExecute() }

    fun run(input: String, vararg command: String): Join<Int, String> {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        process.outputStream.use { it.write(input.encodeToByteArray()) }
        val text = process.inputStream.readBytes().decodeToString()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        return process.exitValue() j text
    }

    /** An HTTP/1.1 answer with the request's first line for a body, [body] bytes after it. */
    fun http(body: Int = 0) = TlsConnectionHandler { connection ->
        var request = ""
        while ("\r\n\r\n" !in request) request += connection.read(4096).also { if (it.isEmpty()) return@TlsConnectionHandler }.decodeToString()
        val text = request.substringBefore("\r\n") + "\n" + "x".repeat(body)
        connection.write("HTTP/1.1 200 OK\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".encodeToByteArray())
    }

    /** [block] with the port of a server for localhost, and its authority's certificate in a file. */
    fun served(
        handler: TlsConnectionHandler, scheme: SignatureScheme = SignatureScheme.ecdsa_secp256r1_sha256,
        block: suspend CoroutineScope.(Int, File, TlsServerElement) -> Unit,
    ) = runBlocking(Dispatchers.Default) {
        val authority = KeyAuthority.generate("TrikeShed test authority", scheme)
        val certificate = Files.createTempFile("authority", ".pem").toFile()
        val server = TlsServerElement.of(s_["localhost", "127.0.0.1"], handler, coroutineContext + authority)
        try {
            certificate.writeText(authority.certificatePem)
            val port = ServerSocket(0).use { it.localPort }
            server.listen(PeerAddress("127.0.0.1", port))
            block(port, certificate, server)
        } finally {
            withTimeout(20_000) { server.drain() }
            certificate.delete()
        }
    }

    @Test fun openSslUnderEverySuiteAndGroup() {
        val openssl = onPath("openssl")
        assumeTrue(openssl != null && Regex("^OpenSSL [3-9]") in run("", openssl.path, "version").b, "no OpenSSL 3 or later on PATH")
        for (scheme in SigningKey.SCHEMES.view) served({ it.write(it.read(4096).decodeToString().uppercase().encodeToByteArray()) }, scheme = scheme) { port, authority, _ ->
            suspend fun client(vararg options: String) = withContext(Dispatchers.IO) {
                // the line ends, its answer comes, and then the input's end closes
                val process = ProcessBuilder(
                    openssl!!.path, "s_client", "-connect", "127.0.0.1:$port", "-servername", "localhost", "-verify_hostname", "localhost",
                    "-verify_return_error", "-x509_strict", "-CAfile", authority.path, *options,
                ).redirectErrorStream(true).start()
                process.outputStream.write("legion\n".encodeToByteArray())
                process.outputStream.flush()
                val text = process.inputStream.readBytes().decodeToString()
                assertTrue(process.waitFor(30, TimeUnit.SECONDS))
                text
            }
            for (suite in _l["TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256"]) {
                val text = client("-ciphersuites", suite)
                assertTrue("Verify return code: 0 (ok)" in text && "LEGION" in text && suite in text, "$scheme $suite\n$text")
            }
            for (group in _l["X25519", "P-256", "P-384", "P-521:P-384"]) {
                val text = client("-groups", group)
                assertTrue("Verify return code: 0 (ok)" in text && "LEGION" in text, "$scheme $group\n$text")
            }
        }
    }

    @Test fun curl() {
        val curl = onPath("curl")
        assumeTrue(curl != null, "no curl on PATH")
        served(http(body = 300_000)) { port, authority, _ ->
            val (code, text) = withContext(Dispatchers.IO) { run("", curl!!.path, "-sS", "--max-time", "20", "--cacert", authority.path, "https://localhost:$port/a") }
            assertEquals(0, code, text.take(400))
            assertEquals("GET /a HTTP/1.1\n" + "x".repeat(300_000), text)
            assertNotEquals(0, withContext(Dispatchers.IO) { run("", curl!!.path, "-sS", "--max-time", "20", "https://localhost:$port/a") }.a, "a client without the authority")
        }
    }

    @Test fun theJdksClientManyAtOnce() = served(http()) { port, authority, _ ->
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("authority", authority.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) })
        }
        val context = SSLContext.getInstance("TLS").apply {
            init(null, TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }.trustManagers, null)
        }
        val answers = (0 until 24).map { i ->
            async(Dispatchers.IO) {
                val connection = URI("https://localhost:$port/$i").toURL().openConnection() as HttpsURLConnection
                connection.sslSocketFactory = context.socketFactory
                connection.inputStream.readBytes().decodeToString()
            }
        }.awaitAll()
        assertEquals((0 until 24).map { "GET /$it HTTP/1.1\n" }, answers)
    }

    @Test fun aDrainLetsAnAnswerBeFinishedAndAnIdlePeerGo() {
        val answering = CompletableDeferred<Unit>()
        val curl = onPath("curl")
        assumeTrue(curl != null, "no curl on PATH")
        served({ connection ->
            connection.read(4096)
            answering.complete(Unit)
            connection.stop.await()
            delay(500) // the listener has closed by now
            connection.write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nlate".encodeToByteArray())
            assertEquals(0, connection.read(1).size)
        }) { port, authority, server ->
            val answer = async(Dispatchers.IO) { run("", curl!!.path, "-sS", "--max-time", "20", "--cacert", authority.path, "https://localhost:$port/") }
            answering.await()
            val idle = Socket("127.0.0.1", port)
            while (server.handshakes.availablePermits == TlsServerElement.MAX_HANDSHAKES) delay(5)
            withTimeout(5_000) { server.drain() }
            assertEquals("late", answer.await().b)
            assertEquals(-1, withContext(Dispatchers.IO) { idle.getInputStream().read() })
            idle.close()
            assertFails { Socket("127.0.0.1", port).close() }
        }
    }
}
