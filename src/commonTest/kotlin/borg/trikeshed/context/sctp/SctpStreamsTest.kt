package borg.trikeshed.sctp

import kotlin.random.Random
import kotlin.test.*

/**
 * Streams (RFC 9260 §6.5): the handshake agrees the least both ends offer; a whole message on one stream goes up while
 * a chunk of another stream is still missing below it, and a stream's own messages keep their order. One stream stays
 * the default and sends what it always sent.
 */
class SctpStreamsTest {
    class Wire : SctpSink {
        val sent = ArrayList<ByteArray>()
        override fun send(path: SctpPath, packet: ByteArray, length: Int) { sent += packet.copyOf(length) }
        fun take(): List<ByteArray> = sent.toList().also { sent.clear() }
    }

    class Upper : SctpUpper {
        val messages = ArrayList<String>()
        var closed = 0
        override fun associated(tcb: SctpTcb) {}
        override fun message(tcb: SctpTcb, ppid: Ppid, bytes: ByteArray, offset: Int, length: Int) {
            messages += "${tcb.inStream}:${bytes.decodeToString(offset, offset + length)}"
        }
        override fun closed(tcb: SctpTcb) { closed++ }
    }

    /** A client table offering [clientStreams] and a server table offering [serverStreams], the handshake done. */
    class Link(clientStreams: Int, serverStreams: Int, rwnd: Int = 1 shl 20) {
        val clientWire = Wire()
        val serverWire = Wire()
        val serverUpper = Upper()
        val clientUpper = Upper()
        val client = SctpTcbTable(6000, clientUpper, clientWire, ByteArray(32) { 1 }, random = Random(1), streams = clientStreams)
        val server = SctpTcbTable(5000, serverUpper, serverWire, ByteArray(32) { 2 }, rwnd = rwnd, random = Random(2), streams = serverStreams)
        val now = 1_000_000L
        val clientTcb: SctpTcb = client.connect(0, 5000, now)
        val serverTcb: SctpTcb
        val writer = SctpPacketWriter(ByteArray(1452))

        init {
            repeat(3) { exchange() }
            serverTcb = server.tags[clientTcb.peerTag] ?: error("the handshake did not reach the server")
        }

        fun exchange() {
            client.flush(now)
            for (p in clientWire.take()) server.receive(p, p.size, 0, now)
            server.flush(now)
            for (p in serverWire.take()) client.receive(p, p.size, 0, now)
        }

        /** One DATA chunk of the client's, sealed, handed to the server. */
        fun data(tsnOffset: Int, stream: Int, ssn: Int, flags: Int, text: String) {
            val payload = text.encodeToByteArray()
            writer.begin(6000, 5000, serverTcb.localTag)
            writer.data(clientTcb.localInitTsn + tsnOffset, stream, ssn, 0, flags, payload, 0, payload.size)
            server.receive(writer.buffer, writer.seal(), 0, now)
        }

        /** The window the server's next SACK advertises. */
        fun advertised(): Int {
            server.markDirty(serverTcb); serverTcb.sackDue = true
            server.flush(now)
            val p = serverWire.take().last()
            var rwnd = -1
            p.forEachChunk(p.size) { type, _, at, _ -> if (type == ChunkType.SACK) rwnd = p.sackRwnd(at) }
            return rwnd
        }
    }

    @Test fun handshakeAgreesTheLeast() {
        val p = Link(8, 4)
        assertEquals(4, p.clientTcb.streams)
        assertEquals(4, p.serverTcb.streams)
        val one = Link(1, 1)
        assertEquals(1, one.clientTcb.streams)
        assertEquals(1, Link(8, 1).serverTcb.streams)
    }

    /** One stream sends stream 0 and SSN 0 in every DATA chunk, as before streams. */
    @Test fun oneStreamSendsWhatItAlwaysSent() {
        val p = Link(1, 1)
        repeat(2) { p.client.send(p.clientTcb, 7, "m$it".encodeToByteArray(), 0, 2) }
        p.client.flush(p.now)
        val sids = ArrayList<String>()
        for (packet in p.clientWire.take()) packet.forEachChunk(packet.size) { type, _, at, _ ->
            if (type == ChunkType.DATA) sids += "${packet.dataStream(at)}/${packet.dataSsn(at)}"
        }
        assertEquals(listOf("0/0", "0/0"), sids)
    }

