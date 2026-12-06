package borg.trikeshed.cas

import borg.trikeshed.ipfs.*
import borg.trikeshed.ipns.*
import borg.trikeshed.job.CasStore
import borg.trikeshed.lib.*
import kotlinx.coroutines.*

/** No source had the block: not the local store, no bitswap peer asked, and no gateway. */
class BlockUnavailable(val cid: IpnsCid) : IllegalStateException("block $cid is unavailable")

/**
 * Block exchange as a Kubo node does it, without Kubo: the local [cas] first, then bitswap 1.2 ([bitswap]) with the
 * providers the DHT ([dht]) names for the CID's multihash plus the fixed [peers], then the trustless [gateway].
 * Every block is checked against its CID before it is returned or admitted to [cas], which is also what [bitswap]
 * serves to peers ([served]). A drop-in for [KuboContextBlockExchange]: callers swap the instance, not the calls.
 */
class NativeContextBlockExchange(
    val cas: CasStore,
    val bitswap: BitswapEngine? = null,
    val dht: IpnsDht? = null,
    val peers: Series<Libp2pPeer> = emptySeriesOf(),
    val gateway: TrustlessGateway? = null,
    /** Providers to collect from the DHT before bitswap starts asking. */
    val providers: Int = 8,
) : ContextBlockExchange {
    companion object {
        const val MAX_BLOCK_BYTES = IpfsBlock.MAX_BLOCK

        /** [cas] as a block source for [BitswapEngine]: sha2-256 CIDs name CAS blocks by the same digest. */
        fun served(cas: CasStore): suspend (IpnsCid) -> ByteArray? = { cid -> local(cas, cid) }

        fun local(cas: CasStore, cid: IpnsCid): ByteArray? = IpfsBlock.inline(cid)
            ?: runCatching { UnixFsFile.contentId(cid) }.getOrNull()?.let(cas::get)
    }

    override suspend fun fetch(cid: IpnsCid, maxBytes: Int): ByteArray {
        require(maxBytes in 1..MAX_BLOCK_BYTES) { "maxBytes must be 1..$MAX_BLOCK_BYTES" }
        val block = local(cas, cid) ?: remote(cid) ?: throw BlockUnavailable(cid)
        if (block.size > maxBytes) throw BlockTooLarge(maxBytes)
        return block
    }

    suspend fun remote(cid: IpnsCid): ByteArray? {
        bitswap?.fetch(cid, candidates(cid))?.let { return admit(cid, it) }
        return gateway?.block(cid)?.let { admit(cid, it) }
    }

    /** [bytes], checked against [cid], into [cas] (an identity CID holds its bytes itself). */
    fun admit(cid: IpnsCid, bytes: ByteArray): ByteArray {
        check(IpfsBlock.verify(cid, bytes)) { "bytes do not match $cid" }
        if (IpfsBlock.inline(cid) == null) cas.put(bytes)
        return bytes
    }

    /** The fixed [peers], then the providers the DHT names; a provider named without an address is looked up. */
    suspend fun candidates(cid: IpnsCid): Series<Libp2pPeer> {
        val routing = dht ?: return peers
        val found = try { routing.findProviders(cid.multihash, providers).view.toList() } catch (failure: Exception) {
            currentCoroutineContext().ensureActive(); emptyList()
        }
        val dialable = found.mapNotNull { peer ->
            if (peer.addresses.size > 0) peer else try { routing.findPeer(peer.id) } catch (failure: Exception) {
                currentCoroutineContext().ensureActive(); null
            }
        }
        return (peers.view.toList() + dialable).toSeries()
    }

    override suspend fun publish(bytes: ByteArray): IpnsCid {
        require(bytes.size <= MAX_BLOCK_BYTES) { "a block is at most $MAX_BLOCK_BYTES bytes" }
        cas.put(bytes)
        return IpnsCid.raw(bytes)
    }

    /** The block is held in [cas] from now on, fetched if it is not there yet; [cas] keeps what it holds. */
    override suspend fun pin(cid: IpnsCid) {
        fetch(cid, MAX_BLOCK_BYTES)
    }

    /**
     * The UnixFS file under [root] to [sink], as `ipfs cat`. When the root is not local and no bitswap peer gives it,
     * the gateway's CAR of the whole DAG is admitted in one exchange; any block still missing is fetched one by one.
     */
    suspend fun file(root: IpnsCid, maxBytes: Long, sink: suspend (ByteArray) -> Unit): Long {
        if (local(cas, root) == null && bitswap?.fetch(root, candidates(root))?.let { admit(root, it) } == null)
            gateway?.car(root)?.view?.forEach { if (IpfsBlock.inline(it.a) == null) cas.put(it.b) }
        var written = 0L
        return UnixFsWalk.file(root, { fetch(it, MAX_BLOCK_BYTES) }, { bytes ->
            written += bytes.size
            check(written <= maxBytes) { "file under $root exceeds $maxBytes bytes" }
            sink(bytes)
        })
    }
}
