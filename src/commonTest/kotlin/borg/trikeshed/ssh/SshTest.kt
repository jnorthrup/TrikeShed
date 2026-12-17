package borg.trikeshed.ssh

import borg.trikeshed.context.nuid.Nonce
import borg.trikeshed.context.nuid.Subnet
import borg.trikeshed.context.nuid.nuid
import borg.trikeshed.lib._l
import borg.trikeshed.lib.j
import borg.trikeshed.torrent.PeerAddress
import borg.trikeshed.torrent.PeerStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/** An in-memory [PeerStream] end that hands the peer its bytes in [chunk]-sized pieces, as a socket's partial reads do. */
class MemoryWire(val inbound: Channel<ByteArray>, val outbound: Channel<ByteArray>, val chunk: Int) : PeerStream {
    override val address: PeerAddress? = null
    var pending = ByteArray(0)

    override suspend fun read(maxBytes: Int): ByteArray {
        if (pending.isEmpty()) pending = inbound.receiveCatching().getOrNull() ?: return ByteArray(0)
        val count = minOf(maxBytes, pending.size)
        return pending.copyOf(count).also { pending = pending.copyOfRange(count, pending.size) }
    }

    override suspend fun write(bytes: ByteArray) {
        var at = 0
        while (at < bytes.size) {
            val count = minOf(chunk, bytes.size - at)
            outbound.send(bytes.copyOfRange(at, at + count))
            at += count
        }
    }

    override suspend fun close() {
        outbound.close()
    }
}

fun memoryWires(chunk: Int): Pair<MemoryWire, MemoryWire> {
    val toServer = Channel<ByteArray>(Channel.UNLIMITED)
    val toClient = Channel<ByteArray>(Channel.UNLIMITED)
    return MemoryWire(toClient, toServer, chunk) to MemoryWire(toServer, toClient, chunk)
}

class SshTest {
    /** A throwaway ed25519 key made by ssh-keygen for this test only: `ssh-keygen -l` reads its fingerprint as below. */
    val fixture = (
        "-----BEGIN OPENSSH PRIVATE KEY-----\n" +
        "b3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAMwAAAAtzc2gtZW\n" +
        "QyNTUxOQAAACA6gYLhj9v1c8Mg0+xGEId/6yHbUMcwegEDWsazPXs0eAAAAJjnA1Lu5wNS\n" +
        "7gAAAAtzc2gtZWQyNTUxOQAAACA6gYLhj9v1c8Mg0+xGEId/6yHbUMcwegEDWsazPXs0eA\n" +
        "AAAEDv/6MI+uykjgP4VYXSt0LCsWrmc1Ps6scCka1pQWthmDqBguGP2/VzwyDT7EYQh3/r\n" +
        "IdtQxzB6AQNaxrM9ezR4AAAADnRyaWtlc2hlZC10ZXN0AQIDBAUGBw==\n" +
        "-----END OPENSSH PRIVATE KEY-----\n"
        )
    val fixtureFingerprint = "SHA256:eYI1FaLjNKaf6z1gt5421jhVOFEwXp9C/ikL5hKMJos"
    val fixturePublic = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDqBguGP2/VzwyDT7EYQh3/rIdtQxzB6AQNaxrM9ezR4 trikeshed-test"

    val hostKey = SshEd25519Key.generate()
    val userKey = SshEd25519Key.generate()

    val authenticator = object : SshAuthenticator {
        override suspend fun password(user: String, password: String) = user == "jim" && password == "secret"
        override suspend fun publicKey(user: String, key: SshPublicKey) = user == "jim" && key == userKey.publicKey
    }

    val handler = SshCommandHandler { call, channel ->
        when (call.command) {
            "cat" -> {
                while (true) channel.write((channel.read() ?: break).bytes)
                0
            }
            "hello" -> {
                channel.write("hello ${call.environment["LANG"] ?: "-"}".encodeToByteArray())
                0
            }
            else -> {
                channel.write("no ${call.command}".encodeToByteArray(), 1)
                3
            }
        }
    }

