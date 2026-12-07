package borg.trikeshed.kernel

import borg.trikeshed.lib.Join
import borg.trikeshed.lib.get
import borg.trikeshed.lib.j
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel

/**
 * Parent-node seeding: a new node with access to a parent pulls exactly the block ranges it lacks,
 * instead of replicating the parent whole. The exchange is transport-agnostic channels; an SCTP
 * stream (or an SSH channel carrying one) is one pair of them.
 */

/** One block-range request on the wire: `block <lba> <count>`. */
fun blockRequest(lba: Long, count: Int): ByteArray = "block $lba $count".encodeToByteArray()

/** The range a request names, or null when the text is not one. */
fun blockRequest(bytes: ByteArray): Join<Long, Int>? {
    val parts = bytes.decodeToString().trim().split(' ')
    if (parts.size != 3 || parts[0] != "block") return null
    val lba = parts[1].toLongOrNull() ?: return null
    val count = parts[2].toIntOrNull() ?: return null
    if (lba < 0 || count < 0) return null
    return lba j count
}

/** Parent side: answer every `block` request read from [requests] with the member's bytes, until it closes. */
suspend fun serveBlocks(pool: StoragePool, requests: ReceiveChannel<ByteArray>, responses: SendChannel<ByteArray>) {
    val member = pool.members[0]
    for (request in requests) {
        val range = blockRequest(request) ?: continue
        responses.send(member.read(range.a, range.b))
    }
}

/** New node side: ask for one range and return its answer. */
suspend fun pullBlocks(requests: SendChannel<ByteArray>, responses: ReceiveChannel<ByteArray>, lba: Long, count: Int): ByteArray {
    requests.send(blockRequest(lba, count))
    return responses.receive()
}

/** Parent side over one SCTP stream (or any StreamHandle): answers until the peer closes its send side. */
suspend fun serveBlocks(pool: StoragePool, stream: borg.trikeshed.context.StreamHandle) {
    serveBlocks(pool, stream.recv, stream.send)
}

/** New node side over one SCTP stream: one range request and its answer. */
suspend fun pullBlocks(stream: borg.trikeshed.context.StreamHandle, lba: Long, count: Int): ByteArray =
    pullBlocks(stream.send, stream.recv, lba, count)
