package borg.trikeshed.sctp

import kotlin.random.Random
import kotlin.test.*

/**
 * What a peer that finished the handshake can make the receiver keep. Chunks ahead of order, and the pieces of one
 * message that never ends, stay in memory until the gap fills or the message ends. The table advertises its receive
 * window ([SctpTcbTable.rwnd]) and holds no more ahead of order than that, and puts no message together past [SctpTcbTable.maxMessage].
 */
class SctpReceiveBoundsTest {
    /** The most chunks a table holds ahead of order for one association. */
    private val HELD_LIMIT = 4096

    private class Wire : SctpSink {
        private val sent = ArrayList<ByteArray>()
        override fun send(path: SctpPath, packet: ByteArray, length: Int) { sent += packet.copyOf(length) }
        fun take(): List<ByteArray> = sent.toList().also { sent.clear() }
    }

    private class Upper : SctpUpper {
        val messages = ArrayList<ByteArray>()
        var closed = 0
        override fun associated(tcb: SctpTcb) {}
        override fun message(tcb: SctpTcb, ppid: Ppid, bytes: ByteArray, offset: Int, length: Int) { messages += bytes.copyOfRange(offset, offset + length) }
        override fun closed(tcb: SctpTcb) { closed++ }
    }

    /** A client table and a server table joined by in-memory wires, the handshake done; [serverTcb] is the receiver under test. */
    private class Link {
        val clientWire = Wire()
        val serverWire = Wire()
        val serverUpper = Upper()
        val client = SctpTcbTable(6000, Upper(), clientWire, ByteArray(32) { 1 }, random = Random(1))
        val server = SctpTcbTable(5000, serverUpper, serverWire, ByteArray(32) { 2 }, random = Random(2))
        var now = 1_000_000L
        val clientTcb: SctpTcb
        val serverTcb: SctpTcb
        /** The TSN the client's first DATA chunk would carry. */
        val firstTsn: Tsn

        init {
            clientTcb = client.connect(0, 5000, now)
            firstTsn = clientTcb.localInitTsn
            repeat(3) {
                for (p in clientWire.take()) server.receive(p, p.size, 0, now)
                for (p in serverWire.take()) client.receive(p, p.size, 0, now)
                client.flush(now)
                server.flush(now)
            }
            serverTcb = server.tags[clientTcb.peerTag] ?: error("the handshake did not reach the server")
            check(serverTcb.state == SctpState.ESTABLISHED) { "server ${serverTcb.state}" }
        }

        private val writer = SctpPacketWriter(ByteArray(1452))

        /** One DATA chunk as the client's packet would carry it, sealed, handed to the server. */
        fun data(tsn: Tsn, flags: Int, payload: ByteArray) {
            writer.begin(6000, 5000, serverTcb.localTag)
            writer.data(tsn, 0, 0, 0, flags, payload, 0, payload.size)
            val length = writer.seal()
            server.receive(writer.buffer, length, 0, now)
        }

        fun held(): Int = (0 until serverTcb.oooCount).sumOf { serverTcb.oooData[it]!!.size }
    }

    @Test fun chunksAheadOfOrderAreHeldAndDeliveredInOrderWhenTheGapFills() {
        val p = Link()
        for (k in 3 downTo 1) p.data(p.firstTsn + k, DataFlags.WHOLE, ByteArray(10) { k.toByte() })
        assertEquals(0, p.serverUpper.messages.size, "nothing is delivered across the gap")
        assertEquals(3, p.serverTcb.oooCount)
        p.data(p.firstTsn, DataFlags.WHOLE, ByteArray(10) { 0 })
        assertEquals(listOf(0, 1, 2, 3), p.serverUpper.messages.map { it[0].toInt() })
        assertEquals(0, p.serverTcb.oooCount)
    }

    @Test fun fragmentsOutOfOrderMakeOneMessage() {
        val p = Link()
        p.data(p.firstTsn + 2, DataFlags.E, ByteArray(3) { 3 })
        p.data(p.firstTsn + 1, 0, ByteArray(3) { 2 })
        p.data(p.firstTsn, DataFlags.B, ByteArray(3) { 1 })
        assertEquals(1, p.serverUpper.messages.size)
        assertContentEquals(byteArrayOf(1, 1, 1, 2, 2, 2, 3, 3, 3), p.serverUpper.messages[0])
    }

    @Test fun whatIsHeldAheadOfOrderStaysWithinTheReceiveWindow() {
        val p = Link()
        val payload = ByteArray(1000)
        // The chunk at firstTsn never comes; 20,000 chunks of 1,000 bytes (20 MB) arrive behind it.
        for (k in 1..20_000) p.data(p.firstTsn + k, DataFlags.WHOLE, payload)
        assertTrue(p.held() <= p.server.rwnd, "holding ${p.held()} bytes against a window of ${p.server.rwnd}")
        assertEquals(SctpState.ESTABLISHED, p.serverTcb.state, "a chunk that does not fit is dropped, the association is not")
        // What was held is still delivered in order once the gap fills.
        val held = p.serverTcb.oooCount
        p.data(p.firstTsn, DataFlags.WHOLE, payload)
        assertEquals(held + 1, p.serverUpper.messages.size)
    }

    @Test fun theNumberOfChunksHeldAheadOfOrderIsBoundedWhateverTheirSize() {
        val p = Link()
        // Chunks with one byte each cost the window almost nothing, and each takes a slot in four sorted arrays.
        for (k in 1..20_000) p.data(p.firstTsn + k, DataFlags.WHOLE, ByteArray(1))
        assertTrue(p.serverTcb.oooCount <= HELD_LIMIT, "holding ${p.serverTcb.oooCount} chunks")
    }

    @Test fun aMessageThatNeverEndsIsRefusedAtTheLongestMessage() {
        val p = Link()
        val piece = ByteArray(1400)
        var tsn = p.firstTsn
        p.data(tsn++, DataFlags.B, piece)
        // 3,200 more pieces without an E: 4.5 MB against a longest message of 4 MiB.
        for (k in 1..3200) p.data(tsn++, 0, piece)
        assertTrue(p.serverTcb.reasmLength <= p.server.maxMessage, "reassembling ${p.serverTcb.reasmLength} bytes against a longest message of ${p.server.maxMessage}")
        assertEquals(SctpState.CLOSED, p.serverTcb.state, "the association is aborted")
        assertEquals(1, p.serverUpper.closed)
        assertEquals(0, p.serverUpper.messages.size, "a half message is never delivered")
    }

    @Test fun aMessageUnderTheLongestIsDeliveredWhole() {
        val p = Link()
        val piece = ByteArray(1400) { 7 }
        var tsn = p.firstTsn
        p.data(tsn++, DataFlags.B, piece)
        for (k in 1..500) p.data(tsn++, 0, piece)
        p.data(tsn++, DataFlags.E, piece)
        assertEquals(1, p.serverUpper.messages.size)
        assertEquals(502 * 1400, p.serverUpper.messages[0].size)
        assertEquals(SctpState.ESTABLISHED, p.serverTcb.state)
    }
}
