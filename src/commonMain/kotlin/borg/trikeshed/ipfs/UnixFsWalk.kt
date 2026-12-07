package borg.trikeshed.ipfs

import borg.trikeshed.ipns.*
import borg.trikeshed.lib.*
import kotlinx.coroutines.*

/**
 * A UnixFS file in order, as `ipfs cat` gives it: raw leaves, dag-pb leaves carrying their bytes (CIDv0 adds), and file
 * nodes whose children are fetched [prefetch] ahead while the earliest is written. Each node's claimed filesize must
 * equal the bytes under it.
 */
object UnixFsWalk {
    /** Writes the file under [root] to [sink], each block from [source]; returns the bytes written. */
    suspend fun file(root: IpnsCid, source: suspend (IpnsCid) -> ByteArray, sink: suspend (ByteArray) -> Unit, prefetch: Int = 8): Long =
        walk(root, source(root), source, sink, prefetch)

    suspend fun walk(cid: IpnsCid, bytes: ByteArray, source: suspend (IpnsCid) -> ByteArray, sink: suspend (ByteArray) -> Unit, prefetch: Int): Long {
        if (cid.codec == IpfsBlock.RAW) { sink(bytes); return bytes.size.toLong() }
        require(cid.codec == IpfsBlock.DAG_PB) { "Not a UnixFS file: codec ${cid.codec}" }
        val node = UnixFsNode.decode(bytes)
        require(node.type == UnixFsNode.FILE || node.type == UnixFsNode.RAW) { "Not a UnixFS file: type ${node.type}" }
        var written = 0L
        if (node.data.isNotEmpty()) { sink(node.data); written += node.data.size }
        coroutineScope {
            val window = ArrayDeque<Join<IpnsCid, Deferred<ByteArray>>>()
            var next = 0
            while (next < node.links.size || window.isNotEmpty()) {
                while (window.size < prefetch && next < node.links.size) node.links[next++].let { link -> window += link j async { source(link) } }
                val (child, pending) = window.removeFirst()
                written += walk(child, pending.await(), source, sink, prefetch)
            }
        }
        node.fileSize?.let { check(it == written.toULong()) { "UnixFS node $cid claims $it bytes, holds $written" } }
        return written
    }
}
