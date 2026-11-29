package borg.trikeshed.sctp

import borg.trikeshed.lib.j
import borg.trikeshed.userspace.UringOp
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.channels.sockaddrIpv4
import borg.trikeshed.userspace.nio.channels.spi.ChannelOperations
import borg.trikeshed.userspace.nio.channels.spi.ChannelResult
import borg.trikeshed.userspace.nio.channels.spi.ReactorOperations
import borg.trikeshed.userspace.nio.channels.spi.ReactorSignal
import borg.trikeshed.userspace.reactor.Interest
import kotlin.random.Random
import kotlin.test.*
import kotlin.time.Duration

/**
 * The addresses a port keeps. Every datagram from an address no association owns used to take a slot of [SctpUdpPort.paths]
 * for good, before its checksum was looked at, and every later datagram from another address searched them all: a stream
 * of datagrams from changing ports grew the list without end and slowed every datagram that followed.
 */
class SctpUdpPortPathsTest {
    private class Ring : ChannelOperations.ChannelHandle {
        /** Each datagram the port sent: the packet, then its 28-byte address, as the ring would read them. */
        val sent = ArrayList<ByteArray>()
        lateinit var port: SctpUdpPort
        override val id = 0
        override fun read(buffer: ByteBuffer, offset: Long) = -1
        override fun write(buffer: ByteBuffer, offset: Long) = -1
        override fun sendmsg(fd: Int, datagram: ByteBuffer, userData: Long, flags: Int): Int {
            sent += port.windows[userData.toInt()].copyOf(datagram.limit())
            return 0
        }
        override fun submit() = 0
        override fun wait(minComplete: Int): List<ChannelResult> = emptyList()
    }

    private class Channels(val ring: Ring) : ChannelOperations {
        override fun openChannel(entries: Int): ChannelOperations.ChannelHandle = ring
    }

    private object Silent : ReactorOperations {
        override fun register(fd: Int, interests: Set<Interest>, userData: Long) {}
        override fun deregister(fd: Int) {}
        override suspend fun poll(timeout: Duration): List<ReactorSignal> = emptyList()
    }

    private class Wire : SctpSink {
        private val sent = ArrayList<ByteArray>()
        override fun send(path: SctpPath, packet: ByteArray, length: Int) { sent += packet.copyOf(length) }
        fun take(): List<ByteArray> = sent.toList().also { sent.clear() }
    }

    private class Upper : SctpUpper {
        override fun associated(tcb: SctpTcb) {}
        override fun message(tcb: SctpTcb, ppid: Ppid, bytes: ByteArray, offset: Int, length: Int) {}
        override fun closed(tcb: SctpTcb) {}
    }

    private val ring = Ring()
    private val port = SctpUdpPort(Channels(ring), Silent, byteArrayOf(10, 0, 0, 1) j 5000, Upper(), ByteArray(32) { 2 }, half = 4)
        .also { ring.port = it }
    private val clientWire = Wire()
    private val client = SctpTcbTable(6000, Upper(), clientWire, ByteArray(32) { 1 }, random = Random(1))
    private var now = 1_000_000L

    private fun address(a: Int, port: Int): ByteArray = sockaddrIpv4(byteArrayOf(10, 1, (a shr 8).toByte(), a.toByte()), port)

    /** One datagram of [length] bytes from [from] into receive window 0, as a wake would hand it to the port. */
    private fun arrive(packet: ByteArray, length: Int, from: ByteArray) {
        val w = port.windows[0]
        packet.copyInto(w, 0, 0, length)
        w.fill(0, port.window - UringOp.DATAGRAM_ADDRESS, port.window)
        from.copyInto(w, port.window - UringOp.DATAGRAM_ADDRESS)
        port.idleCount = 0
        port.receive(0, length, now)
    }

    @Test fun datagramsFromStrangersKeepNoAddress() {
        val noise = Random(7)
        for (k in 0 until 5000) {
            val packet = noise.nextBytes(64)
            arrive(packet, packet.size, address(k, 1024 + k % 60000))
        }
        assertEquals(5000L, port.table.dropped, "every one of them is refused")
        assertEquals(0, port.table.count)
        assertTrue(port.paths.size <= 1, "${port.paths.size} addresses kept for 5,000 refused datagrams")
    }

