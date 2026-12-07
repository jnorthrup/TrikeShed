package borg.trikeshed.ipfs

import borg.trikeshed.ipns.*
import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.*

/**
 * CARv1 as a trustless gateway answers `?format=car`: varint header length, a dag-cbor header {version: 1, roots: [CID]},
 * then sections of varint length, CID, block. Each block is checked against its CID; one that does not match fails the read.
 */
object CarV1 {
    const val MAX_HEADER = 65_536

    fun read(bytes: ByteArray): Join<Series<IpnsCid>, Series<Join<IpnsCid, ByteArray>>> {
        var at = 0
        fun length(): Int {
            val reader = IpnsVarint(bytes.copyOfRange(at, minOf(bytes.size, at + 10)))
            val value = reader.read()
            at += reader.position
            require(value <= (bytes.size - at).toULong()) { "Truncated CAR section" }
            return value.toInt()
        }
        val headerSize = length()
        require(headerSize in 1..MAX_HEADER) { "CAR header size limit" }
        // dag-cbor: roots are tag-42 links, which the strict bounded decode refuses, so the header is read with work limits.
        val reader = Cbor.Reader(bytes.copyOfRange(at, at + headerSize), 0, maxDepth = 8, maxItems = 4096)
        val header = reader.readItem() as? Item.Map ?: throw IllegalArgumentException("CAR header is not a map")
        require(reader.pos == headerSize) { "Trailing bytes after the CAR header" }
        at += headerSize
        fun field(name: String) = header.entries.view.firstOrNull { it.a == name }?.b
        require((field("version") as? Item.Num)?.value == 1L) { "Only CARv1 is read" }
        val roots = ((field("roots") as? Item.Arr)?.items ?: emptySeriesOf()) α { root ->
            val link = ((root as? Item.Tag)?.takeIf { it.tag == 42uL }?.item as? Item.Bin)?.value
            require(link != null && link.isNotEmpty() && link[0] == 0.toByte()) { "CAR root is not a CID link" }
            IpfsBlock.cidAt(link, 1).a
        }
        val blocks = mutableListOf<Join<IpnsCid, ByteArray>>()
        while (at < bytes.size) {
            val section = length()
            val end = at + section
            val (cid, width) = IpfsBlock.cidAt(bytes.copyOfRange(at, end), 0)
            val block = bytes.copyOfRange(at + width, end)
            require(block.size <= IpfsBlock.MAX_BLOCK && IpfsBlock.verify(cid, block)) { "CAR block does not match $cid" }
            blocks += cid j block
            at = end
        }
        return roots.toList().toSeries() j blocks.toSeries()
    }
}
