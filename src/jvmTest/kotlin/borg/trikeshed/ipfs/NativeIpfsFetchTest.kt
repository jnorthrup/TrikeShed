package borg.trikeshed.ipfs

import borg.trikeshed.cas.*
import borg.trikeshed.htx.*
import borg.trikeshed.ipns.*
import borg.trikeshed.job.CasStore
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.spi.JvmChannelOperations
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.*

/**
 * The native fetch against a peer that answers as Kubo does, with no network beyond loopback: bitswap 1.2 over yamux on
 * a reactor TCP connection, DHT provider lookup, and the trustless gateway through the HTX client reactor.
 * The peer here is TrikeShed's own server half; plaintext stands in for libp2p TLS, which needs a TLS server this repo
 * does not have.
 */
class NativeIpfsFetchTest {
    /** The 174-leaf-plus-one file UnixFsFileTest pins to Kubo 0.43.1's root: a two-level DAG. */
    val content = ByteArray(174 * 262_144 + 1000) { ((it * 7 + it / 1000) % 256).toByte() }
    val blocks = UnixFsFile.blocks(content)
    val root = blocks.last().cid
    val kuboRoot = "bafybeieurkti35apgebuk3yinrbaqy5g57k6vwomcnkncixpi25sk73y7m"

    fun peerId(seed: Int): ByteArray =
        IpnsEncoding.multihash(0u, IpnsEncoding.publicKey(Ed25519.publicKey(ByteArray(32) { (seed + it).toByte() })))

