package borg.trikeshed.ipfs

import borg.trikeshed.ipns.*
import borg.trikeshed.lib.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.*
import kotlinx.coroutines.selects.*
import kotlinx.coroutines.sync.*
import kotlin.coroutines.CoroutineContext

/** A wantlist entry: want the block, or only whether the peer has it (bitswap 1.2 want-have). */
data class BitswapWant(
    val cid: IpnsCid,
    val have: Boolean = false,
    val sendDontHave: Boolean = false,
    val cancel: Boolean = false,
    val priority: Int = 1,
)

/** One bitswap message: wants, blocks (each CID hashed from its bytes on decode), and presences (true HAVE, false DONT_HAVE). */
class BitswapMessage(
    val wants: Series<BitswapWant> = emptySeriesOf(),
    val blocks: Series<Join<IpnsCid, ByteArray>> = emptySeriesOf(),
    val presences: Series<Join<IpnsCid, Boolean>> = emptySeriesOf(),
    val full: Boolean = false,
)

/**
 * The bitswap wire format as Kubo (boxo) speaks it: varint length-prefixed protobuf messages on a stream.
 * Message: wantlist 1 {entries 1 {block 1, priority 2, cancel 3, wantType 4, sendDontHave 5}, full 2}, blocks 2 (1.0),
 * payload 3 {prefix 1, data 2}, blockPresences 4 {cid 1, type 2}, pendingBytes 5.
 */
object Bitswap {
    const val V120 = "/ipfs/bitswap/1.2.0"
    const val V110 = "/ipfs/bitswap/1.1.0"
    val PROTOCOLS: Series<String> = s_[V120, V110]
    const val MAX_MESSAGE = 4 * 1024 * 1024
    /** Kubo answers a want-have with the block itself when the block is no larger than this. */
    const val INLINE = 1024

    /** Encoded for [protocol]: 1.1.0 has no want-have and no presences, so a want-have there asks for the block. */
    fun encode(message: BitswapMessage, protocol: String = V120): ByteArray {
        val presences = protocol == V120
        var out = byteArrayOf()
        if (message.wants.size > 0 || message.full) {
            var list = byteArrayOf()
            for (want in message.wants.view) {
                var entry = IpnsProtobuf.bytes(1, want.cid.bytes)
                if (want.priority != 0) entry += IpnsProtobuf.uint(2, want.priority.toULong())
                if (want.cancel) entry += IpnsProtobuf.uint(3, 1u)
                if (want.have && presences) entry += IpnsProtobuf.uint(4, 1u)
                if (want.sendDontHave && presences) entry += IpnsProtobuf.uint(5, 1u)
                list += IpnsProtobuf.bytes(1, entry)
            }
            if (message.full) list += IpnsProtobuf.uint(2, 1u)
            out += IpnsProtobuf.bytes(1, list)
        }
        for (block in message.blocks.view)
            out += IpnsProtobuf.bytes(3, IpnsProtobuf.bytes(1, IpfsBlock.prefix(block.a)) + IpnsProtobuf.bytes(2, block.b))
        if (presences) for (presence in message.presences.view)
            out += IpnsProtobuf.bytes(4, IpnsProtobuf.bytes(1, presence.a.bytes) + if (presence.b) byteArrayOf() else IpnsProtobuf.uint(2, 1u))
        require(out.size <= MAX_MESSAGE) { "bitswap message exceeds $MAX_MESSAGE bytes" }
        return out
    }