    @Test fun anInitIsAnsweredToItsSourceAndAnAssociationKeepsThatAddress() {
        val a = address(1, 6000)
        val tcb = client.connect(0, 5000, now)
        val init = clientWire.take().single()
        arrive(init, init.size, a)
        val reply = ring.sent.removeAt(0)
        assertContentEquals(a, reply.copyOfRange(reply.size - UringOp.DATAGRAM_ADDRESS, reply.size - UringOp.DATAGRAM_ADDRESS + a.size), "the INIT ACK goes to the INIT's source")
        assertEquals(0, port.table.count, "an INIT creates no association")
        assertTrue(port.paths.size <= 1, "and keeps no address")

        val ack = reply.copyOf(reply.size - UringOp.DATAGRAM_ADDRESS)
        client.receive(ack, ack.size, 0, now)
        client.flush(now)
        val echo = clientWire.take().single()
        arrive(echo, echo.size, a)
        port.table.flush(now)
        assertEquals(1, port.table.count)
        val server = port.table.tags[tcb.peerTag] ?: error("no association for the client's tag")
        assertNotEquals(SctpUdpPort.SCRATCH, server.path, "the association's path is its own")
        assertContentEquals(a, port.paths[server.path].copyOf(a.size))
        assertEquals(2, port.paths.size, "the scratch slot and the association's address")
        val cookieAck = ring.sent.removeAt(0)
        assertContentEquals(a, cookieAck.copyOfRange(cookieAck.size - UringOp.DATAGRAM_ADDRESS, cookieAck.size - UringOp.DATAGRAM_ADDRESS + a.size), "the COOKIE ACK goes to the association's address")
    }

    /** The handshake from [a] through the port: the association the port's table made for it. */
    private fun associate(a: ByteArray): Pair<SctpTcb, SctpTcb> {
        val clientTcb = client.connect(0, 5000, now)
        val init = clientWire.take().single()
        arrive(init, init.size, a)
        val reply = ring.sent.removeAt(0)
        val ack = reply.copyOf(reply.size - UringOp.DATAGRAM_ADDRESS)
        client.receive(ack, ack.size, 0, now)
        client.flush(now)
        val echo = clientWire.take().single()
        arrive(echo, echo.size, a)
        port.table.flush(now)
        ring.sent.clear()
        return clientTcb to (port.table.tags[clientTcb.peerTag] ?: error("no association for the client's tag"))
    }

    private fun dataFrom(tag: VerificationTag, tsn: Tsn): Pair<ByteArray, Int> {
        val writer = SctpPacketWriter(ByteArray(1452))
        writer.begin(6000, 5000, tag)
        writer.data(tsn, 0, 0, 0, DataFlags.WHOLE, ByteArray(8), 0, 8)
        val length = writer.seal()
        return writer.buffer to length
    }

    @Test fun anAssociationFollowsItsPeerToANewAddressOnlyWithItsTag() {
        val a = address(1, 6000)
        val b = address(2, 6000)
        val (clientTcb, server) = associate(a)
        val kept = port.paths.size
        val stray = dataFrom(server.localTag xor 1, clientTcb.localInitTsn)
        arrive(stray.first, stray.second, b)
        assertEquals(kept, port.paths.size, "a datagram that names no association keeps nothing")
        assertContentEquals(a, port.paths[server.path].copyOf(a.size))
        val own = dataFrom(server.localTag, clientTcb.localInitTsn)
        arrive(own.first, own.second, b)
        assertContentEquals(b, port.paths[server.path].copyOf(b.size), "the association follows a datagram that carries its tag")
        assertEquals(kept + 1, port.paths.size)
        val next = dataFrom(server.localTag, clientTcb.localInitTsn + 1)
        arrive(next.first, next.second, b)
        assertEquals(kept + 1, port.paths.size, "the second datagram from there finds the address")
    }
}