    /** A blocking loopback socket as a libp2p stream: the accepting side of the test, outside the reactor. */
    class SocketStream(val socket: Socket) : Libp2pStream {
        override suspend fun read(maxBytes: Int): ByteArray = withContext(Dispatchers.IO) {
            val buffer = ByteArray(maxBytes)
            val count = socket.getInputStream().read(buffer)
            if (count < 0) ByteArray(0) else buffer.copyOf(count)
        }
        override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) { socket.getOutputStream().write(bytes); socket.getOutputStream().flush() }
        override suspend fun close() = withContext(Dispatchers.IO) { socket.close() }
    }

    val plaintext: Libp2pSecurity = { wire, _, _ -> wire }

    /** A serving host on a loopback port: every connection it accepts negotiates yamux and joins its pool. */
    class Server(val host: Libp2pHost, val cas: CasStore, val engine: BitswapEngine, val socket: ServerSocket, val accepting: Job, val peer: Libp2pPeer)

    suspend fun CoroutineScope.server(id: ByteArray, client: ByteArray, cas: CasStore): Server {
        val host = Libp2pHost(JvmChannelOperations(), plaintext, IpnsEncoding.publicKey(ByteArray(32) { 1 }))
        val engine = BitswapEngine.on(host, NativeContextBlockExchange.served(cas))
        val socket = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val accepting = launch(Dispatchers.IO) {
            while (true) {
                val wire = SocketStream(try { socket.accept() } catch (closed: java.net.SocketException) { break })
                launch {
                    Libp2pMultistream.respond(wire, _s[Yamux.PROTOCOL])
                    host.attach(client, wire, initiator = false)
                }
            }
        }
        val address = IpnsDhtAddresses.encode("/ip4/127.0.0.1/tcp/${socket.localPort}")
        return Server(host, cas, engine, socket, accepting, Libp2pPeer(id, s_[address]))
    }

    suspend fun Server.stop() {
        socket.close(); accepting.cancelAndJoin(); host.drain()
    }

    /** The whole file over bitswap from a fixed peer, every block checked; the root matches the one Kubo computes. */
    @Test fun fileOverBitswap(): Unit = runBlocking {
        assertEquals(kuboRoot, root.toString())
        val served = CasStore.inMemory().also { cas -> blocks.forEach { cas.put(it.bytes) } }
        val clientId = peerId(7)
        val server = server(peerId(3), clientId, served)
        val client = Libp2pHost(JvmChannelOperations(), plaintext, IpnsEncoding.publicKey(ByteArray(32) { 2 }))
        try {
            val engine = BitswapEngine.on(client, NativeContextBlockExchange.served(CasStore.inMemory()), timeoutMillis = 5_000)
            val local = CasStore.inMemory()
            val exchange = NativeContextBlockExchange(local, engine, peers = s_[server.peer])
            val out = ByteArrayOutputStream()
            val written = withTimeout(120_000) { exchange.file(root, content.size.toLong()) { out.write(it) } }
            assertEquals(content.size.toLong(), written)
            assertContentEquals(content, out.toByteArray())
            // Admitted locally: the same blocks again need no peer.
            assertContentEquals(blocks.first().bytes, NativeContextBlockExchange(local).fetch(blocks.first().cid, IpfsBlock.MAX_BLOCK))
            // A block the peer lacks ends on its DONT_HAVE, not on a timeout.
            val absent = IpnsCid.raw("absent".encodeToByteArray())
            val started = java.lang.System.nanoTime()
            assertFailsWith<BlockUnavailable> { exchange.fetch(absent, IpfsBlock.MAX_BLOCK) }
            assertTrue(java.lang.System.nanoTime() - started < 4_000_000_000L, "DONT_HAVE should end the fetch before the 5 s want timeout")
        } finally {
            client.drain(); server.stop()
        }
    }

    /** No fixed peer: the DHT's GET_PROVIDERS names the provider, as Kubo's routing would, and bitswap fetches from it. */
    @Test fun providersFromDht(): Unit = runBlocking {
        val leaf = blocks.first()
        val served = CasStore.inMemory().also { it.put(leaf.bytes) }
        val clientId = peerId(9)
        val server = server(peerId(5), clientId, served)
        server.host.handle(IpnsDhtCodec.PROTOCOL) { _, _, stream ->
            val asked = IpnsDhtCodec.receive(stream)
            val answer = if (asked.type == IpnsDhtType.GET_PROVIDERS && asked.key.contentEquals(leaf.cid.multihash))
                IpnsDhtMessage(IpnsDhtType.GET_PROVIDERS, asked.key, providerPeers = s_[server.peer])
            else IpnsDhtMessage(asked.type, asked.key)
            stream.write(IpnsDhtCodec.frame(answer))
        }
        val client = Libp2pHost(JvmChannelOperations(), plaintext, IpnsEncoding.publicKey(ByteArray(32) { 4 }))
        try {
            val engine = BitswapEngine.on(client, NativeContextBlockExchange.served(CasStore.inMemory()), timeoutMillis = 5_000)
            val dht = IpnsDht(client, Ed25519, s_[server.peer], IpnsDhtLimits(allowPrivateAddresses = true))
            assertEquals(_l[IpnsEncoding.base58(server.peer.id)], dht.findProviders(leaf.cid.multihash, 1).view.map { IpnsEncoding.base58(it.id) })
            val exchange = NativeContextBlockExchange(CasStore.inMemory(), engine, dht)
            assertContentEquals(leaf.bytes, withTimeout(30_000) { exchange.fetch(leaf.cid, IpfsBlock.MAX_BLOCK) })
        } finally {
            client.drain(); server.stop()
        }
    }

    /** A trustless gateway serving `?format=car` and `?format=raw`, reached through the HTX client reactor. */
    class Gateway(val blocks: List<UnixFsFile.Block>, val root: IpnsCid, val tamper: Boolean = false) : HtxRouteService {
        fun varint(value: Int) = IpnsEncoding.varint(value.toULong())
        fun car(): ByteArray {
            val link = byteArrayOf(0) + root.bytes
            val header = byteArrayOf(0xa2.toByte(), 0x65) + "roots".encodeToByteArray() + byteArrayOf(0x81.toByte(), 0xd8.toByte(), 0x2a, 0x58, link.size.toByte()) +
                link + byteArrayOf(0x67) + "version".encodeToByteArray() + byteArrayOf(1)
            var out = varint(header.size) + header
            for (block in blocks.reversed()) (block.cid.bytes + block.bytes).let { out += varint(it.size) + it }
            return out
        }
        override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
            val path = request.target.requestPath
            val cid = IpnsCid.parse(path.removePrefix("/ipfs/").substringBefore('?'))
            val body = when {
                path.endsWith("format=car&dag-scope=all") && cid == root -> car()
                path.endsWith("format=raw") -> blocks.firstOrNull { it.cid == cid }?.bytes?.let { if (tamper) it.copyOf().also { b -> b[0] = (b[0] + 1).toByte() } else it }
                else -> null
            }
            val response = if (body == null) HtxResponse(404) else HtxResponse(200, ByteSeries(body))
            return state.copy(response = response) j emptySeriesOf()
        }
    }

    @Test fun fileFromGatewayCar(): Unit = runBlocking {
        val small = content.copyOf(600_000)
        val dag = UnixFsFile.blocks(small)
        assertEquals("bafybeidh42iuxnkp36ctqtqy2zyvqxc7neubdyj4i76iuiybugfjsmrshe", dag.last().cid.toString())
        val client = HtxClientReactorElement(Gateway(dag, dag.last().cid))
        val exchange = NativeContextBlockExchange(CasStore.inMemory(), gateway = TrustlessGateway(client, s_["https://gateway.invalid"]))
        val out = ByteArrayOutputStream()
        assertEquals(small.size.toLong(), exchange.file(dag.last().cid, small.size.toLong()) { out.write(it) })
        assertContentEquals(small, out.toByteArray())
    }

    @Test fun gatewayRawIsChecked(): Unit = runBlocking {
        val leaf = UnixFsFile.blocks(content.copyOf(1000)).single()
        assertEquals("bafkreiej6t7vnis52hnqnjgomazwan3v24c7xfxtb6djg4z755qcuhffgi", leaf.cid.toString())
        val honest = NativeContextBlockExchange(CasStore.inMemory(),
            gateway = TrustlessGateway(HtxClientReactorElement(Gateway(_l[leaf], leaf.cid)), s_["https://gateway.invalid"]))
        assertContentEquals(leaf.bytes, honest.fetch(leaf.cid, 1000))
        assertFailsWith<BlockTooLarge> { NativeContextBlockExchange(honest.cas).fetch(leaf.cid, 999) }
        val lying = NativeContextBlockExchange(CasStore.inMemory(),
            gateway = TrustlessGateway(HtxClientReactorElement(Gateway(_l[leaf], leaf.cid, tamper = true)), s_["https://gateway.invalid"]))
        assertFailsWith<BlockUnavailable> { lying.fetch(leaf.cid, 1000) }
    }

    /** Bitswap 1.2 messages survive the wire format both ways, and a block's CID is computed from its bytes. */
    @Test fun bitswapCodec() {
        val leaf = blocks.first()
        val message = BitswapMessage(
            s_[BitswapWant(root, have = true, sendDontHave = true), BitswapWant(leaf.cid, cancel = true)],
            s_[leaf.cid j leaf.bytes],
            s_[root j true, IpnsCid.raw(byteArrayOf(1)) j false])
        val decoded = Bitswap.decode(Bitswap.encode(message))
        assertEquals(_l[BitswapWant(root, have = true, sendDontHave = true), BitswapWant(leaf.cid, cancel = true)], decoded.wants.view.toList())
        assertEquals(leaf.cid, decoded.blocks[0].a)
        assertContentEquals(leaf.bytes, decoded.blocks[0].b)
        assertEquals(_l[root j true, IpnsCid.raw(byteArrayOf(1)) j false].map { it.pair }, decoded.presences.view.map { it.pair })
    }
}
