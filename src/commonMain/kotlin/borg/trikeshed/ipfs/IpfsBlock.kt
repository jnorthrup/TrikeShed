package borg.trikeshed.ipfs

import borg.trikeshed.ipns.*
import borg.trikeshed.lib.*

/**
 * What every source of blocks agrees on, as Kubo does: a block is believed only when its bytes hash to the multihash its
 * CID names. sha2-256 and identity are the hashes checked here; a CID naming any other hash is refused, not trusted.
 */
object IpfsBlock {
    const val RAW: ULong = 0x55u
    const val DAG_PB: ULong = 0x70u
    const val SHA2_256: ULong = 0x12u
    const val IDENTITY: ULong = 0x00u
    /** Kubo's bitswap block ceiling (boxo's maximum block size). */
    const val MAX_BLOCK = 2_097_152

    /** The multihash of [bytes] under [code], or null when [code] is a hash not checked here. */
    fun multihash(code: ULong, bytes: ByteArray): ByteArray? = when (code) {
        SHA2_256 -> IpnsEncoding.multihash(SHA2_256, IpnsEncoding.sha256(bytes))
        IDENTITY -> IpnsEncoding.multihash(IDENTITY, bytes)
        else -> null
    }

    fun verify(cid: IpnsCid, bytes: ByteArray): Boolean {
        val code = IpnsEncoding.multihashParts(cid.multihash).first
        return multihash(code, bytes)?.contentEquals(cid.multihash) == true
    }

    /** The bytes an identity CID carries inline, or null for a hashed CID. */
    fun inline(cid: IpnsCid): ByteArray? = IpnsEncoding.multihashParts(cid.multihash).let { (code, digest) ->
        if (code == IDENTITY) digest else null
    }

    /** A block named by a bitswap 1.1+ prefix (version, codec, multihash type, multihash length): its CID, hashed here. */
    fun fromPrefix(prefix: ByteArray, bytes: ByteArray): IpnsCid {
        val reader = IpnsVarint(prefix)
        val version = reader.read()
        val codec = reader.read()
        val code = reader.read()
        reader.read() // the length; this side always takes the hash's full digest
        require(reader.position == prefix.size && version <= 1uL) { "Malformed bitswap block prefix" }
        require(version == 1uL || codec == DAG_PB && code == SHA2_256) { "CIDv0 names only sha2-256 dag-pb" }
        return IpnsCid(codec, multihash(code, bytes) ?: throw IllegalArgumentException("Unchecked multihash type $code"))
    }

    /** The bitswap 1.1+ prefix for [cid]: CIDv1, its codec, its multihash type and digest length. */
    fun prefix(cid: IpnsCid): ByteArray = IpnsEncoding.multihashParts(cid.multihash).let { (code, digest) ->
        IpnsEncoding.varint(1u) + IpnsEncoding.varint(cid.codec) + IpnsEncoding.varint(code) + IpnsEncoding.varint(digest.size.toULong())
    }

    /**
     * A CID at the start of [bytes] (CIDv0 as a bare 34-byte sha2-256 multihash, or CIDv1) and how many bytes it took,
     * as CAR sections and dag-pb links carry them.
     */
    fun cidAt(bytes: ByteArray, at: Int): Join<IpnsCid, Int> {
        if (bytes.size - at >= 34 && bytes[at] == 0x12.toByte() && bytes[at + 1] == 32.toByte())
            return IpnsCid(DAG_PB, bytes.copyOfRange(at, at + 34)) j 34
        val reader = IpnsVarint(bytes.copyOfRange(at, minOf(bytes.size, at + 128)))
        require(reader.read() == 1uL) { "Expected CIDv1" }
        val codec = reader.read()
        val start = reader.position
        reader.read()
        val length = reader.read()
        require(length <= 64uL) { "Multihash digest too long" }
        val end = reader.position + length.toInt()
        require(at + end <= bytes.size) { "Truncated CID" }
        return IpnsCid(codec, bytes.copyOfRange(at + start, at + end)) j end
    }
}

/**
 * A dag-pb node as UnixFS writes one: its links in order, its UnixFS type, the file bytes it carries itself (a leaf
 * made without raw leaves, as CIDv0 adds are), and the file size it claims for its whole subtree.
 */
class UnixFsNode(val links: Series<IpnsCid>, val type: ULong, val data: ByteArray, val fileSize: ULong?) {
    companion object {
        const val RAW: ULong = 0u
        const val DIRECTORY: ULong = 1u
        const val FILE: ULong = 2u
        const val MAX_LINKS = 65_536

        /** PBNode: Data 1, Links 2 (PBLink: Hash 1, Name 2, Tsize 3). UnixFS Data: Type 1, Data 2, filesize 3, blocksizes 4. */
        fun decode(bytes: ByteArray): UnixFsNode {
            val fields = IpnsProtobuf.decode(bytes, IpfsBlock.MAX_BLOCK, MAX_LINKS + 1)
            val links = fields.filter { it.number == 2 }.map { link ->
                require(link.wireType == 2) { "Malformed dag-pb link" }
                val hash = IpnsProtobuf.decode(link.bytes, IpfsBlock.MAX_BLOCK, 16).filter { it.number == 1 }
                require(hash.size == 1 && hash[0].wireType == 2) { "dag-pb link without one Hash" }
                IpfsBlock.cidAt(hash[0].bytes, 0).also { require(it.b == hash[0].bytes.size) { "Trailing bytes after link CID" } }.a
            }
            val data = fields.filter { it.number == 1 }
            require(data.size == 1 && data[0].wireType == 2) { "dag-pb node without UnixFS data" }
            val unixfs = IpnsProtobuf.decode(data[0].bytes, IpfsBlock.MAX_BLOCK, MAX_LINKS + 8)
            val type = unixfs.singleOrNull { it.number == 1 }?.integer ?: throw IllegalArgumentException("UnixFS data without a type")
            return UnixFsNode(links.toSeries(), type, unixfs.singleOrNull { it.number == 2 }?.bytes ?: byteArrayOf(),
                unixfs.singleOrNull { it.number == 3 }?.integer)
        }
    }
}