    /** A client connected to a server over one in-memory pair, both under the test scope. */
    suspend fun kotlinx.coroutines.CoroutineScope.pair(
        chunk: Int = 1500,
        preference: SshPreference = SshPreference(),
        rekeyBytes: Long = 1L shl 30,
        credentials: List<SshCredential> = _l[SshCredential.Key(userKey)],
        policy: SshHostKeyPolicy = SshHostKeyPolicy.pinned(hostKey.publicKey.fingerprint),
        direct: SshDirectHandler? = null,
        handler: SshCommandHandler = this@SshTest.handler,
        wrapServer: (PeerStream) -> PeerStream = { it },
    ): Pair<SshConnection, SshConnection> {
        val (clientWire, serverWire) = memoryWires(chunk)
        val server = CompletableDeferred<SshConnection>()
        launch { server.completeWith(runCatching { SshConnection.accept(this@pair, wrapServer(serverWire), _l[hostKey], authenticator, handler, direct, preference, rekeyBytes) }) }
        val client = SshConnection.connect(this, clientWire, "jim", credentials, policy, preference, rekeyBytes)
        return client to server.await()
    }


    @Test fun mpintAndNameListFollowRfc4251() {
        assertContentEquals("00000000".hexBytes(), SshWriter().mpint(ByteArray(0)).bytes())
        assertContentEquals("0000000809a378f9b2e332a7".hexBytes(), SshWriter().mpint("09a378f9b2e332a7".hexBytes()).bytes())
        assertContentEquals("000000020080".hexBytes(), SshWriter().mpint("80".hexBytes()).bytes())
        assertContentEquals("000000097a6c69622c6e6f6e65".hexBytes(), SshWriter().nameList(_l["zlib", "none"]).bytes())
        assertContentEquals("80".hexBytes(), SshReader("000000020080".hexBytes()).mpint())
    }

    @Test fun openSshPrivateKeyFileGivesItsPublicKeyAndFingerprint() {
        val key = SshEd25519Key.parse(fixture)
        assertEquals(fixtureFingerprint, key.publicKey.fingerprint)
        assertEquals(SshPublicKey.parse(fixturePublic), key.publicKey)
        val signature = key.sign("data".encodeToByteArray())
        assertTrue(key.publicKey.verify("data".encodeToByteArray(), signature))
        assertTrue(!key.publicKey.verify("other".encodeToByteArray(), signature))
    }

    @Test fun everyCipherAndMacCarriesAnExecThroughFragmentedReads() = runTest {
        val input = ByteArray(100_000) { (it * 31 + it / 251).toByte() }
        for (cipher in SshAlgorithms.cipher) for (mac in SshAlgorithms.mac) {
            val (client, server) = pair(chunk = 777, preference = SshPreference(cipher = _l[cipher], mac = _l[mac]))
            val result = client.exec("cat", input)
            assertContentEquals(input, result.stdout, "$cipher $mac")
            assertEquals(0, result.exitStatus)
            client.drain()
            server.join()
            if (SshAlgorithms.aead(cipher)) break
        }
    }

    @Test fun everyKeyExchangeAndHostKeyAlgorithmAgrees() = runTest {
        for (kex in SshAlgorithms.kex) {
            val (client, server) = pair(preference = SshPreference(kex = _l[kex], hostKey = _l["ssh-ed25519"]))
            assertEquals("hello -", client.exec("hello").stdout.decodeToString(), kex)
            client.drain()
            server.join()
        }
    }

    @Test fun stderrAndExitStatusReachTheClient() = runTest {
        val (client, server) = pair()
        val result = client.exec("unknown")
        assertEquals("no unknown", result.stderr.decodeToString())
        assertEquals(3, result.exitStatus)
        client.drain()
        server.join()
    }

    @Test fun rekeyingMidTransferKeepsTheStreamIntact() = runTest {
        val input = ByteArray(400_000) { (it * 7 + it / 13).toByte() }
        val (client, server) = pair(rekeyBytes = 30_000)
        val first = client.transport.outCodec
        val result = client.exec("cat", input)
        assertContentEquals(input, result.stdout)
        assertNotSame(first, client.transport.outCodec)
        client.drain()
        server.join()
    }