    fun decode(bytes: ByteArray): BitswapMessage {
        val fields = IpnsProtobuf.decode(bytes, MAX_MESSAGE, 1 shl 16)
        val wants = mutableListOf<BitswapWant>()
        val blocks = mutableListOf<Join<IpnsCid, ByteArray>>()
        val presences = mutableListOf<Join<IpnsCid, Boolean>>()
        var full = false
        for (field in fields) when (field.number) {
            1 -> for (part in IpnsProtobuf.decode(field.bytes, MAX_MESSAGE, 1 shl 16)) when (part.number) {
                1 -> {
                    val entry = IpnsProtobuf.decode(part.bytes, MAX_MESSAGE, 16)
                    fun int(number: Int) = entry.lastOrNull { it.number == number && it.wireType == 0 }?.integer ?: 0u
                    val cid = entry.lastOrNull { it.number == 1 && it.wireType == 2 }?.bytes ?: throw IllegalArgumentException("want without a CID")
                    wants += BitswapWant(IpfsBlock.cidAt(cid, 0).a, int(4) == 1uL, int(5) != 0uL, int(3) != 0uL, int(2).toInt())
                }
                2 -> full = part.integer != 0uL
            }
            2 -> {
                require(field.bytes.size <= IpfsBlock.MAX_BLOCK) { "bitswap block exceeds ${IpfsBlock.MAX_BLOCK} bytes" }
                blocks += IpnsCid(IpfsBlock.DAG_PB, IpfsBlock.multihash(IpfsBlock.SHA2_256, field.bytes)!!) j field.bytes
            }
            3 -> {
                val block = IpnsProtobuf.decode(field.bytes, MAX_MESSAGE, 8)
                val prefix = block.lastOrNull { it.number == 1 }?.bytes ?: throw IllegalArgumentException("bitswap block without a prefix")
                val data = block.lastOrNull { it.number == 2 }?.bytes ?: byteArrayOf()
                require(data.size <= IpfsBlock.MAX_BLOCK) { "bitswap block exceeds ${IpfsBlock.MAX_BLOCK} bytes" }
                blocks += IpfsBlock.fromPrefix(prefix, data) j data
            }
            4 -> {
                val presence = IpnsProtobuf.decode(field.bytes, MAX_MESSAGE, 8)
                val cid = presence.lastOrNull { it.number == 1 }?.bytes ?: throw IllegalArgumentException("presence without a CID")
                presences += IpfsBlock.cidAt(cid, 0).a j ((presence.lastOrNull { it.number == 2 }?.integer ?: 0u) == 0uL)
            }
        }
        return BitswapMessage(wants.toSeries(), blocks.toSeries(), presences.toSeries(), full)
    }

    fun frame(message: BitswapMessage, protocol: String = V120): ByteArray =
        encode(message, protocol).let { IpnsEncoding.varint(it.size.toULong()) + it }

    /** The next message on [stream], or null at a clean end between messages. */
    suspend fun receive(stream: Libp2pStream): BitswapMessage? {
        var length = 0
        for (index in 0..3) {
            val read = stream.read(1)
            if (read.isEmpty()) {
                check(index == 0) { "bitswap stream ended inside a length prefix" }
                return null
            }
            val byte = read[0].toInt() and 255
            length = length or ((byte and 127) shl (index * 7))
            if (byte and 128 == 0) {
                require(length in 0..MAX_MESSAGE) { "bitswap message exceeds $MAX_MESSAGE bytes" }
                val message = ByteArray(length)
                var at = 0
                while (at < length) {
                    val part = stream.read(length - at)
                    check(part.isNotEmpty()) { "bitswap stream ended inside a message: $at/$length" }
                    part.copyInto(message, at)
                    at += part.size
                }
                return decode(message)
            }
        }
        throw IllegalArgumentException("bitswap length prefix overflow")
    }

    /** [blocks] and [presences] as messages each within [MAX_MESSAGE]. */
    fun batches(blocks: List<Join<IpnsCid, ByteArray>>, presences: List<Join<IpnsCid, Boolean>>): List<BitswapMessage> {
        val out = mutableListOf<BitswapMessage>()
        var batch = mutableListOf<Join<IpnsCid, ByteArray>>()
        var size = 0
        for (block in blocks) {
            val cost = block.b.size + 128
            if (batch.isNotEmpty() && size + cost > MAX_MESSAGE - 65_536) {
                out += BitswapMessage(blocks = batch.toSeries())
                batch = mutableListOf(); size = 0
            }
            batch += block; size += cost
        }
        out += BitswapMessage(blocks = batch.toSeries(), presences = presences.toSeries())
        return out
    }
}