    @Test fun aMessageOfAnotherStreamPassesTheGap() {
        val p = Link(4, 4)
        p.data(1, 2, 0, DataFlags.WHOLE, "two")
        assertEquals(listOf("2:two"), p.serverUpper.messages, "stream 2 does not wait for the chunk missing below it")
        p.data(0, 1, 0, DataFlags.WHOLE, "one")
        assertEquals(listOf("2:two", "1:one"), p.serverUpper.messages)
        assertEquals(0, p.serverTcb.oooCount)
        assertEquals(p.clientTcb.localInitTsn + 1, p.serverTcb.cumTsn)
    }

    @Test fun aStreamKeepsItsOwnOrder() {
        val p = Link(4, 4)
        p.data(1, 1, 1, DataFlags.WHOLE, "second")
        p.data(2, 3, 0, DataFlags.WHOLE, "other")
        assertEquals(listOf("3:other"), p.serverUpper.messages, "the second of stream 1 waits for its first")
        p.data(0, 1, 0, DataFlags.WHOLE, "first")
        assertEquals(listOf("3:other", "1:first", "1:second"), p.serverUpper.messages)
    }

    @Test fun aFragmentedMessagePassesTheGapWhole() {
        val p = Link(4, 4)
        p.data(3, 2, 0, DataFlags.E, "c")
        p.data(1, 2, 0, DataFlags.B, "a")
        assertEquals(emptyList(), p.serverUpper.messages)
        p.data(2, 2, 0, 0, "b")
        assertEquals(listOf("2:abc"), p.serverUpper.messages)
        assertEquals(0, p.serverTcb.oooBytes, "a message gone up gives its bytes back to the window")
        p.data(0, 1, 0, DataFlags.WHOLE, "x")
        assertEquals(listOf("2:abc", "1:x"), p.serverUpper.messages)
        assertEquals(0, p.serverTcb.oooCount)
    }

    /** Messages the client table sends on streams carry their own SSNs and arrive on their streams. */
    @Test fun sentOnStreams() {
        val p = Link(4, 4)
        p.client.send(p.clientTcb, 0, "a".encodeToByteArray(), 0, 1, stream = 1)
        p.client.send(p.clientTcb, 0, "b".encodeToByteArray(), 0, 1, stream = 1)
        p.client.send(p.clientTcb, 0, "c".encodeToByteArray(), 0, 1, stream = 3)
        p.exchange()
        assertEquals(listOf("1:a", "1:b", "3:c"), p.serverUpper.messages)
        assertFailsWith<IllegalArgumentException> { p.client.send(p.clientTcb, 0, "d".encodeToByteArray(), 0, 1, stream = 4) }
    }

    @Test fun aStreamNotAgreedEndsTheAssociation() {
        val p = Link(4, 4)
        p.data(0, 4, 0, DataFlags.WHOLE, "nope")
        assertEquals(emptyList(), p.serverUpper.messages)
        assertEquals(1, p.serverUpper.closed)
    }

    /** What the layer above holds closes the window; past it, chunks are dropped, and giving bytes back reopens it. */
    @Test fun takenClosesTheWindow() {
        val p = Link(4, 4, rwnd = 4000)
        assertEquals(4000, p.advertised())
        p.data(0, 1, 0, DataFlags.WHOLE, "x".repeat(1000))
        p.server.taken(p.serverTcb, 3500)
        assertEquals(500, p.advertised())
        p.data(1, 1, 1, DataFlags.WHOLE, "y".repeat(1000))
        assertEquals(1, p.serverUpper.messages.size, "a chunk past the window is dropped")
        p.server.taken(p.serverTcb, -3500)
        p.server.flush(p.now)
        val update = p.serverWire.take()
        assertEquals(1, update.size, "an opened window is told at once")
        p.data(1, 1, 1, DataFlags.WHOLE, "y".repeat(1000))
        assertEquals(2, p.serverUpper.messages.size)
    }
}