    @Test fun passwordAuthenticationAndRefusals() = runTest {
        val (client, server) = pair(credentials = _l[SshCredential.Password("secret")])
        assertEquals("hello -", client.exec("hello").stdout.decodeToString())
        client.drain()
        server.join()

        val wrong = assertFailsWith<SshException> { pair(credentials = _l[SshCredential.Password("wrong")]) }
        assertEquals(SshDisconnectReason.NO_MORE_AUTH_METHODS_AVAILABLE, wrong.reason)
        val stranger = assertFailsWith<SshException> { pair(credentials = _l[SshCredential.Key(SshEd25519Key.generate())]) }
        assertEquals(SshDisconnectReason.NO_MORE_AUTH_METHODS_AVAILABLE, stranger.reason)
        val later = pair(credentials = _l[SshCredential.Password("wrong"), SshCredential.Key(userKey)])
        assertEquals(0, later.first.exec("cat").exitStatus)
        later.first.drain()
        later.second.join()
    }

    @Test fun hostKeyPolicyDecidesTheConnection() = runTest {
        val refused = assertFailsWith<SshException> { pair(policy = SshHostKeyPolicy.pinned(fixtureFingerprint)) }
        assertEquals(SshDisconnectReason.HOST_KEY_NOT_VERIFIABLE, refused.reason)
    }

    @Test fun aWireThatCannotCloseDoesNotStopTheDrain() = runTest {
        // What a socket ring that was closed before the server element's watcher got to its connection does in close(): throws (S70).
        val (client, server) = pair(wrapServer = { wire ->
            object : PeerStream by wire {
                override suspend fun close() {
                    wire.close()
                    throw IllegalStateException("Uring is draining or closed")
                }
            }
        })
        val drained = runCatching { server.drain() }
        assertTrue(drained.isSuccess, "drain: ${drained.exceptionOrNull()}")
        server.join()
        client.drain()
    }

    @Test fun directTcpipPumpsBothWaysAndRefusesWithoutAHandler() = runTest {
        val (client, server) = pair(direct = SshDirectHandler { host, port, _, _ ->
            val (near, far) = memoryWires(100)
            launch {
                while (true) {
                    val bytes = far.read(1000)
                    if (bytes.isEmpty()) break
                    far.write("$host:$port ".encodeToByteArray() + bytes)
                }
            }
            near
        })
        val channel = client.openDirect("target.example", 7)
        channel.write("ping".encodeToByteArray())
        assertEquals("target.example:7 ping", channel.read()!!.bytes.decodeToString())
        channel.eof()
        channel.close()
        client.drain()
        server.join()

        val (bare, bareServer) = pair()
        assertFailsWith<SshException> { bare.openDirect("target.example", 7) }
        bare.drain()
        bareServer.join()
    }

    @Test fun concentricElementGatesByCapabilityAndSubnetThenDrains() = runTest {
        val (connection, server) = pair()
        val scope = SshScope(Subnet.parse("local"), SshCapability("ssh.gateway.lan", 2222))
        val element = SshClientElement(scope, connection)
        val inside = nuid(scope.capability, Nonce.RandomBytes(16), Subnet.parse("local.node1"))
        val ok = element.invoke(inside j ("exec" j "hello".encodeToByteArray()))
        assertEquals("ok", ok.b.a)
        assertEquals("hello -", ok.b.b.decodeToString())
        val failed = element.invoke(inside j ("exec" j "unknown".encodeToByteArray()))
        assertEquals("error", failed.b.a)
        val outside = nuid(scope.capability, Nonce.RandomBytes(16), Subnet.parse("wan.foreign"))
        assertEquals("error", element.invoke(outside j ("exec" j "hello".encodeToByteArray())).b.a)
        element.drain()
        server.join()
    }

    @Test fun strictKexRefusesAnIgnoreAheadOfKexInit() = runTest {
        val (attackerWire, serverWire) = memoryWires(4096)
        val server = SshTransport(serverWire, true, hostKeys = _l[hostKey])
        val outcome = CompletableDeferred<SshException>()
        launch { outcome.complete(assertFailsWith<SshException> { server.handshake() }) }
        attackerWire.write("SSH-2.0-attacker\r\n".encodeToByteArray())
        val client = SshTransport(attackerWire, false)
        client.sendLock.lock()
        client.writePacket(SshWriter().byte(SshMessageNumber.IGNORE.code).string(ByteArray(0)).bytes())
        client.writePacket(client.kexInit(true))
        assertEquals(SshDisconnectReason.PROTOCOL_ERROR, outcome.await().reason)
    }