/**
 * Bitswap 1.2 on a [Libp2pHost], both halves of what Kubo's node does.
 *
 * Serving: wants arriving on any bitswap stream are answered from [store] on this side's own stream to that peer, as
 * Kubo answers: a block, HAVE (or the block itself at most [Bitswap.INLINE] bytes) for want-have, DONT_HAVE when asked for.
 *
 * Fetching: [fetch] sends want-block to one peer and want-have to [helpers] more, all with sendDontHave. A DONT_HAVE or
 * a silence of [timeoutMillis] from the peer asked for the block moves the want-block to a peer that said HAVE, else to
 * the next candidate. Every peer asked gets a cancel when the block arrives or the fetch gives up. Kubo answers on a
 * stream it opens back, so blocks and presences reach [fetch] through the same inbound handler that serves wants.
 */
class BitswapEngine(
    val host: Libp2pHost,
    val store: suspend (IpnsCid) -> ByteArray?,
    val timeoutMillis: Long = 10_000,
    val helpers: Int = 3,
) : CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<BitswapEngine> {
        /** An engine registered on [host] for every bitswap protocol it speaks. */
        suspend fun on(host: Libp2pHost, store: suspend (IpnsCid) -> ByteArray?, timeoutMillis: Long = 10_000): BitswapEngine =
            BitswapEngine(host, store, timeoutMillis).also { engine ->
                for (protocol in Bitswap.PROTOCOLS.view) host.handle(protocol) { connection, name, stream -> engine.inbound(connection, name, stream) }
            }
    }
    override val key: CoroutineContext.Key<*> get() = Key

    /** One wanted CID: the block when it arrives, and each presence as the sending peer's id and HAVE/DONT_HAVE. */
    class Want(val cid: IpnsCid) {
        val block = CompletableDeferred<ByteArray>()
        val presence = Channel<Join<String, Boolean>>(Channel.UNLIMITED)
        var users = 0
    }

    /** This side's long-lived stream to one connection, the protocol it negotiated, and the lock ordering its writes. */
    class Sender(val connection: Libp2pConnection, val protocol: String, val stream: Libp2pStream) {
        val writing = Mutex()
    }

    val table = Mutex()
    val wants = HashMap<IpnsCid, Want>()
    val senders = HashMap<Libp2pConnection, Sender>()

    suspend fun inbound(connection: Libp2pConnection, protocol: String, stream: Libp2pStream) {
        while (true) absorb(connection, Bitswap.receive(stream) ?: return)
    }

    suspend fun absorb(connection: Libp2pConnection, message: BitswapMessage) {
        val from = IpnsEncoding.base58(connection.peerId)
        for (block in message.blocks.view) table.withLock { wants[block.a] }?.block?.complete(block.b)
        for (presence in message.presences.view) table.withLock { wants[presence.a] }?.presence?.trySend(from j presence.b)
        if (message.wants.size > 0) answer(connection, message.wants)
    }

    suspend fun answer(connection: Libp2pConnection, asked: Series<BitswapWant>) {
        val blocks = mutableListOf<Join<IpnsCid, ByteArray>>()
        val presences = mutableListOf<Join<IpnsCid, Boolean>>()
        for (want in asked.view) {
            if (want.cancel) continue
            val bytes = IpfsBlock.inline(want.cid) ?: store(want.cid)
            when {
                bytes == null -> if (want.sendDontHave) presences += want.cid j false
                want.have && bytes.size > Bitswap.INLINE -> presences += want.cid j true
                else -> blocks += want.cid j bytes
            }
        }
        if (blocks.isEmpty() && presences.isEmpty()) return
        for (message in Bitswap.batches(blocks, presences)) send(connection, message)
    }

    suspend fun sender(connection: Libp2pConnection): Sender {
        table.withLock { senders[connection]?.let { return it } }
        val (protocol, stream) = connection.open(Bitswap.PROTOCOLS)
        val created = Sender(connection, protocol, stream)
        val kept = table.withLock {
            senders.keys.filter { it.ended }.forEach { senders.remove(it) }
            senders.getOrPut(connection) { created }
        }
        if (kept !== created) withContext(NonCancellable) { runCatching { stream.close() } }
        // A peer that answers on this stream rather than its own is heard all the same.
        else connection.session.scope.launch { runCatching { inbound(connection, protocol, stream) } }
        return kept
    }

    suspend fun send(connection: Libp2pConnection, message: BitswapMessage) {
        val sender = sender(connection)
        try {
            sender.writing.withLock { sender.stream.write(Bitswap.frame(message, sender.protocol)) }
        } catch (failure: Throwable) {
            table.withLock { if (senders[connection] === sender) senders.remove(connection) }
            withContext(NonCancellable) { runCatching { sender.stream.close() } }
            throw failure
        }
    }

    /** [cid]'s bytes from the first of [peers] that has it, checked against the CID; null when none gave it. */
    suspend fun fetch(cid: IpnsCid, peers: Series<Libp2pPeer>): ByteArray? {
        IpfsBlock.inline(cid)?.let { return it }
        val want = table.withLock { wants.getOrPut(cid) { Want(cid) }.also { it.users++ } }
        val asked = LinkedHashMap<String, Libp2pConnection>()
        try {
            val queue = ArrayDeque(peers.view.toList())
            val haves = ArrayDeque<String>()
            suspend fun next(): Libp2pConnection? {
                while (true) {
                    haves.removeFirstOrNull()?.let { id -> return asked.getValue(id) }
                    val peer = queue.removeFirstOrNull() ?: return null
                    try {
                        return host.connect(peer).also { asked[IpnsEncoding.base58(it.peerId)] = it }
                    } catch (failure: Exception) {
                        currentCoroutineContext().ensureActive()
                    }
                }
            }
            /** Peers asked that have not answered with a presence yet. */
            val silent = mutableSetOf<String>()
            suspend fun ask(connection: Libp2pConnection, have: Boolean): Boolean = try {
                send(connection, BitswapMessage(s_[BitswapWant(cid, have = have, sendDontHave = true)]))
                silent += IpnsEncoding.base58(connection.peerId); true
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive(); false
            }
            suspend fun block(): Libp2pConnection? {
                while (true) next()?.let { if (ask(it, have = false)) return it } ?: return null
            }
            var current = block() ?: return null
            repeat(helpers) { next()?.let { ask(it, have = true) } }
            var grace = false
            while (true) {
                val event = withTimeoutOrNull(timeoutMillis) {
                    select<Join<ByteArray?, Join<String, Boolean>?>> {
                        want.block.onAwait { it j null }
                        want.presence.onReceive { null j it }
                    }
                }
                val block = event?.a
                if (block != null) return block.takeIf { IpfsBlock.verify(cid, it) }
                val presence = event?.b
                presence?.let { silent -= it.a }
                val moveOn = when {
                    presence == null -> true
                    presence.b -> { if (presence.a != IpnsEncoding.base58(current.peerId) && presence.a !in haves) haves += presence.a; false }
                    else -> presence.a == IpnsEncoding.base58(current.peerId)
                }
                if (!moveOn) continue
                val replacement = block()
                if (replacement != null) { current = replacement; grace = false; continue }
                // Nobody left to ask for the block: one more window for a silent peer's HAVE or a late block.
                if (grace || silent.isEmpty()) return null
                grace = true
            }
        } finally {
            withContext(NonCancellable) {
                table.withLock { if (--want.users == 0) wants.remove(cid) }
                for (connection in asked.values) withTimeoutOrNull(timeoutMillis) {
                    runCatching { send(connection, BitswapMessage(s_[BitswapWant(cid, cancel = true)])) }
                }
            }
        }
    }
}
