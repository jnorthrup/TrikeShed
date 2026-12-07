package borg.trikeshed.ipfs

import borg.trikeshed.htx.*
import borg.trikeshed.ipns.*
import borg.trikeshed.lib.*
import kotlinx.coroutines.*

/**
 * The IPFS trustless gateway protocol over the HTX client reactor: `?format=raw` for one block, `?format=car` for a
 * whole DAG. Nothing a gateway sends is believed until it hashes to the CID asked for.
 */
class TrustlessGateway(val client: HtxClientReactorElement, val bases: Series<String>, val timeoutMs: Long = 30_000) {
    companion object {
        const val RAW = "application/vnd.ipld.raw"
        const val CAR = "application/vnd.ipld.car"
        /** A CAR read is bounded like a fetch: this many bytes at most. */
        const val MAX_CAR = 256 * 1024 * 1024
    }

    suspend fun get(path: String, accept: String, maxBytes: Int): ByteArray? {
        for (base in bases.view) {
            val response = try {
                client.request(parseHtxRequest(base.trimEnd('/') + path).withHeader("Accept", accept)
                    .copy(timeoutMs = timeoutMs, maxResponseBytes = maxBytes + 65_536))
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                continue
            }
            if (response.status == 200) return response.body.toArray()
        }
        return null
    }

    /** One block, from the first gateway that returns bytes matching [cid]. */
    suspend fun block(cid: IpnsCid, maxBytes: Int = IpfsBlock.MAX_BLOCK): ByteArray? =
        get("/ipfs/$cid?format=raw", RAW, maxBytes)?.takeIf { it.size <= maxBytes && IpfsBlock.verify(cid, it) }

    /** Every block of the DAG under [root], depth first, each checked; null when no gateway answered. */
    suspend fun car(root: IpnsCid, maxBytes: Int = MAX_CAR): Series<Join<IpnsCid, ByteArray>>? =
        get("/ipfs/$root?format=car&dag-scope=all", "$CAR;version=1;order=dfs;dups=n", maxBytes)?.let { CarV1.read(it).b }
}