    @Test fun aSessionCarriesEnvPtyAndSubsystem() = runTest {
        var seen: SshCall? = null
        val (client, server) = pair(handler = SshCommandHandler { call, channel ->
            seen = call
            channel.write("${call.pty?.term}:${call.pty?.columns}x${call.pty?.rows} ${call.environment["LANG"]}".encodeToByteArray())
            0
        })
        val channel = client.openSession()
        assertTrue(channel.request("env", data = SshWriter().string("LANG").string("en_US.UTF-8").bytes()))
        assertTrue(channel.request("pty-req", data = SshWriter().string("xterm-256color").uint32(120).uint32(40).uint32(0).uint32(0).string(ByteArray(0)).bytes()))
        assertTrue(channel.request("subsystem", data = SshWriter().string("sftp").bytes()))
        val output = SshWriter()
        while (true) {
            val data = channel.read() ?: break
            output.raw(data.bytes)
        }
        channel.closed.await()
        assertEquals("xterm-256color:120x40 en_US.UTF-8", output.bytes().decodeToString())
        assertEquals("subsystem", seen?.kind)
        assertEquals("sftp", seen?.command)
        client.drain()
        server.join()
    }

    @Test fun manyChannelsRunAtOnce() = runTest {
        val (client, server) = pair()
        val results = (1..6).map { n ->
            async {
                val input = ByteArray(20_000) { (it + n).toByte() }
                n to client.exec("cat", input)
            }
        }.awaitAll()
        for ((n, result) in results) {
            assertEquals(0, result.exitStatus)
            assertContentEquals(ByteArray(20_000) { (it + n).toByte() }, result.stdout, "channel $n")
        }
        client.drain()
        server.join()
    }

    @Test fun moreInputThanTheWindowHoldsComesBackThroughTheWindow() = runTest {
        val input = ByteArray(6 shl 20) { (it * 17 + it / 251).toByte() }
        val (client, server) = pair()
        val result = client.exec("cat", input)
        assertEquals(0, result.exitStatus)
        assertContentEquals(input, result.stdout)
        client.drain()
        server.join()
    }

    @Test fun anUnknownChannelRequestIsRefused() = runTest {
        val (client, server) = pair()
        val channel = client.openSession()
        assertFalse(channel.request("bogus", true, ByteArray(0)))
        channel.close()
        client.drain()
        server.join()
    }

    @Test fun anUnknownChannelTypeIsRefusedAtOpen() = runTest {
        val (client, server) = pair()
        val failure = assertFailsWith<SshException> { client.open("bogus") }
        assertEquals(SshDisconnectReason.SERVICE_NOT_AVAILABLE, failure.reason)
        client.drain()
        server.join()
    }

    @Test fun tooManyAuthenticationFailuresEndTheConnection() = runTest {
        val failure = assertFailsWith<SshException> { pair(credentials = List(6) { SshCredential.Password("wrong") }) }
        assertEquals(SshDisconnectReason.NO_MORE_AUTH_METHODS_AVAILABLE, failure.reason)
    }

    @Test fun withNoCommonAlgorithmTheExchangeIsRefused() = runTest {
        val failure = assertFailsWith<SshException> { pair(preference = SshPreference(kex = _l["bogus"])) }
        assertEquals(SshDisconnectReason.KEY_EXCHANGE_FAILED, failure.reason)
    }

    @Test fun aPeerThatIsNotSsh2IsRefused() = runTest {
        val (clientWire, serverWire) = memoryWires(4096)
        val server = SshTransport(serverWire, true, hostKeys = _l[hostKey])
        val outcome = async { assertFailsWith<SshException> { server.handshake() } }
        clientWire.write("SSH-1.5-old\r\n".encodeToByteArray())
        assertEquals(SshDisconnectReason.PROTOCOL_ERROR, outcome.await().reason)
    }

    @Test fun anIdentificationLineOver255BytesIsRefused() = runTest {
        val (clientWire, serverWire) = memoryWires(4096)
        val server = SshTransport(serverWire, true, hostKeys = _l[hostKey])
        val outcome = async { assertFailsWith<SshException> { server.handshake() } }
        clientWire.write(("SSH-2.0-" + "x".repeat(300) + "\r\n").encodeToByteArray())
        assertEquals(SshDisconnectReason.PROTOCOL_ERROR, outcome.await().reason)
    }

    fun String.hexBytes(): ByteArray = ByteArray(length / 2) { substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
